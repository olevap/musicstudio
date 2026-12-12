package it.musicmatch.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Chiamate web (MusicBrainz, Spotify) sempre come ultima fase e con un tempo massimo:
 * se il servizio non risponde la chiamata viene chiusa e si resta sui dati locali.
 */
public final class NetGuard {

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "rete");
        t.setDaemon(true);
        return t;
    });

    public static boolean online(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true; // nel dubbio si prova, il tempo massimo protegge comunque
        }
    }

    public static <T> T call(Context c, Callable<T> task, long timeoutMs) throws Exception {
        if (!online(c)) throw new Exception("Nessuna connessione: restano i dati locali");
        Future<T> f = POOL.submit(task);
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new Exception("Il servizio web non risponde: restano i dati locali");
        } catch (ExecutionException e) {
            Throwable t = e.getCause();
            throw t instanceof Exception ? (Exception) t : new Exception(String.valueOf(t));
        }
    }
}
