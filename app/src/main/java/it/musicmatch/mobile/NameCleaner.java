package it.musicmatch.mobile;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pulizia "aggressiva" dei nomi dei brani (2.6, dall'idea AggressiveRenamer della Mastering Suite).
 * Toglie link, scritte come (Official Video), [320 kbps], numeri di traccia iniziali e caratteri vietati,
 * sistema spazi e trattini e, a richiesta, mette le iniziali maiuscole. Java puro, verificato in tests/.
 */
final class NameCleaner {
    private NameCleaner() {}

    private static final String JUNK = "official|ufficiale|video|videoclip|audio|lyrics?|testo|visuali[sz]er|hd|hq|4k|8k|"
            + "\\d{2,3}\\s*kbps|mp3|flac|wav|m4a|free\\s*download|download|rip|remaster(ed)?\\s*\\d{0,4}|topic|vevo|www\\.|https?://";
    /** Parentesi che contengono una parola "spazzatura": (Official Video), [HD], {lyrics}… */
    private static final Pattern JUNK_BRACKETS = Pattern.compile(
            "\\s*[(\\[{][^)\\]}]*?\\b(?:" + JUNK + ")[^)\\]}]*[)\\]}]", Pattern.CASE_INSENSITIVE);
    /** Coda spazzatura dopo un separatore: " - Official Video", " | Lyrics" */
    private static final Pattern TRAILING_JUNK = Pattern.compile(
            "\\s*[-_|]+\\s*(?:official\\s*(?:music\\s*)?(?:video|audio)|lyrics?(?:\\s*video)?|testo|hd|hq|4k|\\d{2,3}\\s*kbps|topic|vevo)\\s*$",
            Pattern.CASE_INSENSITIVE);
    /** Bitrate sparsi nel nome: "320kbps", "128 kbps" */
    private static final Pattern BITRATE = Pattern.compile("\\b\\d{2,3}\\s*kbps\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL = Pattern.compile("(?:https?://|www\\.)\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern ILLEGAL = Pattern.compile("[\\\\/:*?\"<>|]");
    private static final Pattern SPACES = Pattern.compile("[_\\s]+");
    private static final Pattern TRACK_NUMBER = Pattern.compile("^(?:\\d{1,3}\\s*[-._)]\\s*|0\\d\\s+)(?=\\D)"); // "03 - ", "3. ", "07 " ma non "99 Luftballons"
    private static final Pattern EDGES = Pattern.compile("^[-.\\s]+|[-.\\s]+$");
    private static final Pattern DASH = Pattern.compile("\\s*[-–—]\\s+|\\s+[-–—]\\s*");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("\\s*[(\\[{]\\s*[)\\]}]");
    private static final Pattern AUDIO_EXT = Pattern.compile("(?i)\\.(mp3|wav|flac|m4a|ogg|opus|aac|wma)$");

    /** Parole che in italiano e inglese restano minuscole nel Title Case (tranne all'inizio). */
    private static final java.util.Set<String> SMALL = new java.util.HashSet<>(java.util.Arrays.asList(
            "di", "a", "da", "in", "con", "su", "per", "tra", "fra", "e", "o", "il", "lo", "la", "i", "gli", "le",
            "un", "uno", "una", "del", "della", "dei", "delle", "al", "alla", "nel", "nella", "of", "the", "and", "or",
            "to", "on", "at", "for", "feat.", "ft.", "vs.", "è", "ed", "ad", "od"));

    /** Pulisce un nome; l'estensione audio, se c'è, viene conservata in minuscolo. */
    static String clean(String raw, boolean titleCase) {
        if (raw == null) return "";
        String body = raw, ext = "";
        java.util.regex.Matcher m = AUDIO_EXT.matcher(raw);
        if (m.find()) { ext = m.group().toLowerCase(Locale.ROOT); body = raw.substring(0, m.start()); }
        String s = Normalizer.normalize(body, Normalizer.Form.NFC);
        s = URL.matcher(s).replaceAll(" ");
        for (int i = 0; i < 3; i++) s = JUNK_BRACKETS.matcher(s).replaceAll(""); // anche parentesi annidate ripetute
        s = EMPTY_BRACKETS.matcher(s).replaceAll("");
        s = SPACES.matcher(BITRATE.matcher(SPACES.matcher(s).replaceAll(" ")).replaceAll(" ")).replaceAll(" ").trim();
        String prev;
        do { prev = s; s = TRAILING_JUNK.matcher(s).replaceAll("").trim(); } while (!s.equals(prev)); // prima di togliere "|"
        s = SPACES.matcher(ILLEGAL.matcher(s).replaceAll(" ")).replaceAll(" ").trim();
        s = TRACK_NUMBER.matcher(s).replaceFirst("");
        s = DASH.matcher(s).replaceAll(" - ");
        s = EDGES.matcher(s).replaceAll("");
        if (titleCase) s = titleCase(s);
        return s.isEmpty() ? "" : s + ext;
    }

    /** "artista - titolo" → {artista, titolo}; senza trattino → {"", nome}. */
    static String[] split(String cleaned) {
        String base = AUDIO_EXT.matcher(cleaned).replaceFirst("");
        int i = base.indexOf(" - ");
        if (i <= 0) return new String[]{"", base.trim()};
        return new String[]{base.substring(0, i).trim(), base.substring(i + 3).trim()};
    }

    /** Iniziali maiuscole "intelligenti": sigle (AC/DC, U2, DJ) e parole brevi restano come sono. */
    static String titleCase(String s) {
        String[] words = s.split(" ");
        StringBuilder b = new StringBuilder(s.length());
        boolean start = true;
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            String lower = w.toLowerCase(Locale.ITALIAN);
            boolean acronym = w.length() <= 4 && w.equals(w.toUpperCase(Locale.ROOT)) && w.chars().anyMatch(Character::isLetter)
                    && !w.equals(w.toLowerCase(Locale.ROOT));
            if (w.equals("-")) { b.append('-'); start = true; continue; }
            if (acronym || w.chars().anyMatch(Character::isDigit) && w.equals(w.toUpperCase(Locale.ROOT))) b.append(w);
            else if (!start && SMALL.contains(lower)) b.append(lower);
            else b.append(capitalize(lower));
            start = w.endsWith("(") || w.endsWith(":");
        }
        return b.toString();
    }

    /** Maiuscola dopo l'apostrofo e dopo la parentesi: l'amore → L'Amore, (live) → (Live). */
    private static String capitalize(String w) {
        StringBuilder b = new StringBuilder(w);
        boolean up = true;
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            if (Character.isLetter(c)) {
                if (up) b.setCharAt(i, Character.toTitleCase(c));
                up = false;
            } else if (c == '\'' || c == '’' || c == '(' || c == '[' || c == '-' || c == '"') {
                up = c != '-' || i + 1 < b.length() && Character.isLetter(b.charAt(i + 1));
                if (c == '\'' || c == '’') up = i <= 2; // solo dopo articoli elisi brevi (l', d', un')
            }
        }
        return b.toString();
    }
}
