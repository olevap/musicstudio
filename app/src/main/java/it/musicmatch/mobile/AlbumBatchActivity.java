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
import android.text.Html;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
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
import java.util.HashMap;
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
 * Album Batch Mastering in 4 passi: 1 Musica (libreria interna o gestore file), 2 Brani (selezione e misura),
 * 3 Opzioni, 4 Avvia (avanzamento, indicatori per brano e riquadro di completamento).
 */
public class AlbumBatchActivity extends Activity {

    private static final int REQ_MULTI_FILES = 4010;
    private static final int REQ_ALBUM_FOLDER = 4011;
    private static final int REQ_LIBRARY = 4012;
    private static final int REQ_PICKER = 4013;
    private static final int REQ_WRITE = 4014;

    public static final String EXTRA_MODE = "mode";
    public static final String MODE_RENAME = "rename";
    public static final String MODE_NORMALIZE = "normalize";
    /** true = Normalizzazione audio (misura + master); false = Organizza e rinomina (nessuna analisi audio). */
    private boolean normalize;

    // stato del brano mostrato dall'indicatore a destra
    static final int ST_WAIT = 0, ST_MEAS = 1, ST_READY = 2, ST_WORK = 3, ST_DONE = 4, ST_ERR = 5;
    static final int CORAL = 0xFFFF6B5B, GREEN = 0xFF1DB954, AMBER = 0xFFFFB74D, CYAN = 0xFF29E7FF, MUTED = 0xFF8B99A8, TEXT = 0xFFF0F4F8;

    public static final class BatchTrackItem {
        public Uri uri;
        public String originalName;
        public String proposedName;
        public String albumKey;
        public double measuredLufs = Double.NaN;
        public double measuredPeakDb = -1.0;
        public double computedGainDb = 0.0;
        public boolean selected = true;
        public String status = "Da misurare";
        public String tagArtist = "", tagTitle = "";
        public String guessArtist = "", guessTitle = "", ext = ".mp3";
        public long durationMs = 0;
        public int trackNumber = 0, order = 0;
        volatile int state = ST_WAIT;
        volatile boolean queued;
        /** Titolo o artista corretti (parole attaccate, accenti, brano simile): vanno riscritti nei tag. */
        boolean titleFixed, artistFixed;

        public BatchTrackItem(Uri uri, String originalName, String albumKey) {
            this.uri = uri;
            this.originalName = originalName;
            this.proposedName = originalName;
            this.albumKey = albumKey == null ? "" : albumKey;
            prepare();
        }

        /** Artista e titolo dal nome del file, calcolati una volta sola. */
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

        /** Se il brano ha tag veri (non il nome del file), hanno la precedenza. */
        void useTags(String title, String artist) {
            int dot = originalName.lastIndexOf('.');
            String base = dot > 0 ? originalName.substring(0, dot) : originalName;
            if (title != null && !title.trim().isEmpty() && !title.trim().equalsIgnoreCase(base.trim())) {
                guessTitle = AggressiveRenamer.sanitizeAggressive(title, true);
                if (artist != null && !artist.trim().isEmpty()) guessArtist = AggressiveRenamer.sanitizeAggressive(artist, true);
            }
        }
    }

    static final class AlbumInfo {
        final String title, artist, year, display;

        AlbumInfo(String title, String artist, String year, String display) {
            this.title = title; this.artist = artist; this.year = year; this.display = display;
        }
    }

    static final class FoundAlbum {
        final String id, name, parent;
        final List<Uri> uris = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        boolean checked = true;

        FoundAlbum(String id, String name, String parent) { this.id = id; this.name = name; this.parent = parent; }

        String label() { return parent.isEmpty() ? name : parent + " › " + name; }
    }

    private TextView txtConteggio, txtMediaAlbum, txtTargetAlbumVal, txtStatoBatch, txtCaricati, txtLegenda;
    private TextView txtRiepilogo, txtFase, cntTodo, cntDone, cntErr, txtFinitoTitolo, txtFinito;
    private EditText edtNomeAlbum, edtArtistaAlbum;
    private SeekBar seekTargetAlbum;
    private RadioGroup radioModalitaAlbum;
    private Switch switchRinominaBatch, switchNumeraTracce, switchRenderAlbumM4a;
    private ProgressBar progressBatch, progRun, progressRun;
    private ListView listTracce;
    private Button btnNext, btnPrev;
    private CheckBox chkTutti;
    private View cardFinito;
    private final View[] pages = new View[4];
    private final TextView[] stepDots = new TextView[4], stepLabels = new TextView[4];
    private String[] STEP_NAMES = {"Musica", "Brani", "Opzioni", "Avvia"};
    private String[] STEP_HINTS = {"Scegli la musica", "Controlla i brani e la selezione", "Imposta nomi e tag", "Avvia la rinomina"};
    private final Map<String, BatchTrackItem> byUri = new HashMap<>();
    private long lastResultId = 0;
    private java.util.Set<String> currentMeasured = new java.util.HashSet<>();
    private boolean notifyAsked = false;
    private Switch switchTag, switchWeb;

    private final List<BatchTrackItem> items = new ArrayList<>();
    private final Map<String, Double> albumAverages = new LinkedHashMap<>();
    private final Map<String, AlbumInfo> albumInfo = new HashMap<>();
    private BatchAdapter adapter;

