package it.musicmatch.mobile;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Salva i file esportati in cartelle visibili: Musica/MusicStudio/... (audio e playlist)
 * e Documenti/MusicStudio/... (report). Su Android 8-9 usa la cartella Musica dell'app.
 */
public final class ExportStore {

    public static final class Saved {
        public final String name;
        public final String location;
        public final Uri uri;

        Saved(String name, String location, Uri uri) { this.name = name; this.location = location; this.uri = uri; }
    }

    static String sub(String subFolder) {
        String s = subFolder == null ? "" : AggressiveRenamer.safeFileName(subFolder);
        return s.isEmpty() ? "" : s + "/";
    }

    /** Copia un file nella Musica pubblica e lo cancella dalla cartella temporanea. */
    public static Saved publishAudio(Context c, File src, String subFolder, String mime) throws Exception {
        try (InputStream in = new FileInputStream(src)) {
            return publish(c, src.getName(), subFolder, mime, in, true);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            src.delete();
        }
    }

    public static Saved publishText(Context c, String name, String subFolder, String mime, byte[] data, boolean music) throws Exception {
        try (InputStream in = new java.io.ByteArrayInputStream(data)) {
            return publish(c, name, subFolder, mime, in, music);
        }
    }

    static Saved publish(Context c, String name, String subFolder, String mime, InputStream in, boolean music) throws Exception {
        String root = music ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_DOCUMENTS;
        String rel = root + "/MusicStudio/" + sub(subFolder);
        String shown = (music ? "Musica" : "Documenti") + "/MusicStudio/" + sub(subFolder);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver r = c.getContentResolver();
            boolean audio = music && mime.startsWith("audio/") && !mime.contains("mpegurl");
            Uri coll = audio ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            try {
                r.delete(coll, MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{name, rel});
            } catch (Exception ignored) {
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri item = r.insert(coll, v);
            if (item == null) throw new Exception("Impossibile creare " + name + " in " + shown);
            try (OutputStream out = r.openOutputStream(item, "w")) {
                if (out == null) throw new Exception("Destinazione non scrivibile");
                copy(in, out);
            } catch (Exception e) {
                r.delete(item, null, null);
                throw e;
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(item, v, null, null);
            return new Saved(name, shown + name, item);
        }
        File dir = new File(c.getExternalFilesDir(music ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_DOCUMENTS), "MusicStudio/" + sub(subFolder));
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File out = new File(dir, name);
        try (OutputStream o = new FileOutputStream(out)) {
            copy(in, o);
        }
        return new Saved(name, out.getAbsolutePath(), Uri.fromFile(out));
    }

    static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
