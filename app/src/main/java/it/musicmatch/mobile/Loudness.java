package it.musicmatch.mobile;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decodifica, misura, normalizzazione ed esportazione (WAV 16 bit o M4A AAC). */
public final class Loudness {

    public interface Progress { boolean update(float fraction); }

    public static final class Cancelled extends Exception { Cancelled() { super("Interrotto"); } }

    interface Pcm {
        void format(int sampleRate, int channels) throws Exception;
        void frames(float[] x, int n) throws Exception;
    }

    interface Sink {
        void write(short[] pcm, int samples) throws Exception;
        void close() throws Exception;
    }

    public static final int WAV = 0, M4A = 1;
    static final int BINS = 400;

    /** Prima misura del file originale. */
    public static LoudMeter.Stats analyze(Context c, Uri uri, Progress p) throws Exception {
        LoudMeter[] meter = new LoudMeter[1];
        decode(c, uri, new Pcm() {
            public void format(int fs, int ch) { meter[0] = new LoudMeter(fs, ch); }
            public void frames(float[] x, int n) { meter[0].push(x, n); }
        }, p);
        if (meter[0] == null) throw new Exception("Nessun audio decodificato");
        return meter[0].finish(BINS);
    }

    /**
     * Applica guadagno e limitatore. Con out == null misura soltanto (passaggio di verifica).
     * Restituisce la misura del risultato.
     */
    public static LoudMeter.Stats process(Context c, Uri uri, double gainDb, boolean limiter, float ceilingDb, boolean enhance,
                                          File out, int format, Progress p) throws Exception {
        Stage stage = new Stage((float) Math.pow(10, gainDb / 20), limiter, (float) Math.pow(10, ceilingDb / 20), out, format);
        stage.enhance = enhance;
        try {
            decode(c, uri, stage, p);
            stage.finish();
        } finally {
            stage.abort();
        }
        if (stage.meter == null) throw new Exception("Nessun audio decodificato");
        return stage.meter.finish(BINS);
    }

    /** Catena: guadagno, limitatore, misura, dither e scrittura. */
    static final class Stage implements Pcm {
        final float gain, ceiling;
        final boolean useLimiter;
        final File out;
        final int format;
        LoudMeter meter;
        LoudMeter.Limiter limiter;
        LoudMeter.Shelf shelf;
        boolean enhance;
        Sink sink;
        int ch, rnd = 0x12345678;
        float[] work = new float[0];
        short[] pcm = new short[0];

        Stage(float gain, boolean useLimiter, float ceiling, File out, int format) {
            this.gain = gain;
            this.useLimiter = useLimiter;
            this.ceiling = ceiling;
            this.out = out;
            this.format = format;
        }

        public void format(int fs, int channels) throws Exception {
            ch = channels;
            meter = new LoudMeter(fs, ch);
            if (useLimiter) limiter = new LoudMeter.Limiter(fs, ch, ceiling, 5, 80);
            if (enhance) shelf = new LoudMeter.Shelf(fs, ch, 8000, 2);
            if (out != null) {
                if (format == M4A && (ch > 2 || fs > 48000)) throw new Exception("M4A supporta al massimo 2 canali e 48 kHz: scegli WAV");
                sink = format == M4A ? new AacSink(out, fs, ch, 256000) : new WavSink(out, fs, ch);
            }
        }

        public void frames(float[] x, int n) throws Exception {
            if (shelf != null) shelf.process(x, n);
            for (int i = 0; i < n * ch; i++) x[i] *= gain;
            if (limiter != null) {
                if (work.length < n * ch) work = new float[n * ch];
                emit(work, limiter.process(x, n, work));
            } else emit(x, n);
        }

        void emit(float[] y, int n) throws Exception {
            if (n <= 0) return;
            if (limiter == null) for (int i = 0; i < n * ch; i++) { if (y[i] > 1f) y[i] = 1f; else if (y[i] < -1f) y[i] = -1f; }
            meter.push(y, n);
            if (sink == null) return;
            if (pcm.length < n * ch) pcm = new short[n * ch];
            int r = rnd;
            for (int i = 0; i < n * ch; i++) {
                // dither TPDF di 1 LSB
                r ^= r << 13; r ^= r >>> 17; r ^= r << 5;
                float d1 = (r & 0xffff) / 65536f;
                r ^= r << 13; r ^= r >>> 17; r ^= r << 5;
                float d2 = (r & 0xffff) / 65536f;
                int q = Math.round(y[i] * 32767f + (d1 - d2));
                pcm[i] = (short) Math.max(-32768, Math.min(32767, q));
            }
            rnd = r;
            sink.write(pcm, n * ch);
        }

        void finish() throws Exception {
            if (limiter != null) {
                float[] tail = new float[(limiter.latency() + 1) * Math.max(1, ch)];
                emit(tail, limiter.flush(tail));
            }
            if (sink != null) { Sink s = sink; sink = null; s.close(); }
        }

        void abort() {
            if (sink != null) try { sink.close(); } catch (Exception ignored) {}
            sink = null;
        }
    }

