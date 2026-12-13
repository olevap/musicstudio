package it.musicmatch.mobile;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.images.Artwork;
import org.jaudiotagger.tag.images.ArtworkFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@OptIn(markerClass = UnstableApi.class)
public final class AudioExportEngine {

    /**
     * Catena di mastering su PCM 16 bit: EQ 5 bande (stesso preset dell'anteprima),
     * guadagno e limitatore look-ahead (5 ms) con tetto sul picco; senza limitatore taglia a 0 dBFS.
     */
    public static final class GainLimiterAudioProcessor extends BaseAudioProcessor {
        private final float linearGain;
        private final float ceiling;
        private final boolean limiterActive;
        private final float[] eqGains;
        private int channels = 2, sampleRate = 44100;
        private LoudMeter.Limiter limiter;
        private Biquad[] eq;
        private float[] in = new float[0], out = new float[0];
        private short[] pcm = new short[0];

        public GainLimiterAudioProcessor(double gainDb, double truePeakMaxDb, boolean limiterActive, int eqPreset) {
            this.linearGain = (float) Math.pow(10.0, gainDb / 20.0);
            // margine di 0,5 dB per i picchi tra un campione e l'altro
            this.ceiling = (float) Math.pow(10.0, (truePeakMaxDb - 0.5) / 20.0);
            this.limiterActive = limiterActive;
            float[] g = eqPreset > 0 && eqPreset < NormalizzazioneStudioActivity.EQ_PRESET_GAINS.length
                    ? NormalizzazioneStudioActivity.EQ_PRESET_GAINS[eqPreset] : null;
            this.eqGains = g;
        }

        @Override
        public AudioFormat onConfigure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException {
            if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw new UnhandledAudioFormatException(inputAudioFormat);
            channels = inputAudioFormat.channelCount;
            sampleRate = inputAudioFormat.sampleRate;
            return inputAudioFormat;
        }

        @Override
        protected void onFlush() {
            limiter = limiterActive ? new LoudMeter.Limiter(sampleRate, channels, ceiling, 5, 80) : null;
            eq = null;
            if (eqGains != null) {
                float[] f = NormalizzazioneStudioActivity.EQ_BAND_FREQS;
                eq = new Biquad[]{
                        Biquad.lowShelf(sampleRate, channels, f[0], eqGains[0]),
                        Biquad.peak(sampleRate, channels, Math.sqrt(f[0] * f[1]), eqGains[1], 0.9),
                        Biquad.peak(sampleRate, channels, Math.sqrt(f[1] * f[2]), eqGains[2], 0.9),
                        Biquad.peak(sampleRate, channels, Math.sqrt(f[2] * f[3]), eqGains[3], 0.9),
                        Biquad.highShelf(sampleRate, channels, Math.sqrt(f[3] * f[4]), eqGains[4])};
            }
        }

        @Override
        protected void onReset() {
            limiter = null;
            eq = null;
        }

        @Override
        public void queueInput(ByteBuffer inputBuffer) {
            int samples = inputBuffer.remaining() / 2;
            if (samples == 0) return;
            int frames = samples / channels;
            if (in.length < samples) { in = new float[samples]; out = new float[samples]; }
            int count = frames * channels;
            if (pcm.length < Math.max(count, samples)) pcm = new short[Math.max(count, samples)];
            // lettura in blocco (molto più rapida di getShort() per campione)
            inputBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm, 0, count);
            for (int i = 0; i < count; i++) in[i] = pcm[i] * (1f / 32768f);
            // consumati anche gli eventuali byte residui non allineati al frame
            inputBuffer.position(inputBuffer.limit());
            if (eq != null) for (Biquad b : eq) b.process(in, frames);
            for (int i = 0; i < frames * channels; i++) in[i] *= linearGain;
            int n;
            float[] y;
            if (limiter != null) { n = limiter.process(in, frames, out); y = out; }
            else { n = frames; y = in; }
            write(y, n);
        }

