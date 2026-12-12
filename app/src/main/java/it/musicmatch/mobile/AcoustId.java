package it.musicmatch.mobile;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Riconoscimento: impronta Chromaprint calcolata sul telefono, confronto con AcoustID come ultima fase (web). */
public final class AcoustId {

    public static final class Print { public final String fingerprint; public final int seconds; Print(String f, int s) { fingerprint = f; seconds = s; } }

    public static final class Match {
        public final String artist, title, album;
        public final double score;
        Match(String a, String t, String al, double s) { artist = a; title = t; album = al; score = s; }
    }

    /** Impronta dei primi 120 secondi (solo locale, nessuna rete). */
    public static Print fingerprint(Context c, Uri uri) throws Exception {
        if (!NativeLib.LOADED) throw new Exception("Librerie native non disponibili");
        final long[] h = {0};
        final long[] dur = {0};
        final int[] chans = {1};
        final short[][] buf = {new short[0]};
        final Exception[] fail = {null};
        String err;
        try (android.os.ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) throw new Exception("File non apribile");
            err = NativeLib.decode(pfd.getFd(), new NativeLib.PcmSink() {
                public boolean format(int fs, int ch, long durMs) {
                    dur[0] = durMs;
                    chans[0] = Math.max(1, ch);
                    h[0] = NativeLib.fpStart(fs, ch);
                    return h[0] != 0;
                }

                public boolean pcm(float[] d, int frames) {
                    int samples = Math.min(d.length, frames * chans[0]);
                    if (buf[0].length < samples) buf[0] = new short[samples];
                    for (int i = 0; i < samples; i++) buf[0][i] = (short) Math.max(-32768, Math.min(32767, Math.round(d[i] * 32767f)));
                    return NativeLib.fpFeed(h[0], buf[0], samples);
                }
            }, 120);
        }
        if (h[0] == 0) throw new Exception("Impronta non calcolabile" + (err != null ? ": " + err : ""));
        String fp = NativeLib.fpFinish(h[0]);
        if (fp == null || fp.isEmpty()) throw new Exception("Impronta vuota");
        if (fail[0] != null) throw fail[0];
        return new Print(fp, (int) Math.max(1, dur[0] / 1000));
    }

    /** Ricerca su AcoustID (serve una chiave applicazione gratuita). Va chiamata tramite NetGuard. */
    public static Match lookup(String clientKey, Print p) throws Exception {
        String body = "client=" + URLEncoder.encode(clientKey, "UTF-8") + "&meta=recordings+releasegroups+compress&format=json"
                + "&duration=" + p.seconds + "&fingerprint=" + URLEncoder.encode(p.fingerprint, "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.acoustid.org/v2/lookup").openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(6000);
        conn.setDoOutput(true);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try {
            try (OutputStream o = conn.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONObject root = new JSONObject(sb.toString());
            if (!"ok".equals(root.optString("status"))) {
                JSONObject e = root.optJSONObject("error");
                throw new Exception("AcoustID: " + (e != null ? e.optString("message", "errore") : "errore"));
            }
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) throw new Exception("Brano non riconosciuto");
            JSONObject best = results.getJSONObject(0);
            JSONArray recs = best.optJSONArray("recordings");
            if (recs == null || recs.length() == 0) throw new Exception("Impronta trovata ma senza dati del brano");
            JSONObject rec = recs.getJSONObject(0);
            String title = rec.optString("title", "");
            String artist = "";
            JSONArray ar = rec.optJSONArray("artists");
            if (ar != null && ar.length() > 0) artist = ar.getJSONObject(0).optString("name", "");
            String album = "";
            JSONArray rg = rec.optJSONArray("releasegroups");
            if (rg != null && rg.length() > 0) album = rg.getJSONObject(0).optString("title", "");
            return new Match(artist, title, album, best.optDouble("score", 0));
        } finally {
            conn.disconnect();
        }
    }
}
