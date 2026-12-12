package it.musicmatch.mobile;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;

/** Tag con TagLib scritti sul posto (niente copia del file). false = usare jaudiotagger. */
public final class TagWriter {

    /** Campi: titolo, artista, album, artista album, anno, traccia, totale, commento ("" = non cambiare). */
    public static String[] fields(String title, String artist, String album, String albumArtist, String year, int track, int total, String comment) {
        return new String[]{nz(title), nz(artist), nz(album), nz(albumArtist), nz(year),
                track > 0 ? String.valueOf(track) : "", total > 0 ? String.valueOf(total) : "", nz(comment)};
    }

    static String nz(String s) { return s == null ? "" : s; }

    public static String[] read(Context c, Uri uri, String fileName) {
        if (!NativeLib.LOADED) return null;
        try (ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r")) {
            return pfd == null ? null : NativeLib.tagRead(pfd.getFd(), fileName);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean write(Context c, Uri uri, String fileName, String[] fields, byte[] cover, String coverMime) {
        if (!NativeLib.LOADED) return false;
        try (ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "rw")) {
            return pfd != null && NativeLib.tagWrite(pfd.getFd(), fileName, fields, cover, coverMime);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean write(File f, String[] fields, byte[] cover, String coverMime) {
        if (!NativeLib.LOADED) return false;
        try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE)) {
            return NativeLib.tagWrite(pfd.getFd(), f.getName(), fields, cover, coverMime);
        } catch (Throwable t) {
            return false;
        }
    }

    static String mimeOf(byte[] img) {
        return img != null && img.length > 3 && (img[0] & 0xff) == 0x89 && img[1] == 'P' ? "image/png" : "image/jpeg";
    }
}
