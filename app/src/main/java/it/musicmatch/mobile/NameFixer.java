package it.musicmatch.mobile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Correzione dei nomi (Java puro, senza Android):
 * - accenti scritti con l'apostrofo: perche' → perché, citta' → città, E' → È
 * - accenti mancanti: perche → perché, piu → più (solo dove la forma senza accento non è una parola valida)
 * - parole attaccate: LucioBattisti → Lucio Battisti, Laprimavolta → La prima volta, iloveyou → I love you
 * I dizionari (italiano e inglese, parole ordinate per frequenza) sono negli asset "nomi/".
 */
public final class NameFixer {

    private final Map<String, Integer> it, en;
    private final Map<String, String> accents;

    private static final Set<String> FUNC_IT = new HashSet<>(Arrays.asList((
            "il lo la gli le un una uno di del della dello dei degli delle al alla allo ai agli alle da dal dalla dai "
                    + "in nel nella nei con per su sul sulla tra fra che non mi ti si ci vi ne ma come se tu io lui lei noi voi "
                    + "mio mia tuo tua suo sua me te e o a i l d all dell nell sull dall coll quell quest").split(" ")));
    private static final Set<String> FUNC_EN = new HashSet<>(Arrays.asList((
            "the an of and to in on at for with my your you me is it we be by from this that our his her a i no not all "
                    + "so do up out").split(" ")));
    /** Parti che in italiano si uniscono con l'apostrofo alla parola seguente (dell'amore, l'estate). */
    private static final Set<String> ELIDE = new HashSet<>(Arrays.asList("l", "d", "all", "dell", "nell", "sull", "dall", "coll", "quell", "quest"));
    /** Forme con apostrofo corrette in italiano: non diventano accenti (un po', va', di'). */
    private static final Set<String> KEEP_APOS = new HashSet<>(Arrays.asList("po", "mo", "va", "da", "di", "fa", "sta", "be", "to", "ve", "ca", "pie", "fe"));

