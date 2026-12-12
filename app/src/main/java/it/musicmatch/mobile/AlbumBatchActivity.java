package it.musicmatch.mobile;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Album Batch Mastering v2.6.2:
 * - Rendering fisico dell'intero album normalizzato (.m4a) in cartella dedicata
 * - Generazione automatica playlist .m3u8 e report CSV/TXT dei livelli LUFS
 * - Rinomina aggressiva + Tagging completo album e traccia
 */
public class AlbumBatchActivity extends Activity {

    private static final int REQ_MULTI_FILES = 4010;
    private static final int REQ_ALBUM_FOLDER = 4011;

    public static final class BatchTrackItem {
        public Uri uri;
        public String originalName;
        public String proposedName;
        public double measuredLufs = Double.NaN;
        public double measuredPeakDb = -1.0;
        public double computedGainDb = 0.0;
        public boolean selected = true;
        public String status = "In attesa";
        public String tagArtist = "", tagTitle = "";
        public long durationMs = 0;
        public int trackNumber = 0;

        public BatchTrackItem(Uri uri, String originalName) {
            this.uri = uri;
            this.originalName = originalName;
            this.proposedName = originalName;
        }
    }

    private TextView txtConteggio, txtMediaAlbum, txtTargetAlbumVal, txtStatoBatch;
    private EditText edtNomeAlbum, edtArtistaAlbum;
    private SeekBar seekTargetAlbum;
    private RadioGroup radioModalitaAlbum;
    private Switch switchRinominaBatch, switchNumeraTracce, switchRenderAlbumM4a;
    private ProgressBar progressBatch;
    private ListView listTracce;
    private Button btnEseguiBatch;

    private final List<BatchTrackItem> items = new ArrayList<>();
    private BatchAdapter adapter;

    private double targetLufs = -14.0;
    private double albumAverageLufs = -20.0;
    private boolean albumModeUnified = true;

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(Math.min(3, Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_album_batch);
        DspUi.edgeToEdge(this);

        bindViews();
        setupListeners();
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

        adapter = new BatchAdapter();
        listTracce.setAdapter(adapter);
    }

