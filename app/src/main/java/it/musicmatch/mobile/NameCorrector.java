package it.musicmatch.mobile;

import android.content.Context;
import android.database.Cursor;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Correzione dei nomi per il lavoro a lotti, in ordine di affidabilità:
 * 1) confronto online (MusicBrainz) se eseguito, 2) brano simile della libreria del telefono
 *    (stesso nome senza spazi/accenti/punteggiatura, scritto meglio), 3) dizionario (NameFixer).
 * Ogni correzione si può escludere dalla revisione.
 */
public final class NameCorrector {

    public static final int TITLE = 0, ARTIST = 1, ALBUM = 2;
    public static final String SRC_DICT = "dizionario", SRC_LIB = "libreria", SRC_WEB = "online", SRC_CLEAN = "pulizia";

    public static final class Change {
        public final int kind;
        public final String from, to, source;
        Change(int kind, String from, String to, String source) { this.kind = kind; this.from = from; this.to = to; this.source = source; }
        public String key() { return kind + "|" + from; }
    }

    public volatile boolean split = true, accents = true, library = true, clean = true;
    private volatile NameFixer fixer;
    private volatile List<Map<String, String>> libIndex;
    private final Map<String, String> web = new HashMap<>();
    private final Set<String> rejected = new HashSet<>();
    private final Map<String, Change> cache = new HashMap<>();

    public boolean ready() { return fixer != null; }
    public boolean libraryReady() { return libIndex != null; }

    /** Carica i dizionari e l'indice della libreria (da chiamare fuori dal thread principale). */
    public void prepare(Context c) {
        if (fixer == null) {
            try {
                fixer = NameFixer.load(c.getAssets().open("nomi/parole_it.txt"), c.getAssets().open("nomi/parole_en.txt"), c.getAssets().open("nomi/accenti.txt"));
            } catch (Exception e) {
                android.util.Log.w("NameCorrector", "dizionari non caricati", e);
            }
        }
        if (libIndex == null) libIndex = buildLibraryIndex(c);
        synchronized (this) { cache.clear(); }
    }

    /** Indice della libreria: chiave senza spazi/accenti → la forma scritta meglio, per titolo, artista e album. */
    private static List<Map<String, String>> buildLibraryIndex(Context c) {
        List<Map<String, String>> idx = new ArrayList<>();
        for (int i = 0; i < 3; i++) idx.add(new HashMap<>());
        String[] cols = {MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM};
        try (Cursor cur = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                MediaStore.Audio.Media.IS_MUSIC + "!=0", null, null)) {
            while (cur != null && cur.moveToNext()) {
                for (int k = 0; k < 3; k++) {
                    String v = cur.getString(k);
                    if (v == null || v.trim().isEmpty() || v.startsWith("<unknown")) continue;
                    v = v.trim();
                    String key = SmartText.key(v);
                    if (key.length() < 4) continue;
                    String old = idx.get(k).get(key);
                    if (old == null || quality(v) > quality(old)) idx.get(k).put(key, v);
                }
            }
        } catch (Exception ignored) {
        }
        return idx;
    }

    /** Quanto è "scritto bene" un nome: spazi, accenti, apostrofi, maiuscole miste; male: tutto maiuscolo, trattini bassi. */
    static int quality(String v) {
        int q = 0;
        boolean lower = false, upper = false;
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            if (ch == ' ') q += 2;
            else if (ch == '\'' || ch == '’') q += 2;
            else if (ch == '_') q -= 4;
            else if ("àèéìòóùÀÈÉÌÒÓÙ".indexOf(ch) >= 0) q += 3;
            if (Character.isLowerCase(ch)) lower = true;
            if (Character.isUpperCase(ch)) upper = true;
        }
        if (lower && upper) q += 2;
        if (upper && !lower && v.length() > 3) q -= 3;
        return q;
    }

    /** Nome corretto (o lo stesso se non c'è nulla da correggere o la correzione è stata esclusa). */
    public String correct(String s, int kind) {
        if (s == null || s.trim().isEmpty()) return s == null ? "" : s;
        Change ch = change(s, kind);
        return ch == null || rejected(ch) ? s : ch.to;
    }

    /** La correzione proposta, anche se esclusa (serve alla revisione). */
    public Change change(String s, int kind) {
        String k = kind + "|" + s;
        synchronized (this) {
            if (cache.containsKey(k)) return cache.get(k);
        }
        Change ch = compute(s, kind);
        synchronized (this) { cache.put(k, ch); }
        return ch;
    }

    private Change compute(String s, int kind) {
        String w;
        synchronized (this) { w = web.get(kind + "|" + s); }
        if (w != null && !w.equals(s)) return new Change(kind, s, w, SRC_WEB);
        // prima si tolgono i riferimenti superflui, poi si confronta e si corregge il nome pulito
        String base = clean ? NameFixer.cleanRefs(s) : s;
        Change c = correctOnly(base, kind);
        if (c == null) return base.equals(s) ? null : new Change(kind, s, base, SRC_CLEAN);
        return new Change(kind, s, c.to, base.equals(s) ? c.source : SRC_CLEAN + " + " + c.source);
    }

    private Change correctOnly(String s, int kind) {
        List<Map<String, String>> idx = libIndex;
        if (library && idx != null) {
            String key = SmartText.key(s);
            String best = key.length() >= 4 ? idx.get(kind).get(key) : null;
            if (best != null && !best.equals(s) && quality(best) > quality(s)) return new Change(kind, s, best, SRC_LIB);
        }
        NameFixer f = fixer;
        if (f != null && (split || accents)) {
            String fixed = f.fix(s, split, accents, kind == ARTIST);
            if (!fixed.equals(s)) return new Change(kind, s, fixed, SRC_DICT);
        }
        return null;
    }

    public synchronized boolean rejected(Change c) { return rejected.contains(c.key()); }

    public synchronized void setRejected(Change c, boolean r) {
        if (r) rejected.add(c.key()); else rejected.remove(c.key());
    }

    public synchronized void putWeb(int kind, String from, String to) {
        web.put(kind + "|" + from, to);
        cache.remove(kind + "|" + from);
    }

    /** Dopo un cambio delle opzioni: si ricalcola tutto. */
    public synchronized void invalidate() { cache.clear(); }

    /** Nomi da verificare online: attaccati, tutto minuscolo/maiuscolo, trattini bassi, o già toccati dal dizionario. */
    public boolean suspicious(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() < 4) return false;
        if (t.indexOf('_') >= 0) return true;
        if (t.indexOf(' ') < 0 && t.length() >= 8) return true;
        if (t.equals(t.toLowerCase(Locale.ITALY)) || t.equals(t.toUpperCase(Locale.ITALY))) return true;
        Change c = change(t, TITLE);
        return c != null && c.source.contains(SRC_DICT);
    }

    /** Tutte le correzioni proposte per un insieme di nomi, senza ripetizioni. */
    public List<Change> changesFor(Iterable<String[]> namesWithKind) {
        Map<String, Change> out = new LinkedHashMap<>();
        for (String[] nk : namesWithKind) {
            Change c = change(nk[1], Integer.parseInt(nk[0]));
            if (c != null) out.put(c.key(), c);
        }
        return new ArrayList<>(out.values());
    }
}
