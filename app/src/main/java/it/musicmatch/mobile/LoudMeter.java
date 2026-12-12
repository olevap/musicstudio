package it.musicmatch.mobile;

import java.util.Arrays;

/**
 * Misura di loudness secondo ITU-R BS.1770-4 / EBU R128 (Java puro, senza Android).
 * Integrato con gate assoluto -70 LUFS e relativo -10 LU, LRA (EBU Tech 3342),
 * massimi momentaneo e breve termine, picco campione e picco reale con sovracampionamento 4x.
 */
public final class LoudMeter {

    /** Risultato di una misura. Valori in LUFS, dBFS, dBTP e LU. */
    public static final class Stats {
        public double integrated = -70, lra, maxMomentary = -70, maxShort = -70, truePeak = -120, samplePeak = -120;
        public int sampleRate, channels;
        public long frames, clipped;
        public float[] envelope = new float[0];
        /** Energie dei blocchi da 400 ms (passo 100 ms): servono al loudness integrato di un album intero. */
        public float[] blocks = new float[0];

        static final int CACHE_VERSION = 1;

        /** Salva la misura (cache su file: riaprire un album non richiede una nuova analisi). */
        public void write(java.io.DataOutput o) throws java.io.IOException {
            o.writeInt(CACHE_VERSION);
            o.writeDouble(integrated); o.writeDouble(lra); o.writeDouble(maxMomentary); o.writeDouble(maxShort);
            o.writeDouble(truePeak); o.writeDouble(samplePeak);
            o.writeInt(sampleRate); o.writeInt(channels); o.writeLong(frames); o.writeLong(clipped);
            o.writeInt(envelope.length); for (float v : envelope) o.writeFloat(v);
            o.writeInt(blocks.length); for (float v : blocks) o.writeFloat(v);
        }

        public static Stats read(java.io.DataInput in) throws java.io.IOException {
            if (in.readInt() != CACHE_VERSION) throw new java.io.IOException("Versione cache diversa");
            Stats s = new Stats();
            s.integrated = in.readDouble(); s.lra = in.readDouble(); s.maxMomentary = in.readDouble(); s.maxShort = in.readDouble();
            s.truePeak = in.readDouble(); s.samplePeak = in.readDouble();
            s.sampleRate = in.readInt(); s.channels = in.readInt(); s.frames = in.readLong(); s.clipped = in.readLong();
            int n = in.readInt(); if (n < 0 || n > 100_000) throw new java.io.IOException("Cache danneggiata");
            s.envelope = new float[n]; for (int i = 0; i < n; i++) s.envelope[i] = in.readFloat();
            n = in.readInt(); if (n < 0 || n > 10_000_000) throw new java.io.IOException("Cache danneggiata");
            s.blocks = new float[n]; for (int i = 0; i < n; i++) s.blocks[i] = in.readFloat();
            return s;
        }

        public double seconds() { return sampleRate == 0 ? 0 : frames / (double) sampleRate; }
        public boolean silent() { return integrated <= -69.9; }
    }

    static final int TAPS = 12, PHASES = 4;
    static final double[][] TP = new double[PHASES][TAPS];

    static {
        for (int p = 1; p < PHASES; p++)
            for (int i = 0; i < TAPS; i++) {
                double t = i - (TAPS / 2 - 1) - p / (double) PHASES;
                double sinc = Math.abs(t) < 1e-9 ? 1 : Math.sin(Math.PI * t) / (Math.PI * t);
                double w = 0.5 * (1 + Math.cos(Math.PI * t / (TAPS / 2 + .5)));
                TP[p][i] = sinc * w;
            }
    }

    final int fs, ch, subLen;
    final double[] weight;
    // filtri K: due biquad in cascata per canale (forma diretta II trasposta)
    final double a1, a2, b0, b1, b2, c1, c2, d0, d1, d2;
    final double[] s1, s2, r1, r2;
    double subSum, peak, truePk;
    int subCount;
    float subPeak;
    long frames, clipped;
    double[] subs = new double[256];
    float[] peaks = new float[256];
    int nSubs;
    final double[][] hist;
    int hpos;

