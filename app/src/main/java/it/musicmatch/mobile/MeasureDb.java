package it.musicmatch.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/** Misure LUFS salvate su disco: un brano già misurato non viene ridecodificato. */
final class MeasureDb extends SQLiteOpenHelper {
    private static MeasureDb instance;

    static synchronized MeasureDb get(Context c) {
        if (instance == null) instance = new MeasureDb(c.getApplicationContext());
        return instance;
    }

    private MeasureDb(Context c) { super(c, "misure.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) { db.execSQL("CREATE TABLE m (k TEXT PRIMARY KEY, v TEXT NOT NULL)"); }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) { db.execSQL("DROP TABLE IF EXISTS m"); onCreate(db); }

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
}
