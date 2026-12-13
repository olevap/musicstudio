package it.musicmatch.mobile;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.LruCache;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Analisi BS.1770-4 / EBU R128 sull'intero brano (vedi LoudMeter):
 * filtro K per canale, blocchi 400 ms con gate assoluto e relativo, LRA,
 * picco reale con sovracampionamento 4x. Cache LRU per non ridecodificare.
 */
public final class VolumeScan {

    public static final class ScanResult {
        public final double lufs;
        public final double truePeakDb;
        public final double samplePeakDb;
        public final double lra;
        public final double maxShortTerm;
        public final int sampleRate;
        public final int channels;
        public final long durationMs;
        public final float[] waveformPeaks;

        public ScanResult(double lufs, double tp, double sp, double lra, double maxShort, int fs, int ch, long durMs, float[] peaks) {
            this.lufs = lufs; this.truePeakDb = tp; this.samplePeakDb = sp; this.lra = lra; this.maxShortTerm = maxShort;
            this.sampleRate = fs; this.channels = ch; this.durationMs = durMs; this.waveformPeaks = peaks;
        }

        String encode() {
            StringBuilder b = new StringBuilder(String.format(java.util.Locale.ROOT, "%.3f;%.3f;%.3f;%.3f;%.3f;%d;%d;%d;",
                    lufs, truePeakDb, samplePeakDb, lra, maxShortTerm, sampleRate, channels, durationMs));
            for (int i = 0; i < waveformPeaks.length; i++) b.append(i == 0 ? "" : ",").append(String.format(java.util.Locale.ROOT, "%.3f", waveformPeaks[i]));
            return b.toString();
        }

        static ScanResult decode(String v) {
            try {
                String[] p = v.split(";");
                String[] q = p[8].split(",");
                float[] peaks = new float[q.length];
                for (int i = 0; i < q.length; i++) peaks[i] = Float.parseFloat(q[i]);
                return new ScanResult(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                        Double.parseDouble(p[4]), Integer.parseInt(p[5]), Integer.parseInt(p[6]), Long.parseLong(p[7]), peaks);
            } catch (Exception e) {
                return null;
            }
        }

        public ScanResult(LoudMeter.Stats s, float[] peaks) {
            this.lufs = s.integrated;
            this.truePeakDb = s.truePeak;
            this.samplePeakDb = s.samplePeak;
            this.lra = s.lra;
            this.maxShortTerm = s.maxShort;
            this.sampleRate = s.sampleRate;
            this.channels = s.channels;
            this.durationMs = (long) (s.seconds() * 1000);
            this.waveformPeaks = peaks;
        }
    }

    public interface Progress { boolean update(float fraction); }

    private static final int BINS = 48;
    private static final LruCache<String, ScanResult> SCAN_CACHE = new LruCache<>(64);

    public static void invalidateCache(Uri uri) {
        if (uri != null) SCAN_CACHE.remove(uri.toString());
    }

    public static double read(Context c, Uri uri) throws Exception {
        return analyze(c, uri).lufs;
    }

    public static ScanResult analyze(Context c, Uri uri) throws Exception {
        if (uri == null) throw new Exception("URI audio nullo");
        ScanResult cached = SCAN_CACHE.get(uri.toString());
        if (cached != null) return cached;
        String diskKey = stamp(c, uri);
        if (diskKey != null) {
            String v = MeasureDb.get(c).read(diskKey);
            ScanResult r = v == null ? null : ScanResult.decode(v);
            if (r != null) { SCAN_CACHE.put(uri.toString(), r); return r; }
        }
        LoudMeter[] meter = new LoudMeter[1];
        decode(c, uri, new Pcm() {
            public void format(int fs, int ch) { meter[0] = new LoudMeter(fs, ch); }
            public void frames(float[] x, int n) { meter[0].push(x, n); }
        }, null);
        if (meter[0] == null) throw new Exception("Analisi audio vuota");
        LoudMeter.Stats s = meter[0].finish(BINS);
        float[] peaks = new float[BINS];
        for (int i = 0; i < BINS; i++) {
            float v = s.envelope.length == 0 ? 0 : s.envelope[Math.min(s.envelope.length - 1, i * s.envelope.length / BINS)];
            peaks[i] = Math.max(0.05f, Math.min(1f, v));
        }
        ScanResult res = new ScanResult(s, peaks);
        SCAN_CACHE.put(uri.toString(), res);
        if (diskKey != null) MeasureDb.get(c).write(diskKey, res.encode());
        return res;
    }