    public LoudMeter(int sampleRate, int channels) {
        fs = sampleRate;
        ch = channels;
        subLen = Math.max(1, Math.round(sampleRate / 10f));
        weight = new double[ch];
        Arrays.fill(weight, 1);
        if (ch == 6) { weight[3] = 0; weight[4] = 1.41; weight[5] = 1.41; }
        // stadio 1: filtro shelving (pre-filtro della testa)
        double f0 = 1681.974450955533, g = 3.999843853973347, q = 0.7071752369554196;
        double k = Math.tan(Math.PI * f0 / fs), vh = Math.pow(10, g / 20), vb = Math.pow(vh, 0.4996667741545416);
        double a0 = 1 + k / q + k * k;
        b0 = (vh + vb * k / q + k * k) / a0;
        b1 = 2 * (k * k - vh) / a0;
        b2 = (vh - vb * k / q + k * k) / a0;
        a1 = 2 * (k * k - 1) / a0;
        a2 = (1 - k / q + k * k) / a0;
        // stadio 2: passa-alto RLB
        f0 = 38.13547087602444;
        q = 0.5003270373238773;
        k = Math.tan(Math.PI * f0 / fs);
        double e0 = 1 + k / q + k * k;
        d0 = 1; d1 = -2; d2 = 1;
        c1 = 2 * (k * k - 1) / e0;
        c2 = (1 - k / q + k * k) / e0;
        s1 = new double[ch]; s2 = new double[ch]; r1 = new double[ch]; r2 = new double[ch];
        hist = new double[ch][TAPS * 2];
    }

    /** Aggiunge campioni float interlacciati (-1..1). */
    public void push(float[] x, int n) {
        for (int f = 0; f < n; f++) {
            double e = 0;
            int base = f * ch;
            for (int c = 0; c < ch; c++) {
                double v = x[base + c];
                double av = Math.abs(v);
                if (av > peak) peak = av;
                if (av > subPeak) subPeak = (float) av;
                if (av >= 1.0) clipped++;
                // picco reale: storia circolare raddoppiata
                double[] hh = hist[c];
                hh[hpos] = v;
                hh[hpos + TAPS] = v;
                if (av * 1.0 > truePk) truePk = av;
                int start = hpos + 1;
                for (int p = 1; p < PHASES; p++) {
                    double[] t = TP[p];
                    double y = 0;
                    for (int i = 0; i < TAPS; i++) y += hh[start + i] * t[i];
                    y = Math.abs(y);
                    if (y > truePk) truePk = y;
                }
                // filtri K
                double y1 = b0 * v + s1[c];
                s1[c] = b1 * v - a1 * y1 + s2[c];
                s2[c] = b2 * v - a2 * y1;
                double y2 = d0 * y1 + r1[c];
                r1[c] = d1 * y1 - c1 * y2 + r2[c];
                r2[c] = d2 * y1 - c2 * y2;
                e += weight[c] * y2 * y2;
            }
            hpos = (hpos + 1) % TAPS;
            subSum += e;
            frames++;
            if (++subCount == subLen) closeSub();
        }
    }

    void closeSub() {
        if (nSubs == subs.length) { subs = Arrays.copyOf(subs, nSubs * 2); peaks = Arrays.copyOf(peaks, nSubs * 2); }
        subs[nSubs] = subSum / subLen;
        peaks[nSubs++] = subPeak;
        subSum = 0;
        subCount = 0;
        subPeak = 0;
    }

    /**
     * Loudness integrato di più brani come se fossero un unico programma (EBU R128 "album"):
     * gate assoluto -70 LUFS e relativo -10 LU calcolati su tutti i blocchi insieme.
     */
    public static double integrated(java.util.List<float[]> blockSets) {
        double sum = 0;
        long count = 0;
        for (float[] b : blockSets) for (float z : b) if (lufs(z) > -70) { sum += z; count++; }
        if (count == 0) return -70;
        double rel = lufs(sum / count) - 10, sum2 = 0;
        long count2 = 0;
        for (float[] b : blockSets) for (float z : b) { double l = lufs(z); if (l > -70 && l > rel) { sum2 += z; count2++; } }
        return count2 == 0 ? -70 : Math.max(-70, lufs(sum2 / count2));
    }

