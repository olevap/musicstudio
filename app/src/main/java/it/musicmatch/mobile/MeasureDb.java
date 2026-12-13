package it.musicmatch.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Database condiviso fra l'app e il processo di misura:
 * m = misure in cache (per file), r = risultati del lavoro in corso, s = stato del lavoro.
 */
final class MeasureDb extends SQLiteOpenHelper {
    private static MeasureDb instance;

    static synchronized MeasureDb get(Context c) {
        if (instance == null) instance = new MeasureDb(c.getApplicationContext());
        return instance;
    }

    private MeasureDb(Context c) {
        super(c, "misure.db", null, 2);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS m (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS r (id INTEGER PRIMARY KEY AUTOINCREMENT, uri TEXT UNIQUE, v TEXT, err TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS s (k TEXT PRIMARY KEY, v TEXT)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) { onCreate(db); }

    String read(String k) {
        try (Cursor c = getReadableDatabase().query("m", new String[]{"v"}, "k=?", new String[]{k}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        } catch (Exception e) {
            return null;
        }
    }

    void write(String k, String v) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("k", k);
            cv.put("v", v);
            getWritableDatabase().insertWithOnConflict("m", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    // ---- lavoro di misura ----
    static final class Row {
        final long id;
        final String uri, v, err;
        Row(long id, String uri, String v, String err) { this.id = id; this.uri = uri; this.v = v; this.err = err; }
    }

    void clearJob() {
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.delete("r", null, null);
            db.delete("s", null, null);
        } catch (Exception ignored) {
        }
    }

    void putResult(String uri, String v, String err) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("uri", uri);
            cv.put("v", v);
            cv.put("err", err);
            getWritableDatabase().insertWithOnConflict("r", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    boolean hasResult(String uri) {
        try (Cursor c = getReadableDatabase().query("r", new String[]{"id"}, "uri=?", new String[]{uri}, null, null, null)) {
            return c.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    /** Tutti gli indirizzi già misurati (una sola query invece di una per brano). */
    java.util.Set<String> resultUris() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try (Cursor c = getReadableDatabase().query("r", new String[]{"uri"}, null, null, null, null, null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        } catch (Exception ignored) {
        }
        return out;
    }

    List<Row> results(long sinceId) {
        List<Row> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("r", new String[]{"id", "uri", "v", "err"}, "id>?", new String[]{String.valueOf(sinceId)}, null, null, "id")) {
            while (c.moveToNext()) out.add(new Row(c.getLong(0), c.getString(1), c.getString(2), c.getString(3)));
        } catch (Exception ignored) {
        }
        return out;
    }

    void setStatus(String k, String v) {
        try {
            if (v == null) { getWritableDatabase().delete("s", "k=?", new String[]{k}); return; }
            ContentValues cv = new ContentValues();
            cv.put("k", k);
            cv.put("v", v);
            getWritableDatabase().insertWithOnConflict("s", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    String status(String k) {
        try (Cursor c = getReadableDatabase().query("s", new String[]{"v"}, "k=?", new String[]{k}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        } catch (Exception e) {
            return null;
        }
    }
}
