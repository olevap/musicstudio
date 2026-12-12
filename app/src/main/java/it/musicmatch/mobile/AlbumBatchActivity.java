package it.musicmatch.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.documentfile.provider.DocumentFile;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Album Batch Mastering:
 * - uno o più album (scelti da una cartella musica con la finestra "Album da correggere")
 * - Album Gain per ogni album oppure guadagno traccia per traccia
 * - render .m4a normalizzato, playlist .m3u8 per album, report CSV, tag e rinomina
 */
public class AlbumBatchActivity extends Activity {

    private static final int REQ_MULTI_FILES = 4010;
    private static final int REQ_ALBUM_FOLDER = 4011;
    private static final int REQ_LIBRARY = 4012;

    public static final class BatchTrackItem {
        public Uri uri;
        public String originalName;
        public String proposedName;
        public String albumKey;          // cartella dell'album ("" = file scelti a mano)
        public double measuredLufs = Double.NaN;
        public double measuredPeakDb = -1.0;
        public double computedGainDb = 0.0;
        public boolean selected = true;
        public String status = "In attesa";
        public String tagArtist = "", tagTitle = "";
        public String guessArtist = "", guessTitle = "", ext = ".mp3";
        public long durationMs = 0;
        public int trackNumber = 0;
        volatile boolean queued;

        public BatchTrackItem(Uri uri, String originalName, String albumKey) {
            this.uri = uri;
            this.originalName = originalName;
            this.proposedName = originalName;
            this.albumKey = albumKey == null ? "" : albumKey;
            prepare();
        }

        /** Artista e titolo ricavati dal nome del file, calcolati una volta sola (le regex sono lente su migliaia di brani). */
        void prepare() {
            int dot = originalName.lastIndexOf('.');
            ext = dot > 0 ? originalName.substring(dot).toLowerCase(Locale.ROOT) : ".mp3";
            String base = dot > 0 ? originalName.substring(0, dot) : originalName;
            String cleaned = AggressiveRenamer.sanitizeAggressive(base, false);
            String[] parts = cleaned.split("\\s*-\\s*", 2);
            if (parts.length == 2) {
                guessArtist = AggressiveRenamer.sanitizeAggressive(parts[0], true);
                guessTitle = AggressiveRenamer.sanitizeAggressive(parts[1], true);
            } else {
                guessArtist = "";
                guessTitle = AggressiveRenamer.sanitizeAggressive(cleaned, true);
            }
        }
    }

    /** Titolo, artista, anno e nome da mostrare per ogni album (chiave = cartella). */
    static final class AlbumInfo {
        final String title, artist, year, display;

        AlbumInfo(String title, String artist, String year, String display) {
            this.title = title; this.artist = artist; this.year = year; this.display = display;
        }
    }

    /** Album trovato nella libreria: nome della cartella e brani audio. */
    static final class FoundAlbum {
        final String id, name, parent;
        final List<Uri> uris = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        boolean checked = true;

        FoundAlbum(String id, String name, String parent) { this.id = id; this.name = name; this.parent = parent; }

        String label() { return parent.isEmpty() ? name : parent + " › " + name; }
    }

    private TextView txtConteggio, txtMediaAlbum, txtTargetAlbumVal, txtStatoBatch;
    private EditText edtNomeAlbum, edtArtistaAlbum;
    private SeekBar seekTargetAlbum;
    private RadioGroup radioModalitaAlbum;
    private Switch switchRinominaBatch, switchNumeraTracce, switchRenderAlbumM4a;
    private ProgressBar progressBatch;
    private ListView listTracce;
    private Button btnEseguiBatch;
    private CheckBox chkTutti;

    private final List<BatchTrackItem> items = new ArrayList<>();
    private final Map<String, Double> albumAverages = new LinkedHashMap<>();
    private final Map<String, AlbumInfo> albumInfo = new java.util.HashMap<>();
    private int albums = 0;
    private boolean uiPending = false;
    private final AtomicInteger scanDone = new AtomicInteger(), scanTotal = new AtomicInteger();
    private BatchAdapter adapter;

