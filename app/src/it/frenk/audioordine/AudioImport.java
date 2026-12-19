package it.frenk.audioordine;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.UUID;

final class AudioImport {
    private final ContentResolver resolver;
    private final LibraryStore library;

    AudioImport(Context context, LibraryStore library) {
        resolver = context.getContentResolver();
        this.library = library;
    }

    boolean add(Uri uri, String revision, AudioClassifier classifier) throws IOException {
        if (library.hasSource(uri.toString(), revision)) return false;
        File directory = library.directory();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Archivio non disponibile");
        String id = UUID.randomUUID().toString();
        File temporary = File.createTempFile("import-", ".part", directory);
        try {
            String name = fileName(uri);
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
            if (dot > 0) name = name.substring(0, dot);
            String digest = copy(uri, temporary);
            String duplicate = library.trackForDigest(digest);
            if (duplicate != null) {
                library.noteSource(uri.toString(), revision, duplicate);
                return false;
            }
            long duration = duration(temporary);
            AudioClassifier.Result result = new AudioClassifier.Result(false, true);
            if (classifier != null) {
                try {
                    result = classifier.analyze(temporary, duration);
                } catch (IOException | RuntimeException ignored) {
                    // Keep the playable import available for manual review.
                }
            }
            File destination = library.file(id);
            if (!temporary.renameTo(destination)) throw new IOException("Impossibile salvare il file");
            try {
                LibraryStore.Track track = new LibraryStore.Track(id, name, extension,
                        result.music ? LibraryStore.MUSIC : LibraryStore.VOICE, result.uncertain, 0, duration);
                library.add(track, digest, uri.toString(), revision);
            } catch (RuntimeException error) {
                destination.delete();
                throw error;
            }
            return true;
        } finally {
            temporary.delete();
        }
    }

    private long duration(File file) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            MediaFormat track = AudioClassifier.selectAudio(extractor);
            return track.containsKey(MediaFormat.KEY_DURATION) ? track.getLong(MediaFormat.KEY_DURATION) / 1000 : 0;
        } finally {
            extractor.release();
        }
    }

    private String fileName(Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.trim().isEmpty()) return name;
            }
        } catch (RuntimeException ignored) {
            // Some document providers only expose the stream.
        }
        return "Audio importato";
    }

    private String copy(Uri uri, File temporary) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        try (InputStream source = resolver.openInputStream(uri);
             FileOutputStream target = new FileOutputStream(temporary)) {
            if (source == null) throw new IOException("File non disponibile");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = source.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Importazione interrotta");
                target.write(buffer, 0, count);
                digest.update(buffer, 0, count);
            }
            target.getFD().sync();
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value & 255) >>> 4, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }
}