    /** Decodifica il primo flusso audio in float interlacciati. */
    static void decode(Context c, Uri uri, Pcm out, Progress p) throws Exception {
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
            if (f == null) throw new Exception("Nessuna traccia audio");
            long duration = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            codec.configure(f, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean eos = false, done = false, announced = false;
            int encoding = 2, ch = 0, idle = 0;
            float[] buf = new float[0];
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
                    if (encoding != 2 && encoding != 4) throw new Exception("Formato PCM non supportato");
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
                    else { for (int k = 0; k < n; k++) buf[k] = b.getShort() / 32768f; }
                    int frames = n / ch;
                    if (frames > 0) out.frames(buf, frames);
                }
                done = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(o, false);
                if (p != null && duration > 0) {
                    float frac = Math.min(1f, info.presentationTimeUs / (float) duration);
                    if (frac - last >= 0.005f || done) { last = frac; if (!p.update(frac)) throw new Cancelled(); }
                }
            }
        } finally {
            if (codec != null) try { codec.stop(); } catch (Exception ignored) {}
            if (codec != null) codec.release();
            ex.release();
        }
    }

    /** WAV PCM 16 bit. */
    static final class WavSink implements Sink {
        final RandomAccessFile f;
        final int fs, ch;
        long bytes;
        byte[] tmp = new byte[0];

        WavSink(File file, int fs, int ch) throws Exception {
            this.fs = fs;
            this.ch = ch;
            f = new RandomAccessFile(file, "rw");
            f.setLength(0);
            f.write(new byte[44]);
        }

        public void write(short[] pcm, int samples) throws Exception {
            if (tmp.length < samples * 2) tmp = new byte[samples * 2];
            for (int i = 0; i < samples; i++) { tmp[2 * i] = (byte) pcm[i]; tmp[2 * i + 1] = (byte) (pcm[i] >> 8); }
            f.write(tmp, 0, samples * 2);
            bytes += samples * 2L;
        }

        public void close() throws Exception {
            ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            h.put("RIFF".getBytes("US-ASCII")).putInt((int) Math.min(0xffffffffL, 36 + bytes)).put("WAVE".getBytes("US-ASCII"));
            h.put("fmt ".getBytes("US-ASCII")).putInt(16).putShort((short) 1).putShort((short) ch).putInt(fs).putInt(fs * ch * 2).putShort((short) (ch * 2)).putShort((short) 16);
            h.put("data".getBytes("US-ASCII")).putInt((int) Math.min(0xffffffffL, bytes));
            f.seek(0);
            f.write(h.array());
            f.close();
        }
    }

    /** M4A con codificatore AAC-LC di sistema. */
    static final class AacSink implements Sink {
        final MediaCodec enc;
        final MediaMuxer mux;
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        final int fs, ch;
        int track = -1;
        long frames;
        boolean started;

        AacSink(File file, int fs, int ch, int bitrate) throws Exception {
            this.fs = fs;
            this.ch = ch;
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, fs, ch);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            mux = new MediaMuxer(file.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }

        public void write(short[] pcm, int samples) throws Exception {
            int pos = 0, guard = 0;
            while (pos < samples) {
                int i = enc.dequeueInputBuffer(10000);
                if (i < 0) { drain(false); if (++guard > 3000) throw new Exception("Codificatore AAC bloccato"); continue; }
                guard = 0;
                ByteBuffer b = enc.getInputBuffer(i);
                b.clear();
                b.order(ByteOrder.nativeOrder());
                int n = Math.min(samples - pos, b.remaining() / 2 / ch * ch);
                for (int k = 0; k < n; k++) b.putShort(pcm[pos + k]);
                enc.queueInputBuffer(i, 0, n * 2, frames * 1_000_000L / fs, 0);
                frames += n / ch;
                pos += n;
                drain(false);
            }
        }

        void drain(boolean end) throws Exception {
            int guard = 0;
            while (true) {
                int o = enc.dequeueOutputBuffer(info, end ? 10000 : 0);
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end) return;
                    if (++guard > 1000) throw new Exception("Chiusura AAC non riuscita");
                    continue;
                }
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(enc.getOutputFormat());
                    mux.start();
                    started = true;
                    continue;
                }
                if (o < 0) continue;
                ByteBuffer b = enc.getOutputBuffer(o);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && started && b != null) {
                    b.position(info.offset);
                    b.limit(info.offset + info.size);
                    mux.writeSampleData(track, b, info);
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                enc.releaseOutputBuffer(o, false);
                if (eos) return;
            }
        }

        public void close() throws Exception {
            try {
                int i, guard = 0;
                while ((i = enc.dequeueInputBuffer(10000)) < 0) { drain(false); if (++guard > 3000) throw new Exception("Codificatore AAC bloccato"); }
                enc.queueInputBuffer(i, 0, 0, frames * 1_000_000L / fs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                drain(true);
            } finally {
                try { enc.stop(); } catch (Exception ignored) {}
                enc.release();
                try { if (started) mux.stop(); } catch (Exception ignored) {}
                mux.release();
            }
        }
    }
}
