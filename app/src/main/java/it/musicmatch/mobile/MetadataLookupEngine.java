package it.musicmatch.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Ricerca automatica metadati ufficiali e copertine ad alta risoluzione
 * tramite MusicBrainz + Cover Art Archive (zero API key richieste).
 */
public final class MetadataLookupEngine {

    public static final class LookupResult {
        public final String artist;
        public final String title;
        public final String album;
        public final String releaseMbid;
        public final byte[] coverBytes;

        public LookupResult(String artist, String title, String album, String releaseMbid, byte[] coverBytes) {
            this.artist = artist;
            this.title = title;
            this.album = album;
            this.releaseMbid = releaseMbid;
            this.coverBytes = coverBytes;
        }
    }

    public static LookupResult searchAndFetchCover(String artistQuery, String titleQuery) throws Exception {
        String cleanA = AggressiveRenamer.sanitizeAggressive(artistQuery, false);
        String cleanT = AggressiveRenamer.sanitizeAggressive(titleQuery, false);

        if (cleanA.isEmpty() && cleanT.isEmpty()) {
            throw new Exception("Inserisci almeno un titolo o un artista per la ricerca");
        }

        StringBuilder q = new StringBuilder();
        if (!cleanT.isEmpty()) {
            q.append("recording:\"").append(cleanT).append("\"");
        }
        if (!cleanA.isEmpty()) {
            if (q.length() > 0) q.append(" AND ");
            q.append("artist:\"").append(cleanA).append("\"");
        }

        String encodedQuery = URLEncoder.encode(q.toString(), StandardCharsets.UTF_8.name());
        String apiUrl = "https://musicbrainz.org/ws/2/recording/?query=" + encodedQuery + "&fmt=json&limit=1";

        HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
        conn.setRequestProperty("User-Agent", "MusicStudioAndroid/" + BuildInfo.VERSION + " (contact@musicmatch.it)");
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(5000);

        if (conn.getResponseCode() != 200) {
            throw new Exception("MusicBrainz non raggiungibile (" + conn.getResponseCode() + ")");
        }

        String body = readText(conn);
        conn.disconnect();

        JSONObject root = new JSONObject(body);
        JSONArray recordings = root.optJSONArray("recordings");
        if (recordings == null || recordings.length() == 0) {
            throw new Exception("Nessuna corrispondenza trovata su MusicBrainz");
        }

        JSONObject rec = recordings.getJSONObject(0);
        String foundTitle = rec.optString("title", cleanT);
        String foundArtist = cleanA;
        if (rec.has("artist-credit") && rec.getJSONArray("artist-credit").length() > 0) {
            foundArtist = rec.getJSONArray("artist-credit").getJSONObject(0).optString("name", cleanA);
        }

        String foundAlbum = "";
        String releaseId = "";
        if (rec.has("releases") && rec.getJSONArray("releases").length() > 0) {
            JSONObject rel = rec.getJSONArray("releases").getJSONObject(0);
            foundAlbum = rel.optString("title", "");
            releaseId = rel.optString("id", "");
        }

        byte[] cover = null;
        if (!releaseId.isEmpty()) {
            cover = downloadCoverArt(releaseId);
        }

        return new LookupResult(
                AggressiveRenamer.sanitizeAggressive(foundArtist, true),
                AggressiveRenamer.sanitizeAggressive(foundTitle, true),
                AggressiveRenamer.sanitizeAggressive(foundAlbum, true),
                releaseId,
                cover
        );
    }

    /** Dati di un album trovati sul web (solo per completare quelli locali mancanti). */
    public static final class ReleaseInfo {
        public final String title, artist, year;
        ReleaseInfo(String title, String artist, String year) { this.title = title; this.artist = artist; this.year = year; }
    }