    private static final Pattern APOS_ACCENT = Pattern.compile("(?<![\\p{L}])(\\p{L}*[aeiouAEIOU])['’`´](?![\\p{L}])");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}+");
    private static final Pattern WORD_DIGITS = Pattern.compile("(?<=\\p{L}{3})(?=\\d{2,}(?!\\p{L}))");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    private NameFixer(Map<String, Integer> it, Map<String, Integer> en, Map<String, String> accents) {
        this.it = it;
        this.en = en;
        this.accents = accents;
    }

    public static NameFixer load(InputStream wordsIt, InputStream wordsEn, InputStream accentMap) throws IOException {
        Map<String, String> acc = new HashMap<>();
        try (BufferedReader r = reader(accentMap)) {
            String l;
            while ((l = r.readLine()) != null) {
                int sp = l.indexOf(' ');
                if (sp > 0) acc.put(l.substring(0, sp), l.substring(sp + 1).trim());
            }
        }
        return new NameFixer(ranks(wordsIt), ranks(wordsEn), acc);
    }

    private static BufferedReader reader(InputStream in) { return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }

    private static Map<String, Integer> ranks(InputStream in) throws IOException {
        Map<String, Integer> m = new HashMap<>(60000);
        try (BufferedReader r = reader(in)) {
            String l;
            int rank = 0;
            while ((l = r.readLine()) != null) {
                l = l.trim();
                if (!l.isEmpty()) m.putIfAbsent(l, ++rank);
            }
        }
        return m;
    }

    static String strip(String s) {
        return MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("");
    }

    public boolean known(String word) {
        String k = strip(word.toLowerCase(Locale.ROOT));
        return it.containsKey(k) || en.containsKey(k);
    }

    /**
     * Corregge un nome. properName = true per artisti: niente divisione col dizionario
     * (i cognomi non sono parole), solo maiuscole interne e accenti.
     */
    public String fix(String s, boolean split, boolean accentsOn, boolean properName) {
        if (s == null || s.isEmpty()) return s == null ? "" : s;
        String out = s;
        if (accentsOn) out = apostropheAccents(out);
        if (split) {
            out = camelSplit(out);
            out = WORD_DIGITS.matcher(out).replaceAll(" ");
            if (!properName) out = gluedSplit(out);
        }
        if (accentsOn) out = missingAccents(out);
        return out;
    }

    // ------------------------------------------------------------------ riferimenti superflui
    private static final String JUNK_WORDS =
            "\\d{2,4}\\s*k(?:bps|bit/s|bit)?\\b|kbps|vbr|cbr|v0|v2|mp3|flac|wav|m4a|aac|ogg|alac|ape|wma|lossless|hi-?res|"
            + "(?:16|24|32)\\s*-?\\s*bits?|\\d{2,3}(?:[.,]\\d)?\\s*khz|cd\\s*-?\\s*rip|vinyl\\s*-?\\s*rip|web\\s*-?\\s*(?:dl|rip)|\\brip\\b|torrent|"
            + "www\\.|https?://|\\.(?:com|net|org|it|info|ru|to)\\b|official|ufficiale|video\\s*clip|videoclip|music\\s*video|\\bvideo\\b|"
            + "\\baudio\\b|lyrics?|testo|visuali[sz]er|\\bhd\\b|\\bhq\\b|\\b[48]k\\b|1080p|720p|full\\s*album|album\\s*completo|"
            + "remaster(?:ed)?|rimasterizzat\\w*|free\\s*download|download|uploaded|ripped|\\bby\\s+\\w+\\s*$|vevo|topic|explicit";
    /** Gruppi tra parentesi che contengono solo informazioni tecniche o di provenienza. */
    private static final Pattern JUNK_GROUP = Pattern.compile("\\s*[\\(\\[\\{][^\\)\\]\\}]*?(?:" + JUNK_WORDS + ")[^\\)\\]\\}]*[\\)\\]\\}]", Pattern.CASE_INSENSITIVE);
    /** Code dopo un trattino o una barra: " - 320 kbps", " | Official Video", " - 2011 Remaster". */
    private static final Pattern JUNK_TAIL = Pattern.compile("\\s*[-_|~]+\\s*(?:(?:19|20)\\d{2}\\s*)?(?:" + JUNK_WORDS + ")(?:[^-|]*)$", Pattern.CASE_INSENSITIVE);
    /** Parole tecniche sciolte in fondo: "Album 320kbps", "Album MP3 FLAC". */
    private static final Pattern JUNK_END = Pattern.compile("(?:\\s+(?:\\d{2,4}\\s*kbps|\\d{3}k|mp3|flac|wav|m4a|aac|ogg|alac|lossless|hi-?res|24\\s*bit|16\\s*bit|cd\\s*rip|web|hq|hd))+\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern URLS = Pattern.compile("(?:https?://|www\\.)\\S+|\\S+\\.(?:com|net|org|info|ru|to)\\b|@\\w+", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMPTY_GROUP = Pattern.compile("\\s*[\\(\\[\\{]\\s*[\\)\\]\\}]");
    private static final Pattern SPACES = Pattern.compile("[_\\s]+");
    private static final Pattern EDGES = Pattern.compile("^[\\s\\-–|~.,;:]+|[\\s\\-–|~,;:]+$");

    /**
     * Toglie i riferimenti superflui (bitrate, formato, qualità, siti, "Official Video", "Remastered"…).
     * Non tocca anno, edizioni (Deluxe, Live) e numeri dei dischi (CD1), che distinguono davvero gli album.
     */
    public static String cleanRefs(String s) {
        if (s == null) return "";
        String out = s;
        for (int i = 0; i < 3; i++) {
            String before = out;
            out = JUNK_GROUP.matcher(out).replaceAll("");
            out = URLS.matcher(out).replaceAll(" ");
            out = JUNK_TAIL.matcher(out).replaceAll("");
            out = JUNK_END.matcher(out).replaceAll("");
            out = EMPTY_GROUP.matcher(out).replaceAll("");
            out = SPACES.matcher(out).replaceAll(" ").trim();
            out = EDGES.matcher(out).replaceAll("");
            if (out.equals(before)) break;
        }
        return out.isEmpty() ? s.trim() : out;
    }

    // ------------------------------------------------------------------ accenti
    private String apostropheAccents(String s) {
        Matcher m = APOS_ACCENT.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String w = m.group(1);
            String lower = w.toLowerCase(Locale.ITALY);
            String rep;
            if (KEEP_APOS.contains(lower)) rep = m.group(0);
            else rep = matchCase(w, accentedForm(lower));
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** perche → perché, citta → città, e → è (dalla mappa se c'è, altrimenti regole italiane). */
    private String accentedForm(String lower) {
        String a = accents.get(lower);
        if (a != null) return a;
        char last = lower.charAt(lower.length() - 1);
        String head = lower.substring(0, lower.length() - 1);
        char acc;
        switch (last) {
            case 'a': acc = 'à'; break;
            case 'i': acc = 'ì'; break;
            case 'o': acc = 'ò'; break;
            case 'u': acc = 'ù'; break;
            default:
                acc = lower.endsWith("che") || lower.equals("ne") || lower.equals("se") || (lower.endsWith("tre") && lower.length() > 3) ? 'é' : 'è';
        }
        return head + acc;
    }

    private String missingAccents(String s) {
        Matcher m = LETTERS.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String w = m.group();
            String rep = w;
            String lower = w.toLowerCase(Locale.ITALY);
            if (lower.equals(strip(lower))) {
                String a = accents.get(lower);
                // non toccare parole seguite da apostrofo (dell'…, po')
                boolean apos = m.end() < s.length() && "'’`´".indexOf(s.charAt(m.end())) >= 0;
                if (a != null && !apos) rep = matchCase(w, a);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Riporta su "a" le maiuscole di "model": TUTTO MAIUSCOLO, Iniziale o minuscolo. */
    static String matchCase(String model, String a) {
        if (model.length() > 1 && model.equals(model.toUpperCase(Locale.ITALY)) && !model.equals(model.toLowerCase(Locale.ITALY)))
            return a.toUpperCase(Locale.ITALY);
        if (Character.isUpperCase(model.charAt(0)))
            return a.substring(0, 1).toUpperCase(Locale.ITALY) + a.substring(1);
        return a;
    }

    // ------------------------------------------------------------------ parole attaccate
    /** LucioBattisti → Lucio Battisti; non divide McCartney, iPhone, sigle MAIUSCOLE. */
    static String camelSplit(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        int wordStart = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetter(c)) wordStart = i + 1;
            if (i > 0 && Character.isUpperCase(c) && Character.isLowerCase(s.charAt(i - 1))
                    && i + 1 < s.length() && Character.isLowerCase(s.charAt(i + 1))) {
                String left = s.substring(wordStart, i);
                if (left.length() >= 2 && !left.equals("Mc") && !left.equals("Mac")) {
                    b.append(' ');
                    wordStart = i;
                }
            }
            b.append(c);
        }
        return b.toString();
    }

    private String gluedSplit(String s) {
        Matcher m = LETTERS.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String w = m.group();
            // parola seguita da apostrofo (dell'…): non si tocca
            boolean apos = m.end() < s.length() && "'’`´".indexOf(s.charAt(m.end())) >= 0;
            String rep = apos ? w : splitWord(w);
            m.appendReplacement(sb, Matcher.quoteReplacement(rep == null ? w : rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** null se la parola va lasciata com'è. */
    String splitWord(String w) {
        if (w.length() < 7) return null;
        String low = w.toLowerCase(Locale.ROOT);
        String key = strip(low);
        if (key.length() != w.length() || it.containsKey(key) || en.containsKey(key)) return null;
        List<String> best = null;
        boolean bestIt = false;
        double bestCost = 0;
        for (int lang = 0; lang < 2; lang++) {
            Map<String, Integer> dict = lang == 0 ? it : en;
            Set<String> func = lang == 0 ? FUNC_IT : FUNC_EN;
            List<String> p = segment(key, dict, func, lang == 0);
            if (p == null || p.size() < 2) continue;
            if (p.get(p.size() - 1).length() < 2) continue;
            boolean hasFunc = false, allCommon = true;
            for (String x : p) {
                if (func.contains(x)) hasFunc = true;
                Integer r = dict.get(x);
                if (r == null || r > 3000) allCommon = false;
            }
            if (!hasFunc && !allCommon) continue;
            if (lang == 0 && !elisionOk(p)) continue;
            double cost = 0;
            for (String x : p) { Integer r = dict.get(x); cost += Math.log((r == null ? 50 : r) + 1); }
            // meno parti vince; a parità, la lingua in cui le parole sono più comuni
            if (best == null || p.size() < best.size() || (p.size() == best.size() && cost < bestCost)) {
                best = p;
                bestIt = lang == 0;
                bestCost = cost;
            }
        }
        if (best == null) return null;
        // ricompone sui caratteri originali (stessa lunghezza), con apostrofi per le elisioni
        StringBuilder b = new StringBuilder();
        int pos = 0;
        boolean upper = w.length() > 1 && w.equals(w.toUpperCase(Locale.ROOT));
        for (int i = 0; i < best.size(); i++) {
            String piece = w.substring(pos, pos + best.get(i).length());
            pos += piece.length();
            if (!upper) piece = i == 0 && Character.isUpperCase(w.charAt(0))
                    ? piece.substring(0, 1).toUpperCase(Locale.ROOT) + piece.substring(1).toLowerCase(Locale.ROOT)
                    : piece.toLowerCase(Locale.ROOT);
            if (!bestIt && piece.equalsIgnoreCase("i")) piece = "I";
            b.append(piece);
            if (i < best.size() - 1) b.append(bestIt && ELIDE.contains(best.get(i)) ? "'" : " ");
        }
        return b.toString();
    }

    private static boolean elisionOk(List<String> p) {
        for (int i = 0; i < p.size(); i++) {
            String x = p.get(i);
            boolean needsVowel = x.equals("l") || x.equals("d");
            if (!ELIDE.contains(x)) continue;
            boolean nextVowel = i + 1 < p.size() && "aeiouh".indexOf(p.get(i + 1).charAt(0)) >= 0;
            if (needsVowel && !nextVowel) return false;
            if (!needsVowel && !nextVowel && !(x.equals("all") || x.equals("quest") || x.equals("quell"))) return false;
        }
        return true;
    }

    /** Divisione col costo minimo (frequenza delle parole), solo con parole note. */
    private static List<String> segment(String t, Map<String, Integer> dict, Set<String> func, boolean italian) {
        int n = t.length();
        double[] best = new double[n + 1];
        int[] back = new int[n + 1];
        Arrays.fill(best, Double.MAX_VALUE);
        best[0] = 0;
        for (int j = 1; j <= n; j++) {
            for (int i = Math.max(0, j - 18); i < j; i++) {
                if (best[i] == Double.MAX_VALUE) continue;
                String w = t.substring(i, j);
                boolean f = func.contains(w);
                Integer r = dict.get(w);
                if (r == null && !(f && italian && ELIDE.contains(w))) continue;
                if (w.length() < 2 && !f) continue;
                if (!f && (w.length() < 3 || r > 8000)) continue;
                double c = best[i] + Math.log((r == null ? 50 : r) + 1) + 3;
                if (c < best[j]) { best[j] = c; back[j] = i; }
            }
        }
        if (best[n] == Double.MAX_VALUE) return null;
        List<String> out = new ArrayList<>();
        for (int j = n; j > 0; j = back[j]) out.add(0, t.substring(back[j], j));
        return out;
    }
}