    private int step = 0, albums = 0;
    private double targetLufs = -14.0;
    private boolean albumModeUnified = true;
    private volatile boolean running = false;
    private boolean finished = false, uiPending = false;
    private final AtomicInteger scanDone = new AtomicInteger(), scanTotal = new AtomicInteger();

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(Math.min(3, Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));
    private final ExecutorService batchExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService prepExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_album_batch);
        DspUi.edgeToEdge(this);
        normalize = MODE_NORMALIZE.equals(getIntent().getStringExtra(EXTRA_MODE));
        if (normalize) {
            STEP_NAMES = new String[]{"Musica", "Misura", "Opzioni", "Avvia"};
            STEP_HINTS = new String[]{"Scegli la musica", "Misura LUFS dei brani scelti", "Imposta obiettivo e modalità", "Esporta i master normalizzati"};
            MeasureService.stop(this);
            MeasureDb.get(this).clearJob();
        }
        bindViews();
        configureMode();
        setupCorrection();
        setupOrganize();
        setupRunControls();
        buildStepper();
        setupListeners();
        showStep(0);
    }

    private int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())); }

    private void bindViews() {
        txtConteggio = findViewById(R.id.txt_batch_conteggio);
        txtMediaAlbum = findViewById(R.id.txt_batch_media_album);
        txtTargetAlbumVal = findViewById(R.id.txt_batch_target_val);
        txtStatoBatch = findViewById(R.id.txt_batch_stato);
        txtCaricati = findViewById(R.id.txt_batch_caricati);
        txtLegenda = findViewById(R.id.txt_batch_legenda);
        txtRiepilogo = findViewById(R.id.txt_batch_riepilogo);
        txtFase = findViewById(R.id.txt_batch_fase);
        cntTodo = findViewById(R.id.txt_cnt_todo);
        cntDone = findViewById(R.id.txt_cnt_done);
        cntErr = findViewById(R.id.txt_cnt_err);
        txtFinitoTitolo = findViewById(R.id.txt_batch_finito_titolo);
        txtFinito = findViewById(R.id.txt_batch_finito);
        cardFinito = findViewById(R.id.card_batch_finito);
        edtNomeAlbum = findViewById(R.id.edt_batch_album);
        edtArtistaAlbum = findViewById(R.id.edt_batch_artista);
        seekTargetAlbum = findViewById(R.id.seek_batch_target);
        radioModalitaAlbum = findViewById(R.id.radio_batch_mode);
        switchRinominaBatch = findViewById(R.id.switch_batch_rinomina);
        switchNumeraTracce = findViewById(R.id.switch_batch_numera);
        switchRenderAlbumM4a = findViewById(R.id.switch_batch_render_m4a);
        progressBatch = findViewById(R.id.progress_batch);
        progRun = findViewById(R.id.prog_batch_run);
        progressRun = findViewById(R.id.progress_batch_run);
        listTracce = findViewById(R.id.list_batch_tracce);
        btnNext = findViewById(R.id.btn_batch_esegui);
        btnPrev = findViewById(R.id.btn_batch_prev);
        chkTutti = findViewById(R.id.chk_batch_tutti);
        pages[0] = findViewById(R.id.page_musica);
        pages[1] = findViewById(R.id.page_brani);
        pages[2] = findViewById(R.id.page_opzioni);
        pages[3] = findViewById(R.id.page_avvia);
        adapter = new BatchAdapter();
        listTracce.setAdapter(adapter);
        mainHandler.postDelayed(ticker, 1000);
        txtLegenda.setTextColor(MUTED);
        if (!OfflineRender.available()) {
            findViewById(R.id.rb_fmt_mp3).setEnabled(false);
            findViewById(R.id.rb_fmt_flac).setEnabled(false);
        }
        ((RadioGroup) findViewById(R.id.radio_batch_format)).setOnCheckedChangeListener((g, id) -> { adapter.notifyDataSetChanged(); if (step == 3) updateSummary(); });
    }

    private void configureMode() {
        switchTag = findViewById(R.id.switch_batch_tag);
        switchWeb = findViewById(R.id.switch_batch_web);
        switchWeb.setVisibility(normalize ? View.GONE : View.VISIBLE);
        ((TextView) findViewById(R.id.txt_batch_titolo)).setText(normalize ? "Normalizzazione audio" : "Organizza e rinomina");
        findViewById(R.id.card_loudness).setVisibility(normalize ? View.VISIBLE : View.GONE);
        switchRinominaBatch.setVisibility(normalize ? View.GONE : View.VISIBLE);
        switchTag.setVisibility(normalize ? View.GONE : View.VISIBLE);
        switchRenderAlbumM4a.setVisibility(View.GONE);
        switchRinominaBatch.setOnCheckedChangeListener((b, c) -> updateNav());
        switchTag.setOnCheckedChangeListener((b, c) -> updateNav());
        String legend = normalize
                ? "<font color='#FF6B5B'>●</font> da misurare &nbsp; <font color='#29E7FF'>◌</font> in corso &nbsp; <font color='#29E7FF'>●</font> pronto &nbsp; <font color='#1DB954'>✓</font> esportato &nbsp; <font color='#FFB74D'>!</font> errore"
                : "<font color='#FF6B5B'>●</font> da fare &nbsp; <font color='#29E7FF'>◌</font> in corso &nbsp; <font color='#1DB954'>✓</font> rinominato &nbsp; <font color='#FFB74D'>!</font> errore";
        txtLegenda.setText(Html.fromHtml(legend, Html.FROM_HTML_MODE_LEGACY));
        if (normalize) mainHandler.postDelayed(poll, 1000);
    }

    /** Legge i risultati scritti dal processo di misura e aggiorna elenco e indicatori. */
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            MeasureDb db = MeasureDb.get(AlbumBatchActivity.this);
            boolean changed = false;
            for (MeasureDb.Row r : db.results(lastResultId)) {
                lastResultId = Math.max(lastResultId, r.id);
                BatchTrackItem it = byUri.get(r.uri);
                if (it == null) continue;
                VolumeScan.ScanResult res = r.v == null ? null : VolumeScan.ScanResult.decode(r.v);
                if (res != null) {
                    double l = Math.max(-45.0, Math.min(-3.0, res.lufs));
                    it.measuredPeakDb = res.truePeakDb;
                    it.durationMs = res.durationMs;
                    it.status = String.format(Locale.ITALY, "%.1f LUFS", l);
                    it.measuredLufs = l;
                    it.state = ST_READY;
                } else {
                    it.status = "Non misurato: " + (r.err == null ? "errore" : r.err);
                    it.measuredLufs = -20.0;
                    it.state = ST_ERR;
                }
                changed = true;
            }
            // brani in misura adesso (più di uno: la misura è parallela)
            java.util.Set<String> cur = new java.util.HashSet<>(MeasureService.lines(db.status("current")));
            if (!cur.equals(currentMeasured)) {
                for (String u : currentMeasured) {
                    if (cur.contains(u)) continue;
                    BatchTrackItem old = byUri.get(u);
                    if (old != null && old.state == ST_MEAS) old.state = ST_WAIT;
                }
                for (String u : cur) {
                    BatchTrackItem now = byUri.get(u);
                    if (now != null && Double.isNaN(now.measuredLufs)) now.state = ST_MEAS;
                }
                currentMeasured = cur;
                changed = true;
            }
            if (changed) {
                recalculateAlbumMetrics();
                adapter.notifyDataSetChanged();
                if (step == 3) updateSummary();
            }
            int sel = 0, missing = 0;
            for (BatchTrackItem it : items) if (it.selected) { sel++; if (Double.isNaN(it.measuredLufs)) missing++; }
            if (!running) {
                progressBatch.setVisibility(missing > 0 ? View.VISIBLE : View.GONE);
                progressBatch.setIndeterminate(false);
                progressBatch.setMax(Math.max(1, sel));
                progressBatch.setProgress(sel - missing);
            }
            updateHeader();
            updateNav();
            mainHandler.postDelayed(this, 1000);
        }
    };

    private void buildStepper() {
        LinearLayout bar = findViewById(R.id.stepper);
        for (int i = 0; i < 4; i++) {
            LinearLayout s = new LinearLayout(this);
            s.setOrientation(LinearLayout.VERTICAL);
            s.setGravity(Gravity.CENTER_HORIZONTAL);
            s.setPadding(0, dp(4), 0, dp(4));
            TextView dot = new TextView(this);
            dot.setGravity(Gravity.CENTER);
            dot.setTextSize(13);
            dot.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            s.addView(dot, new LinearLayout.LayoutParams(dp(28), dp(28)));
            TextView label = new TextView(this);
            label.setText(STEP_NAMES[i]);
            label.setTextSize(11);
            label.setPadding(0, dp(3), 0, 0);
            s.addView(label);
            final int target = i;
            s.setOnClickListener(v -> goTo(target));
            bar.addView(s, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            stepDots[i] = dot;
            stepLabels[i] = label;
        }
    }

    private void goTo(int target) {
        if (running) { Toast.makeText(this, "Attendi la fine dell'elaborazione", Toast.LENGTH_SHORT).show(); return; }
        if (target > 0 && items.isEmpty()) { Toast.makeText(this, "Prima scegli la musica", Toast.LENGTH_SHORT).show(); return; }
        showStep(target);
    }

    private void showStep(int s) {
        step = s;
        for (int i = 0; i < 4; i++) {
            pages[i].setVisibility(i == s ? View.VISIBLE : View.GONE);
            boolean done = i < s && (i > 0 || !items.isEmpty());
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            if (i == s) { g.setColor(CYAN); stepDots[i].setTextColor(0xFF0E1318); stepDots[i].setText(String.valueOf(i + 1)); }
            else if (done) { g.setColor(0x331DB954); g.setStroke(dp(1), GREEN); stepDots[i].setTextColor(GREEN); stepDots[i].setText("✓"); }
            else { g.setColor(0xFF1E2832); g.setStroke(dp(1), 0xFF28333F); stepDots[i].setTextColor(MUTED); stepDots[i].setText(String.valueOf(i + 1)); }
            stepDots[i].setBackground(g);
            stepLabels[i].setTextColor(i == s ? CYAN : done ? GREEN : MUTED);
        }
        if (s == 3) updateSummary();
        updateNav();
        updateHeader();
    }

    private int masterFormat() {
        RadioGroup g = findViewById(R.id.radio_batch_format);
        int id = g.getCheckedRadioButtonId();
        return id == R.id.rb_fmt_mp3 ? OfflineRender.MP3 : id == R.id.rb_fmt_flac ? OfflineRender.FLAC : OfflineRender.M4A;
    }

    private String masterName(BatchTrackItem it) {
        int f = masterFormat();
        return it.proposedName.replaceFirst("\\.[^.]+$", "") + (f == OfflineRender.MP3 ? ".mp3" : f == OfflineRender.FLAC ? ".flac" : ".m4a");
    }

    private void updateNav() {
        if (btnPause != null) {
            btnPause.setVisibility(running ? View.VISIBLE : View.GONE);
            btnStop.setVisibility(running ? View.VISIBLE : View.GONE);
            btnPrev.setVisibility(running ? View.GONE : View.VISIBLE);
            btnPause.setImageResource(runPaused ? R.drawable.ic_run_play : R.drawable.ic_run_pause);
            btnPause.setContentDescription(runPaused ? "Riprendi" : "Pausa");
            btnStop.setEnabled(!runStopped);
            btnStop.setAlpha(runStopped ? 0.4f : 1f);
        }
        btnPrev.setEnabled(step > 0 && !running);
        btnPrev.setAlpha(step > 0 && !running ? 1f : 0.4f);
        if (step < 3) {
            btnNext.setText("AVANTI →");
            btnNext.setEnabled(true);
            btnNext.setAlpha(step == 0 && items.isEmpty() ? 0.45f : 1f);
        } else if (running) {
            btnNext.setText(runStopped ? "ARRESTO IN CORSO…" : runPaused ? "⏸ IN PAUSA" : "ELABORAZIONE IN CORSO…");
            btnNext.setEnabled(false);
            btnNext.setAlpha(0.6f);
        } else if (finished) {
            btnNext.setText("✓ CHIUDI");
            btnNext.setEnabled(true);
            btnNext.setAlpha(1f);
        } else {
            int missing = missingMeasures();
            btnNext.setText(missing > 0 ? "ATTENDI MISURA (" + missing + ")" : normalize ? "▶ ESPORTA I MASTER" : organizeOn() ? "▶ ORGANIZZA" : "▶ AVVIA LA RINOMINA");
            btnNext.setEnabled(true);
            btnNext.setAlpha(missing > 0 ? 0.6f : 1f);
        }
        // pulsante rosso quando si organizzano le cartelle
        if (nextBg == null) nextBg = btnNext.getBackground();
        boolean red = step == 3 && !running && !finished && organizeOn();
        btnNext.setBackground(red ? getDrawable(R.drawable.btn_dsp_red) : nextBg);
        if (red) btnNext.setTextColor(0xFFFFFFFF); else if (nextColor != null) btnNext.setTextColor(nextColor);
    }

    private android.graphics.drawable.Drawable nextBg;
    private android.content.res.ColorStateList nextColor;

    private void updateHeader() {
        int missing = missingMeasures(), sel = 0;
        for (BatchTrackItem it : items) if (it.selected) sel++;
        String m = missing > 0 ? " • Misura " + (sel - missing) + "/" + sel : "";
        if (running) txtStatoBatch.setText("Passo 4 di 4 • Elaborazione in corso");
        else txtStatoBatch.setText("Passo " + (step + 1) + " di 4 • " + STEP_HINTS[step] + m);
    }

    private int missingMeasures() {
        if (!normalize) return 0;
        int n = 0;
        for (BatchTrackItem it : items) if (it.selected && Double.isNaN(it.measuredLufs)) n++;
        return n;
    }

    private void setupListeners() {
        findViewById(R.id.btn_batch_indietro).setOnClickListener(v -> finish());
        btnPrev.setOnClickListener(v -> { if (step > 0 && !running) showStep(step - 1); });
        btnNext.setOnClickListener(v -> {
            if (step < 3) {
                if (step == 0 && items.isEmpty()) { Toast.makeText(this, "Scegli prima la musica dalla libreria", Toast.LENGTH_SHORT).show(); return; }
                showStep(step + 1);
            } else if (finished) finish();
            else runBatchProcessing();
        });

        findViewById(R.id.btn_batch_libreria).setOnClickListener(v -> {
            if (busy()) return;
            Intent i = new Intent(this, LibraryPickerActivity.class);
            i.putExtra(LibraryPickerActivity.EXTRA_MODE, LibraryPickerActivity.MODE_ALBUMS);
            startActivityForResult(i, REQ_PICKER);
        });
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
        findViewById(R.id.btn_batch_svuota).setOnClickListener(v -> {
            if (busy()) return;
            if (normalize) {
                MeasureService.stop(this);
                MeasureDb.get(this).clearJob();
                lastResultId = 0;
                currentMeasured = new java.util.HashSet<>();
            }
            byUri.clear();
            items.clear();
            albumInfo.clear();
            albums = 0;
            finished = false;
            cardFinito.setVisibility(View.GONE);
            updateAlbumFields();
            refreshAll();
            showStep(0);
        });
        findViewById(R.id.btn_batch_nuova).setOnClickListener(v -> findViewById(R.id.btn_batch_svuota).performClick());

        chkTutti.setOnClickListener(v -> {
            if (running) { chkTutti.setChecked(!chkTutti.isChecked()); return; }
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
        if (requestCode == REQ_WRITE) {
            if (resultCode == RESULT_OK) startRun(true);
            else askWithoutWrite();
            return;
        }
        if (requestCode == REQ_PICKER) {
            if (resultCode == LibraryPickerActivity.RESULT_USE_FILE_MANAGER) openTree(REQ_LIBRARY);
            else if (resultCode == RESULT_OK && LibraryPickerActivity.picked != null) {
                List<LibraryPickerActivity.Group> g = LibraryPickerActivity.picked;
                LibraryPickerActivity.picked = null;
                addLibraryGroups(g);
            }
            return;
        }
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
            FoundAlbum f = new FoundAlbum("", "", "");
            for (Uri u : uris) { f.uris.add(u); f.names.add(AggressiveRenamer.queryDisplayName(this, u)); }
            sortAlbum(f);
            addAlbums(Collections.singletonList(f));
        } else if ((requestCode == REQ_ALBUM_FOLDER || requestCode == REQ_LIBRARY) && data.getData() != null) {
            Uri treeUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            scanTree(treeUri, requestCode == REQ_LIBRARY);
        }
    }

    private void startBusy(String text) {
        txtCaricati.setText(text);
        progressBatch.setVisibility(View.VISIBLE);
        progressBatch.setIndeterminate(true);
    }

    private void endBusy() {
        progressBatch.setIndeterminate(false);
        progressBatch.setVisibility(View.GONE);
    }

    /** Album dalla libreria interna: tag e ordine dei brani già noti. */
    private void addLibraryGroups(List<LibraryPickerActivity.Group> groups) {
        int count = 0;
        for (LibraryPickerActivity.Group g : groups) count += g.tracks.size();
        startBusy("Preparazione di " + count + " brani…");
        final Set<String> present = new HashSet<>();
        for (BatchTrackItem it : items) present.add(it.uri.toString());
        prepExecutor.execute(() -> {
            List<BatchTrackItem> fresh = new ArrayList<>();
            Map<String, AlbumInfo> infos = new HashMap<>();
            for (LibraryPickerActivity.Group g : groups) {
                AlbumInfo info;
                if (g.byFolder) {
                    AlbumInfo d = describe(g.folder, g.parent);
                    info = new AlbumInfo(d.title, d.artist.isEmpty() ? AggressiveRenamer.sanitizeAggressive(g.artist, true) : d.artist,
                            d.year.isEmpty() ? g.year : d.year, d.display);
                } else {
                    String t = AggressiveRenamer.sanitizeAggressive(g.title, true), a = AggressiveRenamer.sanitizeAggressive(g.artist, true);
                    info = new AlbumInfo(t, a, g.year, a.isEmpty() ? t : a + " › " + t);
                }
                infos.put(g.key, info);
                int order = 0;
                for (LibraryPickerActivity.LibTrack t : g.tracks) {
                    if (!present.add(t.uri.toString())) continue;
                    BatchTrackItem it = new BatchTrackItem(t.uri, t.name, g.key);
                    it.useTags(t.title, t.artist);
                    it.durationMs = t.durationMs;
                    it.order = order++;
                    fresh.add(it);
                }
            }
            mainHandler.post(() -> integrate(fresh, infos));
        });
    }

    /** Cerca gli album (cartelle con brani audio) con il gestore file. */
    private void scanTree(Uri treeUri, boolean library) {
        startBusy(library ? "Ricerca degli album nella cartella…" : "Lettura della cartella…");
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
                endBusy();
                updateLoaded();
                if (err != null) { Toast.makeText(this, "Lettura non riuscita: " + err, Toast.LENGTH_LONG).show(); return; }
                if (found.isEmpty()) { Toast.makeText(this, "Nessun file audio trovato", Toast.LENGTH_SHORT).show(); return; }
                if (!library) addAlbums(found);
                else showAlbumPicker(found);
            });
        });
    }

    /** Finestra "Album da correggere" (gestore file) con la spunta "Seleziona tutti". */
    private void showAlbumPicker(List<FoundAlbum> list) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        CheckBox all = new CheckBox(this);
        all.setTextColor(CYAN);
        all.setButtonTintList(android.content.res.ColorStateList.valueOf(CYAN));
        all.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        box.addView(all);
        View line = new View(this);
        line.setBackgroundColor(0xFF28333F);
        box.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        ListView lv = new ListView(this);
        lv.setDivider(null);
        BaseAdapter a = new BaseAdapter() {
            @Override public int getCount() { return list.size(); }
            @Override public Object getItem(int p) { return list.get(p); }
            @Override public long getItemId(int p) { return p; }

            @Override
            public View getView(int p, View v, ViewGroup parent) {
                CheckBox cb = v instanceof CheckBox ? (CheckBox) v : new CheckBox(AlbumBatchActivity.this);
                FoundAlbum f = list.get(p);
                cb.setOnCheckedChangeListener(null);
                cb.setText(f.label() + "\n" + f.uris.size() + (f.uris.size() == 1 ? " brano" : " brani"));
                cb.setTextColor(TEXT);
                cb.setTextSize(13);
                cb.setPadding(dp(4), dp(8), 0, dp(8));
                cb.setButtonTintList(android.content.res.ColorStateList.valueOf(CYAN));
                cb.setChecked(f.checked);
                cb.setOnCheckedChangeListener((b, c) -> { f.checked = c; pickerHeader(all, list); });
                return cb;
            }
        };
        for (FoundAlbum f : list) f.checked = false;
        lv.setAdapter(a);
        box.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Math.min(420, 64 * list.size() + 8))));
        pickerHeader(all, list);
        all.setOnClickListener(v -> {
            for (FoundAlbum f : list) f.checked = all.isChecked();
            pickerHeader(all, list);
            a.notifyDataSetChanged();
        });
        new AlertDialog.Builder(this)
                .setTitle("Album da correggere")
                .setView(box)
                .setPositiveButton("AGGIUNGI SELEZIONATI", (d, w) -> {
                    List<FoundAlbum> chosen = new ArrayList<>();
                    for (FoundAlbum f : list) if (f.checked) chosen.add(f);
                    if (chosen.isEmpty()) Toast.makeText(this, "Nessun album selezionato", Toast.LENGTH_SHORT).show();
                    else addAlbums(chosen);
                })
                .setNegativeButton("ANNULLA", null)
                .show();
    }

    private void pickerHeader(CheckBox all, List<FoundAlbum> list) {
        int n = 0, tracks = 0;
        for (FoundAlbum f : list) if (f.checked) { n++; tracks += f.uris.size(); }
        all.setChecked(n == list.size());
        all.setText("Seleziona tutti • " + n + " / " + list.size() + " album, " + tracks + " brani");
    }

    /** Album dal gestore file: preparazione in background, un solo aggiornamento dell'elenco. */
    private void addAlbums(List<FoundAlbum> chosen) {
        int count = 0;
        for (FoundAlbum f : chosen) count += f.uris.size();
        if (count == 0) { Toast.makeText(this, "Nessun file audio trovato", Toast.LENGTH_SHORT).show(); return; }
        startBusy("Preparazione di " + count + " brani…");
        final Set<String> present = new HashSet<>();
        for (BatchTrackItem it : items) present.add(it.uri.toString());
        prepExecutor.execute(() -> {
            List<BatchTrackItem> fresh = new ArrayList<>();
            Map<String, AlbumInfo> infos = new HashMap<>();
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
                    BatchTrackItem it = new BatchTrackItem(u, f.names.get(i), key);
                    it.order = i;
                    fresh.add(it);
                }
            }
            mainHandler.post(() -> integrate(fresh, infos));
        });
    }

    private void integrate(List<BatchTrackItem> fresh, Map<String, AlbumInfo> infos) {
        endBusy();
        exported = false;
        albumInfo.putAll(infos);
        for (BatchTrackItem it : fresh) {
            if (!normalize) it.status = "Da rinominare";
            byUri.put(it.uri.toString(), it);
        }
        items.addAll(fresh);
        Collections.sort(items, Comparator.comparing((BatchTrackItem o) -> displayOf(o.albumKey).toLowerCase(Locale.ROOT))
                .thenComparingInt(o -> o.order));
        Set<String> keys = new HashSet<>();
        for (BatchTrackItem it : items) keys.add(it.albumKey);
        albums = keys.size();
        if (albums == 1 && !items.isEmpty() && edtNomeAlbum.getText().toString().trim().isEmpty()) {
            AlbumInfo info = albumInfo.get(items.get(0).albumKey);
            if (info != null) {
                edtNomeAlbum.setText(info.title);
                if (edtArtistaAlbum.getText().toString().trim().isEmpty()) edtArtistaAlbum.setText(info.artist);
            }
        }
        finished = false;
        cardFinito.setVisibility(View.GONE);
        updateAlbumFields();
        refreshAll();
        if (!fresh.isEmpty()) {
            Toast.makeText(this, fresh.size() + " brani aggiunti" + (albums > 1 ? " in " + albums + " album" : ""), Toast.LENGTH_SHORT).show();
            showStep(1);
        } else updateLoaded();
    }

    private void updateLoaded() {
        int sel = 0;
        for (BatchTrackItem it : items) if (it.selected) sel++;
        txtCaricati.setText(items.isEmpty() ? "Nessun brano caricato"
                : items.size() + " brani" + (albums > 1 ? " in " + albums + " album" : "") + " • " + sel + " selezionati");
    }

    private String displayOf(String key) {
        AlbumInfo i = albumInfo.get(key);
        return i == null ? "" : i.display;
    }

    private void updateAlbumFields() {
        boolean multi = albums > 1;
        edtNomeAlbum.setEnabled(!multi);
        edtArtistaAlbum.setEnabled(!multi);
        edtNomeAlbum.setAlpha(multi ? 0.5f : 1f);
        edtArtistaAlbum.setAlpha(multi ? 0.5f : 1f);
        edtNomeAlbum.setHint(multi ? "Titolo dalle cartelle/tag" : "Titolo Album");
        edtArtistaAlbum.setHint(multi ? "Artista dalle cartelle/tag" : "Artista Album");
    }

    private String albumNameFor(String key) { return corrector.correct(rawAlbumName(key), NameCorrector.ALBUM); }

    private String albumArtistFor(String key) { return corrector.correct(rawAlbumArtist(key), NameCorrector.ARTIST); }

    private String rawAlbumName(String key) {
        if (albums <= 1) {
            String typed = AggressiveRenamer.sanitizeAggressive(edtNomeAlbum.getText().toString(), true);
            if (!typed.isEmpty()) return typed;
        }
        AlbumInfo i = albumInfo.get(key);
        return i == null ? "" : i.title;
    }

    private String rawAlbumArtist(String key) {
        if (albums <= 1) {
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

    /** Normalizzazione: manda al processo di misura i brani selezionati non ancora misurati. */
    private void scanAllTracksLufs() {
        if (!normalize || running) return;
        List<String> queue = new ArrayList<>();
        for (BatchTrackItem it : items) if (it.selected && Double.isNaN(it.measuredLufs)) queue.add(it.uri.toString());
        if (queue.isEmpty()) return;
        if (android.os.Build.VERSION.SDK_INT >= 33 && !notifyAsked
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifyAsked = true;
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 4020);
        }
        MeasureService.start(this, queue);
    }

    private void refreshAll() {
        updateProposedNames();
        recalculateAlbumMetrics();
        adapter.notifyDataSetChanged();
        scanAllTracksLufs();
        updateLoaded();
        updateNav();
        updateFixSummary();
        updateOrgPreview();
    }

    private void refreshCounters() {
        int sel = 0;
        Set<String> selAlbums = new HashSet<>();
        for (BatchTrackItem it : items) if (it.selected) { sel++; selAlbums.add(it.albumKey); }
        txtConteggio.setText(sel + " / " + items.size() + " brani" + (albums > 1 ? " • " + selAlbums.size() + " / " + albums + " album" : ""));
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
        Map<String, Integer> counters = new HashMap<>();
        Map<String, String> artistOf = new HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            BatchTrackItem it = items.get(i);
            String artist = artistOf.get(it.albumKey);
            if (artist == null) artistOf.put(it.albumKey, artist = albumArtistFor(it.albumKey));
            String rawArtist = rawAlbumArtist(it.albumKey);
            if (artist.isEmpty()) { rawArtist = it.guessArtist; artist = corrector.correct(it.guessArtist, NameCorrector.ARTIST); }
            String title = stripArtistPrefix(corrector.correct(it.guessTitle, NameCorrector.TITLE), artist);
            it.titleFixed = !title.equals(it.guessTitle);
            it.artistFixed = !artist.equals(rawArtist);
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

    private void updateSummary() {
        int sel = 0, done = 0, err = 0;
        Set<String> a = new HashSet<>();
        for (BatchTrackItem it : items) {
            if (!it.selected) continue;
            sel++;
            a.add(it.albumKey);
            if (it.state == ST_DONE) done++;
            if (it.state == ST_ERR && running) err++;
        }
        int missing = missingMeasures();
        if (normalize)
            txtRiepilogo.setText(sel + " brani in " + a.size() + " album\n"
                    + "Loudness: " + (albumModeUnified ? "Album Gain" : "traccia per traccia") + String.format(Locale.ITALY, ", obiettivo %.1f LUFS", targetLufs) + "\n"
                    + "Uscita: master " + OfflineRender.label(masterFormat()) + " in Musica/MusicStudio + playlist .m3u8 + report CSV\n"
                    + "Numerazione nei nomi: " + (switchNumeraTracce.isChecked() ? "sì" : "no") + " • Originali: non modificati\n"
                    + "Correzione nomi: " + fixSummaryShort() + "\n"
                    + (missing > 0 ? "Misure LUFS: mancano " + missing + " brani" : "Misure LUFS: pronte"));
        else
            txtRiepilogo.setText(sel + " brani in " + a.size() + " album\n"
                    + "Rinomina dei file: " + (switchRinominaBatch.isChecked() ? "sì" : "no") + " • Numerazione: " + (switchNumeraTracce.isChecked() ? "sì" : "no") + "\n"
                    + "Tag artista/album/numero/anno: " + (switchTag.isChecked() ? "sì" : "no") + "\n"
                    + "Correzione nomi: " + fixSummaryShort() + (switchTag.isChecked() ? " (anche nei tag)" : " (solo nei nomi dei file)") + "\n"
                    + "Cartelle: " + (organizeOn() ? (radioOrg.getCheckedRadioButtonId() != R.id.rb_org_piatto ? "Artista / Album (Anno)" : "Artista - Album (Anno)") : "lasciate come sono") + "\n"
                    + "Dati: prima quelli locali (tag, nomi, cartelle)" + (switchTag.isChecked() && switchWeb.isChecked() ? "; web solo per i mancanti, poi si resta sul locale" : "") + "\n"
                    + "Audio: non toccato (la normalizzazione è una sezione a parte)");
        if (!running && !finished) {
            cntTodo.setText("● " + sel + " da fare");
            cntDone.setText("✓ 0 fatti");
            cntErr.setText("! 0 errori");
            progressRun.setMax(Math.max(1, sel));
            progressRun.setProgress(0);
            txtFase.setText(missing > 0 ? "In attesa delle misure LUFS (" + missing + ")" : normalize ? "Pronto: premi ▶ ESPORTA I MASTER" : "Pronto: premi ▶ AVVIA LA RINOMINA");
        }
    }

    private void runBatchProcessing() {
        if (running) return;
        updateProposedNames();
        recalculateAlbumMetrics();
        int total = 0;
        List<Uri> uris = new ArrayList<>();
        for (BatchTrackItem it : items) if (it.selected) { total++; uris.add(it.uri); }
        if (total == 0) { Toast.makeText(this, "Seleziona almeno un brano (passo 2)", Toast.LENGTH_SHORT).show(); return; }
        int missing = missingMeasures();
        if (missing > 0) {
            Toast.makeText(this, "Attendi la fine della misura LUFS (" + missing + " brani mancanti)", Toast.LENGTH_LONG).show();
            scanAllTracksLufs();
            return;
        }
        if (!normalize && !switchRinominaBatch.isChecked() && !switchTag.isChecked() && !organizeOn()) {
            Toast.makeText(this, "Attiva la rinomina, i tag o Organizza cartelle (passo 3)", Toast.LENGTH_LONG).show();
            return;
        }
        if (normalize) { startRun(false); return; }
        // tag e rinomina modificano i file originali: per i brani della libreria serve la conferma di Android
        List<Uri> need = MediaWrite.missing(this, uris);
        if (!need.isEmpty() && MediaWrite.request(this, need, REQ_WRITE)) return;
        startRun(true);
    }

    private void askWithoutWrite() {
        new AlertDialog.Builder(this)
                .setTitle("Permesso non concesso")
                .setMessage("Senza il permesso di Android i file non possono essere rinominati né modificati. Riprova e scegli \"Consenti\".")
                .setPositiveButton("OK", null)
                .show();
    }

    private void startRun(boolean allowWrite) {
        Map<String, List<BatchTrackItem>> groups = new LinkedHashMap<>();
        int total = 0;
        for (BatchTrackItem it : items) {
            if (!it.selected) continue;
            List<BatchTrackItem> g = groups.get(it.albumKey);
            if (g == null) groups.put(it.albumKey, g = new ArrayList<>());
            g.add(it);
            it.state = ST_WAIT;
            total++;
        }
        final boolean doRename = !normalize && switchRinominaBatch.isChecked() && allowWrite;
        final boolean doTags = !normalize && switchTag.isChecked() && allowWrite;
        final boolean doRenderM4a = normalize;
        final boolean useWeb = doTags && switchWeb.isChecked();
        final boolean doOrganize = !normalize && organizeOn() && allowWrite;
        final boolean orgTree = radioOrg.getCheckedRadioButtonId() != R.id.rb_org_piatto;
        final int outFormat = masterFormat();
        final int totalTracks = total;
        final Map<String, String> names = new LinkedHashMap<>(), artists = new LinkedHashMap<>(), years = new LinkedHashMap<>();
        for (String key : groups.keySet()) { names.put(key, albumNameFor(key)); artists.put(key, albumArtistFor(key)); years.put(key, albumYearFor(key)); }

        runPaused = false;
        runStopped = false;
        running = true;
        exported = true;
        finished = false;
        cardFinito.setVisibility(View.GONE);
        progRun.setVisibility(View.VISIBLE);
        progressRun.setMax(totalTracks);
        progressRun.setProgress(0);
        txtFase.setText(normalize ? "Esportazione dei master in corso…" : "Rinomina in corso…");
        updateCounts(0, 0, totalTracks);
        updateNav();
        updateHeader();
        adapter.notifyDataSetChanged();

        batchExecutor.execute(() -> {
            int okCount = 0, errCount = 0, done = 0, albumIndex = 0, orgOk = 0, orgFail = 0;
            int webOk = 0, webMiss = 0, webFails = 0;
            boolean webDead = false;
            StringBuilder csv = new StringBuilder("Album;Traccia;File_Originale;File_Finale;LUFS_Iniziale;Guadagno_dB;Target_LUFS\n");
            StringBuilder places = new StringBuilder();
            boolean stopped = false;
            for (Map.Entry<String, List<BatchTrackItem>> group : groups.entrySet()) {
                if (!checkpoint()) { stopped = true; break; }
                albumIndex++;
                String key = group.getKey();
                List<BatchTrackItem> list = group.getValue();
                String albumName = names.get(key), albumArtist = artists.get(key);
                final String albumLabel0 = groups.size() > 1 ? "Album " + albumIndex + "/" + groups.size() + " • " : "";
                // ultima fase: il web completa solo artista e anno mancanti; dopo 2 mancate risposte non si riprova
                if (useWeb && !webDead && !albumName.isEmpty() && (albumArtist.isEmpty() || years.get(key).isEmpty())) {
                    mainHandler.post(() -> txtFase.setText(albumLabel0 + "Ultima fase: dati mancanti dal web…"));
                    try {
                        final String qa = albumArtist, qt = albumName;
                        MetadataLookupEngine.ReleaseInfo ri = NetGuard.call(this, () -> MetadataLookupEngine.searchRelease(qa, qt), 9000);
                        if (albumArtist.isEmpty() && !ri.artist.isEmpty()) { albumArtist = ri.artist; artists.put(key, albumArtist); }
                        if (years.get(key).isEmpty() && !ri.year.isEmpty()) years.put(key, ri.year);
                        webOk++;
                        webFails = 0;
                        Thread.sleep(1100); // MusicBrainz: al massimo una richiesta al secondo
                    } catch (Throwable e) {
                        webMiss++;
                        if (++webFails >= 2) webDead = true;
                    }
                }
                String folderSub = !albumName.isEmpty() ? (albumArtist.isEmpty() ? albumName : albumArtist + " - " + albumName) : "Album_Normalizzato";
                StringBuilder m3u = new StringBuilder("#EXTM3U\n");
                String exportLocation = "";
                final String albumLabel = groups.size() > 1 ? "Album " + albumIndex + "/" + groups.size() + " • " : "";

                boolean albumComplete = true;
                for (int idx = 0; idx < list.size(); idx++) {
                    // pausa e stop si applicano tra un brano e l'altro: il brano in corso finisce sempre
                    if (!checkpoint()) { stopped = true; albumComplete = false; break; }
                    BatchTrackItem item = list.get(idx);
                    final int trackNum = idx + 1;
                    final String label = albumLabel + "Brano " + trackNum + "/" + list.size() + ": " + item.originalName;
                    item.state = ST_WORK;
                    mainHandler.post(() -> { txtFase.setText(label); adapter.notifyDataSetChanged(); });
                    try {
                        String origBefore = item.originalName;
                        String baseName = item.proposedName.replaceFirst("\\.[^.]+$", "");
                        Process_setBackground();
                        String trackArtist = !albumArtist.isEmpty() ? albumArtist : item.tagArtist;
                        String exportedFileName = item.proposedName;
                        if (doRenderM4a) {
                            ExportStore.Saved rendered = outFormat == OfflineRender.M4A
                                    ? AudioExportEngine.renderNormalizedAudio(
                                    this, item.uri, baseName, folderSub,
                                    item.computedGainDb, -1.0, true, 0,
                                    trackArtist, item.tagTitle, albumName,
                                    trackNum, list.size(), null, targetLufs)
                                    : OfflineRender.render(this, item.uri, baseName, folderSub, item.computedGainDb, -1.0, true, 0, outFormat,
                                    TagWriter.fields(item.tagTitle, trackArtist, albumName, albumArtist, years.get(key), trackNum, list.size(),
                                            String.format(Locale.US, "MusicStudio %s %.1f LUFS (%+.1f dB)", BuildInfo.VERSION, targetLufs, item.computedGainDb)), null, null);
                            exportedFileName = rendered.name;
                            exportLocation = rendered.location.substring(0, rendered.location.length() - rendered.name.length());
                        }
                        if (doTags) writeAlbumTags(item, albumName, albumArtist, years.get(key), trackNum, list.size());
                        boolean renameFailed = false;
                        if (doRename && !item.proposedName.equals(item.originalName)) {
                            Uri renamedUri = AggressiveRenamer.renameTo(this, item.uri, item.proposedName);
                            if (renamedUri != null) {
                                VolumeScan.invalidateCache(item.uri);
                                item.uri = renamedUri;
                                item.originalName = item.proposedName;
                            } else renameFailed = true;
                        }
                        long secs = item.durationMs > 0 ? Math.round(item.durationMs / 1000.0) : -1;
                        m3u.append("#EXTINF:").append(secs).append(",")
                                .append(trackArtist.isEmpty() ? item.tagTitle : trackArtist + " - " + item.tagTitle).append("\n")
                                .append(exportedFileName).append("\n");
                        csv.append(String.format(Locale.US, "%s;%02d;%s;%s;%.1f;%+.1f;%.1f\n",
                                folderSub.replace(';', ','), trackNum, origBefore.replace(';', ','), exportedFileName.replace(';', ','),
                                item.measuredLufs, item.computedGainDb, targetLufs));
                        if (renameFailed) {
                            item.status = "Rinomina non riuscita";
                            item.state = ST_ERR;
                            errCount++;
                        } else {
                            item.status = doRenderM4a ? String.format(Locale.ITALY, "Master OK (%+.1f dB)", item.computedGainDb)
                                    : doRename ? "Rinominato e taggato" : "Tag aggiornati";
                            item.state = ST_DONE;
                            okCount++;
                        }
                    } catch (Throwable e) {
                        item.status = "Errore: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        item.state = ST_ERR;
                        errCount++;
                    }
                    final int prog = ++done, ok = okCount, er = errCount;
                    mainHandler.post(() -> {
                        progressRun.setProgress(prog);
                        updateCounts(ok, er, totalTracks - prog);
                        adapter.notifyDataSetChanged();
                    });
                }
                if (doOrganize && albumComplete && checkpoint()) {
                    // ultima operazione dell'album: cartelle per artista e album (cambia gli indirizzi dei file)
                    mainHandler.post(() -> txtFase.setText(albumLabel + "Organizzazione della cartella…"));
                    if (organizeAlbum(key, list, albumName, albumArtist, years.get(key), orgTree)) orgOk++; else orgFail++;
                }
                if (stopped) break;
                if (doRenderM4a) {
                    try {
                        ExportStore.publishText(this, "playlist.m3u8", folderSub, "audio/x-mpegurl", m3u.toString().getBytes(StandardCharsets.UTF_8), true);
                    } catch (Exception ignored) {
                    }
                    if (!exportLocation.isEmpty() && groups.size() == 1) places.append("\nMaster e playlist: ").append(exportLocation);
                }
            }
            if (doRenderM4a && groups.size() > 1) places.append("\nMaster: Musica/MusicStudio (una cartella per album)");
            if (doRenderM4a) try {
                String first = names.values().iterator().next();
                String reportName = (groups.size() == 1 ? AggressiveRenamer.safeFileName(first.isEmpty() ? "Album" : first)
                        : "Batch " + new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.ROOT).format(new Date()))
                        + " - loudness_report.csv";
                ExportStore.Saved rep = ExportStore.publishText(this, reportName, "", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8), false);
                places.append("\nReport: ").append(rep.location);
            } catch (Exception e) {
                places.append("\nReport non salvato");
            }
            if (doOrganize) places.append("\nCartelle: ").append(orgOk).append(orgOk == 1 ? " album organizzato" : " album organizzati")
                    .append(orgTree ? " in Artista / Album" : " come Artista - Album").append(orgFail > 0 ? " • " + orgFail + " non spostati" : "");
            if (useWeb) places.append(webDead ? "\nWeb non disponibile: usati i dati locali" : webOk + webMiss > 0
                    ? "\nWeb: " + webOk + " album completati, " + webMiss + " con soli dati locali" : "\nDati locali sufficienti: web non usato");
            int notDone = 0;
            for (List<BatchTrackItem> l : groups.values())
                for (BatchTrackItem it : l)
                    if (it.state == ST_WAIT) { notDone++; it.status = "Fermato: non elaborato"; }
            if (stopped) places.insert(0, "\nFermato dall'utente: " + notDone + " brani non elaborati");
            final boolean wasStopped = stopped;
            final int finalOk = okCount, finalErr = errCount, albumsDone = groups.size();
            final String where = places.toString();
            mainHandler.post(() -> {
                running = false;
                finished = true;
                progRun.setVisibility(View.GONE);
                runPaused = false;
                txtFase.setText(wasStopped ? "■ Fermato" : finalErr == 0 ? "✓ Finito" : "Finito con " + finalErr + " errori");
                txtFase.setTextColor(finalErr == 0 && !wasStopped ? GREEN : AMBER);
                updateCounts(finalOk, finalErr, 0);
                cardFinito.setVisibility(View.VISIBLE);
                txtFinitoTitolo.setText(wasStopped ? "■ Fermato dall'utente" : finalErr == 0 ? (normalize ? "✓ Normalizzazione completata" : doOrganize ? "✓ Musica organizzata" : "✓ Rinomina completata") : "✓ Completato • " + finalErr + " brani da controllare");
                txtFinitoTitolo.setTextColor(finalErr == 0 && !wasStopped ? GREEN : AMBER);
                txtFinito.setText(finalOk + " di " + totalTracks + " brani in " + albumsDone + (albumsDone == 1 ? " album" : " album")
                        + (doRename ? "\nFile originali rinominati" : "") + (doTags ? "\nTag scritti" : "") + (normalize ? "\nFile originali non modificati" : "") + where
                        + (finalErr > 0 ? "\nI brani con ! ambra sono al passo 2" : ""));
                Toast.makeText(this, finalErr == 0 ? "✓ Elaborazione completata" : "Completato con " + finalErr + " errori", Toast.LENGTH_LONG).show();
                updateNav();
                updateHeader();
                showStep(3);
                refreshAll();
            });
        });
    }

    private void updateCounts(int ok, int err, int todo) {
        cntTodo.setText("● " + todo + " da fare");
        cntDone.setText("✓ " + ok + " fatti");
        cntErr.setText("! " + err + " errori");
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
    private void writeAlbumTags(BatchTrackItem item, String albumName, String albumArtist, String year, int trackNum, int totalTracks) {
        // TagLib: scrittura sul posto, senza copiare il file; se non riesce si usa jaudiotagger
        String[] cur = TagWriter.read(this, item.uri, item.originalName);
        if (cur != null) {
            String[] f = TagWriter.fields(
                    cur[0] == null || cur[0].isEmpty() || item.titleFixed ? item.tagTitle : "",
                    cur[1] == null || cur[1].isEmpty() || item.artistFixed ? (albumArtist.isEmpty() ? item.tagArtist : albumArtist) : "",
                    albumName, albumArtist, year != null && (cur[4] == null || cur[4].isEmpty()) ? year : "",
                    trackNum, totalTracks, "MusicStudio " + BuildInfo.VERSION);
            if (TagWriter.write(this, item.uri, item.originalName, f, null, null)) {
                VolumeScan.invalidateCache(item.uri);
                return;
            }
        }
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
                if (tag.getFirst(FieldKey.ARTIST).isEmpty() || item.artistFixed) tag.setField(FieldKey.ARTIST, albumArtist);
            } else if ((tag.getFirst(FieldKey.ARTIST).isEmpty() || item.artistFixed) && !item.tagArtist.isEmpty()) {
                tag.setField(FieldKey.ARTIST, item.tagArtist);
            }
            if ((tag.getFirst(FieldKey.TITLE).isEmpty() || item.titleFixed) && !item.tagTitle.isEmpty()) tag.setField(FieldKey.TITLE, item.tagTitle);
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

    // ------------------------------------------------------------------ pausa e stop dell'elaborazione
    private android.widget.ImageButton btnPause, btnStop;
    private volatile boolean runPaused, runStopped;

    private void setupRunControls() {
        btnPause = findViewById(R.id.btn_run_pausa);
        btnStop = findViewById(R.id.btn_run_stop);
        btnPause.setOnClickListener(v -> {
            if (!running || runStopped) return;
            runPaused = !runPaused;
            txtFase.setText(runPaused ? "⏸ In pausa: si ferma dopo il brano in corso" : "▶ Ripresa…");
            updateNav();
        });
        btnStop.setOnClickListener(v -> {
            if (!running || runStopped) return;
            new AlertDialog.Builder(this)
                    .setTitle("Fermare l'elaborazione?")
                    .setMessage("Il brano in corso viene completato, gli altri restano come sono. Un album fermato a metà non viene spostato.")
                    .setPositiveButton("FERMA", (d, w) -> {
                        runStopped = true;
                        runPaused = false;
                        txtFase.setText("■ Arresto dopo il brano in corso…");
                        updateNav();
                    })
                    .setNegativeButton("CONTINUA", null)
                    .show();
        });
    }

    /** Punto di controllo del lavoro: attende finché è in pausa; false se è stato premuto stop. */
    private boolean checkpoint() {
        while (runPaused && !runStopped && !isFinishing()) {
            try { Thread.sleep(250); } catch (InterruptedException e) { return false; }
        }
        return !runStopped && !isFinishing();
    }

    // ------------------------------------------------------------------ organizza cartelle
    private Switch switchOrg;
    private RadioGroup radioOrg;
    private TextView txtOrg;

    private boolean organizeOn() { return !normalize && switchOrg != null && switchOrg.isChecked(); }

    private void setupOrganize() {
        switchOrg = findViewById(R.id.switch_org_cartelle);
        radioOrg = findViewById(R.id.radio_org);
        txtOrg = findViewById(R.id.txt_org_anteprima);
        findViewById(R.id.card_organizza).setVisibility(normalize ? View.GONE : View.VISIBLE);
        nextColor = btnNext.getTextColors();
        switchOrg.setOnCheckedChangeListener((b, c) -> { radioOrg.setVisibility(c ? View.VISIBLE : View.GONE); updateOrgPreview(); updateNav(); if (step == 3) updateSummary(); });
        radioOrg.setOnCheckedChangeListener((g, id) -> { updateOrgPreview(); if (step == 3) updateSummary(); });
        findViewById(R.id.btn_organizza).setOnClickListener(v -> {
            if (busy() || running) return;
            if (items.isEmpty()) { Toast.makeText(this, "Scegli prima la musica (passo 1)", Toast.LENGTH_SHORT).show(); return; }
            switchOrg.setChecked(true);
            showStep(3);
            runBatchProcessing();
        });
    }

    /** "Vasco Rossi - Albachiara" con artista Vasco Rossi → "Albachiara" (riferimento superfluo). */
    static String stripArtistPrefix(String title, String artist) {
        if (artist == null || artist.isEmpty() || title == null) return title;
        String[] p = title.split("\\s+-\\s+", 2);
        if (p.length == 2 && !p[1].trim().isEmpty() && SmartText.key(p[0]).equals(SmartText.key(artist))) return p[1].trim();
        return title;
    }

    /** Artista per la cartella: artista dell'album, altrimenti quello prevalente fra i brani. */
    private String folderArtist(String key, List<BatchTrackItem> list, String albumArtist) {
        if (albumArtist != null && !albumArtist.isEmpty()) return albumArtist;
        List<String> a = new ArrayList<>();
        for (BatchTrackItem it : list) a.add(it.tagArtist);
        return FolderOrganizer.mainArtist(a);
    }

    private String folderAlbum(String key, String albumName) {
        if (albumName != null && !albumName.isEmpty()) return albumName;
        AlbumInfo i = albumInfo.get(key);
        return i != null && !i.title.isEmpty() ? corrector.correct(i.title, NameCorrector.ALBUM) : "Senza titolo";
    }

    private void updateOrgPreview() {
        if (txtOrg == null || normalize) return;
        if (!switchOrg.isChecked()) { txtOrg.setText("Cartelle lasciate come sono"); return; }
        boolean tree = radioOrg.getCheckedRadioButtonId() != R.id.rb_org_piatto;
        Map<String, List<BatchTrackItem>> groups = new LinkedHashMap<>();
        for (BatchTrackItem it : items) {
            if (!it.selected) continue;
            List<BatchTrackItem> g = groups.get(it.albumKey);
            if (g == null) groups.put(it.albumKey, g = new ArrayList<>());
            g.add(it);
        }
        if (groups.isEmpty()) { txtOrg.setText("Nessun album selezionato"); return; }
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, List<BatchTrackItem>> e : groups.entrySet()) {
            if (n++ == 8) { b.append("… e altri ").append(groups.size() - 8).append(" album"); break; }
            String key = e.getKey();
            AlbumInfo info = albumInfo.get(key);
            String old = info != null ? info.display : displayOf(key);
            String dest = FolderOrganizer.target(folderArtist(key, e.getValue(), albumArtistFor(key)), folderAlbum(key, albumNameFor(key)), albumYearFor(key), tree);
            b.append(old).append("\n   → ").append(dest).append("\n");
        }
        txtOrg.setText(b.toString().trim());
    }

    /** Sposta/rinomina la cartella di un album; true se riuscito. Chiamato dal thread di lavoro. */
    private boolean organizeAlbum(String key, List<BatchTrackItem> list, String albumName, String albumArtist, String year, boolean tree) {
        String artist = folderArtist(key, list, albumArtist);
        String album = folderAlbum(key, albumName);
        boolean ok = true;
        List<BatchTrackItem> media = new ArrayList<>(), docs = new ArrayList<>();
        for (BatchTrackItem it : list) (MediaWrite.isMedia(it.uri) ? media : docs).add(it);
        if (!media.isEmpty()) {
            String rel = FolderOrganizer.mediaRoot(this, media.get(0).uri) + FolderOrganizer.target(artist, album, year, tree) + "/";
            for (BatchTrackItem it : media) if (!FolderOrganizer.moveMedia(this, it.uri, rel)) ok = false;
        }
        if (!docs.isEmpty()) {
            if (key.isEmpty()) return false;
            FolderOrganizer.TreeResult r = FolderOrganizer.organizeTree(this, docs.get(0).uri, key, artist, album, year, tree);
            if (!r.ok) ok = false;
            else for (BatchTrackItem it : docs) {
                Uri u = FolderOrganizer.childUri(it.uri, r.folderId, it.originalName);
                if (u != null) it.uri = u;
            }
        }
        return ok;
    }

    // ------------------------------------------------------------------ correzione dei nomi
    private final NameCorrector corrector = new NameCorrector();
    private TextView txtFix;
    private Button btnFixOnline;
    private volatile boolean webFixRunning, webFixStop;

    private void setupCorrection() {
        txtFix = findViewById(R.id.txt_fix_riepilogo);
        btnFixOnline = findViewById(R.id.btn_fix_online);
        Switch sSplit = findViewById(R.id.switch_fix_split), sAcc = findViewById(R.id.switch_fix_accenti), sSim = findViewById(R.id.switch_fix_simili),
                sClean = findViewById(R.id.switch_fix_pulizia);
        android.widget.CompoundButton.OnCheckedChangeListener l = (b, c) -> {
            corrector.split = sSplit.isChecked();
            corrector.accents = sAcc.isChecked();
            corrector.library = sSim.isChecked();
            corrector.clean = sClean.isChecked();
            corrector.invalidate();
            refreshNames();
        };
        sSplit.setOnCheckedChangeListener(l);
        sAcc.setOnCheckedChangeListener(l);
        sSim.setOnCheckedChangeListener(l);
        sClean.setOnCheckedChangeListener(l);
        findViewById(R.id.btn_fix_rivedi).setOnClickListener(v -> reviewCorrections());
        btnFixOnline.setOnClickListener(v -> {
            if (webFixRunning) { webFixStop = true; return; }
            if (!running) compareOnline();
        });
        // dizionari e indice della libreria fuori dal thread principale
        new Thread(() -> {
            Process_setBackground();
            corrector.prepare(this);
            mainHandler.post(this::refreshNames);
        }, "correzione-nomi").start();
    }

    /** Ricalcola nomi proposti e riepiloghi dopo un cambio delle correzioni. */
    private void refreshNames() {
        if (isFinishing()) return;
        updateProposedNames();
        adapter.notifyDataSetChanged();
        updateFixSummary();
        updateOrgPreview();
        if (step == 3) updateSummary();
    }

    /** Nomi in uso (originali, prima della correzione), con il tipo. */
    private List<String[]> namesInUse() {
        List<String[]> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (BatchTrackItem it : items) {
            if (!it.selected) continue;
            out.add(new String[]{String.valueOf(NameCorrector.TITLE), it.guessTitle});
            if (rawAlbumArtist(it.albumKey).isEmpty()) out.add(new String[]{String.valueOf(NameCorrector.ARTIST), it.guessArtist});
            keys.add(it.albumKey);
        }
        for (String k : keys) {
            out.add(new String[]{String.valueOf(NameCorrector.ALBUM), rawAlbumName(k)});
            out.add(new String[]{String.valueOf(NameCorrector.ARTIST), rawAlbumArtist(k)});
        }
        return out;
    }

    private String fixSummaryShort() {
        if (!corrector.ready()) return "dizionari in caricamento";
        int n = 0;
        for (NameCorrector.Change c : corrector.changesFor(namesInUse())) if (!corrector.rejected(c)) n++;
        return n == 0 ? "nessuna" : n + (n == 1 ? " correzione" : " correzioni");
    }

    private void updateFixSummary() {
        if (txtFix == null || webFixRunning) return;
        if (!corrector.ready()) { txtFix.setText("Caricamento dizionari…"); return; }
        int dict = 0, lib = 0, web = 0, cln = 0, off = 0;
        for (NameCorrector.Change c : corrector.changesFor(namesInUse())) {
            if (corrector.rejected(c)) { off++; continue; }
            if (c.source.contains(NameCorrector.SRC_WEB)) web++;
            else if (c.source.contains(NameCorrector.SRC_LIB)) lib++;
            else if (c.source.contains(NameCorrector.SRC_DICT)) dict++;
            else cln++;
        }
        int tot = dict + lib + web + cln;
        String t = tot == 0 ? "Nessun nome da correggere" : tot + (tot == 1 ? " correzione" : " correzioni") + ": "
                + dict + " dal dizionario • " + lib + " dalla libreria • " + web + " online • " + cln + " solo pulizia";
        if (off > 0) t += " (" + off + " escluse)";
        if (!corrector.libraryReady()) t += "\nIndice della libreria in preparazione…";
        txtFix.setText(t + "\nI nomi corretti sovrascrivono quelli dei file" + (normalize ? " dei master" : switchTag.isChecked() ? " e i tag" : ""));
    }

    /** Elenco delle correzioni con la spunta: togliendola si tiene il nome originale. */
    private void reviewCorrections() {
        if (!corrector.ready()) { Toast.makeText(this, "Dizionari ancora in caricamento", Toast.LENGTH_SHORT).show(); return; }
        final List<NameCorrector.Change> list = corrector.changesFor(namesInUse());
        if (list.isEmpty()) { Toast.makeText(this, "Nessun nome da correggere", Toast.LENGTH_SHORT).show(); return; }
        String[] kinds = {"Titolo", "Artista", "Album"};
        CharSequence[] labels = new CharSequence[list.size()];
        boolean[] checked = new boolean[list.size()];
        for (int i = 0; i < list.size(); i++) {
            NameCorrector.Change c = list.get(i);
            labels[i] = Html.fromHtml("<font color='#8B99A8'>" + kinds[c.kind] + " • " + c.source + "</font><br>"
                    + TextUtils.htmlEncode(c.from) + " → <font color='#FF8A00'><b>" + TextUtils.htmlEncode(c.to) + "</b></font>", Html.FROM_HTML_MODE_LEGACY);
            checked[i] = !corrector.rejected(c);
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Correzioni (" + list.size() + ")")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("APPLICA", (d, w) -> {
                    for (int i = 0; i < list.size(); i++) corrector.setRejected(list.get(i), !checked[i]);
                    refreshNames();
                })
                .setNeutralButton("NESSUNA", (d, w) -> {
                    for (NameCorrector.Change c : list) corrector.setRejected(c, true);
                    refreshNames();
                })
                .setNegativeButton("ANNULLA", null)
                .show();
    }

    /**
     * Ultima fase, su richiesta: confronta i titoli dubbi con i brani simili di MusicBrainz e,
     * se la somiglianza è alta, sovrascrive con il nome scritto correttamente.
     */
    private void compareOnline() {
        final List<String[]> todo = new ArrayList<>(); // artista, titolo originale, titolo già corretto
        final Set<String> seen = new HashSet<>();
        List<String[]> all = new ArrayList<>();
        for (BatchTrackItem it : items) {
            if (!it.selected || it.guessTitle.isEmpty()) continue;
            String rawArtist = rawAlbumArtist(it.albumKey).isEmpty() ? it.guessArtist : rawAlbumArtist(it.albumKey);
            String[] row = {rawArtist, it.guessTitle, corrector.correct(it.guessTitle, NameCorrector.TITLE)};
            if (!seen.add(rawArtist + "|" + it.guessTitle)) continue;
            all.add(row);
            if (corrector.suspicious(it.guessTitle)) todo.add(row);
        }
        if (todo.isEmpty()) todo.addAll(all);
        if (todo.isEmpty()) { Toast.makeText(this, "Nessun brano da confrontare", Toast.LENGTH_SHORT).show(); return; }
        webFixRunning = true;
        webFixStop = false;
        btnFixOnline.setText("INTERROMPI");
        txtFix.setText("Confronto online: 0 / " + todo.size());
        new Thread(() -> {
            Process_setBackground();
            int found = 0, fails = 0, n = 0;
            String end = null;
            for (String[] r : todo) {
                if (webFixStop || isFinishing()) { end = "Confronto interrotto"; break; }
                n++;
                try {
                    MetadataLookupEngine.SimilarSong s = NetGuard.call(this, () -> MetadataLookupEngine.similarSong(r[0], r[1], r[2]), 8000);
                    fails = 0;
                    if (s != null) {
                        String t = s.title.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
                        if (!t.isEmpty() && !t.equals(r[1])) { corrector.putWeb(NameCorrector.TITLE, r[1], t); found++; }
                        String a = s.artist.trim();
                        if (!r[0].isEmpty() && !a.isEmpty() && !a.equals(r[0]) && SmartText.key(a).equals(SmartText.key(r[0])))
                            corrector.putWeb(NameCorrector.ARTIST, r[0], a);
                    }
                } catch (Exception e) {
                    if (++fails >= 2) { end = "Il web non risponde: restano le correzioni locali"; break; }
                }
                final String prog = "Confronto online: " + n + " / " + todo.size() + " • " + found + " brani simili trovati";
                mainHandler.post(() -> { if (txtFix != null) txtFix.setText(prog); });
                try { Thread.sleep(1100); } catch (InterruptedException ie) { break; } // limite di MusicBrainz: 1 richiesta al secondo
            }
            final String msg = (end != null ? end + " • " : "Confronto online finito • ") + found + " nomi corretti dai brani simili";
            mainHandler.post(() -> {
                webFixRunning = false;
                btnFixOnline.setText("CONFRONTA ONLINE");
                refreshNames();
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            });
        }, "confronto-online").start();
    }

    // ------------------------------------------------------------------ righe arancioni degli album
    static final int ORANGE = 0xFFFF8A00;

    /** Riga di intestazione di un album (sottocartella) con avanzamento e tempi. */
    static final class AlbumRow {
        final String key;
        int total, done, active;
        long audioMs;
        AlbumRow(String key) { this.key = key; }
    }

    /** Inizio e fine (ms) per album nella fase corrente: misura o esportazione. */
    private final Map<String, long[]> albumTimes = new HashMap<>();
    private String timesPhase = "";

    /** true dopo un'esportazione: le righe arancioni continuano a mostrarne i tempi. */
    private boolean exported;

    private String phase() { return running || exported ? "R" : normalize ? "M" : "-"; }

    private boolean timersActive() {
        if (timesPhase.equals("R") && !running) return false;
        for (long[] t : albumTimes.values()) if (t[0] > 0 && t[1] == 0) return true;
        return false;
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            if (timersActive()) adapter.notifyDataSetChanged();
            mainHandler.postDelayed(this, 1000);
        }
    };

    static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.ITALY, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ITALY, "%d:%02d", s / 60, s % 60);
    }

    private final class BatchAdapter extends BaseAdapter {
        private final List<Object> rows = new ArrayList<>();

        /** Ricostruisce l'elenco: una riga arancione per ogni album quando gli album sono più di uno. */
        private void rebuild() {
            rows.clear();
            String ph = phase();
            if (!ph.equals(timesPhase)) { albumTimes.clear(); timesPhase = ph; }
            if (albums <= 1) { rows.addAll(items); return; }
            long now = System.currentTimeMillis();
            AlbumRow head = null;
            for (BatchTrackItem it : items) {
                if (head == null || !head.key.equals(it.albumKey)) {
                    if (head != null) stamp(head, now);
                    head = new AlbumRow(it.albumKey);
                    rows.add(head);
                }
                rows.add(it);
                if (!it.selected) continue;
                head.total++;
                head.audioMs += Math.max(0, it.durationMs);
                int st = it.state;
                boolean done = ph.equals("M") ? (!Double.isNaN(it.measuredLufs) || st == ST_ERR) : (st == ST_DONE || st == ST_ERR);
                if (done) head.done++;
                else if (st == ST_MEAS || st == ST_WORK) head.active++;
            }
            if (head != null) stamp(head, now);
        }

        private void stamp(AlbumRow r, long now) {
            if (timesPhase.equals("-") && !running) return;
            long[] t = albumTimes.get(r.key);
            if (t == null) albumTimes.put(r.key, t = new long[2]);
            boolean complete = r.total > 0 && r.done >= r.total;
            boolean live = !timesPhase.equals("R") || running; // esportazione ferma: i tempi si congelano
            if (live && t[0] == 0 && (r.active > 0 || (r.done > 0 && !complete))) t[0] = now;
            if (complete && t[0] > 0 && t[1] == 0) t[1] = now;
            if (!complete) {
                if (live) t[1] = 0;
                else if (t[0] > 0 && t[1] == 0) t[1] = now;
            }
        }

        @Override public void notifyDataSetChanged() { rebuild(); super.notifyDataSetChanged(); }
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return rows.get(position) instanceof AlbumRow ? 1 : 0; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object o = rows.get(position);
            if (o instanceof AlbumRow) return albumView((AlbumRow) o, convertView, parent);
            View row = convertView;
            if (row == null) row = LayoutInflater.from(AlbumBatchActivity.this).inflate(R.layout.item_batch_track, parent, false);
            BatchTrackItem it = (BatchTrackItem) o;
            CheckBox chk = row.findViewById(R.id.chk_item_select);
            TextView txtOrig = row.findViewById(R.id.txt_item_orig);
            TextView txtNew = row.findViewById(R.id.txt_item_new);
            TextView txtGain = row.findViewById(R.id.txt_item_gain);
            ProgressBar prog = row.findViewById(R.id.prog_item);
            TextView state = row.findViewById(R.id.txt_item_state);

            chk.setOnCheckedChangeListener(null);
            chk.setChecked(it.selected);
            chk.setOnCheckedChangeListener((b, isChecked) -> {
                if (running) { b.setChecked(it.selected); return; }
                it.selected = isChecked;
                refreshAll();
            });
            txtOrig.setText(it.originalName);
            // ✎ = nome corretto (parole attaccate, accenti o brano simile)
            txtNew.setText("→ " + (normalize ? masterName(it) : it.proposedName) + (it.titleFixed || it.artistFixed ? "  ✎" : ""));
            txtGain.setText(normalize && !Double.isNaN(it.measuredLufs) ? String.format(Locale.ITALY, "%s • %+.1f dB", it.status, it.computedGainDb) : it.status);
            row.setAlpha(it.selected ? 1f : 0.45f);

            int st = it.state;
            boolean spin = it.selected && (st == ST_MEAS || st == ST_WORK);
            prog.setVisibility(spin ? View.VISIBLE : View.GONE);
            state.setVisibility(spin ? View.GONE : View.VISIBLE);
            if (!it.selected) { state.setText("–"); state.setTextColor(MUTED); }
            else if (st == ST_DONE) { state.setText("✓"); state.setTextColor(GREEN); }
            else if (st == ST_ERR) { state.setText("!"); state.setTextColor(AMBER); }
            else if (st == ST_READY) { state.setText("●"); state.setTextColor(CYAN); }
            else { state.setText("●"); state.setTextColor(CORAL); }
            txtGain.setTextColor(st == ST_DONE ? GREEN : st == ST_ERR ? AMBER : MUTED);
            row.setOnClickListener(v -> chk.setChecked(!chk.isChecked()));
            return row;
        }

        private View albumView(AlbumRow r, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) v = LayoutInflater.from(AlbumBatchActivity.this).inflate(R.layout.item_batch_album, parent, false);
            TextView nome = v.findViewById(R.id.txt_album_nome);
            TextView conta = v.findViewById(R.id.txt_album_conta);
            TextView tempi = v.findViewById(R.id.txt_album_tempi);
            ProgressBar bar = v.findViewById(R.id.prog_album);
            String name = displayOf(r.key);
            nome.setText("▸ " + (name.isEmpty() ? "Brani sciolti" : name));
            conta.setText(r.done + " / " + r.total);
            bar.setProgress(r.total == 0 ? 0 : (int) (1000L * r.done / r.total));

            String music = r.audioMs > 0 ? " • " + clock(r.audioMs) + " di musica" : "";
            long[] t = albumTimes.get(r.key);
            long now = System.currentTimeMillis();
            boolean measure = timesPhase.equals("M");
            String verb = measure ? "Misura" : normalize ? "Esportazione" : "Rinomina";
            String past = measure ? "Misurato" : normalize ? "Esportato" : "Rinominato";
            String text;
            if (r.total == 0) text = "Nessun brano selezionato";
            else if (timesPhase.equals("-")) text = r.total + " brani" + music;
            else if (t == null || t[0] == 0) text = (r.done >= r.total ? (measure ? "Già misurato" : past) : "In attesa") + " • " + r.total + " brani" + music;
            else if (t[1] > 0 && r.done < r.total) {
                text = "Interrotto dopo " + clock(t[1] - t[0]) + " • " + r.done + " di " + r.total + " brani" + music;
            } else if (t[1] > 0) {
                long el = t[1] - t[0];
                text = String.format(Locale.ITALY, "%s in %s • %.1f s a brano%s", past, clock(el), el / 1000.0 / Math.max(1, r.total), music);
            } else {
                long el = now - t[0];
                text = verb + " in corso • " + clock(el) + " trascorsi";
                if (r.done > 0) text += " • ~" + clock(el * (r.total - r.done) / r.done) + " rimasti";
            }
            tempi.setText(text);
            v.setAlpha(r.total == 0 ? 0.5f : 1f);
            v.setOnClickListener(x -> {
                // tocco sulla riga arancione: seleziona o deseleziona tutto l'album
                if (running) return;
                boolean all = true;
                for (BatchTrackItem it : items) if (it.albumKey.equals(r.key) && !it.selected) { all = false; break; }
                for (BatchTrackItem it : items) if (it.albumKey.equals(r.key)) it.selected = !all;
                refreshAll();
            });
            return v;
        }
    }

    private static void Process_setBackground() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(poll);
        mainHandler.removeCallbacks(ticker);
        runStopped = true;
        if (normalize && isFinishing()) MeasureService.stop(this);
        ioExecutor.shutdownNow();
        batchExecutor.shutdownNow();
        prepExecutor.shutdownNow();
        super.onDestroy();
    }
}