    /** Cerca un album su MusicBrainz: titolo, artista e anno della prima uscita. */
    public static ReleaseInfo searchRelease(String artistQuery, String albumQuery) throws Exception {
        String a = AggressiveRenamer.sanitizeAggressive(artistQuery, false), t = AggressiveRenamer.sanitizeAggressive(albumQuery, false);
        if (t.isEmpty()) throw new Exception("Titolo album mancante");
        String q = "release:\"" + t.replace("\"", "") + "\"" + (a.isEmpty() ? "" : " AND artist:\"" + a.replace("\"", "") + "\"");
        String apiUrl = "https://musicbrainz.org/ws/2/release/?query=" + URLEncoder.encode(q, StandardCharsets.UTF_8.name()) + "&fmt=json&limit=1";
        HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
        conn.setRequestProperty("User-Agent", "MusicStudioAndroid/" + BuildInfo.VERSION + " (contact@musicmatch.it)");
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(5000);
        try {
            if (conn.getResponseCode() != 200) throw new Exception("MusicBrainz non raggiungibile (" + conn.getResponseCode() + ")");
            JSONObject root = new JSONObject(readText(conn));
            JSONArray rel = root.optJSONArray("releases");
            if (rel == null || rel.length() == 0) throw new Exception("Album non trovato sul web");
            JSONObject r = rel.getJSONObject(0);
            if (r.optInt("score", 0) < 85) throw new Exception("Nessuna corrispondenza sicura sul web");
            String artist = "";
            JSONArray ac = r.optJSONArray("artist-credit");
            if (ac != null && ac.length() > 0) artist = ac.getJSONObject(0).optString("name", "");
            String date = r.optString("date", "");
            String year = date.length() >= 4 && date.substring(0, 4).matches("\\d{4}") ? date.substring(0, 4) : "";
            return new ReleaseInfo(AggressiveRenamer.sanitizeAggressive(r.optString("title", ""), true), AggressiveRenamer.sanitizeAggressive(artist, true), year);
        } finally {
            conn.disconnect();
        }
    }

    /** Brano simile trovato su MusicBrainz, con il nome scritto correttamente. */
    public static final class SimilarSong {
        public final String title, artist;
        public final double similarity;
        SimilarSong(String title, String artist, double similarity) { this.title = title; this.artist = artist; this.similarity = similarity; }
    }

    /**
     * Cerca su MusicBrainz il brano più somigliante: confronta il titolo originale e quello già corretto
     * (senza spazi, accenti e punteggiatura) e accetta solo somiglianze alte; null se non c'è un brano sicuro.
     */
    public static SimilarSong similarSong(String artist, String original, String candidate) throws Exception {
        String words = (candidate == null || candidate.isEmpty() ? original : candidate).replaceAll("[\\p{Punct}&&[^']]", " ").toLowerCase(java.util.Locale.ROOT).trim();
        if (words.isEmpty()) return null;
        String a = artist == null ? "" : artist.replace("\"", "").trim();
        String aq = a.replaceAll("[\\p{Punct}&&[^']]", " ").trim();
        String q = "recording:(" + words + ")" + (aq.isEmpty() ? "" : " AND artist:(" + aq + ")");
        String apiUrl = "https://musicbrainz.org/ws/2/recording/?query=" + URLEncoder.encode(q, StandardCharsets.UTF_8.name()) + "&fmt=json&limit=8";
        HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
        conn.setRequestProperty("User-Agent", "MusicStudioAndroid/" + BuildInfo.VERSION + " (contact@musicmatch.it)");
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(5000);
        try {
            if (conn.getResponseCode() != 200) throw new Exception("MusicBrainz non raggiungibile (" + conn.getResponseCode() + ")");
            JSONArray recs = new JSONObject(readText(conn)).optJSONArray("recordings");
            if (recs == null) return null;
            SimilarSong best = null;
            for (int i = 0; i < recs.length(); i++) {
                JSONObject r = recs.getJSONObject(i);
                String title = r.optString("title", "").trim();
                String who = "";
                JSONArray ac = r.optJSONArray("artist-credit");
                if (ac != null && ac.length() > 0) who = ac.getJSONObject(0).optString("name", "");
                double sim = Math.max(SmartText.similarity(title, original), candidate == null ? 0 : SmartText.similarity(title, candidate));
                if (!a.isEmpty()) {
                    double as = SmartText.similarity(who, a);
                    if (as < 0.6 && !SmartText.key(who).contains(SmartText.key(a)) && !SmartText.key(a).contains(SmartText.key(who))) continue;
                } else if (sim < 0.95) continue;
                if (sim >= 0.85 && (best == null || sim > best.similarity)) best = new SimilarSong(title, who, sim);
            }
            return best;
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] downloadCoverArt(String releaseMbid) {
        try {
            String coverUrl = "https://coverartarchive.org/release/" + releaseMbid + "/front-500";
            HttpURLConnection conn = (HttpURLConnection) new URL(coverUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            if (conn.getResponseCode() == 200) {
                try (InputStream is = conn.getInputStream();
                     ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
                    return baos.toByteArray();
                }
            }
            conn.disconnect();
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String readText(HttpURLConnection conn) throws Exception {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }
}
