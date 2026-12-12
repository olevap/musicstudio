package it.musicmatch.mobile;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.List;

/** Permesso di modifica per i brani della libreria (Android 11+: una sola conferma per tutti i file). */
public final class MediaWrite {

    public static boolean isMedia(Uri u) { return u != null && "media".equals(u.getAuthority()); }

    /** Brani della libreria per cui serve ancora la conferma dell'utente. */
    public static List<Uri> missing(Activity a, List<Uri> uris) {
        List<Uri> out = new ArrayList<>();
        if (Build.VERSION.SDK_INT < 30) return out;
        for (Uri u : uris)
            if (isMedia(u) && a.checkUriPermission(u, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED)
                out.add(u);
        return out;
    }

    /** Apre la richiesta di sistema; il risultato arriva in onActivityResult con requestCode. */
    public static boolean request(Activity a, List<Uri> uris, int requestCode) {
        if (Build.VERSION.SDK_INT < 30 || uris.isEmpty()) return false;
        try {
            PendingIntent pi = MediaStore.createWriteRequest(a.getContentResolver(), uris);
            a.startIntentSenderForResult(pi.getIntentSender(), requestCode, null, 0, 0, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
