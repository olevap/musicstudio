package it.musicmatch.mobile;

/**
 * Librerie native (FFmpeg, LAME, libFLAC, TagLib, Chromaprint).
 * Se non si caricano, tutto il resto dell'app usa i metodi Java/Android di riserva.
 */
public final class NativeLib {

    public static final boolean LOADED;
    public static final String ERROR;

    static {
        boolean ok;
        String err = null;
        try {
            System.loadLibrary("msnative");
            ok = true;
        } catch (Throwable t) {
            ok = false;
            err = t.getMessage();
        }
        LOADED = ok;
        ERROR = err;
    }

    /** Riceve il PCM decodificato: float interlacciati. Restituire false per interrompere. */
    public interface PcmSink {
        boolean format(int sampleRate, int channels, long durationMs);
        boolean pcm(float[] data, int frames);
    }

    /** Decodifica dal descrittore; null se tutto ok, altrimenti il motivo (anche "annullato"). maxSeconds 0 = tutto. */
    public static native String decode(int fd, PcmSink sink, int maxSeconds);

    public static native long mp3Open(int rate, int channels, int kbps);
    public static native byte[] mp3Encode(long h, float[] pcm, int frames);
    public static native byte[] mp3Flush(long h);
    public static native byte[] mp3Tag(long h);
    public static native void mp3Close(long h);

    public static native long flacOpen(String path, int rate, int channels, int bits);
    public static native boolean flacWrite(long h, int[] samples, int frames);
    public static native boolean flacClose(long h);

    public static native long fpStart(int rate, int channels);
    public static native boolean fpFeed(long h, short[] data, int samples);
    public static native String fpFinish(long h);

    /** 0 titolo, 1 artista, 2 album, 3 artista album, 4 anno, 5 traccia, 6 totale, 7 commento. */
    public static native String[] tagRead(int fd, String name);
    public static native boolean tagWrite(int fd, String name, String[] fields, byte[] cover, String coverMime);

    public static native String versions();

    public static String describe() {
        if (!LOADED) return "Librerie native non disponibili (" + ERROR + "): uso i metodi di Android";
        try { return versions(); } catch (Throwable t) { return "Librerie native caricate"; }
    }
}