    private void setupListeners() {
        findViewById(R.id.btn_batch_indietro).setOnClickListener(v -> finish());

        findViewById(R.id.btn_batch_add_files).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            intent.setType("audio/*");
            startActivityForResult(intent, REQ_MULTI_FILES);
        });

        findViewById(R.id.btn_batch_add_folder).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQ_ALBUM_FOLDER);
        });

        findViewById(R.id.btn_batch_seleziona_tutti).setOnClickListener(v -> {
            boolean anyUnselected = false;
            for (BatchTrackItem it : items) {
                if (!it.selected) {
                    anyUnselected = true;
                    break;
                }
            }
            for (BatchTrackItem it : items) it.selected = anyUnselected;
            recalculateAlbumMetrics();
            updateProposedNames();
            adapter.notifyDataSetChanged();
        });

        edtArtistaAlbum.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateProposedNames();
                adapter.notifyDataSetChanged();
            }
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

        switchNumeraTracce.setOnCheckedChangeListener((b, c) -> {
            updateProposedNames();
            adapter.notifyDataSetChanged();
        });

        btnEseguiBatch.setOnClickListener(v -> runBatchProcessing());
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
            addAudioUris(uris);
        } else if (requestCode == REQ_ALBUM_FOLDER && data.getData() != null) {
            Uri treeUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(
                        treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );
            } catch (Exception ignored) {}

            DocumentFile dir = DocumentFile.fromTreeUri(this, treeUri);
            if (dir != null && dir.isDirectory()) {
                String folderName = dir.getName();
                if (folderName != null && edtNomeAlbum.getText().toString().trim().isEmpty()) {
                    edtNomeAlbum.setText(AggressiveRenamer.sanitizeAggressive(folderName, true));
                }
                List<Uri> found = new ArrayList<>();
                for (DocumentFile f : dir.listFiles()) {
                    if (f.isFile() && isAudioFile(f)) {
                        found.add(f.getUri());
                    }
                }
                addAudioUris(found);
            }
        }
    }

    private boolean isAudioFile(DocumentFile f) {
        String mime = f.getType();
        if (mime != null && mime.startsWith("audio/")) return true;
        String n = f.getName();
        if (n == null) return false;
        String low = n.toLowerCase(Locale.ROOT);
        return low.endsWith(".mp3") || low.endsWith(".wav") || low.endsWith(".flac")
                || low.endsWith(".m4a") || low.endsWith(".ogg") || low.endsWith(".aac");
    }

    private void addAudioUris(List<Uri> uris) {
        if (uris.isEmpty()) {
            Toast.makeText(this, "Nessun file audio trovato", Toast.LENGTH_SHORT).show();
            return;
        }

        for (Uri u : uris) {
            try {
                getContentResolver().takePersistableUriPermission(
                        u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );
            } catch (Exception ignored) {}
            String name = AggressiveRenamer.queryDisplayName(this, u);
            items.add(new BatchTrackItem(u, name));
        }

        Collections.sort(items, Comparator.comparing(o -> o.originalName.toLowerCase(Locale.ROOT)));
        updateProposedNames();
        adapter.notifyDataSetChanged();
        scanAllTracksLufs();
    }

    private void scanAllTracksLufs() {
        txtStatoBatch.setText("Scansione BS.1770 LUFS di " + items.size() + " tracce...");
        progressBatch.setVisibility(View.VISIBLE);
        progressBatch.setMax(items.size());
        progressBatch.setProgress(0);

        final List<BatchTrackItem> snapshot = new ArrayList<>(items);
        final int totalToScan = snapshot.size();
        final java.util.concurrent.atomic.AtomicInteger completed = new java.util.concurrent.atomic.AtomicInteger(0);

        for (final BatchTrackItem item : snapshot) {
            ioExecutor.execute(() -> {
                if (Double.isNaN(item.measuredLufs)) {
                    try {
                        VolumeScan.ScanResult scan = VolumeScan.analyze(this, item.uri);
                        item.measuredLufs = Math.max(-45.0, Math.min(-3.0, scan.lufs));
                        item.measuredPeakDb = scan.truePeakDb;
                        item.durationMs = scan.durationMs;
                        item.status = String.format(Locale.ITALY, "%.1f LUFS", item.measuredLufs);
                    } catch (Exception e) {
                        item.measuredLufs = -20.0;
                        item.status = "Stimato: -20.0 LUFS";
                    }
                }
                final int doneCount = completed.incrementAndGet();
                mainHandler.post(() -> {
                    progressBatch.setProgress(doneCount);
                    recalculateAlbumMetrics();
                    adapter.notifyDataSetChanged();
                    if (doneCount >= totalToScan) {
                        progressBatch.setVisibility(View.GONE);
                        txtStatoBatch.setText("Analisi completata • Pronto per mastering batch");
                    }
                });
            });
        }
    }

    private void recalculateAlbumMetrics() {
        int selCount = 0, measuredCount = 0;
        double sumPower = 0.0, sumWeight = 0.0;

        for (BatchTrackItem it : items) {
            if (it.selected) selCount++;
            if (it.selected && !Double.isNaN(it.measuredLufs)) {
                measuredCount++;
                // media dell'album pesata sulla durata (come una misura dell'album intero)
                double w = it.durationMs > 0 ? it.durationMs : 1.0;
                sumPower += w * Math.pow(10.0, it.measuredLufs / 10.0);
                sumWeight += w;
            }
        }

        txtConteggio.setText(selCount + " / " + items.size() + " tracce selezionate");

        if (measuredCount > 0 && sumPower > 0) {
            albumAverageLufs = 10.0 * Math.log10(sumPower / sumWeight);
            txtMediaAlbum.setText(String.format(Locale.ITALY, "Media Album: %.1f LUFS", albumAverageLufs));
        } else {
            albumAverageLufs = -20.0;
            txtMediaAlbum.setText("Media Album: -- LUFS");
        }

        for (BatchTrackItem it : items) {
            double refDb = albumModeUnified ? albumAverageLufs : (Double.isNaN(it.measuredLufs) ? albumAverageLufs : it.measuredLufs);
            it.computedGainDb = Math.max(-12.0, Math.min(18.0, targetLufs - refDb));
        }
    }

    private void updateProposedNames() {
        String albumArtist = AggressiveRenamer.sanitizeAggressive(edtArtistaAlbum.getText().toString(), true);
        boolean numberTracks = switchNumeraTracce.isChecked();
        int n = 0;
        for (int i = 0; i < items.size(); i++) {
            BatchTrackItem it = items.get(i);
            int dot = it.originalName.lastIndexOf('.');
            String ext = dot > 0 ? it.originalName.substring(dot).toLowerCase(Locale.ROOT) : ".mp3";
            String base = dot > 0 ? it.originalName.substring(0, dot) : it.originalName;
            String cleaned = AggressiveRenamer.sanitizeAggressive(base, false);

            String artist = albumArtist;
            String title;
            String[] parts = cleaned.split("\\s*-\\s*", 2);
            if (parts.length == 2) {
                if (artist.isEmpty()) artist = AggressiveRenamer.sanitizeAggressive(parts[0], true);
                title = AggressiveRenamer.sanitizeAggressive(parts[1], true);
            } else {
                title = AggressiveRenamer.sanitizeAggressive(cleaned, true);
            }
            // numerazione nell'ordine delle sole tracce selezionate (uguale al numero scritto nei tag)
            it.trackNumber = it.selected ? ++n : 0;
            it.tagArtist = artist;
            it.tagTitle = title.isEmpty() ? "Traccia " + (i + 1) : title;
            String prefix = numberTracks && it.selected ? String.format(Locale.ROOT, "%02d - ", it.trackNumber) : "";
            String core = (!artist.isEmpty() && !title.isEmpty()) ? (artist + " - " + title) : title;
            if (core.isEmpty()) core = "Traccia_" + (i + 1);
            it.proposedName = AggressiveRenamer.safeFileName(prefix + core) + ext;
        }
    }

    private void runBatchProcessing() {
        List<BatchTrackItem> selectedList = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).selected) selectedList.add(items.get(i));
        }
        if (selectedList.isEmpty()) {
            Toast.makeText(this, "Seleziona almeno una traccia da elaborare", Toast.LENGTH_SHORT).show();
            return;
        }

        updateProposedNames();
        recalculateAlbumMetrics();

        final String albumName = AggressiveRenamer.sanitizeAggressive(edtNomeAlbum.getText().toString(), true);
        final String albumArtist = AggressiveRenamer.sanitizeAggressive(edtArtistaAlbum.getText().toString(), true);
        final boolean doRename = switchRinominaBatch.isChecked();
        final boolean doRenderM4a = switchRenderAlbumM4a.isChecked();

        btnEseguiBatch.setEnabled(false);
        progressBatch.setVisibility(View.VISIBLE);
        progressBatch.setMax(selectedList.size());
        progressBatch.setProgress(0);

        ioExecutor.execute(() -> {
            int okCount = 0;
            String exportLocation = "";
            StringBuilder m3uBuilder = new StringBuilder("#EXTM3U\n");
            StringBuilder csvBuilder = new StringBuilder("Traccia;File_Originale;File_Finale;LUFS_Iniziale;Guadagno_dB;Target_LUFS\n");

            String folderSub = !albumName.isEmpty() ? albumName : "Album_Normalizzato";

            for (int idx = 0; idx < selectedList.size(); idx++) {
                BatchTrackItem item = selectedList.get(idx);
                final int trackNum = idx + 1;
                final int totalTracks = selectedList.size();

                mainHandler.post(() -> txtStatoBatch.setText("Mastering " + trackNum + "/" + totalTracks + ": " + item.originalName));

                try {
                    String origBefore = item.originalName;
                    String baseName = item.proposedName.replaceFirst("\\.[^.]+$", "");
                    String trackArtist = !albumArtist.isEmpty() ? albumArtist : item.tagArtist;

                    // 1. Rendering fisico .m4a normalizzato se attivo
                    String exportedFileName = item.proposedName;
                    if (doRenderM4a) {
                        ExportStore.Saved rendered = AudioExportEngine.renderNormalizedAudio(
                                this, item.uri, baseName, folderSub,
                                item.computedGainDb, -1.0, true, 0,
                                trackArtist, item.tagTitle, albumName,
                                trackNum, totalTracks, null, targetLufs
                        );
                        exportedFileName = rendered.name;
                        exportLocation = rendered.location.substring(0, rendered.location.length() - rendered.name.length());
                    }

                    // 2. Aggiornamento tag + rinomina fisica originale (nome esatto dell'anteprima)
                    writeAlbumTags(item, albumName, albumArtist, trackNum, totalTracks);
                    if (doRename && !item.proposedName.equals(item.originalName)) {
                        Uri renamedUri = AggressiveRenamer.renameTo(this, item.uri, item.proposedName);
                        if (renamedUri != null) {
                            VolumeScan.invalidateCache(item.uri);
                            item.uri = renamedUri;
                            item.originalName = item.proposedName;
                        }
                    }

                    long secs = item.durationMs > 0 ? Math.round(item.durationMs / 1000.0) : -1;
                    m3uBuilder.append("#EXTINF:").append(secs).append(",").append(trackArtist.isEmpty() ? item.tagTitle : trackArtist + " - " + item.tagTitle).append("\n")
                              .append(exportedFileName).append("\n");
                    csvBuilder.append(String.format(
                            Locale.US, "%02d;%s;%s;%.1f;%+.1f;%.1f\n",
                            trackNum, origBefore, exportedFileName, item.measuredLufs, item.computedGainDb, targetLufs
                    ));

                    item.status = doRenderM4a
                            ? String.format(Locale.ITALY, "MASTER OK (%+.1f dB)", item.computedGainDb)
                            : String.format(Locale.ITALY, "TAG/NOME OK (%+.1f dB)", item.computedGainDb);
                    okCount++;
                } catch (Exception e) {
                    item.status = "Errore: " + e.getMessage();
                }

                final int prog = idx + 1;
                mainHandler.post(() -> {
                    progressBatch.setProgress(prog);
                    adapter.notifyDataSetChanged();
                });
            }

            // Salva Playlist .m3u8 (accanto ai master) e Report Loudness .csv (Documenti)
            String saved = savePlaylistAndReport(folderSub, doRenderM4a ? m3uBuilder.toString() : null, csvBuilder.toString());
            final String where = doRenderM4a && !exportLocation.isEmpty() ? " • Master in " + exportLocation : "";

            final int finalOk = okCount;
            mainHandler.post(() -> {
                btnEseguiBatch.setEnabled(true);
                progressBatch.setVisibility(View.GONE);
                txtStatoBatch.setText("Completato: " + finalOk + "/" + selectedList.size() + " tracce" + where + saved);
                Toast.makeText(this, "Album completato (" + finalOk + " file + M3U8 + Report)", Toast.LENGTH_LONG).show();
            });
        });
    }

    private String savePlaylistAndReport(String folderSub, String m3uContent, String csvContent) {
        StringBuilder r = new StringBuilder();
        try {
            if (m3uContent != null) {
                ExportStore.publishText(this, "playlist.m3u8", folderSub, "audio/x-mpegurl", m3uContent.getBytes(StandardCharsets.UTF_8), true);
                r.append(" + playlist.m3u8");
            }
        } catch (Exception e) {
            r.append(" • Playlist non salvata");
        }
        try {
            ExportStore.Saved csv = ExportStore.publishText(this, AggressiveRenamer.safeFileName(folderSub) + " - loudness_report.csv", "",
                    "text/csv", csvContent.getBytes(StandardCharsets.UTF_8), false);
            r.append(" • Report in ").append(csv.location);
        } catch (Exception e) {
            r.append(" • Report non salvato");
        }
        return r.toString();
    }

    private void writeAlbumTags(BatchTrackItem item, String albumName, String albumArtist, int trackNum, int totalTracks) {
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
                if (tag.getFirst(FieldKey.ARTIST).isEmpty()) {
                    tag.setField(FieldKey.ARTIST, albumArtist);
                }
            }
            if (tag.getFirst(FieldKey.TITLE).isEmpty() && !item.tagTitle.isEmpty()) tag.setField(FieldKey.TITLE, item.tagTitle);
            tag.setField(FieldKey.TRACK, String.valueOf(trackNum));
            tag.setField(FieldKey.TRACK_TOTAL, String.valueOf(totalTracks));
            tag.setField(FieldKey.COMMENT, String.format(
                    Locale.US, "MusicStudio " + BuildInfo.VERSION + " AlbumNorm %.1f LUFS (Gain %+.1f dB)", targetLufs, item.computedGainDb
            ));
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
            if (row == null) {
                row = LayoutInflater.from(AlbumBatchActivity.this).inflate(R.layout.item_batch_track, parent, false);
            }
            BatchTrackItem it = items.get(position);
            CheckBox chk = row.findViewById(R.id.chk_item_select);
            TextView txtOrig = row.findViewById(R.id.txt_item_orig);
            TextView txtNew = row.findViewById(R.id.txt_item_new);
            TextView txtGain = row.findViewById(R.id.txt_item_gain);

            chk.setOnCheckedChangeListener(null);
            chk.setChecked(it.selected);
            chk.setOnCheckedChangeListener((b, isChecked) -> {
                it.selected = isChecked;
                recalculateAlbumMetrics();
                updateProposedNames();
                notifyDataSetChanged();
            });

            txtOrig.setText(it.originalName);
            txtNew.setText("→ " + it.proposedName);
            txtGain.setText(String.format(Locale.ITALY, "%s • %+.1f dB", it.status, it.computedGainDb));

            row.setOnClickListener(v -> chk.setChecked(!chk.isChecked()));
            return row;
        }
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        super.onDestroy();
    }
}