    static double lufs(double ms) { return ms <= 0 ? -200 : -0.691 + 10 * Math.log10(ms); }

    /** Conclude la misura. bins = numero di colonne dell'inviluppo per la forma d'onda. */
    public Stats finish(int bins) {
        if (subCount > subLen / 2) { subSum *= subLen / (double) subCount; closeSub(); }
        Stats s = new Stats();
        s.sampleRate = fs;
        s.channels = ch;
        s.frames = frames;
        s.clipped = clipped;
        s.samplePeak = peak > 0 ? 20 * Math.log10(peak) : -120;
        s.truePeak = truePk > 0 ? 20 * Math.log10(truePk) : -120;
        // blocchi da 400 ms con sovrapposizione 75% = 4 sottoblocchi da 100 ms
        int nb = Math.max(0, nSubs - 3);
        double[] blocks = new double[nb];
        for (int j = 0; j < nb; j++) blocks[j] = (subs[j] + subs[j + 1] + subs[j + 2] + subs[j + 3]) / 4;
        s.blocks = new float[nb];
        for (int j = 0; j < nb; j++) s.blocks[j] = (float) blocks[j];
        double sum = 0;
        int count = 0;
        for (double z : blocks) {
            double l = lufs(z);
            if (l > s.maxMomentary) s.maxMomentary = l;
            if (l > -70) { sum += z; count++; }
        }
        if (count > 0) {
            double rel = lufs(sum / count) - 10;
            double sum2 = 0;
            int count2 = 0;
            for (double z : blocks) { double l = lufs(z); if (l > -70 && l > rel) { sum2 += z; count2++; } }
            if (count2 > 0) s.integrated = Math.max(-70, lufs(sum2 / count2));
        }
        // breve termine: finestre di 3 s (30 sottoblocchi), passo 100 ms
        int ns = Math.max(0, nSubs - 29);
        double[] shorts = new double[ns];
        double run = 0;
        for (int j = 0; j < nSubs; j++) {
            run += subs[j];
            if (j >= 30) run -= subs[j - 30];
            if (j >= 29) shorts[j - 29] = Math.max(0, run) / 30;
        }
        double ssum = 0;
        int sc = 0;
        for (double z : shorts) {
            double l = lufs(z);
            if (l > s.maxShort) s.maxShort = l;
            if (l > -70) { ssum += z; sc++; }
        }
        if (sc > 0) {
            double rel = lufs(ssum / sc) - 20;
            double[] gated = new double[sc];
            int gc = 0;
            for (double z : shorts) { double l = lufs(z); if (l > -70 && l > rel) gated[gc++] = l; }
            if (gc > 1) {
                Arrays.sort(gated, 0, gc);
                double lo = gated[(int) Math.round((gc - 1) * 0.10)], hi = gated[(int) Math.round((gc - 1) * 0.95)];
                s.lra = Math.max(0, hi - lo);
            }
        }
        // inviluppo per la forma d'onda
        s.envelope = new float[nSubs == 0 ? 0 : Math.min(bins, nSubs)];
        for (int b = 0; b < s.envelope.length; b++) {
            int from = (int) ((long) b * nSubs / s.envelope.length), to = (int) ((long) (b + 1) * nSubs / s.envelope.length);
            float m = 0;
            for (int j = from; j < Math.max(to, from + 1); j++) m = Math.max(m, peaks[j]);
            s.envelope[b] = m;
        }
        return s;
    }

    /**
     * Limitatore a look-ahead con guadagno comune a tutti i canali.
     * Uscita ritardata di "look" frame; chiamare flush() alla fine.
     */
    public static final class Limiter {
        final int ch, look, size;
        final float ceiling;
        final float[] ring;
        final float[] dqVal;
        final long[] dqIdx;
        int head, tail;
        long in, out;
        double env = 1;
        final double att, rel;

