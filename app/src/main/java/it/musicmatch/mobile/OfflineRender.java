package it.musicmatch.mobile;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;

/**
 * Master in MP3 (LAME 320 kbps) o FLAC (24 bit) con la stessa catena del render M4A:
 * EQ 5 bande, guadagno, limitatore look-ahead. Decodifica con FFmpeg (riserva: Android).
 */
public final class OfflineRender {

    public static final int M4A = 0, MP3 = 1, FLAC = 2;

    public static boolean available() { return NativeLib.LOADED; }

    public static String label(int format) { return format == MP3 ? "MP3 320 kbps" : format == FLAC ? "FLAC 24 bit" : "M4A AAC"; }

    public static ExportStore.Saved render(Context c, Uri src, String baseName, String subFolder, double gainDb, double truePeakMaxDb,
                                           boolean limiterOn, int eqPreset, int format, String[] tags, byte[] cover, VolumeScan.Progress progress) throws Exception {
        if (!available()) throw new Exception("Librerie native non disponibili: usa M4A");
        String safe = AggressiveRenamer.safeFileName(baseName);
        if (safe.isEmpty()) safe = "Traccia_Normalizzata_" + System.currentTimeMillis();
        File work = new File(c.getCacheDir(), "render");
        //noinspection ResultOfMethodCallIgnored
        work.mkdirs();
        final File out = new File(work, safe + (format == MP3 ? ".mp3" : ".flac"));
        final float gain = (float) Math.pow(10, gainDb / 20);
        final float ceiling = (float) Math.pow(10, (truePeakMaxDb - 0.5) / 20);
        final float[] eqGains = eqPreset > 0 && eqPreset < NormalizzazioneStudioActivity.EQ_PRESET_GAINS.length ? NormalizzazioneStudioActivity.EQ_PRESET_GAINS[eqPreset] : null;

        class Chain implements VolumeScan.Pcm {
            int inCh, ch, fs;
            long mp3 = 0, flac = 0;
            OutputStream os;
            LoudMeter.Limiter lim;
            AudioExportEngine.Biquad[] eq;
            float[] buf = new float[0], lout = new float[0];
            int[] ints = new int[0];

            void close() {
                try { if (os != null) os.close(); } catch (Exception ignored) {}
                os = null;
                if (mp3 != 0) { NativeLib.mp3Close(mp3); mp3 = 0; }
                if (flac != 0) { NativeLib.flacClose(flac); flac = 0; }
            }

            public void format(int sampleRate, int channels) throws Exception {
                close(); // un secondo format = la decodifica è ripartita con il decoder di riserva
                fs = sampleRate;
                inCh = channels;
                ch = format == MP3 ? Math.min(2, channels) : channels;
                lim = limiterOn ? new LoudMeter.Limiter(fs, ch, ceiling, 5, 80) : null;
                eq = null;
                if (eqGains != null) {
                    float[] f = NormalizzazioneStudioActivity.EQ_BAND_FREQS;
                    eq = new AudioExportEngine.Biquad[]{
                            AudioExportEngine.Biquad.lowShelf(fs, ch, f[0], eqGains[0]),
                            AudioExportEngine.Biquad.peak(fs, ch, Math.sqrt(f[0] * f[1]), eqGains[1], 0.9),
                            AudioExportEngine.Biquad.peak(fs, ch, Math.sqrt(f[1] * f[2]), eqGains[2], 0.9),
                            AudioExportEngine.Biquad.peak(fs, ch, Math.sqrt(f[2] * f[3]), eqGains[3], 0.9),
                            AudioExportEngine.Biquad.highShelf(fs, ch, Math.sqrt(f[3] * f[4]), eqGains[4])};
                }
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                if (format == MP3) {
                    mp3 = NativeLib.mp3Open(fs, ch, 320);
                    if (mp3 == 0) throw new Exception("Encoder MP3 non inizializzato");
                    os = new FileOutputStream(out);
                } else {
                    flac = NativeLib.flacOpen(out.getAbsolutePath(), fs, ch, 24);
                    if (flac == 0) throw new Exception("Encoder FLAC non inizializzato");
                }
            }

            public void frames(float[] x, int n) throws Exception {
                if (buf.length < n * ch) buf = new float[n * ch];
                for (int f = 0; f < n; f++)
                    for (int c2 = 0; c2 < ch; c2++) buf[f * ch + c2] = x[f * inCh + Math.min(c2, inCh - 1)];
                if (eq != null) for (AudioExportEngine.Biquad b : eq) b.process(buf, n);
                for (int i = 0; i < n * ch; i++) buf[i] *= gain;
                if (lim != null) {
                    if (lout.length < n * ch) lout = new float[n * ch];
                    encode(lout, lim.process(buf, n, lout));
                } else encode(buf, n);
            }

            void encode(float[] y, int n) throws Exception {
                if (n <= 0) return;
                for (int i = 0; i < n * ch; i++) { if (y[i] > 1f) y[i] = 1f; else if (y[i] < -1f) y[i] = -1f; }
                if (mp3 != 0) {
                    byte[] b = NativeLib.mp3Encode(mp3, y, n);
                    if (b != null && b.length > 0) os.write(b);
                } else {
                    if (ints.length < n * ch) ints = new int[n * ch];
                    for (int i = 0; i < n * ch; i++) ints[i] = Math.round(y[i] * 8388607f);
                    if (!NativeLib.flacWrite(flac, ints, n)) throw new Exception("Scrittura FLAC non riuscita");
                }
            }

            void finish() throws Exception {
                if (lim != null) {
                    float[] tail = new float[(lim.latency() + 1) * ch];
                    encode(tail, lim.flush(tail));
                }
                if (mp3 != 0) {
                    byte[] b = NativeLib.mp3Flush(mp3);
                    if (b != null && b.length > 0) os.write(b);
                    byte[] tag = NativeLib.mp3Tag(mp3);
                    os.close();
                    os = null;
                    if (tag != null && tag.length > 0) try (RandomAccessFile raf = new RandomAccessFile(out, "rw")) { raf.seek(0); raf.write(tag); }
                    NativeLib.mp3Close(mp3);
                    mp3 = 0;
                } else if (flac != 0) {
                    boolean ok = NativeLib.flacClose(flac);
                    flac = 0;
                    if (!ok) throw new Exception("Chiusura FLAC non riuscita");
                }
            }
        }

        Chain chain = new Chain();
        try {
            VolumeScan.decode(c, src, chain, progress);
            chain.finish();
        } catch (Exception e) {
            chain.close();
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        }
        if (tags != null || cover != null) TagWriter.write(out, tags != null ? tags : TagWriter.fields("", "", "", "", "", 0, 0, ""), cover, TagWriter.mimeOf(cover));
        return ExportStore.publishAudio(c, out, subFolder, format == MP3 ? "audio/mpeg" : "audio/flac");
    }
}
