package it.musicmatch.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.LoudnessEnhancer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import com.spotify.sdk.android.auth.AuthorizationClient;
import com.spotify.sdk.android.auth.AuthorizationResponse;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PICK_TRACK = 2001;
    private static final int REQ_STUDIO_NORM = 2002;

    private ExoPlayer player;
    private LoudnessEnhancer globalEnhancer;
    private DynamicsProcessing globalDynamics;

    private Uri activeLocalUri;
    private SpotifyBridge.SpotifyTrackInfo activeSpotifyTrack;
    private String spotifyAccessToken = null;

    private double activeGainDb = 0.0;
    private double activeTargetLufs = -14.0;
    private boolean activeLimiterEnabled = true;
    private int activeEqPresetIndex = 0;

    private TextView txtStatoBrano, txtStatoDsp, txtSorgenteBadge, txtVolumeDb;
    private WaveformView waveMainPreview;
    private SeekBar seekMainVolume;
    private Button btnPlayPause;

    private Runnable fileManagerPicker;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        DspUi.edgeToEdge(this);
        TextView engine = findViewById(R.id.txt_main_engine);
        engine.setText(NativeLib.LOADED ? "FFmpeg • LAME • FLAC • TagLib • Chromaprint • Ready" : "Media3 ExoPlayer 1.6.1 Engine • Ready");
        engine.setOnClickListener(v -> Toast.makeText(this, NativeLib.describe(), Toast.LENGTH_LONG).show());

        txtStatoBrano = findViewById(R.id.txt_main_brano);
        txtStatoDsp = findViewById(R.id.txt_main_dsp);
        txtSorgenteBadge = findViewById(R.id.txt_main_sorgente);
        btnPlayPause = findViewById(R.id.btn_main_play);
        txtVolumeDb = findViewById(R.id.txt_main_volume_db);
        waveMainPreview = findViewById(R.id.wave_main_preview);
        seekMainVolume = findViewById(R.id.seek_main_volume);

        seekMainVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float vol = Math.max(0.01f, progress / 100f);
                if (player != null) player.setVolume(vol);
                updateVolumeLabel(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        player = new ExoPlayer.Builder(this).build();
        player.addListener(new Player.Listener() {
            @Override
            public void onAudioSessionIdChanged(int audioSessionId) {
                if (audioSessionId != 0) {
                    setupGlobalDsp(audioSessionId);
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                btnPlayPause.setText(isPlaying ? "PAUSA" : "RIPRODUCI");
            }
        });
        // la sessione audio viene creata con il lettore: senza questa chiamata gli effetti non partirebbero mai
        if (player.getAudioSessionId() != 0) setupGlobalDsp(player.getAudioSessionId());
        updateVolumeLabel(seekMainVolume.getProgress());

        findViewById(R.id.btn_main_importa).setOnClickListener(v -> {
            Intent lib = new Intent(this, LibraryPickerActivity.class);
            lib.putExtra(LibraryPickerActivity.EXTRA_MODE, LibraryPickerActivity.MODE_TRACK);
            startActivityForResult(lib, REQ_PICK_TRACK);
        });
        fileManagerPicker = () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            intent.setType("audio/*");
            startActivityForResult(intent, REQ_PICK_TRACK);
        };

        findViewById(R.id.btn_main_spotify).setOnClickListener(v -> showSpotifyDialog());

        // due sezioni separate: organizzazione dei file (nessuna analisi audio) e normalizzazione
        findViewById(R.id.btn_main_organizza).setOnClickListener(v -> {
            Intent i = new Intent(this, AlbumBatchActivity.class);
            i.putExtra(AlbumBatchActivity.EXTRA_MODE, AlbumBatchActivity.MODE_RENAME);
            startActivity(i);
        });
        findViewById(R.id.btn_main_album_batch).setOnClickListener(v -> {
            Intent i = new Intent(this, AlbumBatchActivity.class);
            i.putExtra(AlbumBatchActivity.EXTRA_MODE, AlbumBatchActivity.MODE_NORMALIZE);
            startActivity(i);
        });

        findViewById(R.id.btn_main_apri_studio).setOnClickListener(v -> {
            Intent intent = new Intent(this, NormalizzazioneStudioActivity.class);
            if (activeLocalUri != null) {
                intent.setData(activeLocalUri);
            } else if (activeSpotifyTrack != null) {
                intent.putExtra("spotify_uri", activeSpotifyTrack.spotifyUri);
                intent.putExtra("spotify_artist", activeSpotifyTrack.artist);
                intent.putExtra("spotify_title", activeSpotifyTrack.title);
                if (activeSpotifyTrack.previewUrl != null) {
                    intent.putExtra("spotify_preview_url", activeSpotifyTrack.previewUrl);
                }
            }
            intent.putExtra("eq_preset_index", activeEqPresetIndex);
            startActivityForResult(intent, REQ_STUDIO_NORM);
        });

        btnPlayPause.setOnClickListener(v -> {
            if (activeLocalUri != null || (activeSpotifyTrack != null && activeSpotifyTrack.previewUrl != null)) {
                if (player.isPlaying()) player.pause(); else player.play();
            } else if (activeSpotifyTrack != null) {
                boolean opened = SpotifyBridge.openInSpotifyApp(this, activeSpotifyTrack.spotifyUri);
                if (!opened) {
                    Toast.makeText(this, "Installa Spotify o collega un account per lo streaming", Toast.LENGTH_SHORT).show();
                }
            } else {
                Toast.makeText(this, "Importa un file locale o carica un link Spotify", Toast.LENGTH_SHORT).show();
            }
        });

        handleIncomingShareIntent(getIntent());
    }

    private void updateVolumeLabel(int progress) {
        double db = 20.0 * Math.log10(Math.max(0.01f, progress / 100f));
        txtVolumeDb.setText(String.format(Locale.ITALY, "%.1f dB", db));
    }

    private void setupGlobalDsp(int sessionId) {
        releaseGlobalDsp();
        try {
            globalEnhancer = new LoudnessEnhancer(sessionId);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                DynamicsProcessing.Config.Builder builder = new DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2, true, 5, false, 0, false, 0, true
                );
                globalDynamics = new DynamicsProcessing(0, sessionId, builder.build());
            }
            applySavedDsp();
        } catch (Exception ignored) {
        }
    }

    private void applySavedDsp() {
        boolean dp = globalDynamics != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P;
        if (globalEnhancer != null) {
            // con DynamicsProcessing il guadagno (anche negativo) passa dall'ingresso del processore
            globalEnhancer.setEnabled(!dp && activeGainDb > 0.1);
            globalEnhancer.setTargetGain((int) Math.max(0, Math.round(activeGainDb * 100.0)));
        }
        if (dp) {
            globalDynamics.setEnabled(true);
            globalDynamics.setInputGainAllChannelsTo((float) activeGainDb);
            DynamicsProcessing.Eq preEq = new DynamicsProcessing.Eq(true, activeEqPresetIndex != 0, 5);
            float[] gains = NormalizzazioneStudioActivity.EQ_PRESET_GAINS[activeEqPresetIndex];
            for (int b = 0; b < 5; b++) {
                preEq.setBand(b, new DynamicsProcessing.EqBand(
                        activeEqPresetIndex != 0,
                        NormalizzazioneStudioActivity.EQ_BAND_FREQS[b],
                        gains[b]
                ));
            }
            globalDynamics.setPreEqAllChannelsTo(preEq);

            DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                    true, activeLimiterEnabled, 0, 2.5f, 60.0f, 10.0f, -1.0f, 0.0f
            );
            globalDynamics.setLimiterAllChannelsTo(limiter);
        }
    }

    private void releaseGlobalDsp() {
        if (globalEnhancer != null) {
            globalEnhancer.release();
            globalEnhancer = null;
        }
        if (globalDynamics != null) {
            globalDynamics.release();
            globalDynamics = null;
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIncomingShareIntent(intent);
    }

    private void handleIncomingShareIntent(Intent intent) {
        if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (sharedText != null && SpotifyBridge.extractTrackId(sharedText) != null) {
                loadFromSpotifyLink(sharedText);
            }
        }
    }

    private void showSpotifyDialog() {
        EditText input = new EditText(this);
        input.setHint("Incolla link o URI Spotify (es. https://open.spotify.com/track/...)");
        input.setPadding(36, 28, 36, 28);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Leggi da Spotify")
                .setMessage("Incolla un link brano Spotify per leggere metadati, applicare normalizzazione -14 LUFS e rinominare, oppure avvia il login OAuth.")
                .setView(input)
                .setPositiveButton("CARICA BRANO", (d, w) -> {
                    String link = input.getText().toString().trim();
                    if (!link.isEmpty()) {
                        loadFromSpotifyLink(link);
                    }
                })
                .setNegativeButton("ANNULLA", null);

        if (!SpotifyBridge.DEFAULT_CLIENT_ID.isEmpty()) {
            builder.setNeutralButton("ACCEDI A SPOTIFY", (d, w) -> SpotifyBridge.startAuth(this, SpotifyBridge.DEFAULT_CLIENT_ID));
        }
        builder.show();
    }

    private void loadFromSpotifyLink(String link) {
        final CharSequence previousBadge = txtSorgenteBadge.getText();
        txtSorgenteBadge.setText("SORGENTE: SPOTIFY (CARICAMENTO...)");
        ioExecutor.execute(() -> {
            try {
                // Spotify è l'ultima fase: massimo 10 secondi, poi si resta sui dati locali
                final String token = spotifyAccessToken;
                SpotifyBridge.SpotifyTrackInfo info = NetGuard.call(this, () -> SpotifyBridge.fetchTrackMetadata(link, token), 10000);
                mainHandler.post(() -> {
                    activeLocalUri = null;
                    activeSpotifyTrack = info;
                    txtSorgenteBadge.setText("SORGENTE: SPOTIFY STREAMING (-14 LUFS)");
                    String label = info.artist.isEmpty() ? info.title : info.artist + " - " + info.title;
                    txtStatoBrano.setText(label);
                    txtStatoDsp.setText("DSP: -14.0 LUFS • EQ: " + NormalizzazioneStudioActivity.EQ_PRESET_NAMES[activeEqPresetIndex]);

                    if (info.previewUrl != null && !info.previewUrl.isEmpty()) {
                        player.setMediaItem(MediaItem.fromUri(Uri.parse(info.previewUrl)));
                        player.prepare();
                        btnPlayPause.setText("ANTEPRIMA 30s");
                    } else {
                        player.stop();
                        btnPlayPause.setText("APRI IN SPOTIFY");
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    txtSorgenteBadge.setText(previousBadge);
                    Toast.makeText(this, "Spotify: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == SpotifyBridge.REQ_SPOTIFY_AUTH) {
            AuthorizationResponse response = AuthorizationClient.getResponse(resultCode, data);
            if (response.getType() == AuthorizationResponse.Type.TOKEN) {
                spotifyAccessToken = response.getAccessToken();
                Toast.makeText(this, "Account Spotify collegato!", Toast.LENGTH_SHORT).show();
            }
            return;
        }

        if (requestCode == REQ_PICK_TRACK && resultCode == LibraryPickerActivity.RESULT_USE_FILE_MANAGER) {
            fileManagerPicker.run();
            return;
        }
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_PICK_TRACK && data.getData() != null) {
            activeSpotifyTrack = null;
            activeLocalUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(
                        activeLocalUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );
            } catch (Exception ignored) {}
            txtSorgenteBadge.setText("SORGENTE: MEMORIA LOCALE");
            String name = AggressiveRenamer.queryDisplayName(this, activeLocalUri);
            txtStatoBrano.setText(name);
            txtStatoDsp.setText("Analisi BS.1770 LUFS in corso...");
            player.setMediaItem(MediaItem.fromUri(activeLocalUri));
            player.prepare();
            ioExecutor.execute(() -> {
                try {
                    VolumeScan.ScanResult scan = VolumeScan.analyze(this, activeLocalUri);
                    mainHandler.post(() -> {
                        if (waveMainPreview != null) waveMainPreview.setPeaks(scan.waveformPeaks);
                        txtStatoDsp.setText(String.format(
                                Locale.ITALY, "Rilevato: %.1f LUFS • Peak: %.1f dBTP • EQ: %s",
                                scan.lufs, scan.truePeakDb, NormalizzazioneStudioActivity.EQ_PRESET_NAMES[activeEqPresetIndex]
                        ));
                    });
                } catch (Throwable ignored) {
                    mainHandler.post(() -> txtStatoDsp.setText("DSP: Pronto (misura non riuscita)"));
                }
            });
            btnPlayPause.setText("RIPRODUCI");
        } else if (requestCode == REQ_STUDIO_NORM) {
            if (data.getData() != null) {
                activeLocalUri = data.getData();
            }
            activeGainDb = data.getDoubleExtra("gain_db", 0.0);
            activeTargetLufs = data.getDoubleExtra("target_lufs", -14.0);
            activeLimiterEnabled = data.getBooleanExtra("limiter_enabled", true);
            activeEqPresetIndex = data.getIntExtra("eq_preset_index", activeEqPresetIndex);

            String renamedFile = data.getStringExtra("renamed_file");
            if (renamedFile != null && !renamedFile.isEmpty()) {
                txtStatoBrano.setText(renamedFile);
            }
            txtStatoDsp.setText(String.format(
                    Locale.ITALY, "DSP: %.1f LUFS (%+.1f dB) • EQ: %s",
                    activeTargetLufs, activeGainDb, NormalizzazioneStudioActivity.EQ_PRESET_NAMES[activeEqPresetIndex]
            ));
            if (activeLocalUri != null) {
                player.setMediaItem(MediaItem.fromUri(activeLocalUri));
                player.prepare();
            }
            applySavedDsp();
        }
    }

    @Override
    protected void onDestroy() {
        releaseGlobalDsp();
        if (player != null) player.release();
        ioExecutor.shutdownNow();
        super.onDestroy();
    }
}