        public Limiter(int sampleRate, int channels, float ceilingLinear, float lookMs, float releaseMs) {
            ch = channels;
            look = Math.max(1, Math.round(sampleRate * lookMs / 1000f));
            size = look + 1;
            ceiling = ceilingLinear;
            ring = new float[size * ch];
            dqVal = new float[size + 1];
            dqIdx = new long[size + 1];
            att = 1 - Math.exp(-5.0 / look);
            rel = 1 - Math.exp(-1.0 / (sampleRate * releaseMs / 1000.0));
        }

        int cap() { return dqVal.length; }

        void pushGain(long idx, float g) {
            while (head != tail) {
                int last = (tail - 1 + cap()) % cap();
                if (dqVal[last] >= g) tail = last; else break;
            }
            dqVal[tail] = g;
            dqIdx[tail] = idx;
            tail = (tail + 1) % cap();
        }

        /** Elabora n frame da x e scrive in y; restituisce i frame scritti (y deve avere spazio per n frame). */
        public int process(float[] x, int n, float[] y) {
            int written = 0;
            for (int f = 0; f < n; f++) {
                float m = 0;
                int slot = (int) (in % size) * ch;
                for (int c = 0; c < ch; c++) {
                    float v = x[f * ch + c];
                    ring[slot + c] = v;
                    float a = Math.abs(v);
                    if (a > m) m = a;
                }
                pushGain(in, m > ceiling ? ceiling / m : 1f);
                in++;
                if (in > look) written += emit(y, written);
            }
            return written;
        }

        int emit(float[] y, int at) {
            long idx = out;
            while (dqIdx[head] < idx) head = (head + 1) % cap();
            double target = dqVal[head];
            env += (target - env) * (target < env ? att : rel);
            float g = (float) env;
            int slot = (int) (idx % size) * ch;
            for (int c = 0; c < ch; c++) {
                float v = ring[slot + c] * g;
                if (v > ceiling) v = ceiling; else if (v < -ceiling) v = -ceiling;
                y[(at) * ch + c] = v;
            }
            out++;
            return 1;
        }

        /** Svuota il ritardo: scrive al massimo look frame in y. */
        public int flush(float[] y) {
            int written = 0;
            long end = in;
            while (out < end) {
                pushGain(in, 1f);
                int slot = (int) (in % size) * ch;
                for (int c = 0; c < ch; c++) ring[slot + c] = 0;
                in++;
                written += emit(y, written);
            }
            return written;
        }

        public int latency() { return look; }
    }
    /** Esaltatore: filtro shelving alto (RBJ, pendenza 1), per canale. */
    public static final class Shelf {
        final int ch;
        final double b0, b1, b2, a1, a2;
        final double[] z1, z2;

        public Shelf(int sampleRate, int channels, double freq, double gainDb) {
            ch = channels;
            double f0 = Math.min(freq, sampleRate * 0.4);
            double a = Math.pow(10, gainDb / 40), w = 2 * Math.PI * f0 / sampleRate, cs = Math.cos(w);
            double alpha = Math.sin(w) / 2 * Math.sqrt(2), sq = 2 * Math.sqrt(a) * alpha;
            double a0 = (a + 1) - (a - 1) * cs + sq;
            b0 = a * ((a + 1) + (a - 1) * cs + sq) / a0;
            b1 = -2 * a * ((a - 1) + (a + 1) * cs) / a0;
            b2 = a * ((a + 1) + (a - 1) * cs - sq) / a0;
            a1 = 2 * ((a - 1) - (a + 1) * cs) / a0;
            a2 = ((a + 1) - (a - 1) * cs - sq) / a0;
            z1 = new double[ch];
            z2 = new double[ch];
        }

        public void process(float[] x, int n) {
            for (int f = 0; f < n; f++)
                for (int c = 0; c < ch; c++) {
                    int i = f * ch + c;
                    double v = x[i], y = b0 * v + z1[c];
                    z1[c] = b1 * v - a1 * y + z2[c];
                    z2[c] = b2 * v - a2 * y;
                    x[i] = (float) y;
                }
        }
    }
}
