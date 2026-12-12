package it.musicmatch.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Servizi online facoltativi (2.6), usati solo quando l'utente li chiede:
 * - MusicBrainz + Cover Art Archive: titolo, artista, album, anno e copertina (nessuna chiave richiesta);
 * - Spotify oEmbed: titolo di un brano da un link condiviso.
 * Rispetta le regole di MusicBrainz: User-Agent identificabile e al massimo una richiesta al secondo.
 */
final class OnlineTags {
    private OnlineTags() {}

    static final String USER_AGENT = "MusicStudio/" + MainActivity.VERSION + " ( https://github.com/olevap/musicstudio )";
    private static final int MAX_COVER = 8 * 1024 * 1024;
    private static long lastMusicBrainz;

    static final class Result {
        String title = "", artist = "", album = "", year = "";
        byte[] cover;
        String coverMime;
        int score;
    }

    /** Cerca la registrazione più somigliante; null se non trova niente di affidabile. */
    static Result lookup(String artist, String title) throws Exception {
        String a = artist == null ? "" : artist.trim(), t = title == null ? "" : title.trim();
        if (t.isEmpty()) throw new Exception("Serve almeno il titolo");
        String query = "recording:\"" + escape(t) + "\"" + (a.isEmpty() ? "" : " AND artist:\"" + escape(a) + "\"");
        JSONObject root = new JSONObject(get("https://musicbrainz.org/ws/2/recording/?fmt=json&limit=8&query="
                + URLEncoder.encode(query, "UTF-8"), true));
        JSONArray recs = root.optJSONArray("recordings");
        if (recs == null || recs.length() == 0) return null;

        Result best = null;
        double bestScore = 0;
        String bestRelease = null, bestGroup = null;
        for (int i = 0; i < recs.length(); i++) {
            JSONObject r = recs.getJSONObject(i);
            String rt = r.optString("title");
            String ra = credit(r.optJSONArray("artist-credit"));
            // punteggio MusicBrainz (0-100) + somiglianza effettiva di titolo e artista
            double s = r.optInt("score") / 100.0 + 2 * SmartText.similarity(rt, t) + (a.isEmpty() ? 0 : SmartText.similarity(ra, a));
            if (s <= bestScore) continue;
            JSONObject rel = pickRelease(r.optJSONArray("releases"));
            Result res = new Result();
            res.title = rt;
            res.artist = ra;
            res.score = r.optInt("score");
            String release = null, group = null;
            if (rel != null) {
                res.album = rel.optString("title");
                String date = rel.optString("date");
                if (date.length() >= 4) res.year = date.substring(0, 4);
                release = rel.optString("id", null);
                JSONObject rg = rel.optJSONObject("release-group");
                if (rg != null) group = rg.optString("id", null);
            }
            best = res; bestScore = s; bestRelease = release; bestGroup = group;
        }
        if (best == null || SmartText.similarity(best.title, t) < 0.5) return null; // risultato troppo diverso
        byte[] img = null;
        if (bestRelease != null) img = cover("https://coverartarchive.org/release/" + bestRelease + "/front-500");
        if (img == null && bestGroup != null) img = cover("https://coverartarchive.org/release-group/" + bestGroup + "/front-500");
        if (img != null) {
            best.cover = img;
            best.coverMime = img.length > 3 && (img[0] & 0xff) == 0x89 && img[1] == 'P' ? "image/png" : "image/jpeg";
        }
        return best;
    }

    /** Preferisce le uscite ufficiali di tipo album, poi le altre ufficiali, poi la prima. */
    private static JSONObject pickRelease(JSONArray releases) {
        if (releases == null || releases.length() == 0) return null;
        JSONObject official = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject r = releases.optJSONObject(i);
            if (r == null || !"Official".equals(r.optString("status"))) continue;
            JSONObject rg = r.optJSONObject("release-group");
            if (rg != null && "Album".equals(rg.optString("primary-type"))) return r;
            if (official == null) official = r;
        }
        return official != null ? official : releases.optJSONObject(0);
    }

    private static String credit(JSONArray credits) {
        if (credits == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < credits.length(); i++) {
            JSONObject c = credits.optJSONObject(i);
            if (c == null) continue;
            b.append(c.optString("name")).append(c.optString("joinphrase"));
        }
        return b.toString().trim();
    }

    /** Caratteri speciali della sintassi di ricerca Lucene usata da MusicBrainz. */
    static String escape(String s) {
        return s.replaceAll("([+\\-&|!(){}\\[\\]^\"~*?:\\\\/])", "\\\\$1");
    }

    // ---------- Spotify ----------
    private static final Pattern SPOTIFY_TRACK = Pattern.compile(
            "(?:spotify:track:|open\\.spotify\\.com/(?:intl-[a-z]{2}/)?track/)([A-Za-z0-9]{22})");

    /** Id del brano in un link o URI Spotify condiviso, null se il testo non ne contiene. */
    static String spotifyTrackId(String text) {
        if (text == null) return null;
        Matcher m = SPOTIFY_TRACK.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** Titolo del brano Spotify (oEmbed pubblico, senza account). */
    static String spotifyTitle(String trackId) throws Exception {
        String page = "https://open.spotify.com/track/" + trackId;
        JSONObject o = new JSONObject(get("https://open.spotify.com/oembed?url=" + URLEncoder.encode(page, "UTF-8"), false));
        return o.optString("title", "").trim();
    }

    // ---------- rete ----------
    private static String get(String url, boolean musicBrainz) throws Exception {
        if (musicBrainz) {
            synchronized (OnlineTags.class) {
                long wait = lastMusicBrainz + 1100 - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                lastMusicBrainz = System.currentTimeMillis();
            }
        }
        HttpURLConnection c = open(url);
        try {
            int code = c.getResponseCode();
            if (code == 503) throw new Exception("Servizio occupato, riprova fra qualche secondo");
            if (code != 200) throw new Exception("Risposta " + code + " dal servizio");
            try (InputStream in = c.getInputStream()) {
                return new String(read(in, 2 * 1024 * 1024), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    private static byte[] cover(String url) {
        try {
            HttpURLConnection c = open(url);
            try {
                if (c.getResponseCode() != 200) return null;
                try (InputStream in = c.getInputStream()) { return read(in, MAX_COVER); }
            } finally {
                c.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", USER_AGENT);
        c.setRequestProperty("Accept", "application/json");
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(true); // Cover Art Archive reindirizza ad archive.org
        return c;
    }

    private static byte[] read(InputStream in, int max) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (b.size() + n > max) throw new Exception("Risposta troppo grande");
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }
}
