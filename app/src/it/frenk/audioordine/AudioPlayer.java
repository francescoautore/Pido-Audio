package it.frenk.audioordine;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class AudioPlayer {
    interface Listener {
        void changed();
        void failed();
    }

    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private final AudioAttributes attributes;
    private final LibraryStore library;
    private final Listener listener;
    private final List<String> queue = new ArrayList<>();
    private MediaPlayer engine;
    private int index;
    private boolean ready;
    private boolean autoStart;
    private boolean running;
    private boolean resumeAfterFocus;

    AudioPlayer(Context context, LibraryStore library, Listener listener) {
        this.library = library;
        this.listener = listener;
        audio = context.getSystemService(AudioManager.class);
        attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(this::focusChanged).build();
    }

    String current() {
        return queue.isEmpty() ? null : queue.get(index);
    }

    void remove(String id) {
        int position = queue.indexOf(id);
        if (position < 0) return;
        queue.remove(position);
        if (position == index) {
            close();
            index = Math.max(0, Math.min(index, queue.size() - 1));
        } else if (position < index) {
            index--;
        }
        listener.changed();
    }

    void play(List<LibraryStore.Track> tracks, LibraryStore.Track selected) {
        queue.clear();
        for (LibraryStore.Track track : tracks) queue.add(track.id);
        index = queue.indexOf(selected.id);
        if (index < 0) {
            queue.add(selected.id);
            index = queue.size() - 1;
        }
        load();
    }

    private void load() {
        releaseEngine();
        if (current() == null) return;
        try {
            MediaPlayer next = new MediaPlayer();
            engine = next;
            next.setAudioAttributes(attributes);
            next.setDataSource(library.file(current()).getAbsolutePath());
            next.setOnPreparedListener(prepared -> {
                if (engine != prepared) return;
                ready = true;
                if (autoStart) start();
                listener.changed();
            });
            next.setOnCompletionListener(ended -> {
                if (engine != ended) return;
                running = false;
                if (hasNext()) skip(1);
                else {
                    audio.abandonAudioFocusRequest(focus);
                    ended.seekTo(0);
                    listener.changed();
                }
            });
            next.setOnErrorListener((failed, what, extra) -> {
                if (engine == failed) fail();
                return true;
            });
            autoStart = true;
            next.prepareAsync();
            listener.changed();
        } catch (IOException | RuntimeException error) {
            fail();
        }
    }

    private void fail() {
        releaseEngine();
        audio.abandonAudioFocusRequest(focus);
        listener.failed();
        listener.changed();
    }

    void toggle() {
        if (current() == null) return;
        if (engine == null) load();
        else if (!ready) {
            autoStart = !autoStart;
            listener.changed();
        } else if (running) pause();
        else start();
    }

    private void start() {
        if (ready && !running && audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            engine.start();
            running = true;
            listener.changed();
        }
    }

    private void focusChanged(int change) {
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (resumeAfterFocus && engine != null) {
                resumeAfterFocus = false;
                start();
            }
            return;
        }
        boolean canResume = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
        resumeAfterFocus = canResume && ready && running;
        pauseEngine();
        if (!canResume) audio.abandonAudioFocusRequest(focus);
    }

    void pause() {
        resumeAfterFocus = false;
        pauseEngine();
        audio.abandonAudioFocusRequest(focus);
    }

    private void pauseEngine() {
        autoStart = false;
        if (ready && running) {
            engine.pause();
            running = false;
        }
        listener.changed();
    }

    boolean playing() {
        return running || (engine != null && !ready && autoStart);
    }

    boolean hasNext() {
        return index + 1 < queue.size();
    }

    void skip(int direction) {
        int position = index + direction;
        if (direction < 0 && (position < 0 || elapsed() > 3000)) {
            seek(0);
            return;
        }
        if (position >= 0 && position < queue.size()) {
            index = position;
            load();
        }
    }

    int duration() {
        return ready ? Math.max(0, engine.getDuration()) : 0;
    }

    int elapsed() {
        return ready ? Math.max(0, engine.getCurrentPosition()) : 0;
    }

    void seek(int position) {
        if (ready) engine.seekTo(position);
    }

    String queuePosition() {
        return queue.isEmpty() ? "" : (index + 1) + " / " + queue.size();
    }

    void close() {
        releaseEngine();
        audio.abandonAudioFocusRequest(focus);
    }

    private void releaseEngine() {
        ready = false;
        running = false;
        autoStart = false;
        resumeAfterFocus = false;
        if (engine != null) {
            engine.release();
            engine = null;
        }
    }
}