    /** Chiave su disco: indirizzo, dimensione e data di modifica (se il file cambia, si rimisura). */
    static String stamp(Context c, Uri uri) {
        long size = -1, modified = -1;
        if (MediaWrite.isMedia(uri)) {
            try (android.database.Cursor cur = c.getContentResolver().query(uri, new String[]{
                    android.provider.MediaStore.MediaColumns.SIZE, android.provider.MediaStore.MediaColumns.DATE_MODIFIED}, null, null, null)) {
                if (cur != null && cur.moveToFirst()) {
                    if (!cur.isNull(0)) size = cur.getLong(0);
                    if (!cur.isNull(1)) modified = cur.getLong(1);
                }
            } catch (Exception e) {
                return null;
            }
            return size > 0 && modified > 0 ? uri + "|" + size + "|" + modified : null;
        }
        try (android.database.Cursor cur = c.getContentResolver().query(uri, new String[]{
                android.provider.OpenableColumns.SIZE, android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                if (!cur.isNull(0)) size = cur.getLong(0);
                if (!cur.isNull(1)) modified = cur.getLong(1);
            }
        } catch (Exception e) {
            return null;
        }
        return size > 0 && modified > 0 ? uri + "|" + size + "|" + modified : null;
    }

    interface Pcm {
        void format(int sampleRate, int channels) throws Exception;
        void frames(float[] x, int n) throws Exception;
    }

    /**
     * Decodifica in float interlacciati: prima FFmpeg (più formati: WMA, APE, ALAC, WavPack, DSD…),
     * se non disponibile o se fallisce si usa il decoder di Android.
     */
    static void decode(Context c, Uri uri, Pcm out, Progress p) throws Exception {
        if (NativeLib.LOADED) {
            String err = decodeNative(c, uri, out, p, 0);
            if (err == null) return;
            android.util.Log.w("VolumeScan", "FFmpeg: " + err + " → decoder di Android");
        }
        decodeAndroid(c, uri, out, p);
    }

    /** null = riuscito; altrimenti il motivo del fallimento (si può ripiegare su Android). Le interruzioni sono eccezioni. */
    static String decodeNative(Context c, Uri uri, Pcm out, Progress p, int maxSeconds) throws Exception {
        try (android.os.ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) return "file non apribile";
            final Exception[] fail = {null};
            final long[] info = {0, 0, 0}; // durata ms, frequenza, frame
            final float[] last = {-1};
            String r = NativeLib.decode(pfd.getFd(), new NativeLib.PcmSink() {
                public boolean format(int fs, int ch, long durMs) {
                    try { out.format(fs, ch); info[0] = durMs; info[1] = fs; info[2] = 0; return true; }
                    catch (Exception e) { fail[0] = e; return false; }
                }

                public boolean pcm(float[] d, int n) {
                    try {
                        out.frames(d, n);
                        info[2] += n;
                        if (p != null && info[0] > 0 && info[1] > 0) {
                            float f = Math.min(1f, info[2] * 1000f / info[1] / info[0]);
                            if (f - last[0] >= 0.01f) {
                                last[0] = f;
                                if (!p.update(f)) { fail[0] = new Exception("Interrotto"); return false; }
                            }
                        }
                        return true;
                    } catch (Exception e) {
                        fail[0] = e;
                        return false;
                    }
                }
            }, maxSeconds);
            if (fail[0] != null) throw fail[0];
            return r;
        } catch (Exception e) {
            throw e;
        } catch (Throwable t) {
            return String.valueOf(t);
        }
    }

    static void decodeAndroid(Context c, Uri uri, Pcm out, Progress p) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(c, uri, null);
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat x = ex.getTrackFormat(i);
                String mime = x.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { f = x; ex.selectTrack(i); break; }
            }
            if (f == null) throw new Exception("Nessuna traccia audio trovata");
            long duration = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            codec.configure(f, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean eos = false, done = false, announced = false;
            int encoding = 2, ch = 1, idle = 0;
            float[] buf = new float[0];
            short[] sbuf = new short[0];
            float last = -1;
            while (!done) {
                if (!eos) {
                    int i = codec.dequeueInputBuffer(5000);
                    if (i >= 0) {
                        ByteBuffer b = codec.getInputBuffer(i);
                        int n = b == null ? -1 : ex.readSampleData(b, 0);
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eos = true; }
                        else { codec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 5000);
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (++idle > 4000) throw new Exception("Decodifica bloccata");
                    continue;
                }
                idle = 0;
                if (o < 0) continue;
                if (!announced) {
                    MediaFormat of = codec.getOutputFormat();
                    int fs = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    encoding = of.containsKey(MediaFormat.KEY_PCM_ENCODING) ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
                    if (encoding != 2 && encoding != 4) throw new Exception("Codifica PCM non supportata");
                    out.format(fs, ch);
                    announced = true;
                }
                ByteBuffer b = codec.getOutputBuffer(o);
                if (b != null && info.size > 0) {
                    b = b.duplicate().order(ByteOrder.nativeOrder());
                    b.position(info.offset);
                    b.limit(info.offset + info.size);
                    int n = encoding == 4 ? info.size / 4 : info.size / 2;
                    if (buf.length < n) buf = new float[n];
                    if (encoding == 4) b.asFloatBuffer().get(buf, 0, n);
                    else {
                        // lettura in blocco: molto più rapida di getShort() campione per campione
                        if (sbuf.length < n) sbuf = new short[n];
                        b.asShortBuffer().get(sbuf, 0, n);
                        for (int k = 0; k < n; k++) buf[k] = sbuf[k] * (1f / 32768f);
                    }
                    int frames = n / ch;
                    if (frames > 0) out.frames(buf, frames);
                }
                done = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(o, false);
                if (p != null && duration > 0) {
                    float frac = Math.min(1f, info.presentationTimeUs / (float) duration);
                    if (frac - last >= 0.01f || done) { last = frac; if (!p.update(frac)) throw new Exception("Interrotto"); }
                }
            }
        } finally {
            if (codec != null) try { codec.stop(); } catch (Exception ignored) {}
            if (codec != null) codec.release();
            ex.release();
        }
    }
}
