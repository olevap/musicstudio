package it.musicmatch.mobile;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.LoudnessEnhancer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Studio Mastering Singolo v2.6.0:
 * - Lookup automatico metadati & copertina HD (MusicBrainz + Cover Art Archive)
 * - Equalizzatore Mastering Hardware a 5 bande (DynamicsProcessing PreEQ) con preset
 * - Misura BS.1770 LUFS + True Peak + Waveform reale + Rendering fisico .m4a
 */
public class NormalizzazioneStudioActivity extends Activity {

    private static final int REQ_PICK_AUDIO = 1042;
    private static final int REQ_FILE_MANAGER = 1043;
    private static final int REQ_WRITE = 1044;

    private TextView txtNomeFile, txtDettagliFile, txtAnteprimaNome, txtEqPresetLabel;
    private TextView txtLufsOrig, txtLufsNorm, txtGuadagno, txtPiccoReale;
    private TextView txtTargetVal, txtPiccoBox, txtLraBox;
    private EditText edtArtista, edtTitolo, edtAlbum;
    private ImageView imgCoverPreview;
    private WaveformView waveOrig, waveNorm;
    private SeekBar seekTarget;
    private Switch switchLimiter, switchEnhancer, switchRinominaAggressiva, switchTitleCase;
    private Button btnAnteprima, btnApplica, btnRenderFile, btnAutoTag;

    private ExoPlayer player;
    private LoudnessEnhancer loudnessEnhancer;
    private DynamicsProcessing dynamicsProcessing;

    private Uri currentUri;
    private String spotifyUri;
    private String spotifyPreviewUrl;
    private String currentExtension = ".mp3";
    private byte[] fetchedCoverBytes = null;

    private double measuredLufs = -23.6;
    private double measuredPeakDb = -3.2;
    private double measuredLra = Double.NaN;
    private boolean measured = false;
    private double targetLufs = -14.0;
    private final double truePeakMax = -1.0;

    // 0 = Flat, 1 = Caldo (Warm), 2 = Voce Podcast, 3 = Presenza Brillante
    private int eqPresetIndex = 0;
    public static final String[] EQ_PRESET_NAMES = {"Flat (Neutro)", "Caldo (+Bassi)", "Voce Podcast", "Presenza Brillante"};
    public static final float[][] EQ_PRESET_GAINS = {
            {0f, 0f, 0f, 0f, 0f},
            {3.5f, 1.5f, -0.5f, 1.0f, 2.0f},
            {-4.0f, -1.0f, 2.5f, 3.5f, 1.5f},
            {1.5f, 0f, 1.0f, 3.0f, 4.0f}
    };
    public static final float[] EQ_BAND_FREQS = {80f, 320f, 1200f, 4500f, 12000f};