    private double targetLufs = -14.0;
    private boolean albumModeUnified = true;
    private volatile boolean running = false;

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(Math.min(3, Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));
    private final ExecutorService batchExecutor = Executors.newSingleThreadExecutor();
    // ricerca cartelle e preparazione: separate dalle misure, così non aspettano migliaia di brani in coda
    private final ExecutorService prepExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_album_batch);
        DspUi.edgeToEdge(this);
        bindViews();
        setupListeners();
        refreshCounters();
    }

    private void bindViews() {
        txtConteggio = findViewById(R.id.txt_batch_conteggio);
        txtMediaAlbum = findViewById(R.id.txt_batch_media_album);
        txtTargetAlbumVal = findViewById(R.id.txt_batch_target_val);
        txtStatoBatch = findViewById(R.id.txt_batch_stato);
        edtNomeAlbum = findViewById(R.id.edt_batch_album);
        edtArtistaAlbum = findViewById(R.id.edt_batch_artista);
        seekTargetAlbum = findViewById(R.id.seek_batch_target);
        radioModalitaAlbum = findViewById(R.id.radio_batch_mode);
        switchRinominaBatch = findViewById(R.id.switch_batch_rinomina);
        switchNumeraTracce = findViewById(R.id.switch_batch_numera);
        switchRenderAlbumM4a = findViewById(R.id.switch_batch_render_m4a);
        progressBatch = findViewById(R.id.progress_batch);
        listTracce = findViewById(R.id.list_batch_tracce);
        btnEseguiBatch = findViewById(R.id.btn_batch_esegui);
        chkTutti = findViewById(R.id.chk_batch_tutti);
        adapter = new BatchAdapter();
        listTracce.setAdapter(adapter);
    }

    private void setupListeners() {
        findViewById(R.id.btn_batch_indietro).setOnClickListener(v -> finish());

        findViewById(R.id.btn_batch_add_files).setOnClickListener(v -> {
            if (busy()) return;
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            intent.setType("audio/*");
            startActivityForResult(intent, REQ_MULTI_FILES);
        });

        findViewById(R.id.btn_batch_add_folder).setOnClickListener(v -> { if (!busy()) openTree(REQ_ALBUM_FOLDER); });
        findViewById(R.id.btn_batch_add_library).setOnClickListener(v -> { if (!busy()) openTree(REQ_LIBRARY); });

        // spunta "Seleziona tutto" sopra l'elenco dei brani
        chkTutti.setOnClickListener(v -> {
            boolean all = chkTutti.isChecked();
            for (BatchTrackItem it : items) it.selected = all;
            refreshAll();
        });

        edtArtistaAlbum.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refreshAll(); }
        });

        seekTargetAlbum.setMax(150);
        seekTargetAlbum.setProgress(100);
        seekTargetAlbum.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                targetLufs = -24.0 + (progress / 10.0);
                txtTargetAlbumVal.setText(String.format(Locale.ITALY, "%.1f LUFS", targetLufs));
                recalculateAlbumMetrics();
                adapter.notifyDataSetChanged();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        radioModalitaAlbum.setOnCheckedChangeListener((group, checkedId) -> {
            albumModeUnified = (checkedId == R.id.rb_mode_album);
            recalculateAlbumMetrics();
            adapter.notifyDataSetChanged();
        });

        switchNumeraTracce.setOnCheckedChangeListener((b, c) -> refreshAll());
        btnEseguiBatch.setOnClickListener(v -> runBatchProcessing());
    }

    private boolean busy() {
        if (running) Toast.makeText(this, "Attendi la fine dell'elaborazione", Toast.LENGTH_SHORT).show();
        return running;
    }

    private void openTree(int request) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, request);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_MULTI_FILES) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            List<String> names = new ArrayList<>();
            for (Uri u : uris) names.add(AggressiveRenamer.queryDisplayName(this, u));
            addAudio(uris, names, "");
        } else if ((requestCode == REQ_ALBUM_FOLDER || requestCode == REQ_LIBRARY) && data.getData() != null) {
            Uri treeUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            scanTree(treeUri, requestCode == REQ_LIBRARY);
        }
    }

    /** Cerca gli album (cartelle con brani audio). Libreria: tutte le sottocartelle; altrimenti la sola cartella scelta. */
    private void scanTree(Uri treeUri, boolean library) {
        txtStatoBatch.setText(library ? "Ricerca degli album nella cartella…" : "Lettura della cartella…");
        progressBatch.setVisibility(View.VISIBLE);
        progressBatch.setIndeterminate(true);
        prepExecutor.execute(() -> {
            List<FoundAlbum> found = new ArrayList<>();
            String error = null;
            try {
                String rootId = DocumentsContract.getTreeDocumentId(treeUri);
                DocumentFile root = DocumentFile.fromTreeUri(this, treeUri);
                String rootName = root != null && root.getName() != null ? root.getName() : "Album";
                walk(treeUri, rootId, rootName, "", found, library ? 8 : 0, new HashSet<>(), true);
            } catch (Exception e) {
                error = e.getMessage();
            }
            for (FoundAlbum a : found) sortAlbum(a);
            Collections.sort(found, Comparator.comparing(a -> a.label().toLowerCase(Locale.ROOT)));
            final String err = error;
            mainHandler.post(() -> {
                progressBatch.setIndeterminate(false);
                progressBatch.setVisibility(View.GONE);
                txtStatoBatch.setText("Importa più file, un album o scegli gli album da una cartella musica");
                if (err != null) { Toast.makeText(this, "Lettura non riuscita: " + err, Toast.LENGTH_LONG).show(); return; }
                if (found.isEmpty()) { Toast.makeText(this, "Nessun file audio trovato", Toast.LENGTH_SHORT).show(); return; }
                if (!library) {
                    addAlbums(found);
                } else {
                    showAlbumPicker(found);
                }
            });
        });
    }

    private void walk(Uri tree, String docId, String name, String parent, List<FoundAlbum> out, int depth, Set<String> seen, boolean isRoot) {
        if (!seen.add(docId)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        FoundAlbum album = new FoundAlbum(docId, name, parent);
        List<String[]> dirs = new ArrayList<>();
        try (Cursor c = getContentResolver().query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0), n = c.getString(1), mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) dirs.add(new String[]{id, n});
                else if (isAudio(n, mime)) {
                    album.uris.add(DocumentsContract.buildDocumentUriUsingTree(tree, id));
                    album.names.add(n);
                }
            }
        }
        if (!album.uris.isEmpty()) out.add(album);
        // la cartella scelta non fa da artista; le cartelle sotto di essa sì ("Artista/Album")
        if (depth > 0) for (String[] d : dirs) walk(tree, d[0], d[1] == null ? "Album" : d[1], isRoot ? "" : name, out, depth - 1, seen, false);
    }

    private static void sortAlbum(FoundAlbum a) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < a.names.size(); i++) idx.add(i);
        Collections.sort(idx, Comparator.comparing(i -> a.names.get(i).toLowerCase(Locale.ROOT)));
        List<Uri> u = new ArrayList<>();
        List<String> n = new ArrayList<>();
        for (int i : idx) { u.add(a.uris.get(i)); n.add(a.names.get(i)); }
        a.uris.clear(); a.uris.addAll(u);
        a.names.clear(); a.names.addAll(n);
    }

    private static boolean isAudio(String name, String mime) {
        if (mime != null && mime.startsWith("audio/")) return true;
        if (name == null) return false;
        String low = name.toLowerCase(Locale.ROOT);
        return low.endsWith(".mp3") || low.endsWith(".wav") || low.endsWith(".flac") || low.endsWith(".m4a")
                || low.endsWith(".ogg") || low.endsWith(".opus") || low.endsWith(".aac");
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    /** Finestra "Album da correggere" con la spunta "Seleziona tutti". */
    private void showAlbumPicker(List<FoundAlbum> albums) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);

        CheckBox all = new CheckBox(this);
        all.setChecked(true);
        all.setTextColor(0xFF29E7FF);
        all.setButtonTintList(android.content.res.ColorStateList.valueOf(0xFF29E7FF));
        all.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        box.addView(all);

        View line = new View(this);
        line.setBackgroundColor(0xFF28333F);
        box.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        ListView list = new ListView(this);
        list.setDivider(null);
        BaseAdapter a = new BaseAdapter() {
            @Override public int getCount() { return albums.size(); }
            @Override public Object getItem(int p) { return albums.get(p); }
            @Override public long getItemId(int p) { return p; }

            @Override
            public View getView(int p, View v, ViewGroup parent) {
                CheckBox cb = v instanceof CheckBox ? (CheckBox) v : new CheckBox(AlbumBatchActivity.this);
                FoundAlbum f = albums.get(p);
                cb.setOnCheckedChangeListener(null);
                cb.setText(f.label() + "\n" + f.uris.size() + (f.uris.size() == 1 ? " brano" : " brani"));
                cb.setTextColor(0xFFF0F4F8);
                cb.setTextSize(13);
                cb.setPadding(dp(4), dp(8), 0, dp(8));
                cb.setButtonTintList(android.content.res.ColorStateList.valueOf(0xFF29E7FF));
                cb.setChecked(f.checked);
                cb.setOnCheckedChangeListener((b, c) -> {
                    f.checked = c;
                    updatePickerHeader(all, albums);
                });
                return cb;
            }
        };
        list.setAdapter(a);
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Math.min(420, 64 * albums.size() + 8))));
        updatePickerHeader(all, albums);
        all.setOnClickListener(v -> {
            for (FoundAlbum f : albums) f.checked = all.isChecked();
            updatePickerHeader(all, albums);
            a.notifyDataSetChanged();
        });

        new AlertDialog.Builder(this)
                .setTitle("Album da correggere")
                .setView(box)
                .setPositiveButton("AGGIUNGI SELEZIONATI", (d, w) -> {
                    List<FoundAlbum> chosen = new ArrayList<>();
                    for (FoundAlbum f : albums) if (f.checked) chosen.add(f);
                    if (chosen.isEmpty()) Toast.makeText(this, "Nessun album selezionato", Toast.LENGTH_SHORT).show();
                    else addAlbums(chosen);
                })
                .setNegativeButton("ANNULLA", null)
                .show();
    }

    private void updatePickerHeader(CheckBox all, List<FoundAlbum> albums) {
        int n = 0, tracks = 0;
        for (FoundAlbum f : albums) if (f.checked) { n++; tracks += f.uris.size(); }
        all.setChecked(n == albums.size());
        all.setText("Seleziona tutti • " + n + " / " + albums.size() + " album, " + tracks + " brani");
    }

    private void addAudio(List<Uri> uris, List<String> names, String albumKey) {
        FoundAlbum f = new FoundAlbum(albumKey, "", "");
        f.uris.addAll(uris);
        f.names.addAll(names);
        addAlbums(Collections.singletonList(f));
    }

    /** Aggiunge tutti gli album insieme: preparazione in background, un solo aggiornamento dell'elenco. */
    private void addAlbums(List<FoundAlbum> chosen) {
        int count = 0;
        for (FoundAlbum f : chosen) count += f.uris.size();
        if (count == 0) {
            Toast.makeText(this, "Nessun file audio trovato", Toast.LENGTH_SHORT).show();
            return;
        }
        txtStatoBatch.setText("Preparazione di " + count + " brani…");
        progressBatch.setVisibility(View.VISIBLE);
        progressBatch.setIndeterminate(true);
        btnEseguiBatch.setEnabled(false);
        final Set<String> present = new HashSet<>();
        for (BatchTrackItem it : items) present.add(it.uri.toString());
        prepExecutor.execute(() -> {
            List<BatchTrackItem> fresh = new ArrayList<>();
            Map<String, AlbumInfo> infos = new java.util.HashMap<>();
            for (FoundAlbum f : chosen) {
                String key = f.id == null ? "" : f.id;
                if (!key.isEmpty()) infos.put(key, describe(f.name, f.parent));
                for (int i = 0; i < f.uris.size(); i++) {
                    Uri u = f.uris.get(i);
                    if (!present.add(u.toString())) continue;
                    if (key.isEmpty()) {
                        try {
                            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        } catch (Exception ignored) {
                        }
                    }
                    fresh.add(new BatchTrackItem(u, f.names.get(i), key));
                }
            }
            mainHandler.post(() -> {
                progressBatch.setIndeterminate(false);
                progressBatch.setVisibility(View.GONE);
                btnEseguiBatch.setEnabled(!running);
                albumInfo.putAll(infos);
                items.addAll(fresh);
                Collections.sort(items, Comparator.comparing((BatchTrackItem o) -> displayOf(o.albumKey).toLowerCase(Locale.ROOT))
                        .thenComparing(o -> o.originalName.toLowerCase(Locale.ROOT)));
                Set<String> keys = new HashSet<>();
                for (BatchTrackItem it : items) keys.add(it.albumKey);
                albums = keys.size();
                if (albums == 1 && !items.isEmpty() && !items.get(0).albumKey.isEmpty() && edtNomeAlbum.getText().toString().trim().isEmpty()) {
                    AlbumInfo info = albumInfo.get(items.get(0).albumKey);
                    if (info != null) {
                        edtNomeAlbum.setText(info.title);
                        if (edtArtistaAlbum.getText().toString().trim().isEmpty()) edtArtistaAlbum.setText(info.artist);
                    }
                }
                txtStatoBatch.setText(fresh.size() + " brani aggiunti" + (albums > 1 ? " in " + albums + " album" : ""));
                updateAlbumFields();
                refreshAll();
            });
        });
    }

    private int albumCount() { return albums; }

    /** Con più album, artista e titolo vengono dalle cartelle. */
    private void updateAlbumFields() {
        boolean multi = albums > 1;
        edtNomeAlbum.setEnabled(!multi);
        edtArtistaAlbum.setEnabled(!multi);
        edtNomeAlbum.setAlpha(multi ? 0.5f : 1f);
        edtArtistaAlbum.setAlpha(multi ? 0.5f : 1f);
        if (multi) {
            edtNomeAlbum.setHint("Titolo dalle cartelle");
            edtArtistaAlbum.setHint("Artista dalle cartelle");
        }
    }

    private String displayOf(String key) {
        AlbumInfo i = albumInfo.get(key);
        return i == null ? "" : i.display;
    }

    /**
     * Cartella "Artista - Album", "1972 - Album" (anno) o solo "Album";
     * se manca l'artista si usa la cartella superiore ("Artista/Album").
     */
    static AlbumInfo describe(String folder, String parent) {
        String clean = AggressiveRenamer.sanitizeAggressive(folder, true);
        String[] p = clean.split("\\s+-\\s+", 2);
        String title = clean, artist = "", year = "";
        if (p.length == 2) {
            if (p[0].matches("(19|20)\\d{2}")) { year = p[0]; title = p[1]; }
            else { artist = p[0]; title = p[1]; }
        }
        java.util.regex.Matcher y = java.util.regex.Pattern.compile("[\\(\\[]((19|20)\\d{2})[\\)\\]]").matcher(title);
        if (year.isEmpty() && y.find()) year = y.group(1);
        if (artist.isEmpty() && parent != null && !parent.isEmpty()) artist = AggressiveRenamer.sanitizeAggressive(parent, true);
        String display = parent == null || parent.isEmpty() ? folder : parent + " › " + folder;
        return new AlbumInfo(title, artist, year, display);
    }

    private String albumNameFor(String key) {
        if (albumCount() <= 1) {
            String typed = AggressiveRenamer.sanitizeAggressive(edtNomeAlbum.getText().toString(), true);
            if (!typed.isEmpty()) return typed;
        }
        AlbumInfo i = albumInfo.get(key);
        return i == null ? "" : i.title;
    }

    private String albumArtistFor(String key) {
        if (albumCount() <= 1) {
            String typed = AggressiveRenamer.sanitizeAggressive(edtArtistaAlbum.getText().toString(), true);
            if (!typed.isEmpty()) return typed;
        }
        AlbumInfo i = albumInfo.get(key);
        return i == null ? "" : i.artist;
    }

    private String albumYearFor(String key) {
        AlbumInfo i = albumInfo.get(key);
        return i == null ? "" : i.year;
    }

    /** Misura solo i brani selezionati non ancora misurati né in coda (niente doppioni). */
    private void scanAllTracksLufs() {
        int queuedNow = 0;
        for (final BatchTrackItem item : items) {
            if (!item.selected || item.queued || !Double.isNaN(item.measuredLufs)) continue;
            item.queued = true;
            queuedNow++;
            scanTotal.incrementAndGet();
            ioExecutor.execute(() -> {
                try {
                    if (!item.selected) return; // deselezionato mentre era in coda
                    VolumeScan.ScanResult scan = VolumeScan.analyze(this, item.uri);
                    item.measuredPeakDb = scan.truePeakDb;
                    item.durationMs = scan.durationMs;
                    double l = Math.max(-45.0, Math.min(-3.0, scan.lufs));
                    item.status = String.format(Locale.ITALY, "%.1f LUFS", l);
                    item.measuredLufs = l;
                } catch (Exception e) {
                    item.status = "Non misurato (stima -20 LUFS)";
                    item.measuredLufs = -20.0;
                } finally {
                    item.queued = false;
                    scanDone.incrementAndGet();
                    scheduleUi();
                }
            });
        }
        if (queuedNow > 0) scheduleUi();
    }

    /** Aggiorna elenco e medie al massimo ogni 0,4 s durante le misure. */
    private void scheduleUi() {
        mainHandler.post(() -> {
            if (uiPending) return;
            uiPending = true;
            mainHandler.postDelayed(() -> {
                uiPending = false;
                int done = scanDone.get(), total = scanTotal.get();
                recalculateAlbumMetrics();
                adapter.notifyDataSetChanged();
                if (running) return;
                if (done < total) {
                    progressBatch.setVisibility(View.VISIBLE);
                    progressBatch.setIndeterminate(false);
                    progressBatch.setMax(total);
                    progressBatch.setProgress(done);
                    txtStatoBatch.setText("Misura BS.1770 LUFS: " + done + " / " + total + " brani");
                } else if (total > 0) {
                    progressBatch.setVisibility(View.GONE);
                    txtStatoBatch.setText("Misura completata (" + total + " brani) • Pronto per il mastering");
                    scanDone.set(0);
                    scanTotal.set(0);
                }
            }, 400);
        });
    }

    private void refreshAll() {
        updateProposedNames();
        recalculateAlbumMetrics();
        refreshCounters();
        adapter.notifyDataSetChanged();
        scanAllTracksLufs();
    }

    private void refreshCounters() {
        int sel = 0;
        Set<String> selAlbums = new HashSet<>();
        for (BatchTrackItem it : items) if (it.selected) { sel++; selAlbums.add(it.albumKey); }
        int albums = albumCount();
        txtConteggio.setText(sel + " / " + items.size() + " tracce selezionate" + (albums > 1 ? " • " + selAlbums.size() + " / " + albums + " album" : ""));
        chkTutti.setChecked(!items.isEmpty() && sel == items.size());
        chkTutti.setEnabled(!items.isEmpty());
    }

    /** Media di ogni album (energia pesata sulla durata) e guadagno di ogni brano. */
    private void recalculateAlbumMetrics() {
        albumAverages.clear();
        Map<String, double[]> acc = new LinkedHashMap<>();
        for (BatchTrackItem it : items) {
            if (!it.selected || Double.isNaN(it.measuredLufs)) continue;
            double[] a = acc.get(it.albumKey);
            if (a == null) acc.put(it.albumKey, a = new double[2]);
            double w = it.durationMs > 0 ? it.durationMs : 1.0;
            a[0] += w * Math.pow(10.0, it.measuredLufs / 10.0);
            a[1] += w;
        }
        for (Map.Entry<String, double[]> e : acc.entrySet())
            if (e.getValue()[0] > 0) albumAverages.put(e.getKey(), 10.0 * Math.log10(e.getValue()[0] / e.getValue()[1]));

        if (albumAverages.isEmpty()) txtMediaAlbum.setText("Media Album: -- LUFS");
        else if (albumAverages.size() == 1) txtMediaAlbum.setText(String.format(Locale.ITALY, "Media Album: %.1f LUFS", albumAverages.values().iterator().next()));
        else {
            double lo = 0, hi = -100;
            boolean first = true;
            for (double v : albumAverages.values()) { if (first || v < lo) lo = v; if (v > hi) hi = v; first = false; }
            txtMediaAlbum.setText(String.format(Locale.ITALY, "%d album: da %.1f a %.1f LUFS", albumAverages.size(), lo, hi));
        }

        for (BatchTrackItem it : items) {
            Double avg = albumAverages.get(it.albumKey);
            double ref = albumModeUnified && avg != null ? avg : (Double.isNaN(it.measuredLufs) ? (avg != null ? avg : -20.0) : it.measuredLufs);
            it.computedGainDb = Math.max(-12.0, Math.min(18.0, targetLufs - ref));
        }
        refreshCounters();
    }

    private void updateProposedNames() {
        boolean numberTracks = switchNumeraTracce.isChecked();
        Map<String, Integer> counters = new java.util.HashMap<>();
        Map<String, String> artistOf = new java.util.HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            BatchTrackItem it = items.get(i);
            String artist = artistOf.get(it.albumKey);
            if (artist == null) artistOf.put(it.albumKey, artist = albumArtistFor(it.albumKey));
            if (artist.isEmpty()) artist = it.guessArtist;
            String title = it.guessTitle;
            // numerazione per album, nell'ordine delle sole tracce selezionate (uguale ai tag)
            if (it.selected) {
                Integer prev = counters.get(it.albumKey);
                int n = prev == null ? 1 : prev + 1;
                counters.put(it.albumKey, n);
                it.trackNumber = n;
            } else it.trackNumber = 0;
            it.tagArtist = artist;
            it.tagTitle = title.isEmpty() ? "Traccia " + (i + 1) : title;
            String prefix = numberTracks && it.selected ? String.format(Locale.ROOT, "%02d - ", it.trackNumber) : "";
            String core = (!artist.isEmpty() && !title.isEmpty()) ? (artist + " - " + title) : title;
            if (core.isEmpty()) core = "Traccia_" + (i + 1);
            it.proposedName = AggressiveRenamer.safeFileName(prefix + core) + it.ext;
        }
    }

    private void runBatchProcessing() {
        if (running) return;
        updateProposedNames();
        recalculateAlbumMetrics();
        Map<String, List<BatchTrackItem>> groups = new LinkedHashMap<>();
        int total = 0;
        for (BatchTrackItem it : items) {
            if (!it.selected) continue;
            List<BatchTrackItem> g = groups.get(it.albumKey);
            if (g == null) groups.put(it.albumKey, g = new ArrayList<>());
            g.add(it);
            total++;
        }
        if (total == 0) {
            Toast.makeText(this, "Seleziona almeno una traccia da elaborare", Toast.LENGTH_SHORT).show();
            return;
        }
        int missing = 0;
        for (BatchTrackItem it : items) if (it.selected && Double.isNaN(it.measuredLufs)) missing++;
        if (missing > 0) {
            Toast.makeText(this, "Attendi la fine della misura LUFS (" + missing + " brani mancanti)", Toast.LENGTH_LONG).show();
            scanAllTracksLufs();
            return;
        }
        final boolean doRename = switchRinominaBatch.isChecked();
        final boolean doRenderM4a = switchRenderAlbumM4a.isChecked();
        final int totalTracks = total;
        final Map<String, String> names = new LinkedHashMap<>(), artists = new LinkedHashMap<>(), years = new LinkedHashMap<>();
        for (String key : groups.keySet()) { names.put(key, albumNameFor(key)); artists.put(key, albumArtistFor(key)); years.put(key, albumYearFor(key)); }

        running = true;
        btnEseguiBatch.setEnabled(false);
        progressBatch.setVisibility(View.VISIBLE);
        progressBatch.setMax(totalTracks);
        progressBatch.setProgress(0);

        batchExecutor.execute(() -> {
            int okCount = 0, done = 0, albumIndex = 0;
            StringBuilder csv = new StringBuilder("Album;Traccia;File_Originale;File_Finale;LUFS_Iniziale;Guadagno_dB;Target_LUFS\n");
            StringBuilder places = new StringBuilder();
            for (Map.Entry<String, List<BatchTrackItem>> group : groups.entrySet()) {
                albumIndex++;
                String key = group.getKey();
                List<BatchTrackItem> list = group.getValue();
                String albumName = names.get(key), albumArtist = artists.get(key);
                String folderSub = !albumName.isEmpty() ? (albumArtist.isEmpty() ? albumName : albumArtist + " - " + albumName) : "Album_Normalizzato";
                StringBuilder m3u = new StringBuilder("#EXTM3U\n");
                String exportLocation = "";
                final String albumLabel = groups.size() > 1 ? "Album " + albumIndex + "/" + groups.size() + " • " : "";

                for (int idx = 0; idx < list.size(); idx++) {
                    BatchTrackItem item = list.get(idx);
                    final int trackNum = idx + 1;
                    final String label = albumLabel + "Brano " + trackNum + "/" + list.size() + ": " + item.originalName;
                    mainHandler.post(() -> txtStatoBatch.setText(label));
                    try {
                        String origBefore = item.originalName;
                        String baseName = item.proposedName.replaceFirst("\\.[^.]+$", "");
                        String trackArtist = !albumArtist.isEmpty() ? albumArtist : item.tagArtist;
                        String exportedFileName = item.proposedName;
                        if (doRenderM4a) {
                            ExportStore.Saved rendered = AudioExportEngine.renderNormalizedAudio(
                                    this, item.uri, baseName, folderSub,
                                    item.computedGainDb, -1.0, true, 0,
                                    trackArtist, item.tagTitle, albumName,
                                    trackNum, list.size(), null, targetLufs);
                            exportedFileName = rendered.name;
                            exportLocation = rendered.location.substring(0, rendered.location.length() - rendered.name.length());
                        }
                        writeAlbumTags(item, albumName, albumArtist, years.get(key), trackNum, list.size());
                        if (doRename && !item.proposedName.equals(item.originalName)) {
                            Uri renamedUri = AggressiveRenamer.renameTo(this, item.uri, item.proposedName);
                            if (renamedUri != null) {
                                VolumeScan.invalidateCache(item.uri);
                                item.uri = renamedUri;
                                item.originalName = item.proposedName;
                            }
                        }
                        long secs = item.durationMs > 0 ? Math.round(item.durationMs / 1000.0) : -1;
                        m3u.append("#EXTINF:").append(secs).append(",")
                                .append(trackArtist.isEmpty() ? item.tagTitle : trackArtist + " - " + item.tagTitle).append("\n")
                                .append(exportedFileName).append("\n");
                        csv.append(String.format(Locale.US, "%s;%02d;%s;%s;%.1f;%+.1f;%.1f\n",
                                folderSub.replace(';', ','), trackNum, origBefore.replace(';', ','), exportedFileName.replace(';', ','),
                                item.measuredLufs, item.computedGainDb, targetLufs));
                        item.status = doRenderM4a
                                ? String.format(Locale.ITALY, "MASTER OK (%+.1f dB)", item.computedGainDb)
                                : String.format(Locale.ITALY, "TAG/NOME OK (%+.1f dB)", item.computedGainDb);
                        okCount++;
                    } catch (Exception e) {
                        item.status = "Errore: " + e.getMessage();
                    }
                    final int prog = ++done;
                    mainHandler.post(() -> { progressBatch.setProgress(prog); adapter.notifyDataSetChanged(); });
                }
                if (doRenderM4a) {
                    try {
                        ExportStore.publishText(this, "playlist.m3u8", folderSub, "audio/x-mpegurl", m3u.toString().getBytes(StandardCharsets.UTF_8), true);
                    } catch (Exception ignored) {
                    }
                    if (!exportLocation.isEmpty() && groups.size() == 1) places.append(" • Master e playlist in ").append(exportLocation);
                }
            }
            if (doRenderM4a && groups.size() > 1) places.append(" • Master in Musica/MusicStudio (una cartella per album)");
            try {
                String first = names.values().iterator().next();
                String reportName = (groups.size() == 1 ? AggressiveRenamer.safeFileName(first.isEmpty() ? "Album" : first)
                        : "Batch " + new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.ROOT).format(new Date()))
                        + " - loudness_report.csv";
                ExportStore.Saved rep = ExportStore.publishText(this, reportName, "", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8), false);
                places.append(" • Report in ").append(rep.location);
            } catch (Exception e) {
                places.append(" • Report non salvato");
            }

            final int finalOk = okCount;
            final int albums = groups.size();
            mainHandler.post(() -> {
                running = false;
                btnEseguiBatch.setEnabled(true);
                progressBatch.setVisibility(View.GONE);
                txtStatoBatch.setText("Completato: " + finalOk + "/" + totalTracks + " tracce" + (albums > 1 ? " in " + albums + " album" : "") + places);
                Toast.makeText(this, "Elaborazione completata (" + finalOk + " file)", Toast.LENGTH_LONG).show();
                refreshAll();
            });
        });
    }

    private void writeAlbumTags(BatchTrackItem item, String albumName, String albumArtist, String year, int trackNum, int totalTracks) {
        AggressiveRenamer.initTags();
        int dot = item.originalName.lastIndexOf('.');
        String ext = dot > 0 ? item.originalName.substring(dot).toLowerCase(Locale.ROOT) : ".mp3";
        File tempFile = new File(getCacheDir(), "batch_tmp_" + System.currentTimeMillis() + ext);
        try (InputStream in = getContentResolver().openInputStream(item.uri);
             OutputStream out = new FileOutputStream(tempFile)) {
            if (in != null) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
            }
        } catch (Exception e) {
            return;
        }
        try {
            AudioFile af = AudioFileIO.read(tempFile);
            Tag tag = af.getTagOrCreateAndSetDefault();
            if (!albumName.isEmpty()) tag.setField(FieldKey.ALBUM, albumName);
            if (!albumArtist.isEmpty()) {
                tag.setField(FieldKey.ALBUM_ARTIST, albumArtist);
                if (tag.getFirst(FieldKey.ARTIST).isEmpty()) tag.setField(FieldKey.ARTIST, albumArtist);
            } else if (tag.getFirst(FieldKey.ARTIST).isEmpty() && !item.tagArtist.isEmpty()) {
                tag.setField(FieldKey.ARTIST, item.tagArtist);
            }
            if (tag.getFirst(FieldKey.TITLE).isEmpty() && !item.tagTitle.isEmpty()) tag.setField(FieldKey.TITLE, item.tagTitle);
            if (year != null && !year.isEmpty() && tag.getFirst(FieldKey.YEAR).isEmpty()) tag.setField(FieldKey.YEAR, year);
            tag.setField(FieldKey.TRACK, String.valueOf(trackNum));
            tag.setField(FieldKey.TRACK_TOTAL, String.valueOf(totalTracks));
            tag.setField(FieldKey.COMMENT, String.format(Locale.US, "MusicStudio " + BuildInfo.VERSION + " AlbumNorm %.1f LUFS (Gain %+.1f dB)", targetLufs, item.computedGainDb));
            af.commit();
            try (InputStream inTagged = new FileInputStream(tempFile);
                 OutputStream outOrig = getContentResolver().openOutputStream(item.uri, "wt")) {
                if (outOrig != null) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = inTagged.read(buf)) != -1) outOrig.write(buf, 0, r);
                }
            }
            VolumeScan.invalidateCache(item.uri);
        } catch (Throwable ignored) {
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tempFile.delete();
        }
    }

    private final class BatchAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) row = LayoutInflater.from(AlbumBatchActivity.this).inflate(R.layout.item_batch_track, parent, false);
            BatchTrackItem it = items.get(position);
            CheckBox chk = row.findViewById(R.id.chk_item_select);
            TextView txtOrig = row.findViewById(R.id.txt_item_orig);
            TextView txtNew = row.findViewById(R.id.txt_item_new);
            TextView txtGain = row.findViewById(R.id.txt_item_gain);

            chk.setOnCheckedChangeListener(null);
            chk.setChecked(it.selected);
            chk.setOnCheckedChangeListener((b, isChecked) -> {
                if (running) { b.setChecked(it.selected); return; }
                it.selected = isChecked;
                refreshAll();
            });

            boolean multi = albums > 1;
            txtOrig.setText(multi && !it.albumKey.isEmpty() ? displayOf(it.albumKey) + " • " + it.originalName : it.originalName);
            txtNew.setText("→ " + it.proposedName);
            txtGain.setText(String.format(Locale.ITALY, "%s • %+.1f dB", it.status, it.computedGainDb));
            row.setOnClickListener(v -> chk.setChecked(!chk.isChecked()));
            return row;
        }
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        batchExecutor.shutdownNow();
        prepExecutor.shutdownNow();
        super.onDestroy();
    }
}
