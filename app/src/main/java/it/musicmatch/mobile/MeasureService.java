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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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

    // ------------------------------------------------------------------ lavoro
    private final Object lock = new Object();
    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private final Set<String> done = new HashSet<>();
    private final LinkedHashSet<String> working = new LinkedHashSet<>();
    private long queueStamp = -1;
    private int queueTotal;
    private long lastNotify;

    /** Thread di misura: metà dei core, da 1 a 3 (decodifica e filtri sono indipendenti per brano). */
    static int workers() {
        return Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 2));
    }

    private void work() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        MeasureDb db = MeasureDb.get(this);
        // ripresa dopo un arresto: i brani "in corso" sono i sospetti
        List<String> crashed = new ArrayList<>();
        for (String u : lines(db.status("current"))) if (!db.hasResult(u)) crashed.add(u);
        db.setStatus("current", null);
        List<String> suspects = lines(db.status("suspects"));
        if (crashed.size() == 1) {
            // un solo brano in corso: è sicuramente quello che ha fatto arrestare il decodificatore
            db.putResult(crashed.get(0), null, "File non leggibile: il decodificatore si è arrestato");
        } else if (crashed.size() > 1) {
            // più brani in parallelo: si rimisurano da soli, uno alla volta, per trovare il colpevole
            for (String u : crashed) if (!suspects.contains(u)) suspects.add(u);
            db.setStatus("suspects", String.join("\n", suspects));
        }
        synchronized (lock) { done.addAll(db.resultUris()); }
        for (String u : suspects) {
            if (stop) break;
            synchronized (lock) { if (done.contains(u)) continue; }
            measure(db, u);
        }
        db.setStatus("suspects", null);

        int n = workers();
        while (!stop) {
            Thread[] pool = new Thread[n - 1];
            for (int k = 0; k < pool.length; k++) {
                pool[k] = new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    loop(db);
                }, "misura-lufs-" + (k + 2));
                pool[k].start();
            }
            loop(db);
            for (Thread t : pool) try { t.join(); } catch (InterruptedException ignored) {}
            // una nuova coda può essere arrivata mentre i thread finivano
            synchronized (lock) { queueStamp = -1; }
            String more = stop ? null : next();
            if (more == null) break;
            measure(db, more);
        }
        stopForegroundCompat();
        stopSelf();
    }

    private void loop(MeasureDb db) {
        String u;
        while (!stop && (u = next()) != null) measure(db, u);
    }

    private void measure(MeasureDb db, String u) {
        synchronized (lock) {
            working.add(u);
            db.setStatus("current", String.join("\n", working));
        }
        try {
            VolumeScan.ScanResult r = VolumeScan.analyze(this, Uri.parse(u));
            db.putResult(u, r.encode(), null);
        } catch (Throwable t) {
            db.putResult(u, null, t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
        synchronized (lock) {
            working.remove(u);
            done.add(u);
            db.setStatus("current", working.isEmpty() ? null : String.join("\n", working));
        }
    }

    /** Prossimo brano da misurare; la coda si rilegge solo se il file è cambiato. */
    private String next() {
        int measured, total;
        String u;
        synchronized (lock) {
            File q = queueFile(this);
            long stamp = q.exists() ? q.lastModified() ^ q.length() : 0;
            if (stamp != queueStamp) {
                queueStamp = stamp;
                List<String> queue = readQueue();
                queueTotal = queue.size();
                pending.clear();
                for (String x : queue) if (!done.contains(x) && !working.contains(x)) pending.add(x);
            }
            u = pending.poll();
            total = queueTotal;
            measured = Math.max(0, total - pending.size() - working.size() - (u == null ? 0 : 1));
            long now = System.currentTimeMillis();
            if (u != null && now - lastNotify < 1000) return u;
            lastNotify = now;
        }
        if (u != null) goForeground("Misura LUFS " + measured + " / " + total, measured, total);
        return u;
    }

    static List<String> lines(String v) {
        List<String> out = new ArrayList<>();
        if (v != null) for (String l : v.split("\n")) if (!l.trim().isEmpty()) out.add(l.trim());
        return out;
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