    private float[] currentPeaks = new float[]{
            0.18f, 0.32f, 0.48f, 0.35f, 0.62f, 0.74f, 0.49f, 0.25f,
            0.41f, 0.78f, 0.88f, 0.64f, 0.37f, 0.52f, 0.80f, 0.55f,
            0.31f, 0.44f, 0.68f, 0.51f, 0.28f, 0.36f, 0.61f, 0.84f
    };

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_normalizzazione_studio);
        DspUi.edgeToEdge(this);

        bindViews();
        initPlayer();
        setupListeners();

        Intent launchIntent = getIntent();
        Uri initialUri = launchIntent.getData();
        spotifyUri = launchIntent.getStringExtra("spotify_uri");
        eqPresetIndex = Math.max(0, Math.min(EQ_PRESET_NAMES.length - 1, launchIntent.getIntExtra("eq_preset_index", 0)));
        txtEqPresetLabel.setText("EQ 5-Bande: " + EQ_PRESET_NAMES[eqPresetIndex]);

        if (initialUri != null) {
            loadAudioUri(initialUri);
        } else if (spotifyUri != null) {
            loadFromSpotifyExtras(launchIntent);
        } else {
            refreshUiValues();
        }
    }

    private void loadFromSpotifyExtras(Intent intent) {
        String sArtist = intent.getStringExtra("spotify_artist");
        String sTitle = intent.getStringExtra("spotify_title");
        spotifyPreviewUrl = intent.getStringExtra("spotify_preview_url");

        String cleanA = AggressiveRenamer.sanitizeAggressive(sArtist, true);
        String cleanT = AggressiveRenamer.sanitizeAggressive(sTitle, true);
        edtArtista.setText(cleanA);
        edtTitolo.setText(cleanT);

        String display = cleanA.isEmpty() ? cleanT : cleanA + " - " + cleanT;
        txtNomeFile.setText(display + " [Spotify]");
        txtDettagliFile.setText("Stream Spotify • Target predefinito: -14.0 LUFS");
        measuredLufs = -18.5;
        targetLufs = -14.0;
        seekTarget.setProgress(100);
        updateRenamePreview();
        refreshUiValues();

        if (spotifyPreviewUrl != null && !spotifyPreviewUrl.isEmpty()) {
            player.setMediaItem(MediaItem.fromUri(Uri.parse(spotifyPreviewUrl)));
            player.prepare();
        } else {
            btnAnteprima.setText("APRI SPOTIFY");
        }
    }

    private void bindViews() {
        txtNomeFile = findViewById(R.id.txt_nome_file);
        txtDettagliFile = findViewById(R.id.txt_dettagli_file);
        txtAnteprimaNome = findViewById(R.id.txt_anteprima_nome);
        txtEqPresetLabel = findViewById(R.id.txt_eq_preset);
        edtArtista = findViewById(R.id.edt_artista);
        edtTitolo = findViewById(R.id.edt_titolo);
        edtAlbum = findViewById(R.id.edt_album);
        imgCoverPreview = findViewById(R.id.img_cover_preview);

        txtLufsOrig = findViewById(R.id.txt_lufs_orig);
        txtLufsNorm = findViewById(R.id.txt_lufs_norm);
        txtGuadagno = findViewById(R.id.txt_guadagno);
        txtPiccoReale = findViewById(R.id.txt_picco_reale);
        txtTargetVal = findViewById(R.id.txt_target_val);
        txtPiccoBox = findViewById(R.id.txt_picco_box);
        txtLraBox = findViewById(R.id.txt_lra_box);

        waveOrig = findViewById(R.id.wave_orig);
        waveNorm = findViewById(R.id.wave_norm);
        waveOrig.setBarColor(0xFFFF6B5B);
        waveNorm.setBarColor(0xFF29E7FF);
        waveOrig.setPeaks(currentPeaks);

        seekTarget = findViewById(R.id.seek_target);
        switchLimiter = findViewById(R.id.switch_limiter);
        switchEnhancer = findViewById(R.id.switch_enhancer);
        switchRinominaAggressiva = findViewById(R.id.switch_rinomina_aggressiva);
        switchTitleCase = findViewById(R.id.switch_title_case);
        btnAnteprima = findViewById(R.id.btn_anteprima);
        btnApplica = findViewById(R.id.btn_applica);
        btnRenderFile = findViewById(R.id.btn_render_file);
        btnAutoTag = findViewById(R.id.btn_auto_tag);
    }

    private void initPlayer() {
        player = new ExoPlayer.Builder(this).build();
        player.addListener(new Player.Listener() {
            @Override
            public void onAudioSessionIdChanged(int audioSessionId) {
                if (audioSessionId != 0) {
                    setupDspEffects(audioSessionId);
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                btnAnteprima.setText(isPlaying ? "PAUSA" : "ANTEPRIMA");
            }
        });
        if (player.getAudioSessionId() != 0) setupDspEffects(player.getAudioSessionId());
    }

    private double currentGain() {
        return Math.max(-12.0, Math.min(18.0, targetLufs - measuredLufs));
    }

    private void setupDspEffects(int sessionId) {
        releaseDspEffects();
        try {
            loudnessEnhancer = new LoudnessEnhancer(sessionId);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Configura PreEQ a 5 bande + Limiter hardware
                DynamicsProcessing.Config.Builder builder =
                        new DynamicsProcessing.Config.Builder(
                                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                                2,
                                true, 5,   // PreEQ attivo a 5 bande
                                false, 0,  // MBC
                                false, 0,  // PostEQ
                                true       // Limiter attivo
                        );
                dynamicsProcessing = new DynamicsProcessing(0, sessionId, builder.build());
                DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                        true, true, 0, 2.5f, 60.0f, 10.0f, (float) truePeakMax, 0.0f
                );
                dynamicsProcessing.setLimiterAllChannelsTo(limiter);
            }
            applyDspParameters();
        } catch (Exception ignored) {
        }
    }

    private void applyDspParameters() {
        double gainDb = currentGain();
        boolean applyGain = switchEnhancer.isChecked();
        boolean dp = dynamicsProcessing != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P;
        if (loudnessEnhancer != null) {
            loudnessEnhancer.setEnabled(!dp && applyGain && gainDb > 0.1);
            loudnessEnhancer.setTargetGain((int) Math.max(0, Math.round(gainDb * 100.0)));
        }
        if (!dp && player != null) player.setVolume(applyGain && gainDb < 0 ? (float) Math.pow(10, gainDb / 20) : 1f);
        if (dp) {
            dynamicsProcessing.setEnabled(true);
            // anteprima A/B: interruttore acceso = guadagno di normalizzazione, spento = originale
            dynamicsProcessing.setInputGainAllChannelsTo(applyGain ? (float) gainDb : 0f);
            DynamicsProcessing.Eq preEq = new DynamicsProcessing.Eq(true, eqPresetIndex != 0, 5);
            float[] gains = EQ_PRESET_GAINS[eqPresetIndex];
            for (int b = 0; b < 5; b++) {
                preEq.setBand(b, new DynamicsProcessing.EqBand(eqPresetIndex != 0, EQ_BAND_FREQS[b], gains[b]));
            }
            dynamicsProcessing.setPreEqAllChannelsTo(preEq);

            DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                    true, switchLimiter.isChecked(), 0, 2.5f, 60.0f, 10.0f, (float) truePeakMax, 0.0f
            );
            dynamicsProcessing.setLimiterAllChannelsTo(limiter);
        }
    }

    private void setupListeners() {
        findViewById(R.id.btn_indietro).setOnClickListener(v -> finish());
        findViewById(R.id.card_file).setOnClickListener(v -> openAudioPicker());

        TextWatcher renameWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateRenamePreview(); }
        };
        edtArtista.addTextChangedListener(renameWatcher);
        edtTitolo.addTextChangedListener(renameWatcher);
        switchTitleCase.setOnCheckedChangeListener((b, c) -> updateRenamePreview());

        // Ciclo preset EQ 5-bande hardware
        findViewById(R.id.btn_cycle_eq).setOnClickListener(v -> {
            eqPresetIndex = (eqPresetIndex + 1) % EQ_PRESET_NAMES.length;
            txtEqPresetLabel.setText("EQ 5-Bande: " + EQ_PRESET_NAMES[eqPresetIndex]);
            applyDspParameters();
        });

        // Auto-Tag + Cover Art Archive lookup
        btnAutoTag.setOnClickListener(v -> executeAutoMetadataLookup());

        seekTarget.setMax(150);
        seekTarget.setProgress(100);
        seekTarget.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                targetLufs = -24.0 + (progress / 10.0);
                refreshUiValues();
                applyDspParameters();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        findViewById(R.id.chip_streaming).setOnClickListener(v -> seekTarget.setProgress(100));
        findViewById(R.id.chip_podcast).setOnClickListener(v -> seekTarget.setProgress(80));
        findViewById(R.id.chip_broadcast).setOnClickListener(v -> seekTarget.setProgress(10));

        switchLimiter.setOnCheckedChangeListener((b, checked) -> applyDspParameters());
        switchEnhancer.setOnCheckedChangeListener((b, checked) -> applyDspParameters());

        btnAnteprima.setOnClickListener(v -> {
            if (currentUri == null && spotifyPreviewUrl == null) {
                if (spotifyUri != null) {
                    SpotifyBridge.openInSpotifyApp(this, spotifyUri);
                } else {
                    openAudioPicker();
                }
                return;
            }
            if (player.isPlaying()) {
                player.pause();
            } else {
                player.play();
            }
        });

        btnApplica.setOnClickListener(v -> {
            // brano della libreria su Android 11+: Android chiede conferma prima di modificarlo
            if (currentUri != null && switchRinominaAggressiva.isChecked()) {
                java.util.List<Uri> need = MediaWrite.missing(this, java.util.Collections.singletonList(currentUri));
                if (!need.isEmpty() && MediaWrite.request(this, need, REQ_WRITE)) return;
            }
            executeNormalizationAndRename();
        });
        btnRenderFile.setOnClickListener(v -> {
            if (currentUri == null) { Toast.makeText(this, "Seleziona prima un file audio locale", Toast.LENGTH_SHORT).show(); return; }
            String[] labels = {"M4A AAC 256 kbps", "MP3 320 kbps (LAME)", "FLAC 24 bit (lossless)"};
            new android.app.AlertDialog.Builder(this).setTitle("Formato del master")
                    .setItems(labels, (d, i) -> {
                        int f = i == 1 ? OfflineRender.MP3 : i == 2 ? OfflineRender.FLAC : OfflineRender.M4A;
                        if (f != OfflineRender.M4A && !OfflineRender.available()) {
                            Toast.makeText(this, "MP3/FLAC non disponibili su questo dispositivo: uso M4A", Toast.LENGTH_LONG).show();
                            f = OfflineRender.M4A;
                        }
                        executePhysicalRender(f);
                    }).show();
        });
        findViewById(R.id.btn_riconosci).setOnClickListener(v -> executeRecognize());
    }

    private void executeAutoMetadataLookup() {
        String qArtist = edtArtista.getText().toString().trim();
        String qTitle = edtTitolo.getText().toString().trim();
        if (qArtist.isEmpty() && qTitle.isEmpty()) {
            Toast.makeText(this, "Inserisci almeno il titolo o l'artista da cercare", Toast.LENGTH_SHORT).show();
            return;
        }

        btnAutoTag.setEnabled(false);
        btnAutoTag.setText("RICERCA...");

        ioExecutor.execute(() -> {
            try {
                // web come ultima fase: massimo 15 secondi, poi restano i dati locali
                MetadataLookupEngine.LookupResult res = NetGuard.call(this, () -> MetadataLookupEngine.searchAndFetchCover(qArtist, qTitle), 15000);
                mainHandler.post(() -> {
                    btnAutoTag.setEnabled(true);
                    btnAutoTag.setText("AUTO-TAG + COVER");
                    if (!res.artist.isEmpty()) edtArtista.setText(res.artist);
                    if (!res.title.isEmpty()) edtTitolo.setText(res.title);
                    if (!res.album.isEmpty()) edtAlbum.setText(res.album);

                    if (res.coverBytes != null && res.coverBytes.length > 0) {
                        fetchedCoverBytes = res.coverBytes;
                        Bitmap bmp = BitmapFactory.decodeByteArray(res.coverBytes, 0, res.coverBytes.length);
                        if (bmp != null) {
                            imgCoverPreview.setImageBitmap(bmp);
                        }
                        Toast.makeText(this, "Metadati e copertina HD trovati!", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "Metadati trovati (nessuna cover disponibile)", Toast.LENGTH_SHORT).show();
                    }
                    updateRenamePreview();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnAutoTag.setEnabled(true);
                    btnAutoTag.setText("AUTO-TAG + COVER");
                    String m = e.getMessage() == null ? "Web non disponibile" : e.getMessage();
                    Toast.makeText(this, m.contains("dati locali") ? m : m + ": restano i dati locali", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void executeRecognize() {
        if (currentUri == null) { Toast.makeText(this, "Seleziona prima un brano", Toast.LENGTH_SHORT).show(); return; }
        if (!NativeLib.LOADED) { Toast.makeText(this, "Riconoscimento non disponibile su questo dispositivo", Toast.LENGTH_LONG).show(); return; }
        final String key = getSharedPreferences("acoustid", 0).getString("key", "");
        if (key.isEmpty()) { askAcoustIdKey(); return; }
        final Button b = findViewById(R.id.btn_riconosci);
        b.setEnabled(false);
        b.setText("ASCOLTO…");
        final Uri uri = currentUri;
        ioExecutor.execute(() -> {
            String msg;
            try {
                // impronta calcolata sul telefono; il confronto online è l'ultima fase, con tempo massimo
                final AcoustId.Print p = AcoustId.fingerprint(this, uri);
                mainHandler.post(() -> b.setText("RICERCA…"));
                final AcoustId.Match m = NetGuard.call(this, () -> AcoustId.lookup(key, p), 12000);
                mainHandler.post(() -> {
                    boolean tc = switchTitleCase.isChecked();
                    if (!m.artist.isEmpty()) edtArtista.setText(AggressiveRenamer.sanitizeAggressive(m.artist, tc));
                    if (!m.title.isEmpty()) edtTitolo.setText(AggressiveRenamer.sanitizeAggressive(m.title, tc));
                    if (!m.album.isEmpty()) edtAlbum.setText(AggressiveRenamer.sanitizeAggressive(m.album, true));
                    updateRenamePreview();
                });
                msg = String.format(Locale.ITALY, "Riconosciuto (affidabilità %.0f%%)", m.score * 100);
            } catch (Exception e) {
                String em = e.getMessage() == null ? "Riconoscimento non riuscito" : e.getMessage();
                msg = em + " — restano i dati locali";
            }
            final String text = msg;
            mainHandler.post(() -> {
                b.setEnabled(true);
                b.setText("RICONOSCI");
                Toast.makeText(this, text, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void askAcoustIdKey() {
        final EditText input = new EditText(this);
        input.setHint("Chiave applicazione AcoustID");
        input.setSingleLine();
        input.setPadding(36, 28, 36, 28);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Riconoscimento dall'audio")
                .setMessage("L'impronta del brano si calcola sul telefono. Per confrontarla con l'archivio AcoustID serve una chiave gratuita: registra un'applicazione su acoustid.org/new-application e incollala qui.")
                .setView(input)
                .setPositiveButton("SALVA", (d, w) -> {
                    String k = input.getText().toString().trim();
                    if (k.isEmpty()) return;
                    getSharedPreferences("acoustid", 0).edit().putString("key", k).apply();
                    executeRecognize();
                })
                .setNegativeButton("ANNULLA", null)
                .show();
    }

    private void executePhysicalRender(final int format) {
        if (currentUri == null) {
            Toast.makeText(this, "Seleziona prima un file audio locale", Toast.LENGTH_SHORT).show();
            return;
        }
        btnRenderFile.setEnabled(false);
        btnRenderFile.setText("RENDERING...");

        final boolean titleCase = switchTitleCase.isChecked();
        final String a = AggressiveRenamer.sanitizeAggressive(edtArtista.getText().toString(), titleCase);
        final String t = AggressiveRenamer.sanitizeAggressive(edtTitolo.getText().toString(), titleCase);
        final String alb = AggressiveRenamer.sanitizeAggressive(edtAlbum.getText().toString(), titleCase);
        final String outBase = (!a.isEmpty() && !t.isEmpty()) ? (a + " - " + t) : (!t.isEmpty() ? t : "Traccia_Normalizzata");
        final double gainDb = currentGain();
        final boolean lim = switchLimiter.isChecked();
        final int eq = eqPresetIndex;

        ioExecutor.execute(() -> {
            try {
                ExportStore.Saved rendered = format == OfflineRender.M4A
                        ? AudioExportEngine.renderNormalizedAudio(
                        this, currentUri, outBase, null, gainDb, truePeakMax, lim, eq,
                        a, t, alb, 0, 0, fetchedCoverBytes, targetLufs)
                        : OfflineRender.render(this, currentUri, outBase, null, gainDb, truePeakMax, lim, eq, format,
                        TagWriter.fields(t, a, alb, "", "", 0, 0, String.format(Locale.US, "MusicStudio %s %.1f LUFS (%+.1f dB)", BuildInfo.VERSION, targetLufs, gainDb)),
                        fetchedCoverBytes, null);
                mainHandler.post(() -> {
                    btnRenderFile.setEnabled(true);
                    btnRenderFile.setText("ESPORTA FILE MASTER (M4A • MP3 • FLAC)");
                    Toast.makeText(this, "Master salvato in " + rendered.location, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnRenderFile.setEnabled(true);
                    btnRenderFile.setText("ESPORTA FILE MASTER (M4A • MP3 • FLAC)");
                    Toast.makeText(this, "Errore render: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void executeNormalizationAndRename() {
        final String artistInput = edtArtista.getText().toString();
        final String titleInput = edtTitolo.getText().toString();
        final String albumInput = edtAlbum.getText().toString();
        final boolean doRename = switchRinominaAggressiva.isChecked();
        final boolean titleCase = switchTitleCase.isChecked();
        final double gainDb = currentGain();

        if (currentUri == null && spotifyUri != null) {
            String a = AggressiveRenamer.sanitizeAggressive(artistInput, titleCase);
            String t = AggressiveRenamer.sanitizeAggressive(titleInput, titleCase);
            String cleanLabel = (!a.isEmpty() && !t.isEmpty()) ? (a + " - " + t) : t;

            Intent result = new Intent();
            result.putExtra("target_lufs", targetLufs);
            result.putExtra("gain_db", gainDb);
            result.putExtra("limiter_enabled", switchLimiter.isChecked());
            result.putExtra("eq_preset_index", eqPresetIndex);
            result.putExtra("renamed_file", cleanLabel + " [Spotify]");
            setResult(RESULT_OK, result);
            Toast.makeText(this, "Profilo Spotify " + targetLufs + " LUFS salvato", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        if (currentUri == null) {
            Toast.makeText(this, "Seleziona prima un file audio o un link Spotify", Toast.LENGTH_SHORT).show();
            return;
        }

        btnApplica.setEnabled(false);
        btnApplica.setText("ELABORAZIONE...");

        ioExecutor.execute(() -> {
            try {
                Uri resultUri = currentUri;
                String finalName = txtNomeFile.getText().toString();
                boolean renamed = false;

                if (doRename) {
                    AggressiveRenamer.RenameResult res = AggressiveRenamer.processAndRename(
                            this, currentUri, artistInput, titleInput, albumInput,
                            fetchedCoverBytes, targetLufs, true, titleCase
                    );
                    resultUri = res.finalUri;
                    finalName = res.finalFileName;
                    renamed = res.renamedInPlace;
                }

                final Uri outUri = resultUri;
                final String outName = finalName;
                final boolean wasRenamed = renamed;

                mainHandler.post(() -> {
                    Intent result = new Intent();
                    result.setData(outUri);
                    result.putExtra("target_lufs", targetLufs);
                    result.putExtra("gain_db", gainDb);
                    result.putExtra("limiter_enabled", switchLimiter.isChecked());
            result.putExtra("eq_preset_index", eqPresetIndex);
                    result.putExtra("renamed_file", outName);
                    result.putExtra("renamed_success", wasRenamed);
                    setResult(RESULT_OK, result);

                    String msg = wasRenamed
                            ? "Normalizzato e rinominato in: " + outName
                            : String.format(Locale.ITALY, "Profilo %.1f LUFS applicato", targetLufs);
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    finish();
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    btnApplica.setEnabled(true);
                    btnApplica.setText("APPLICA E RINOMINA");
                    Toast.makeText(this, "Errore: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void openAudioPicker() {
        Intent lib = new Intent(this, LibraryPickerActivity.class);
        lib.putExtra(LibraryPickerActivity.EXTRA_MODE, LibraryPickerActivity.MODE_TRACK);
        startActivityForResult(lib, REQ_PICK_AUDIO);
    }

    private void openFileManager() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        intent.setType("audio/*");
        startActivityForResult(intent, REQ_FILE_MANAGER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_WRITE) {
            if (resultCode == RESULT_OK) executeNormalizationAndRename();
            else Toast.makeText(this, "Permesso negato: il file originale non è stato modificato", Toast.LENGTH_LONG).show();
            return;
        }
        if (requestCode == REQ_PICK_AUDIO && resultCode == LibraryPickerActivity.RESULT_USE_FILE_MANAGER) {
            openFileManager();
            return;
        }
        if ((requestCode == REQ_PICK_AUDIO || requestCode == REQ_FILE_MANAGER) && resultCode == RESULT_OK && data != null && data.getData() != null) {
            spotifyUri = null;
            spotifyPreviewUrl = null;
            fetchedCoverBytes = null;
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );
            } catch (Exception ignored) {}
            loadAudioUri(uri);
        }
    }

    private void loadAudioUri(Uri uri) {
        currentUri = uri;
        measured = false;
        measuredLra = Double.NaN;
        String displayName = AggressiveRenamer.queryDisplayName(this, uri);
        txtNomeFile.setText(displayName);
        txtDettagliFile.setText("Analisi spettrale BS.1770 LUFS e waveform reale...");

        int dot = displayName.lastIndexOf('.');
        currentExtension = dot > 0 ? displayName.substring(dot).toLowerCase(Locale.ROOT) : ".mp3";
        String base = dot > 0 ? displayName.substring(0, dot) : displayName;

        String cleaned = AggressiveRenamer.sanitizeAggressive(base, false);
        String[] parts = cleaned.split("\\s*-\\s*", 2);
        if (parts.length == 2) {
            edtArtista.setText(AggressiveRenamer.sanitizeAggressive(parts[0], switchTitleCase.isChecked()));
            edtTitolo.setText(AggressiveRenamer.sanitizeAggressive(parts[1], switchTitleCase.isChecked()));
        } else {
            edtArtista.setText("");
            edtTitolo.setText(AggressiveRenamer.sanitizeAggressive(cleaned, switchTitleCase.isChecked()));
        }
        updateRenamePreview();

        player.setMediaItem(MediaItem.fromUri(uri));
        player.prepare();

        // prima fase: dati locali dai tag del file (titolo, artista, album, copertina incorporata)
        ioExecutor.execute(() -> {
            String[] tags = new String[3];
            byte[] pic = null;
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            try {
                r.setDataSource(this, uri);
                tags[0] = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
                tags[1] = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE);
                tags[2] = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM);
                pic = r.getEmbeddedPicture();
            } catch (Throwable ignored) {
            } finally {
                try { r.release(); } catch (Throwable ignored) {}
            }
            final byte[] cover = pic;
            mainHandler.post(() -> {
                if (!uri.equals(currentUri)) return;
                boolean tc = switchTitleCase.isChecked();
                if (tags[1] != null && !tags[1].trim().isEmpty()) {
                    edtTitolo.setText(AggressiveRenamer.sanitizeAggressive(tags[1], tc));
                    if (tags[0] != null && !tags[0].trim().isEmpty() && !tags[0].equals("<unknown>")) edtArtista.setText(AggressiveRenamer.sanitizeAggressive(tags[0], tc));
                }
                if (tags[2] != null && !tags[2].trim().isEmpty() && edtAlbum.getText().toString().trim().isEmpty())
                    edtAlbum.setText(AggressiveRenamer.sanitizeAggressive(tags[2], true));
                if (cover != null && cover.length > 0) {
                    Bitmap bmp = BitmapFactory.decodeByteArray(cover, 0, cover.length);
                    if (bmp != null) imgCoverPreview.setImageBitmap(bmp);
                }
                updateRenamePreview();
            });
        });

        ioExecutor.execute(() -> {
            try {
                VolumeScan.ScanResult scan = VolumeScan.analyze(this, uri);
                mainHandler.post(() -> {
                    measuredLufs = Math.max(-45.0, Math.min(-3.0, scan.lufs));
                    measuredPeakDb = scan.truePeakDb;
                    measuredLra = scan.lra;
                    measured = true;
                    currentPeaks = scan.waveformPeaks;
                    waveOrig.setPeaks(currentPeaks);

                    double khz = scan.sampleRate / 1000.0;
                    txtDettagliFile.setText(String.format(
                            Locale.ITALY, "%.1f kHz • %d ch • %.1f LUFS • Picco reale %.1f dBTP",
                            khz, scan.channels, measuredLufs, measuredPeakDb
                    ));
                    refreshUiValues();
                    applyDspParameters();
                });
            } catch (Throwable e) {
                mainHandler.post(() -> txtDettagliFile.setText("Misura non riuscita: pronto per anteprima e rinomina"));
            }
        });
    }

    private void updateRenamePreview() {
        boolean titleCase = switchTitleCase.isChecked();
        String a = AggressiveRenamer.sanitizeAggressive(edtArtista.getText().toString(), titleCase);
        String t = AggressiveRenamer.sanitizeAggressive(edtTitolo.getText().toString(), titleCase);
        String suffix = (currentUri == null && spotifyUri != null) ? " [Spotify]" : currentExtension;
        String name;
        if (!a.isEmpty() && !t.isEmpty()) {
            name = a + " - " + t + suffix;
        } else if (!t.isEmpty()) {
            name = t + suffix;
        } else {
            name = "Traccia_Normalizzata" + suffix;
        }
        txtAnteprimaNome.setText("→ " + name);
    }

    private void refreshUiValues() {
        double gainDb = currentGain();
        txtLufsOrig.setText(String.format(Locale.ITALY, "%.1f LUFS", measuredLufs));
        txtLufsNorm.setText(String.format(Locale.ITALY, "%.1f LUFS", targetLufs));
        txtTargetVal.setText(String.format(Locale.ITALY, "%.1f LUFS", targetLufs));
        txtGuadagno.setText(String.format(Locale.ITALY, "%+.1f dB", gainDb));
        txtPiccoReale.setText(measured
                ? String.format(Locale.ITALY, "Picco reale %.1f → ≤ %.1f dBTP", measuredPeakDb, truePeakMax)
                : String.format(Locale.ITALY, "Picco reale max %.1f dBTP", truePeakMax));
        txtPiccoBox.setText(String.format(Locale.ITALY, "%.1f dBTP", truePeakMax));
        txtLraBox.setText(Double.isNaN(measuredLra) ? "—" : String.format(Locale.ITALY, "%.1f LU", measuredLra));

        float linearGain = (float) Math.pow(10.0, gainDb / 20.0);
        float ceiling = (float) Math.pow(10.0, truePeakMax / 20.0);
        float[] scaled = new float[currentPeaks.length];
        for (int i = 0; i < currentPeaks.length; i++) {
            scaled[i] = Math.min(ceiling, currentPeaks[i] * linearGain);
        }
        waveNorm.setPeaks(scaled);
    }

    private void releaseDspEffects() {
        if (loudnessEnhancer != null) {
            loudnessEnhancer.release();
            loudnessEnhancer = null;
        }
        if (dynamicsProcessing != null) {
            dynamicsProcessing.release();
            dynamicsProcessing = null;
        }
    }

    @Override
    protected void onDestroy() {
        releaseDspEffects();
        if (player != null) {
            player.release();
            player = null;
        }
        ioExecutor.shutdownNow();
        super.onDestroy();
    }
}
