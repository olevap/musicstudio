package it.musicmatch.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import com.spotify.sdk.android.auth.AuthorizationClient;
import com.spotify.sdk.android.auth.AuthorizationRequest;
import com.spotify.sdk.android.auth.AuthorizationResponse;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SpotifyBridge {

    public static final int REQ_SPOTIFY_AUTH = 3010;
    public static final String REDIRECT_URI = "musicstudio://spotify-callback";
    private static final String SPOTIFY_PKG = "com.spotify.music";
    public static final String DEFAULT_CLIENT_ID = "";

    private static final Pattern TRACK_ID_PATTERN = Pattern.compile(
            "(?:spotify:track:|open\\.spotify\\.com/(?:intl-[a-z]{2}/)?track/)([a-zA-Z0-9]{22})"
    );

    public static final class SpotifyTrackInfo {
        public final String trackId;
        public final String spotifyUri;
        public final String webUrl;
        public final String artist;
        public final String title;
        public final String previewUrl;
        public final double suggestedTargetLufs;

        public SpotifyTrackInfo(String trackId, String spotifyUri, String webUrl,
                                String artist, String title, String previewUrl, double suggestedTargetLufs) {
            this.trackId = trackId;
            this.spotifyUri = spotifyUri;
            this.webUrl = webUrl;
            this.artist = artist;
            this.title = title;
            this.previewUrl = previewUrl;
            this.suggestedTargetLufs = suggestedTargetLufs;
        }
    }

    public static boolean isSpotifyInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(SPOTIFY_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    public static String extractTrackId(String input) {
        if (input == null) return null;
        Matcher m = TRACK_ID_PATTERN.matcher(input.trim());
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    public static void startAuth(Activity activity, String clientId) {
        String cid = (clientId != null && !clientId.trim().isEmpty()) ? clientId.trim() : DEFAULT_CLIENT_ID;
        AuthorizationRequest.Builder builder = new AuthorizationRequest.Builder(
                cid, AuthorizationResponse.Type.TOKEN, REDIRECT_URI
        );
        builder.setScopes(new String[]{"user-read-playback-state", "user-modify-playback-state", "user-read-currently-playing"});
        AuthorizationClient.openLoginActivity(activity, REQ_SPOTIFY_AUTH, builder.build());
    }

    public static SpotifyTrackInfo fetchTrackMetadata(String rawLinkOrUri, String accessToken) throws Exception {
        String trackId = extractTrackId(rawLinkOrUri);
        if (trackId == null) {
            throw new Exception("Link o URI Spotify non valido (usa open.spotify.com/track/... o spotify:track:...)");
        }

        String webUrl = "https://open.spotify.com/track/" + trackId;
        String spotifyUri = "spotify:track:" + trackId;
        String title = "";
        String artist = "";
        String previewUrl = null;

        if (accessToken != null && !accessToken.trim().isEmpty()) {
            try {
                URL apiUrl = new URL("https://api.spotify.com/v1/tracks/" + trackId);
                HttpURLConnection conn = (HttpURLConnection) apiUrl.openConnection();
                conn.setRequestProperty("Authorization", "Bearer " + accessToken.trim());
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                if (conn.getResponseCode() == 200) {
                    String jsonStr = readAll(conn);
                    JSONObject obj = new JSONObject(jsonStr);
                    title = obj.optString("name", "");
                    if (obj.has("artists") && obj.getJSONArray("artists").length() > 0) {
                        artist = obj.getJSONArray("artists").getJSONObject(0).optString("name", "");
                    }
                    if (!obj.isNull("preview_url")) {
                        previewUrl = obj.optString("preview_url", null);
                    }
                }
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }

        if (title.isEmpty()) {
            String oembedEndpoint = "https://open.spotify.com/oembed?url=" + URLEncoder.encode(webUrl, StandardCharsets.UTF_8.name());
            URL url = new URL(oembedEndpoint);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            if (conn.getResponseCode() != 200) {
                throw new Exception("Impossibile contattare Spotify (" + conn.getResponseCode() + ")");
            }
            JSONObject obj = new JSONObject(readAll(conn));
            conn.disconnect();
            String rawTitle = obj.optString("title", "Brano Spotify");
            String authorName = obj.optString("author_name", "");

            String[] split = rawTitle.split("\\s*-\\s*", 2);
            if (split.length == 2 && authorName.isEmpty()) {
                title = split[0];
                artist = split[1];
            } else {
                title = rawTitle;
                artist = authorName;
            }
        }

        String cleanArtist = AggressiveRenamer.sanitizeAggressive(artist, true);
        String cleanTitle = AggressiveRenamer.sanitizeAggressive(title, true);

        return new SpotifyTrackInfo(trackId, spotifyUri, webUrl, cleanArtist, cleanTitle, previewUrl, -14.0);
    }

    public static boolean openInSpotifyApp(Context context, String spotifyUriOrUrl) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(spotifyUriOrUrl));
            if (isSpotifyInstalled(context)) {
                intent.setPackage(SPOTIFY_PKG);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }
}
