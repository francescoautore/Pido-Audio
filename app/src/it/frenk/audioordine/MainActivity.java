package it.frenk.audioordine;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import it.frenk.audioordine.LibraryStore.Group;
import it.frenk.audioordine.LibraryStore.Track;

public final class MainActivity extends Activity {
    private static final int PICK_AUDIO = 21;
    private static final int SCAN_AUDIO = 22;
    private static final int BG = Color.rgb(16, 20, 23);
    private static final int SURFACE = Color.rgb(28, 35, 40);
    private static final int BORDER = Color.rgb(54, 65, 72);
    private static final int TEXT = Color.rgb(240, 244, 241);
    private static final int MUTED = Color.rgb(174, 188, 189);
    private static final int GREEN = Color.rgb(185, 248, 131);
    private static final int LAVENDER = Color.rgb(213, 192, 255);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<Uri, String> pending = new LinkedHashMap<>();
    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (player != null) player.pause();
        }
    };
    private LibraryStore library;
    private AudioPlayer player;
    private LinearLayout root, heading, content, nav, playerPanel;
    private ScrollView scroll;
    private TextView status, playerTitle, playButton, nextButton, playedTime, totalTime, queueCounter;
    private SeekBar seek;
    private int tab, category, added, duplicates, failed, attempted;
    private Group group;
    private String query = "";
    private boolean busy, scanPending, scrubbing, alive;
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!alive) return;
            updatePosition();
            ui.postDelayed(this, 350);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        alive = true;
        library = new LibraryStore(getApplicationContext());
        library.recoverDeletions();
        player = new AudioPlayer(this, library, new AudioPlayer.Listener() {
            @Override public void changed() { renderPlayer(); }
            @Override public void failed() { toast("Impossibile riprodurre questo audio"); }
        });
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        IntentFilter noisy = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unplugged, noisy, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(unplugged, noisy);
        buildLayout();
        renderPage();
        ui.post(clock);
        if (state == null) acceptShared(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        acceptShared(intent);
    }

    private void acceptShared(Intent intent) {
        if (intent == null) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) uris.add(uri);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) uris.addAll(streams);
        }
        enqueue(uris);
    }

    private void buildLayout() {
        root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(18), dp(12), dp(18), dp(5));
        setContentView(root);

        heading = column();
        root.addView(heading, full());
        status = text("", 13, GREEN, true);
        status.setVisibility(View.GONE);
        status.setPadding(dp(6), dp(2), dp(6), dp(8));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, full());

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        content = column();
        content.setPadding(0, dp(5), 0, dp(10));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        buildPlayer();
        nav = row();
        nav.setPadding(0, dp(5), 0, dp(3));
        root.addView(nav, full());
    }

    private void renderPage() {
        heading.removeAllViews();
        LinearLayout bar = row();
        if (group != null) {
            TextView back = icon("‹", "Torna all’elenco", this::back);
            bar.addView(back, new LinearLayout.LayoutParams(dp(42), dp(48)));
        }
        TextView title = text(group != null ? group.name : "AudioOrdine", group != null ? 25 : 30, TEXT, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView plus = pill("+  Importa", 14, GREEN, BG, this::importMenu);
        bar.addView(plus, new LinearLayout.LayoutParams(-2, dp(44)));
        heading.addView(bar, full());

        if (tab == 0) {
            LinearLayout chips = row();
            chips.setPadding(0, dp(10), 0, dp(7));
            String[] labels = {"Tutti", "Musica", "Vocali"};
            for (int i = 0; i < labels.length; i++) {
                final int value = i;
                TextView chip = pill(labels[i], 14, category == i ? GREEN : SURFACE,
                        category == i ? BG : TEXT, () -> {
                            category = value;
                            renderPage();
                        });
                chip.setSelected(category == i);
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(43), 1);
                if (i > 0) size.leftMargin = dp(7);
                chips.addView(chip, size);
            }
            heading.addView(chips, full());
        }
        renderContent();
        renderNavigation();
        renderPlayer();
        scroll.scrollTo(0, 0);
    }

    private void renderNavigation() {
        nav.removeAllViews();
        String[] names = {"Audio", "Cartelle", "Playlist"};
        for (int i = 0; i < names.length; i++) {
            final int destination = i;
            TextView button = pill(names[i], 14, tab == i ? GREEN : BG, tab == i ? BG : MUTED, () -> {
                tab = destination;
                group = null;
                query = "";
                hideKeyboard();
                renderPage();
            });
            button.setSelected(tab == i);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(46), 1);
            size.leftMargin = i == 0 ? 0 : dp(5);
            nav.addView(button, size);
        }
    }

    private void renderContent() {
        if (tab != 0 && group == null) {
            renderGroups();
            return;
        }
        content.removeAllViews();
        LinearLayout listing = column();
        if (tab == 0) {
            EditText search = new EditText(this);
            search.setTextColor(TEXT);
            search.setHintTextColor(MUTED);
            search.setTextSize(15);
            search.setSingleLine(true);
            search.setHint("Cerca per nome");
            search.setContentDescription("Cerca audio per nome");
            search.setPadding(dp(14), 0, dp(14), 0);
            search.setBackground(box(SURFACE, 13));
            search.setText(query);
            content.setFocusableInTouchMode(true);
            content.requestFocus();
            content.addView(search, new LinearLayout.LayoutParams(-1, dp(46)));
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    query = s.toString();
                    renderTracks(listing);
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        } else {
            LinearLayout controls = row();
            TextView add = pill("+  Aggiungi audio", 14, SURFACE, GREEN, this::addToGroupDialog);
            controls.addView(add, new LinearLayout.LayoutParams(0, dp(45), 1));
            TextView options = icon("⋮", "Opzioni raccolta", () -> groupOptions(group));
            controls.addView(options, new LinearLayout.LayoutParams(dp(48), dp(45)));
            content.addView(controls, full());
        }
        content.addView(listing, full());
        renderTracks(listing);
    }

    private void renderTracks(LinearLayout listing) {
        listing.removeAllViews();
        List<Track> tracks = library.tracks(tab == 0 ? category : LibraryStore.ALL,
                tab == 1 && group != null ? group.id : 0, tab == 2 && group != null ? group.id : 0);
        List<Track> visible = new ArrayList<>();
        String search = tab == 0 ? query.trim().toLowerCase(Locale.ROOT) : "";
        for (Track track : tracks) {
            if (search.isEmpty() || track.name.toLowerCase(Locale.ROOT).contains(search)) visible.add(track);
        }
        String count = visible.size() == 1 ? "1 audio" : visible.size() + " audio";
        LinearLayout summary = row();
        TextView label = text(count, 13, MUTED, true);
        label.setGravity(Gravity.CENTER_VERTICAL);
        summary.addView(label, new LinearLayout.LayoutParams(0, dp(48), 1));
        if (visible.size() > 1) {
            TextView playAll = pill("▶  Riproduci", 13, SURFACE, GREEN, () -> {
                hideKeyboard();
                player.play(visible, visible.get(0));
            });
            summary.addView(playAll, new LinearLayout.LayoutParams(-2, dp(40)));
        }
        listing.addView(summary, full());
        if (visible.isEmpty()) {
            if (!search.isEmpty()) empty(listing, "Nessun risultato", "Prova un altro nome.");
            else if (group != null) empty(listing, "Qui è ancora vuoto", "Tocca Aggiungi audio per iniziare.");
            else if (category != LibraryStore.ALL) empty(listing, "Nessun audio in questa categoria",
                    "Gli audio importati verranno classificati automaticamente.");
            else empty(listing, "La tua raccolta audio", "Tocca Importa per scegliere i file dal telefono.");
            return;
        }
        appendTrackRows(listing, visible, 0);
    }

    private void appendTrackRows(LinearLayout listing, List<Track> visible, int start) {
        int end = Math.min(visible.size(), start + 75);
        for (Track track : visible.subList(start, end)) {
            String detail = track.category == LibraryStore.MUSIC ? "Musica" : "Vocale";
            if (!track.ext.isEmpty()) detail += " · " + track.ext.toUpperCase(Locale.ROOT);
            if (track.duration > 0) detail += " · " + time(track.duration);
            if (track.uncertain) detail += " · Da verificare";
            boolean music = track.category == LibraryStore.MUSIC;
            LinearLayout item = card(music ? "♫" : "≋", track.name, detail, music ? GREEN : LAVENDER,
                    () -> {
                        hideKeyboard();
                        player.play(visible, track);
                    });
            TextView more = icon("⋮", "Opzioni per " + track.name, null);
            more.setOnClickListener(v -> trackMenu(more, track));
            item.addView(more, new LinearLayout.LayoutParams(dp(47), dp(52)));
            addCard(listing, item);
        }
        if (end < visible.size()) {
            TextView next = pill("Mostra altri audio", 14, SURFACE, GREEN, null);
            next.setFocusable(true);
            ripple(next);
            next.setOnClickListener(v -> {
                listing.removeView(next);
                appendTrackRows(listing, visible, end);
            });
            listing.addView(next, new LinearLayout.LayoutParams(-1, dp(45)));
        }
    }

    private void renderGroups() {
        content.removeAllViews();
        boolean playlists = tab == 2;
        String label = playlists ? "Playlist" : "Cartelle";
        LinearLayout bar = row();
        bar.setPadding(0, dp(7), 0, dp(10));
        TextView title = text(label, 23, TEXT, true);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView add = pill(playlists ? "+ Nuova playlist" : "+ Nuova cartella", 13, SURFACE, GREEN,
                () -> createGroup(playlists, id -> renderContent()));
        bar.addView(add, new LinearLayout.LayoutParams(-2, dp(43)));
        content.addView(bar, full());
        List<Group> groups = library.groups(playlists);
        if (groups.isEmpty()) {
            empty(content, playlists ? "Crea la prima playlist" : "Crea la prima cartella",
                    playlists ? "Raccogli musica e vocali nella sequenza che preferisci."
                            : "Raggruppa i tuoi audio per argomento, progetto o artista.");
            return;
        }
        for (Group item : groups) {
            LinearLayout entry = card(playlists ? "♫" : "▤", item.name,
                    item.count == 1 ? "1 audio" : item.count + " audio", playlists ? GREEN : LAVENDER, () -> {
                        group = item;
                        renderPage();
                    });
            TextView more = icon("⋮", "Opzioni per " + item.name, () -> groupOptions(item));
            entry.addView(more, new LinearLayout.LayoutParams(dp(47), dp(52)));
            addCard(content, entry);
        }
    }

    private void trackMenu(View anchor, Track track) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("Rinomina").setOnMenuItemClickListener(item -> {
            nameDialog("Rinomina audio", track.name, value -> {
                library.rename(track, value);
                refresh();
            });
            return true;
        });
        menu.getMenu().add(track.category == LibraryStore.MUSIC ? "Classifica come vocale" : "Classifica come musica")
                .setOnMenuItemClickListener(item -> {
                    library.categorize(track, track.category == LibraryStore.MUSIC ? LibraryStore.VOICE : LibraryStore.MUSIC);
                    refresh();
                    return true;
                });
        if (track.uncertain) {
            menu.getMenu().add("Conferma categoria").setOnMenuItemClickListener(item -> {
                library.categorize(track, track.category);
                refresh();
                return true;
            });
        }
        menu.getMenu().add("Sposta in una cartella").setOnMenuItemClickListener(item -> {
            chooseGroup(false, track);
            return true;
        });
        menu.getMenu().add("Aggiungi a una playlist").setOnMenuItemClickListener(item -> {
            chooseGroup(true, track);
            return true;
        });
        if (group != null) {
            final long groupId = group.id;
            final boolean playlist = tab == 2;
            menu.getMenu().add(playlist ? "Rimuovi dalla playlist" : "Togli da questa cartella")
                    .setOnMenuItemClickListener(item -> {
                        if (playlist) library.removeMember(groupId, track);
                        else library.move(track, 0);
                        refresh();
                        return true;
                    });
        }
        menu.getMenu().add("Elimina audio").setOnMenuItemClickListener(item -> {
            confirmDeleteTrack(track);
            return true;
        });
        menu.show();
    }

    private void confirmDeleteTrack(Track track) {
        new AlertDialog.Builder(this).setTitle("Eliminare “" + track.name + "”?")
                .setMessage("La copia importata verrà cancellata da AudioOrdine, comprese le cartelle e le playlist. "
                        + "Il file originale sul telefono verrà conservato.")
                .setNegativeButton("Annulla", null)
                .setPositiveButton("Elimina", (dialog, button) -> worker.execute(() -> {
                    try {
                        library.deleteTrack(track.id);
                    } catch (IOException | RuntimeException error) {
                        ui.post(() -> {
                            if (alive) toast("Impossibile eliminare questo audio");
                        });
                        return;
                    }
                    ui.post(() -> {
                        if (!alive) return;
                        player.remove(track.id);
                        refresh();
                        toast("Audio eliminato");
                    });
                })).show();
    }

    private void chooseGroup(boolean playlist, Track track) {
        List<Group> groups = library.groups(playlist);
        String[] choices = new String[groups.size() + 1];
        choices[0] = playlist ? "+ Nuova playlist" : "+ Nuova cartella";
        for (int i = 0; i < groups.size(); i++) choices[i + 1] = groups.get(i).name;
        Consumer<Long> apply = id -> {
            if (playlist) {
                toast(library.addMember(id, track) ? "Aggiunto alla playlist" : "Già presente nella playlist");
            } else {
                library.move(track, id);
                toast("Spostato nella cartella");
            }
            refresh();
        };
        new AlertDialog.Builder(this).setTitle(playlist ? "Scegli playlist" : "Scegli cartella")
                .setItems(choices, (dialog, selected) -> {
                    if (selected == 0) createGroup(playlist, apply);
                    else apply.accept(groups.get(selected - 1).id);
                }).setNegativeButton("Annulla", null).show();
    }

    private void groupOptions(Group selected) {
        boolean playlists = tab == 2;
        new AlertDialog.Builder(this).setTitle(selected.name)
                .setItems(new String[]{"Rinomina", "Elimina " + (playlists ? "playlist" : "cartella")}, (dialog, which) -> {
                    if (which == 0) {
                        nameDialog("Rinomina", selected.name, name -> {
                            library.renameGroup(playlists, selected.id, name);
                            if (group != null) group = new Group(selected.id, name, selected.count);
                            renderPage();
                        });
                    } else {
                        new AlertDialog.Builder(this).setTitle("Eliminare “" + selected.name + "”?")
                                .setMessage("Gli audio resteranno nella raccolta.")
                                .setNegativeButton("Annulla", null).setPositiveButton("Elimina", (confirm, button) -> {
                                    library.removeGroup(playlists, selected.id);
                                    group = null;
                                    renderPage();
                                }).show();
                    }
                }).setNegativeButton("Chiudi", null).show();
    }

    private void addToGroupDialog() {
        boolean playlist = tab == 2;
        long groupId = group.id;
        List<Track> items = library.tracks(LibraryStore.ALL, 0, 0);
        List<Track> selected = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        List<String> existing = new ArrayList<>();
        if (playlist) {
            for (Track member : library.tracks(LibraryStore.ALL, 0, groupId)) existing.add(member.id);
        }
        for (Track track : items) {
            if (playlist ? existing.contains(track.id) : track.folder == groupId) continue;
            selected.add(track);
            labels.add(track.name + (track.ext.isEmpty() ? "" : " · " + track.ext));
        }
        if (selected.isEmpty()) {
            toast(items.isEmpty() ? "Importa prima degli audio" : "Tutti gli audio sono già presenti");
            return;
        }
        List<Track> checked = new ArrayList<>();
        new AlertDialog.Builder(this).setTitle(playlist ? "Aggiungi alla playlist" : "Sposta nella cartella")
                .setMultiChoiceItems(labels.toArray(new String[0]), null, (dialog, index, enabled) -> {
                    Track track = selected.get(index);
                    if (enabled) checked.add(track);
                    else checked.remove(track);
                }).setNegativeButton("Annulla", null).setPositiveButton(playlist ? "Aggiungi" : "Sposta", (dialog, which) -> {
                    for (Track track : checked) {
                        if (playlist) library.addMember(groupId, track);
                        else library.move(track, groupId);
                    }
                    refresh();
                }).show();
    }

    private void createGroup(boolean playlists, Consumer<Long> next) {
        nameDialog(playlists ? "Nuova playlist" : "Nuova cartella", "",
                value -> next.accept(library.createGroup(playlists, value)));
    }

    private void nameDialog(String title, String value, Consumer<String> action) {
        LinearLayout body = column();
        body.setPadding(dp(22), dp(6), dp(22), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Nome");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});
        name.setText(value);
        name.selectAll();
        body.addView(name, full());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(body)
                .setNegativeButton("Annulla", null).setPositiveButton("Salva", null).create();
        dialog.setOnShowListener(d -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            save.setOnClickListener(v -> {
                String entered = name.getText().toString().trim();
                if (entered.isEmpty()) {
                    name.setError("Inserisci un nome");
                    return;
                }
                try {
                    action.accept(entered);
                    dialog.dismiss();
                } catch (SQLiteConstraintException duplicate) {
                    name.setError("Questo nome è già in uso");
                }
            });
            name.requestFocus();
        });
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private void importMenu() {
        hideKeyboard();
        new AlertDialog.Builder(this).setTitle("Importa audio")
                .setItems(new String[]{"Scegli file", "Cerca audio sul telefono"}, (dialog, selected) -> {
                    if (selected == 0) pickAudio();
                    else scanWithPermission();
                }).setNegativeButton("Annulla", null).show();
    }

    private void pickAudio() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.setType("audio/*");
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(picker, PICK_AUDIO);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_AUDIO || resultCode != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) uris.add(clips.getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        enqueue(uris);
    }

    private String mediaPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private void scanWithPermission() {
        String permission = mediaPermission();
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            scanPending = true;
            startPending();
        } else requestPermissions(new String[]{permission}, SCAN_AUDIO);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != SCAN_AUDIO) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            scanPending = true;
            startPending();
        } else toast("Puoi importare gli audio con Scegli file.");
    }

    private void enqueue(List<Uri> uris) {
        for (Uri uri : uris) {
            if (uri != null && "content".equals(uri.getScheme())) pending.put(uri, null);
        }
        startPending();
    }

    private void startPending() {
        if (busy || (pending.isEmpty() && !scanPending)) return;
        Map<Uri, String> batch = new LinkedHashMap<>(pending);
        boolean scan = scanPending;
        pending.clear();
        scanPending = false;
        busy = true;
        added = duplicates = failed = attempted = 0;
        showStatus(scan ? "Ricerca audio sul telefono…" : "Importazione in corso…");
        worker.execute(() -> importBatch(batch, scan));
    }

    private void importBatch(Map<Uri, String> batch, boolean scan) {
        boolean scanError = false;
        if (scan) {
            try {
                findAudio(batch);
            } catch (RuntimeException error) {
                scanError = true;
            }
        }
        AudioClassifier analyzer = null;
        if (!batch.isEmpty()) {
            try {
                analyzer = new AudioClassifier(getApplicationContext());
            } catch (IOException | RuntimeException | LinkageError ignored) {
                // Imported files stay available and are marked for category review.
            }
        }
        AudioImport importer = new AudioImport(getApplicationContext(), library);
        try {
            int position = 0;
            for (Map.Entry<Uri, String> entry : batch.entrySet()) {
                if (Thread.currentThread().isInterrupted()) break;
                int current = ++position;
                int total = batch.size();
                if (current == 1 || current == total || current % 5 == 0) {
                    ui.post(() -> {
                        if (alive) showStatus("Analisi audio " + current + " di " + total + "…");
                    });
                }
                boolean result = false;
                boolean error = false;
                try {
                    result = importer.add(entry.getKey(), entry.getValue(), analyzer);
                } catch (IOException | RuntimeException failure) {
                    error = true;
                }
                boolean imported = result;
                boolean failedImport = error;
                ui.post(() -> {
                    if (!alive) return;
                    attempted++;
                    if (failedImport) failed++;
                    else if (imported) added++;
                    else duplicates++;
                });
            }
        } finally {
            if (analyzer != null) analyzer.close();
            boolean error = scanError;
            ui.post(() -> finishImport(error));
        }
    }

    private void findAudio(Map<Uri, String> batch) {
        Uri collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] columns = {"_id", "date_modified", "_size"};
        try (Cursor cursor = getContentResolver().query(collection, columns, null, null, "_id")) {
            if (cursor == null) throw new IllegalStateException("Raccolta non disponibile");
            while (cursor.moveToNext() && !Thread.currentThread().isInterrupted()) {
                Uri uri = ContentUris.withAppendedId(collection, cursor.getLong(0));
                String revision = cursor.getLong(1) + "/" + cursor.getLong(2);
                batch.put(uri, revision);
            }
        }
    }

    private void finishImport(boolean scanError) {
        if (!alive) return;
        busy = false;
        String summary = attempted == 0 ? "Nessun file audio trovato" : added + " importati";
        if (duplicates > 0) summary += " · " + duplicates + " già presenti";
        if (failed > 0) summary += " · " + failed + " non leggibili";
        if (scanError) summary += " · Ricerca sul telefono non riuscita";
        showStatus(summary);
        refresh();
        startPending();
    }

    private void showStatus(String message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private void buildPlayer() {
        playerPanel = column();
        playerPanel.setPadding(dp(13), dp(7), dp(10), dp(4));
        playerPanel.setBackground(box(SURFACE, 17));
        playerPanel.setVisibility(View.GONE);
        LinearLayout top = row();
        LinearLayout info = column();
        playerTitle = text("", 15, TEXT, true);
        playerTitle.setMaxLines(1);
        playerTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(playerTitle, full());
        queueCounter = text("", 11, MUTED, false);
        info.addView(queueCounter, full());
        top.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        TextView previous = icon("◀", "Precedente", () -> player.skip(-1));
        top.addView(previous, new LinearLayout.LayoutParams(dp(42), dp(46)));
        playButton = pill("▶", 20, GREEN, BG, () -> player.toggle());
        top.addView(playButton, new LinearLayout.LayoutParams(dp(46), dp(44)));
        nextButton = icon("▶▏", "Successivo", () -> player.skip(1));
        top.addView(nextButton, new LinearLayout.LayoutParams(dp(44), dp(46)));
        playerPanel.addView(top, full());

        LinearLayout timeline = row();
        playedTime = text("0:00", 11, MUTED, false);
        timeline.addView(playedTime, new LinearLayout.LayoutParams(dp(39), -2));
        seek = new SeekBar(this);
        seek.setContentDescription("Posizione di riproduzione");
        seek.setPadding(dp(7), 0, dp(7), 0);
        seek.setProgressTintList(ColorStateList.valueOf(GREEN));
        seek.setThumbTintList(ColorStateList.valueOf(GREEN));
        timeline.addView(seek, new LinearLayout.LayoutParams(0, dp(39), 1));
        totalTime = text("0:00", 11, MUTED, false);
        totalTime.setGravity(Gravity.END);
        timeline.addView(totalTime, new LinearLayout.LayoutParams(dp(39), -2));
        playerPanel.addView(timeline, full());
        root.addView(playerPanel, full());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                player.seek(bar.getProgress());
                scrubbing = false;
            }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    playedTime.setText(time(progress));
                    if (!scrubbing) player.seek(progress);
                }
            }
        });
    }

    private void renderPlayer() {
        if (!alive || playerPanel == null) return;
        String id = player.current();
        if (id == null) {
            playerPanel.setVisibility(View.GONE);
            return;
        }
        Track track = library.track(id);
        if (track == null) {
            playerPanel.setVisibility(View.GONE);
            return;
        }
        playerPanel.setVisibility(View.VISIBLE);
        playerTitle.setText(track.name);
        queueCounter.setText(player.queuePosition());
        boolean playing = player.playing();
        playButton.setText(playing ? "Ⅱ" : "▶");
        playButton.setContentDescription(playing ? "Pausa" : "Riproduci");
        nextButton.setEnabled(player.hasNext());
        nextButton.setAlpha(player.hasNext() ? 1f : .45f);
        updatePosition();
    }

    private void updatePosition() {
        if (playerPanel.getVisibility() != View.VISIBLE || scrubbing) return;
        int duration = player.duration();
        int elapsed = player.elapsed();
        seek.setMax(Math.max(1, duration));
        seek.setEnabled(duration > 0);
        seek.setProgress(elapsed);
        playedTime.setText(time(elapsed));
        totalTime.setText(time(duration));
    }

    private void refresh() {
        int position = scroll.getScrollY();
        renderContent();
        renderPlayer();
        scroll.post(() -> scroll.scrollTo(0, position));
    }

    private LinearLayout card(String glyph, String name, String detail, int accent, Runnable action) {
        LinearLayout card = row();
        card.setBackground(box(SURFACE, 15));
        LinearLayout primary = row();
        primary.setPadding(dp(9), dp(8), dp(4), dp(8));
        primary.setBackground(box(SURFACE, 15));
        ripple(primary);
        primary.setOnClickListener(v -> action.run());
        primary.setFocusable(true);
        TextView mark = pill(glyph, 23, accent, BG, null);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        primary.addView(mark, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout description = column();
        description.setPadding(dp(11), 0, 0, 0);
        TextView title = text(name, 16, TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        description.addView(title, full());
        TextView line = text(detail, 12, MUTED, false);
        line.setPadding(0, dp(3), 0, 0);
        description.addView(line, full());
        primary.addView(description, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(primary, new LinearLayout.LayoutParams(0, -2, 1));
        return card;
    }

    private void addCard(LinearLayout parent, LinearLayout item) {
        LinearLayout.LayoutParams size = full();
        size.bottomMargin = dp(7);
        parent.addView(item, size);
    }

    private void empty(LinearLayout parent, String title, String detail) {
        LinearLayout panel = column();
        panel.setBackground(box(SURFACE, 16));
        panel.setPadding(dp(17), dp(19), dp(17), dp(19));
        panel.addView(text(title, 17, TEXT, true), full());
        TextView description = text(detail, 14, MUTED, false);
        description.setPadding(0, dp(5), 0, 0);
        panel.addView(description, full());
        parent.addView(panel, full());
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }

    private LinearLayout column() {
        LinearLayout stack = new LinearLayout(this);
        stack.setOrientation(LinearLayout.VERTICAL);
        return stack;
    }

    private LinearLayout.LayoutParams full() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView text(String value, int size, int color, boolean strong) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setTypeface(Typeface.create(strong ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return label;
    }

    private TextView pill(String title, int size, int background, int foreground, Runnable action) {
        TextView control = text(title, size, foreground, true);
        control.setGravity(Gravity.CENTER);
        if (action != null) {
            control.setPadding(dp(11), 0, dp(11), 0);
            control.setOnClickListener(v -> action.run());
            control.setFocusable(true);
            ripple(control);
        }
        control.setBackground(box(background, 12));
        return control;
    }

    private TextView icon(String glyph, String description, Runnable action) {
        TextView button = text(glyph, 24, TEXT, true);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setFocusable(true);
        ripple(button);
        if (action != null) button.setOnClickListener(v -> action.run());
        return button;
    }

    private void ripple(View view) {
        GradientDrawable mask = box(Color.WHITE, 12);
        view.setForeground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x20FFFFFF), null, mask));
    }

    private GradientDrawable box(int color, int corner) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(corner));
        if (color == SURFACE) shape.setStroke(dp(1), BORDER);
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String time(long millis) {
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
            focus.clearFocus();
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void back() {
        if (group == null) {
            super.onBackPressed();
            return;
        }
        group = null;
        renderPage();
    }

    @Override public void onBackPressed() {
        back();
    }

    @Override protected void onDestroy() {
        alive = false;
        ui.removeCallbacksAndMessages(null);
        unregisterReceiver(unplugged);
        player.close();
        worker.execute(library::close);
        worker.shutdown();
        super.onDestroy();
    }
}
