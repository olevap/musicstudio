package it.musicmatch.mobile;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import androidx.documentfile.provider.DocumentFile;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.images.Artwork;
import org.jaudiotagger.tag.images.ArtworkFactory;
import org.jaudiotagger.tag.TagOptionSingleton;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class AggressiveRenamer {

    public static final class RenameResult {
        public final Uri finalUri;
        public final String finalFileName;
        public final String cleanArtist;
        public final String cleanTitle;
        public final boolean renamedInPlace;

        public RenameResult(Uri finalUri, String finalFileName, String cleanArtist, String cleanTitle, boolean renamedInPlace) {
            this.finalUri = finalUri;
            this.finalFileName = finalFileName;
            this.cleanArtist = cleanArtist;
            this.cleanTitle = cleanTitle;
            this.renamedInPlace = renamedInPlace;
        }
    }

    private static final Pattern JUNK_BRACKETS = Pattern.compile(
            "\\s*[\\(\\[\\{][^\\)\\]\\}]*?(official|video|audio|lyric|lyrics|visualizer|hd|4k|8k|hq|320\\s*kbps|256\\s*kbps|192\\s*kbps|128\\s*kbps|mp3|flac|wav|m4a|free\\s*download|rip|www\\.|https?://|topic|vevo)[^\\)\\]\\}]*[\\)\\]\\}]",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TRAILING_JUNK = Pattern.compile(
            "\\s*[-_|]+\\s*(official\\s*(video|audio)|lyrics?|hd|4k|320kbps|128kbps|topic|vevo).*$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern URL_PATTERN = Pattern.compile("(https?://|www\\.)\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern MULTI_SPACE = Pattern.compile("[_\\s]+");
    private static final Pattern ILLEGAL_CHARS = Pattern.compile("[\\\\/:*?\"<>|]");
    private static final Pattern AUDIO_EXT_PATTERN = Pattern.compile("^\\.(mp3|wav|flac|m4a|ogg|aac)$", Pattern.CASE_INSENSITIVE);
    // "01 - Titolo", "01. Titolo", "01_Titolo", "01 Titolo" (solo con zero iniziale): non tocca "50 Cent" o "99 Luftballons"
    private static final Pattern LEADING_TRACK_NUM = Pattern.compile("^(?:\\d{1,3}\\s*[._-]+\\s*|0\\d\\s+)");
    private static final Pattern EDGE_PUNCT = Pattern.compile("^[\\-\\.\\s]+|[\\-\\.\\s]+$");
    private static final Pattern HYPHEN_SPACING = Pattern.compile("\\s*-\\s*");

    private static volatile boolean tagsReady;

    /** jaudiotagger su Android: evita le classi java.awt/ImageIO assenti. */
    public static void initTags() {
        if (tagsReady) return;
        try { TagOptionSingleton.getInstance().setAndroid(true); } catch (Throwable ignored) {}
        tagsReady = true;
    }

    /** Nome file valido senza togliere numeri o parole: solo caratteri vietati e spazi doppi. */
    public static String safeFileName(String raw) {
        if (raw == null) return "";
        String s = ILLEGAL_CHARS.matcher(raw).replaceAll(" ");
        s = s.replaceAll("[\\p{Cntrl}]", "");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        s = s.replaceAll("^[.\\s]+|[.\\s]+$", "");
        return s.length() > 150 ? s.substring(0, 150).trim() : s;
    }

    /** Rinomina un documento con il nome esatto indicato. */
    public static Uri renameTo(Context context, Uri uri, String targetFileName) {
        if (MediaWrite.isMedia(uri)) return renameMedia(context, uri, targetFileName);
        try {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                Uri u = DocumentsContract.renameDocument(context.getContentResolver(), uri, targetFileName);
                if (u != null) return u;
            }
        } catch (Exception ignored) {
        }
        try {
            DocumentFile d = DocumentFile.fromSingleUri(context, uri);
            if (d != null && d.renameTo(targetFileName)) return d.getUri();
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Brano della libreria: Android 11+ rinomina con MediaStore, prima sposta il file e aggiorna la libreria. */
    @SuppressWarnings("deprecation")
    static Uri renameMedia(Context context, Uri uri, String targetFileName) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, targetFileName);
                return context.getContentResolver().update(uri, v, null, null) > 0 ? uri : null;
            }
            String path = null;
            try (Cursor c = context.getContentResolver().query(uri, new String[]{android.provider.MediaStore.MediaColumns.DATA}, null, null, null)) {
                if (c != null && c.moveToFirst()) path = c.getString(0);
            }
            if (path == null) return null;
            File f = new File(path), nf = new File(f.getParentFile(), targetFileName);
            if (nf.exists() || !f.renameTo(nf)) return null;
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.MediaColumns.DATA, nf.getAbsolutePath());
            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, targetFileName);
            try { context.getContentResolver().update(uri, v, null, null); } catch (Exception ignored) {}
            android.media.MediaScannerConnection.scanFile(context, new String[]{f.getAbsolutePath(), nf.getAbsolutePath()}, null, null);
            return uri;
        } catch (Exception e) {
            return null;
        }
    }

    public static String sanitizeAggressive(String raw, boolean forceTitleCase) {
        if (raw == null) return "";
        int dot = raw.lastIndexOf('.');
        String ext = "";
        String body = raw;
        if (dot > 0 && AUDIO_EXT_PATTERN.matcher(raw.substring(dot)).matches()) {
            ext = raw.substring(dot).toLowerCase(Locale.ROOT);
            body = raw.substring(0, dot);
        }

        String s = URL_PATTERN.matcher(body).replaceAll("");
        s = JUNK_BRACKETS.matcher(s).replaceAll("");
        s = TRAILING_JUNK.matcher(s).replaceAll("");
        s = ILLEGAL_CHARS.matcher(s).replaceAll(" ");
        s = Normalizer.normalize(s, Normalizer.Form.NFC);
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        s = LEADING_TRACK_NUM.matcher(s).replaceAll("");
        s = EDGE_PUNCT.matcher(s).replaceAll("");
        s = HYPHEN_SPACING.matcher(s).replaceAll(" - ");
        if (forceTitleCase && !s.isEmpty()) {
            s = toSmartTitleCase(s);
        }
        return s + ext;
    }

    /** Parola con una maiuscola dopo una minuscola (McCartney, DeGregori, LucioBattisti). */
    static boolean camel(String w) {
        for (int i = 1; i < w.length(); i++)
            if (Character.isUpperCase(w.charAt(i)) && Character.isLowerCase(w.charAt(i - 1))) return true;
        return false;
    }

    private static String toSmartTitleCase(String input) {
        String[] words = input.split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.isEmpty()) continue;
            if (i > 0) sb.append(' ');
            if (w.equals("-")) {
                sb.append("-");
            } else if (w.length() <= 3 && w.equals(w.toUpperCase(Locale.ROOT))) {
                sb.append(w);
            } else if (camel(w)) {
                // maiuscole interne (McCartney, LucioBattisti): si tengono, la correzione nomi le separa se serve
                sb.append(w.substring(0, 1).toUpperCase(Locale.ITALY)).append(w.substring(1));
            } else {
                sb.append(w.substring(0, 1).toUpperCase(Locale.ITALY))
                  .append(w.substring(1).toLowerCase(Locale.ITALY));
            }
        }
        return sb.toString();
    }

    public static RenameResult processAndRename(
            Context context,
            Uri sourceUri,
            String customArtist,
            String customTitle,
            String customAlbum,
            byte[] coverJpegBytes,
            double targetLufs,
            boolean writeTags,
            boolean forceTitleCase
    ) throws Exception {
        String origName = queryDisplayName(context, sourceUri);
        int dotIdx = origName.lastIndexOf('.');
        String ext = dotIdx > 0 ? origName.substring(dotIdx).toLowerCase(Locale.ROOT) : ".mp3";
        String baseName = dotIdx > 0 ? origName.substring(0, dotIdx) : origName;

        String artist = sanitizeAggressive(customArtist, forceTitleCase);
        String title = sanitizeAggressive(customTitle, forceTitleCase);
        String album = sanitizeAggressive(customAlbum, forceTitleCase);

        if (artist.isEmpty() && title.isEmpty()) {
            String cleanedBase = sanitizeAggressive(baseName, false);
            String[] parts = cleanedBase.split("\\s*-\\s*", 2);
            if (parts.length == 2) {
                artist = sanitizeAggressive(parts[0], forceTitleCase);
                title = sanitizeAggressive(parts[1], forceTitleCase);
            } else {
                title = sanitizeAggressive(cleanedBase, forceTitleCase);
            }
        }

        String newBaseName;
        if (!artist.isEmpty() && !title.isEmpty()) {
            newBaseName = artist + " - " + title;
        } else if (!title.isEmpty()) {
            newBaseName = title;
        } else {
            newBaseName = sanitizeAggressive(baseName, forceTitleCase);
        }
        if (newBaseName.isEmpty()) newBaseName = "Traccia_Normalizzata";
        String targetFileName = newBaseName + ext;

        // TagLib: tag scritti sul posto senza copiare il file; se non riesce si usa jaudiotagger
        if (writeTags && TagWriter.write(context, sourceUri, origName,
                TagWriter.fields(title, artist, album, "", "", 0, 0, String.format(Locale.US, "MusicStudio %s Normalized %.1f LUFS", BuildInfo.VERSION, targetLufs)),
                coverJpegBytes, TagWriter.mimeOf(coverJpegBytes))) {
            writeTags = false;
        }
        if (writeTags) {
            initTags();
            File tempFile = new File(context.getCacheDir(), "tag_tmp_" + System.currentTimeMillis() + ext);
            try (InputStream in = context.getContentResolver().openInputStream(sourceUri);
                 OutputStream out = new FileOutputStream(tempFile)) {
                if (in != null) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                }
            }

            try {
                AudioFile audioFile = AudioFileIO.read(tempFile);
                Tag tag = audioFile.getTagOrCreateAndSetDefault();
                if (!artist.isEmpty()) tag.setField(FieldKey.ARTIST, artist);
                if (!title.isEmpty()) tag.setField(FieldKey.TITLE, title);
                if (!album.isEmpty()) tag.setField(FieldKey.ALBUM, album);
                tag.setField(FieldKey.COMMENT, String.format(Locale.US, "MusicStudio " + BuildInfo.VERSION + " Normalized %.1f LUFS", targetLufs));

                if (coverJpegBytes != null && coverJpegBytes.length > 0) {
                    File tmpCover = new File(context.getCacheDir(), "id3_cov_" + System.currentTimeMillis() + ".jpg");
                    try (FileOutputStream fos = new FileOutputStream(tmpCover)) {
                        fos.write(coverJpegBytes);
                    }
                    Artwork art = ArtworkFactory.createArtworkFromFile(tmpCover);
                    tag.deleteArtworkField();
                    tag.setField(art);
                    //noinspection ResultOfMethodCallIgnored
                    tmpCover.delete();
                }

                audioFile.commit();

                try (InputStream inTagged = new FileInputStream(tempFile);
                     OutputStream outOrig = context.getContentResolver().openOutputStream(sourceUri, "wt")) {
                    if (outOrig != null) {
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = inTagged.read(buf)) != -1) outOrig.write(buf, 0, r);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }

        Uri finalUri = sourceUri;
        boolean renamed = false;
        if (!targetFileName.equals(origName)) {
            Uri u = renameTo(context, sourceUri, targetFileName);
            if (u != null) { finalUri = u; renamed = true; }
        }

        VolumeScan.invalidateCache(sourceUri);
        VolumeScan.invalidateCache(finalUri);
        return new RenameResult(finalUri, targetFileName, artist, title, renamed);
    }

    public static String queryDisplayName(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last != null ? last : "audio.mp3";
    }
}