        @Override
        protected void onQueueEndOfStream() {
            if (limiter == null) return;
            float[] tail = new float[(limiter.latency() + 1) * channels];
            write(tail, limiter.flush(tail));
        }

        private void write(float[] y, int frames) {
            if (frames <= 0) return;
            int count = frames * channels;
            if (pcm.length < count) pcm = new short[count];
            for (int i = 0; i < count; i++) {
                float v = y[i];
                if (v > 1f) v = 1f; else if (v < -1f) v = -1f;
                pcm[i] = (short) Math.round(v * 32767f);
            }
            ByteBuffer o = replaceOutputBuffer(count * 2);
            o.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, 0, count);
            o.position(count * 2);
            o.flip();
        }
    }

    /** Filtri RBJ per l'EQ del render. */
    static final class Biquad {
        final double b0, b1, b2, a1, a2;
        final double[] z1, z2;
        final int ch;

        Biquad(int ch, double b0, double b1, double b2, double a0, double a1, double a2) {
            this.ch = ch;
            this.b0 = b0 / a0; this.b1 = b1 / a0; this.b2 = b2 / a0; this.a1 = a1 / a0; this.a2 = a2 / a0;
            z1 = new double[ch];
            z2 = new double[ch];
        }

        static double w(int fs, double f) { return 2 * Math.PI * Math.min(f, fs * 0.45) / fs; }

        static Biquad peak(int fs, int ch, double f, double db, double q) {
            double a = Math.pow(10, db / 40), w = w(fs, f), al = Math.sin(w) / (2 * q), cs = Math.cos(w);
            return new Biquad(ch, 1 + al * a, -2 * cs, 1 - al * a, 1 + al / a, -2 * cs, 1 - al / a);
        }

        static Biquad lowShelf(int fs, int ch, double f, double db) {
            double a = Math.pow(10, db / 40), w = w(fs, f), cs = Math.cos(w), sq = 2 * Math.sqrt(a) * Math.sin(w) / 2 * Math.sqrt(2);
            return new Biquad(ch, a * ((a + 1) - (a - 1) * cs + sq), 2 * a * ((a - 1) - (a + 1) * cs), a * ((a + 1) - (a - 1) * cs - sq),
                    (a + 1) + (a - 1) * cs + sq, -2 * ((a - 1) + (a + 1) * cs), (a + 1) + (a - 1) * cs - sq);
        }

        static Biquad highShelf(int fs, int ch, double f, double db) {
            double a = Math.pow(10, db / 40), w = w(fs, f), cs = Math.cos(w), sq = 2 * Math.sqrt(a) * Math.sin(w) / 2 * Math.sqrt(2);
            return new Biquad(ch, a * ((a + 1) + (a - 1) * cs + sq), -2 * a * ((a - 1) + (a + 1) * cs), a * ((a + 1) + (a - 1) * cs - sq),
                    (a + 1) - (a - 1) * cs + sq, 2 * ((a - 1) - (a + 1) * cs), (a + 1) - (a - 1) * cs - sq);
        }

        void process(float[] x, int frames) {
            for (int f = 0; f < frames; f++)
                for (int c = 0; c < ch; c++) {
                    int i = f * ch + c;
                    double v = x[i], y = b0 * v + z1[c];
                    z1[c] = b1 * v - a1 * y + z2[c];
                    z2[c] = b2 * v - a2 * y;
                    x[i] = (float) y;
                }
        }
    }

    public static ExportStore.Saved renderNormalizedAudio(
            Context context,
            Uri sourceUri,
            String outputBaseName,
            String subFolderName,
            double gainDb,
            double truePeakMaxDb,
            boolean limiterActive,
            int eqPreset,
            String artist,
            String title,
            String album,
            int trackNum,
            int totalTracks,
            byte[] coverJpegBytes,
            double targetLufs
    ) throws Exception {
        String safeName = AggressiveRenamer.safeFileName(outputBaseName);
        if (safeName.isEmpty()) safeName = "Traccia_Normalizzata_" + System.currentTimeMillis();
        File work = new File(context.getCacheDir(), "render");
        //noinspection ResultOfMethodCallIgnored
        work.mkdirs();
        File outFile = new File(work, safeName + ".m4a");
        //noinspection ResultOfMethodCallIgnored
        outFile.delete();

        AudioProcessor dspProcessor = new GainLimiterAudioProcessor(gainDb, truePeakMaxDb, limiterActive, eqPreset);
        Effects effects = new Effects(Collections.singletonList(dspProcessor), Collections.emptyList());
        EditedMediaItem editedItem = new EditedMediaItem.Builder(MediaItem.fromUri(sourceUri))
                .setRemoveVideo(true)
                .setEffects(effects)
                .build();

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Exception> errorRef = new AtomicReference<>(null);
        AtomicReference<Transformer> running = new AtomicReference<>(null);
        Handler mainHandler = new Handler(Looper.getMainLooper());
        mainHandler.post(() -> {
            try {
                Transformer transformer = new Transformer.Builder(context)
                        .addListener(new Transformer.Listener() {
                            @Override
                            public void onCompleted(Composition composition, ExportResult exportResult) { latch.countDown(); }

                            @Override
                            public void onError(Composition composition, ExportResult exportResult, ExportException exportException) {
                                errorRef.set(exportException);
                                latch.countDown();
                            }
                        })
                        .build();
                running.set(transformer);
                transformer.start(editedItem, outFile.getAbsolutePath());
            } catch (Exception e) {
                errorRef.set(e);
                latch.countDown();
            }
        });

        boolean finished;
        try {
            finished = latch.await(20, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            mainHandler.post(() -> { if (running.get() != null) running.get().cancel(); });
            throw new Exception("Rendering interrotto");
        }
        if (!finished) {
            mainHandler.post(() -> { if (running.get() != null) running.get().cancel(); });
            throw new Exception("Timeout durante il rendering audio");
        }
        if (errorRef.get() != null) throw errorRef.get();

        boolean tagged = TagWriter.write(outFile, TagWriter.fields(title, artist, album, "", "", trackNum, totalTracks,
                String.format(Locale.US, "MusicStudio %s Rendered %.1f LUFS (Gain %+.1f dB)", BuildInfo.VERSION, targetLufs, gainDb)),
                coverJpegBytes, TagWriter.mimeOf(coverJpegBytes));
        if (!tagged) try {
            AggressiveRenamer.initTags();
            AudioFile af = AudioFileIO.read(outFile);
            Tag tag = af.getTagOrCreateAndSetDefault();
            if (artist != null && !artist.isEmpty()) tag.setField(FieldKey.ARTIST, artist);
            if (title != null && !title.isEmpty()) tag.setField(FieldKey.TITLE, title);
            if (album != null && !album.isEmpty()) tag.setField(FieldKey.ALBUM, album);
            if (trackNum > 0) tag.setField(FieldKey.TRACK, String.valueOf(trackNum));
            if (totalTracks > 0) tag.setField(FieldKey.TRACK_TOTAL, String.valueOf(totalTracks));
            tag.setField(FieldKey.COMMENT, String.format(Locale.US, "MusicStudio %s Rendered %.1f LUFS (Gain %+.1f dB)", BuildInfo.VERSION, targetLufs, gainDb));
            if (coverJpegBytes != null && coverJpegBytes.length > 0) {
                File tmpCover = new File(context.getCacheDir(), "cover_" + System.currentTimeMillis() + ".jpg");
                try (FileOutputStream fos = new FileOutputStream(tmpCover)) { fos.write(coverJpegBytes); }
                Artwork art = ArtworkFactory.createArtworkFromFile(tmpCover);
                tag.deleteArtworkField();
                tag.setField(art);
                //noinspection ResultOfMethodCallIgnored
                tmpCover.delete();
            }
            af.commit();
        } catch (Throwable ignored) {
            // i tag sono facoltativi: il file audio resta valido
        }
        return ExportStore.publishAudio(context, outFile, subFolderName, "audio/mp4");
    }
}
