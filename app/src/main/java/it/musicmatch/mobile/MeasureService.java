package it.musicmatch.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Misura LUFS in un processo separato (":misura"), un brano alla volta e a bassa priorità.
 * Se un file manda in crash il decodificatore, muore solo questo processo: al riavvio
 * il file colpevole viene segnato come illeggibile e la misura riprende dal successivo.
 */
public class MeasureService extends Service {

    static final String ACTION_STOP = "it.musicmatch.mobile.MISURA_STOP";
    static final String CHANNEL = "misura";
    static final int NOTIFY_ID = 41;

    private volatile boolean stop;
    private Thread worker;

    /** Scrive la coda (un indirizzo per riga) e avvia il servizio. */
    static void start(Context c, List<String> uris) {
        try {
            File q = queueFile(c);
            File tmp = new File(q.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(String.join("\n", uris).getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(q);
            Intent i = new Intent(c, MeasureService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void stop(Context c) {
        try {
            Intent i = new Intent(c, MeasureService.class);
            i.setAction(ACTION_STOP);
            c.startService(i);
        } catch (Exception ignored) {
            // servizio già fermo
        }
        //noinspection ResultOfMethodCallIgnored
        queueFile(c).delete();
    }

    static File queueFile(Context c) { return new File(c.getFilesDir(), "misura_coda.txt"); }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stop = true;
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        goForeground("Misura LUFS in preparazione…", 0, 0);
        if (worker == null || !worker.isAlive()) {
            stop = false;
            worker = new Thread(this::work, "misura-lufs");
            worker.start();
        }
        return START_STICKY;
    }

    private void work() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        MeasureDb db = MeasureDb.get(this);
        // ripresa dopo un arresto: il brano che si stava misurando è quello che l'ha causato
        String crashed = db.status("current");
        if (crashed != null && !db.hasResult(crashed)) db.putResult(crashed, null, "File non leggibile: il decodificatore si è arrestato");
        db.setStatus("current", null);
        int done = 0;
        while (!stop) {
            List<String> queue = readQueue();
            String next = null;
            int total = queue.size(), measured = 0;
            for (String u : queue) {
                if (db.hasResult(u)) measured++;
                else if (next == null) next = u;
            }
            if (next == null) break;
            if (done++ % 3 == 0) goForeground("Misura LUFS " + measured + " / " + total, measured, total);
            db.setStatus("current", next);
            try {
                VolumeScan.ScanResult r = VolumeScan.analyze(this, Uri.parse(next));
                db.putResult(next, r.encode(), null);
            } catch (Throwable t) {
                db.putResult(next, null, t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            }
            db.setStatus("current", null);
        }
        stopForegroundCompat();
        stopSelf();
    }

    private List<String> readQueue() {
        List<String> out = new ArrayList<>();
        try {
            File q = queueFile(this);
            if (!q.exists()) return out;
            for (String line : new String(Files.readAllBytes(q.toPath()), StandardCharsets.UTF_8).split("\n"))
                if (!line.trim().isEmpty()) out.add(line.trim());
        } catch (Exception ignored) {
        }
        return out;
    }

    private void goForeground(String text, int done, int total) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Misura LUFS", NotificationManager.IMPORTANCE_LOW));
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("MusicStudio • Normalizzazione")
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(pi);
            if (total > 0) b.setProgress(total, done, false);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 35) startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
            else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTIFY_ID, n);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE); else stopForeground(true);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        stop = true;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
