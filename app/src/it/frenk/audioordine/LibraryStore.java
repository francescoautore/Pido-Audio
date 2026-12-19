package it.frenk.audioordine;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

final class LibraryStore extends SQLiteOpenHelper {
    static final int ALL = 0;
    static final int MUSIC = 1;
    static final int VOICE = 2;
    private static final String TRACK_COLUMNS = "t.id,t.name,t.ext,t.category,t.uncertain,t.folder,t.duration";
    private static final String DELETED_SUFFIX = ".audio.deleted";
    private static final Object DELETE_LOCK = new Object();
    private final File audioDirectory;

    LibraryStore(Context context) {
        super(context, "audio-library.db", null, 1);
        audioDirectory = new File(context.getFilesDir(), "audio");
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE folders (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE)");
        db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE)");
        db.execSQL("CREATE TABLE tracks (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, ext TEXT NOT NULL,"
                + " category INTEGER NOT NULL CHECK(category IN (1,2)), uncertain INTEGER NOT NULL, folder INTEGER"
                + " REFERENCES folders(id) ON DELETE SET NULL, duration INTEGER NOT NULL, digest TEXT NOT NULL UNIQUE)");
        db.execSQL("CREATE TABLE members (position INTEGER PRIMARY KEY, playlist INTEGER NOT NULL"
                + " REFERENCES playlists(id) ON DELETE CASCADE, track TEXT NOT NULL REFERENCES tracks(id)"
                + " ON DELETE CASCADE, UNIQUE(playlist,track))");
        db.execSQL("CREATE INDEX members_playlist ON members(playlist,position)");
        db.execSQL("CREATE TABLE sources (uri TEXT PRIMARY KEY NOT NULL, revision TEXT NOT NULL,"
                + " track TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Versione archivio sconosciuta");
    }

    File directory() {
        return audioDirectory;
    }

    File file(String id) {
        return new File(audioDirectory, id + ".audio");
    }

    void deleteTrack(String id) throws IOException {
        synchronized (DELETE_LOCK) {
            File audio = file(id);
            File staged = new File(audioDirectory, id + DELETED_SUFFIX);
            // Stage the file so it can be restored if the database change fails.
            if (audio.exists()) Files.move(audio.toPath(), staged.toPath());
            try {
                getWritableDatabase().delete("tracks", "id=?", new String[]{id});
            } finally {
                recoverDeletion(staged, id);
            }
        }
    }

    void recoverDeletions() {
        synchronized (DELETE_LOCK) {
            File[] stagedFiles = audioDirectory.listFiles((dir, name) -> name.endsWith(DELETED_SUFFIX));
            if (stagedFiles == null) return;
            for (File staged : stagedFiles) {
                String name = staged.getName();
                recoverDeletion(staged, name.substring(0, name.length() - DELETED_SUFFIX.length()));
            }
        }
    }

    private void recoverDeletion(File staged, String id) {
        if (!staged.exists()) return;
        if (track(id) == null) staged.delete();
        else staged.renameTo(file(id));
    }

    boolean hasSource(String uri, String revision) {
        if (revision == null) return false;
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT 1 FROM sources WHERE uri=? AND revision=?", new String[]{uri, revision})) {
            return cursor.moveToFirst();
        }
    }

    String trackForDigest(String digest) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT id FROM tracks WHERE digest=?", new String[]{digest})) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    void noteSource(String uri, String revision, String id) {
        if (revision == null) return;
        ContentValues values = new ContentValues();
        values.put("uri", uri);
        values.put("revision", revision);
        values.put("track", id);
        getWritableDatabase().replaceOrThrow("sources", null, values);
    }

    void add(Track track, String digest, String uri, String revision) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("id", track.id);
            values.put("name", track.name);
            values.put("ext", track.ext);
            values.put("category", track.category);
            values.put("uncertain", track.uncertain ? 1 : 0);
            values.put("duration", track.duration);
            values.put("digest", digest);
            db.insertOrThrow("tracks", null, values);
            noteSource(uri, revision, track.id);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    List<Track> tracks(int category, long folder, long playlist) {
        String sql = "SELECT " + TRACK_COLUMNS + " FROM tracks t";
        String[] args = null;
        if (playlist > 0) {
            sql += " JOIN members m ON m.track=t.id WHERE m.playlist=? ORDER BY m.position";
            args = new String[]{Long.toString(playlist)};
        } else {
            if (folder > 0) {
                sql += " WHERE t.folder=?";
                args = new String[]{Long.toString(folder)};
            } else if (category != ALL) {
                sql += " WHERE t.category=?";
                args = new String[]{Integer.toString(category)};
            }
            sql += " ORDER BY t.name COLLATE NOCASE,t.id";
        }
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, args)) {
            List<Track> items = new ArrayList<>();
            while (cursor.moveToNext()) {
                items.add(new Track(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                        cursor.getInt(3), cursor.getInt(4) != 0, cursor.getLong(5), cursor.getLong(6)));
            }
            return items;
        }
    }

    Track track(String id) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT " + TRACK_COLUMNS + " FROM tracks t WHERE t.id=?", new String[]{id})) {
            if (!cursor.moveToFirst()) return null;
            return new Track(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                    cursor.getInt(3), cursor.getInt(4) != 0, cursor.getLong(5), cursor.getLong(6));
        }
    }

    void rename(Track track, String name) {
        ContentValues values = new ContentValues();
        values.put("name", name);
        update(track.id, values);
    }

    void categorize(Track track, int category) {
        ContentValues values = new ContentValues();
        values.put("category", category);
        values.put("uncertain", 0);
        update(track.id, values);
    }

    void move(Track track, long folder) {
        ContentValues values = new ContentValues();
        if (folder > 0) values.put("folder", folder);
        else values.putNull("folder");
        update(track.id, values);
    }

    private void update(String id, ContentValues values) {
        getWritableDatabase().update("tracks", values, "id=?", new String[]{id});
    }

    List<Group> groups(boolean playlists) {
        String table = playlists ? "playlists" : "folders";
        String count = playlists ? "members.playlist" : "tracks.folder";
        String child = playlists ? "members" : "tracks";
        String sql = "SELECT g.id,g.name,COUNT(" + count + ") FROM " + table + " g LEFT JOIN "
                + child + " ON " + count + "=g.id GROUP BY g.id ORDER BY g.name COLLATE NOCASE";
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, null)) {
            List<Group> result = new ArrayList<>();
            while (cursor.moveToNext()) {
                result.add(new Group(cursor.getLong(0), cursor.getString(1), cursor.getInt(2)));
            }
            return result;
        }
    }

    long createGroup(boolean playlists, String name) {
        ContentValues values = new ContentValues();
        values.put("name", name);
        return getWritableDatabase().insertOrThrow(playlists ? "playlists" : "folders", null, values);
    }

    void renameGroup(boolean playlists, long id, String name) {
        ContentValues values = new ContentValues();
        values.put("name", name);
        getWritableDatabase().update(playlists ? "playlists" : "folders", values, "id=?",
                new String[]{Long.toString(id)});
    }

    void removeGroup(boolean playlists, long id) {
        getWritableDatabase().delete(playlists ? "playlists" : "folders", "id=?", new String[]{Long.toString(id)});
    }

    boolean addMember(long playlist, Track track) {
        ContentValues values = new ContentValues();
        values.put("playlist", playlist);
        values.put("track", track.id);
        return getWritableDatabase().insertWithOnConflict("members", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    void removeMember(long playlist, Track track) {
        getWritableDatabase().delete("members", "playlist=? AND track=?",
                new String[]{Long.toString(playlist), track.id});
    }

    static final class Track {
        final String id;
        final String name;
        final String ext;
        final int category;
        final boolean uncertain;
        final long folder;
        final long duration;

        Track(String id, String name, String ext, int category, boolean uncertain, long folder, long duration) {
            this.id = id;
            this.name = name;
            this.ext = ext;
            this.category = category;
            this.uncertain = uncertain;
            this.folder = folder;
            this.duration = duration;
        }
    }

    static final class Group {
        final long id;
        final String name;
        final int count;

        Group(long id, String name, int count) {
            this.id = id;
            this.name = name;
            this.count = count;
        }
    }
}
