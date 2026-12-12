package it.musicmatch.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Libreria musicale interna (MediaStore): album o cartelle con ricerca, copertine e "Seleziona tutti",
 * oppure scelta di un singolo brano. Niente gestore file di sistema.
 */
public class LibraryPickerActivity extends Activity {

    public static final String EXTRA_MODE = "mode";
    public static final String MODE_ALBUMS = "albums";
    public static final String MODE_TRACK = "track";
    /** Il gestore file è stato chiesto dall'utente (alternativa). */
    public static final int RESULT_USE_FILE_MANAGER = RESULT_FIRST_USER + 1;

    private static final int REQ_PERMISSION = 7001;

    public static final class LibTrack {
        public long id, albumId, durationMs;
        public Uri uri;
        public String name = "", title = "", artist = "", album = "", year = "", folder = "", parent = "", path = "";
        public int trackNo, discNo;
    }

    public static final class Group {
        public final String key;
        public final boolean byFolder;
        public String title = "", artist = "", year = "", folder = "", parent = "";
        public long albumId = -1;
        public final List<LibTrack> tracks = new ArrayList<>();
        boolean checked;

        Group(String key, boolean byFolder) { this.key = key; this.byFolder = byFolder; }

        String label() {
            if (byFolder) return parent.isEmpty() ? folder : parent + " › " + folder;
            return title.isEmpty() ? "Album senza titolo" : title;
        }

        String sub() {
            StringBuilder b = new StringBuilder();
            if (!byFolder && !artist.isEmpty()) b.append(artist).append(" • ");
            if (!year.isEmpty()) b.append(year).append(" • ");
            b.append(tracks.size()).append(tracks.size() == 1 ? " brano" : " brani");
            return b.toString();
        }
    }

    /** Risultato passato in memoria alla schermata che ha aperto la libreria (evita limiti di dimensione degli Intent). */
    public static volatile List<Group> picked;

    private String mode = MODE_ALBUMS;
    private boolean byFolder = true;
    private final List<LibTrack> allTracks = new ArrayList<>();
    private final List<Group> groups = new ArrayList<>();
    private final List<Group> shownGroups = new ArrayList<>();
    private final List<LibTrack> shownTracks = new ArrayList<>();

    private ListView list;
    private EditText search;
    private CheckBox chkAll;
    private Button btnAdd;
    private TextView txtInfo, segFolder, segAlbum;
    private ProgressBar loading;
    private BaseAdapter adapter;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService art = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<Long, Bitmap> covers = new LruCache<>(120);

    static final int BG = 0xFF0E1318, CARD = 0xFF161D24, BORDER = 0xFF28333F, CYAN = 0xFF29E7FF, TEXT = 0xFFF0F4F8, MUTED = 0xFF8B99A8, INNER = 0xFF1E2832;

    private int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())); }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String m = getIntent().getStringExtra(EXTRA_MODE);
        if (MODE_TRACK.equals(m)) mode = MODE_TRACK;
        picked = null;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        setContentView(root);
        DspUi.edgeToEdge(this);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(12), dp(16), dp(8));
        TextView back = text("←", 22, TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        head.addView(back, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("Libreria musicale", 17, TEXT, true));
        titles.addView(text(isAlbums() ? "Scegli gli album da correggere" : "Scegli un brano", 11, MUTED, false));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.setMarginStart(dp(8));
        head.addView(titles, tp);
        TextView fm = text("Gestore file", 12, CYAN, true);
        fm.setPadding(dp(8), dp(8), 0, dp(8));
        fm.setOnClickListener(v -> { setResult(RESULT_USE_FILE_MANAGER); finish(); });
        head.addView(fm);
        root.addView(head);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), 0, dp(16), 0);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        if (isAlbums()) {
            LinearLayout seg = new LinearLayout(this);
            seg.setBackgroundResource(R.drawable.bg_inner_dsp);
            seg.setPadding(dp(3), dp(3), dp(3), dp(3));
            segFolder = segment("CARTELLE");
            segAlbum = segment("ALBUM (TAG)");
            segFolder.setOnClickListener(v -> { byFolder = true; regroup(); });
            segAlbum.setOnClickListener(v -> { byFolder = false; regroup(); });
            seg.addView(segFolder, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            seg.addView(segAlbum, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            body.addView(seg);
        }

        search = new EditText(this);
        search.setSingleLine();
        search.setHint(isAlbums() ? "Cerca album, cartella o artista" : "Cerca titolo, artista o album");
        search.setTextSize(13);
        search.setTextColor(TEXT);
        search.setHintTextColor(0xFF5A6877);
        search.setBackgroundResource(R.drawable.bg_inner_dsp);
        search.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(8);
        body.addView(search, sp);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) {}
            public void onTextChanged(CharSequence s, int a, int c, int d) {}
            public void afterTextChanged(Editable e) { filter(); }
        });

        if (isAlbums()) {
            chkAll = new CheckBox(this);
            chkAll.setTextColor(CYAN);
            chkAll.setTypeface(Typeface.DEFAULT_BOLD);
            chkAll.setTextSize(13);
            chkAll.setButtonTintList(ColorStateList.valueOf(CYAN));
            chkAll.setPadding(dp(4), dp(10), 0, dp(10));
            chkAll.setOnClickListener(v -> {
                for (Group g : shownGroups) g.checked = chkAll.isChecked();
                updateCounters();
                adapter.notifyDataSetChanged();
            });
            body.addView(chkAll);
            View line = new View(this);
            line.setBackgroundColor(BORDER);
            body.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        }

        txtInfo = text("Lettura della libreria…", 12, MUTED, false);
        txtInfo.setPadding(0, dp(8), 0, dp(4));
        body.addView(txtInfo);
        loading = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loading.setIndeterminate(true);
        loading.setIndeterminateTintList(ColorStateList.valueOf(CYAN));
        body.addView(loading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        list = new ListView(this);
        list.setDivider(null);
        list.setFastScrollEnabled(true);
        body.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        adapter = isAlbums() ? new GroupAdapter() : new TrackAdapter();
        list.setAdapter(adapter);

        if (isAlbums()) {
            LinearLayout bar = new LinearLayout(this);
            bar.setPadding(dp(16), dp(10), dp(16), dp(12));
            btnAdd = new Button(this, null, 0, R.style.DspButton_Cyan);
            btnAdd.setText("AGGIUNGI");
            btnAdd.setOnClickListener(v -> deliver());
            bar.addView(btnAdd, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
            root.addView(bar);
        }

        if (hasReadPermission()) load();
        else requestPermissions(new String[]{readPermission()}, REQ_PERMISSION);
    }

    private TextView segment(String s) {
        TextView t = text(s, 12, MUTED, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(9), 0, dp(9));
        return t;
    }

    private boolean isAlbums() { return MODE_ALBUMS.equals(mode); }

    static String readPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasReadPermission() { return checkSelfPermission(readPermission()) == PackageManager.PERMISSION_GRANTED; }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) load();
        else {
            loading.setVisibility(View.GONE);
            txtInfo.setText("Serve il permesso \"Musica e audio\" per leggere la libreria. Puoi darlo dalle impostazioni dell'app oppure usare \"Gestore file\" in alto.");
        }
    }

    private void load() {
        io.execute(() -> {
            List<LibTrack> found = new ArrayList<>();
            String error = null;
            try {
                found = queryTracks();
            } catch (Exception e) {
                error = e.getMessage();
            }
            final List<LibTrack> result = found;
            final String err = error;
            main.post(() -> {
                if (isFinishing()) return;
                loading.setVisibility(View.GONE);
                if (err != null) { txtInfo.setText("Lettura non riuscita: " + err); return; }
                allTracks.clear();
                allTracks.addAll(result);
                if (allTracks.isEmpty()) { txtInfo.setText("Nessun brano trovato nella libreria del telefono."); return; }
                if (isAlbums()) regroup(); else filter();
            });
        });
    }

    @SuppressWarnings("deprecation")
    private List<LibTrack> queryTracks() {
        Uri coll = Build.VERSION.SDK_INT >= 29 ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String pathCol = Build.VERSION.SDK_INT >= 29 ? MediaStore.Audio.Media.RELATIVE_PATH : MediaStore.Audio.Media.DATA;
        String[] proj = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.YEAR, pathCol};
        List<LibTrack> out = new ArrayList<>();
        try (Cursor c = getContentResolver().query(coll, proj, MediaStore.Audio.Media.IS_MUSIC + "!=0", null, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                LibTrack t = new LibTrack();
                t.id = c.getLong(0);
                t.uri = ContentUris.withAppendedId(Build.VERSION.SDK_INT >= 29 ? coll : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, t.id);
                t.name = nz(c.getString(1));
                t.title = nz(c.getString(2));
                String ar = nz(c.getString(3));
                t.artist = ar.equals("<unknown>") ? "" : ar;
                t.album = nz(c.getString(4));
                t.albumId = c.isNull(5) ? -1 : c.getLong(5);
                int tr = c.isNull(6) ? 0 : c.getInt(6);
                t.trackNo = tr % 1000;
                t.discNo = tr / 1000;
                t.durationMs = c.isNull(7) ? 0 : c.getLong(7);
                t.year = c.isNull(8) || c.getInt(8) <= 0 ? "" : String.valueOf(c.getInt(8));
                String path = nz(c.getString(9));
                if (Build.VERSION.SDK_INT < 29) path = relativeFromData(path);
                t.path = path;
                String[] seg = path.replaceAll("/+$", "").split("/");
                t.folder = seg.length > 0 && !seg[seg.length - 1].isEmpty() ? seg[seg.length - 1] : "Memoria";
                // "Music/Artista/Album/": la prima cartella (Music, Download…) non è un artista
                t.parent = seg.length >= 3 ? seg[seg.length - 2] : "";
                out.add(t);
            }
        }
        return out;
    }

    static String nz(String s) { return s == null ? "" : s; }

    /** Da "/storage/emulated/0/Music/A/B/file.mp3" a "Music/A/B/". */
    static String relativeFromData(String data) {
        String p = data;
        int slash = p.lastIndexOf('/');
        if (slash >= 0) p = p.substring(0, slash + 1);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^/storage/(?:emulated/\\d+|[^/]+)/(.*)$").matcher(p);
        return m.find() ? m.group(1) : p.replaceFirst("^/", "");
    }

    private void regroup() {
        if (segFolder != null) {
            segFolder.setTextColor(byFolder ? CYAN : MUTED);
            segAlbum.setTextColor(byFolder ? MUTED : CYAN);
            segFolder.setBackgroundResource(byFolder ? R.drawable.bg_chip_dsp : 0);
            segAlbum.setBackgroundResource(byFolder ? 0 : R.drawable.bg_chip_dsp);
        }
        Map<String, Group> map = new LinkedHashMap<>();
        for (LibTrack t : allTracks) {
            String key = byFolder ? "dir:" + t.path : "alb:" + t.albumId;
            Group g = map.get(key);
            if (g == null) {
                g = new Group(key, byFolder);
                g.folder = t.folder;
                g.parent = t.parent;
                g.title = byFolder ? t.folder : t.album;
                g.albumId = t.albumId;
                map.put(key, g);
            }
            g.tracks.add(t);
        }
        groups.clear();
        for (Group g : map.values()) {
            Map<String, Integer> artists = new HashMap<>();
            String year = "";
            for (LibTrack t : g.tracks) {
                if (!t.artist.isEmpty()) artists.put(t.artist, artists.containsKey(t.artist) ? artists.get(t.artist) + 1 : 1);
                if (t.year.compareTo(year) > 0) year = t.year;
            }
            String best = "";
            int n = 0;
            for (Map.Entry<String, Integer> e : artists.entrySet()) if (e.getValue() > n) { n = e.getValue(); best = e.getKey(); }
            g.artist = best;
            g.year = year;
            Collections.sort(g.tracks, Comparator.comparingInt((LibTrack t) -> t.discNo).thenComparingInt(t -> t.trackNo == 0 ? 9999 : t.trackNo)
                    .thenComparing(t -> t.name.toLowerCase(Locale.ROOT)));
            groups.add(g);
        }
        Collections.sort(groups, Comparator.comparing(g -> g.label().toLowerCase(Locale.ROOT)));
        filter();
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (isAlbums()) {
            shownGroups.clear();
            for (Group g : groups)
                if (q.isEmpty() || (g.label() + " " + g.artist + " " + g.year).toLowerCase(Locale.ROOT).contains(q)) shownGroups.add(g);
            updateCounters();
        } else {
            shownTracks.clear();
            for (LibTrack t : allTracks)
                if (q.isEmpty() || (t.title + " " + t.artist + " " + t.album + " " + t.name).toLowerCase(Locale.ROOT).contains(q)) shownTracks.add(t);
            Collections.sort(shownTracks, Comparator.comparing((LibTrack t) -> (t.artist + " " + t.title).toLowerCase(Locale.ROOT)));
            txtInfo.setText(shownTracks.size() + " brani" + (q.isEmpty() ? "" : " trovati"));
        }
        adapter.notifyDataSetChanged();
    }

    private void updateCounters() {
        int checked = 0, tracks = 0, visibleChecked = 0;
        for (Group g : groups) if (g.checked) { checked++; tracks += g.tracks.size(); }
        for (Group g : shownGroups) if (g.checked) visibleChecked++;
        chkAll.setChecked(!shownGroups.isEmpty() && visibleChecked == shownGroups.size());
        boolean filtered = shownGroups.size() != groups.size();
        chkAll.setText("Seleziona tutti" + (filtered ? " (" + shownGroups.size() + " visibili)" : "") + " • " + checked + " / " + groups.size());
        txtInfo.setText(groups.size() + (byFolder ? " cartelle" : " album") + " • " + allTracks.size() + " brani nella libreria");
        btnAdd.setEnabled(checked > 0);
        btnAdd.setAlpha(checked > 0 ? 1f : 0.45f);
        btnAdd.setText(checked == 0 ? "SELEZIONA GLI ALBUM" : "AGGIUNGI " + checked + (checked == 1 ? " ALBUM" : " ALBUM") + " (" + tracks + " BRANI)");
    }

    private void deliver() {
        List<Group> chosen = new ArrayList<>();
        for (Group g : groups) if (g.checked) chosen.add(g);
        if (chosen.isEmpty()) return;
        picked = chosen;
        setResult(RESULT_OK);
        finish();
    }

    private void loadCover(ImageView v, long albumId) {
        v.setTag(albumId);
        Bitmap cached = albumId < 0 ? null : covers.get(albumId);
        if (cached != null) { v.setImageBitmap(cached); return; }
        v.setImageResource(R.drawable.ic_launcher_fg);
        if (albumId < 0) return;
        art.execute(() -> {
            Bitmap bmp = null;
            try {
                Uri u = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId);
                if (Build.VERSION.SDK_INT >= 29) bmp = getContentResolver().loadThumbnail(u, new Size(dp(48), dp(48)), null);
                else bmp = legacyArt(albumId);
            } catch (Exception ignored) {
            }
            if (bmp == null) return;
            covers.put(albumId, bmp);
            final Bitmap b = bmp;
            main.post(() -> { if (Long.valueOf(albumId).equals(v.getTag())) v.setImageBitmap(b); });
        });
    }

    @SuppressWarnings("deprecation")
    private Bitmap legacyArt(long albumId) {
        try (Cursor c = getContentResolver().query(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, new String[]{MediaStore.Audio.Albums.ALBUM_ART},
                MediaStore.Audio.Albums._ID + "=?", new String[]{String.valueOf(albumId)}, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 4;
                return BitmapFactory.decodeFile(c.getString(0), o);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private View row(boolean withCheck) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(8), 0, dp(8));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundResource(R.drawable.bg_inner_dsp);
        img.setClipToOutline(true);
        r.addView(img, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView a = text("", 14, TEXT, true);
        a.setSingleLine();
        a.setEllipsize(TextUtils.TruncateAt.END);
        TextView b = text("", 12, MUTED, false);
        b.setSingleLine();
        b.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(a);
        t.addView(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMarginStart(dp(12));
        r.addView(t, lp);
        if (withCheck) {
            CheckBox cb = new CheckBox(this);
            cb.setButtonTintList(ColorStateList.valueOf(CYAN));
            cb.setClickable(false);
            cb.setFocusable(false);
            r.addView(cb);
        }
        r.setLayoutParams(new ListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private final class GroupAdapter extends BaseAdapter {
        public int getCount() { return shownGroups.size(); }
        public Object getItem(int p) { return shownGroups.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int p, View v, ViewGroup parent) {
            LinearLayout r = (LinearLayout) (v != null ? v : row(true));
            Group g = shownGroups.get(p);
            ImageView img = (ImageView) r.getChildAt(0);
            LinearLayout t = (LinearLayout) r.getChildAt(1);
            ((TextView) t.getChildAt(0)).setText(g.label());
            ((TextView) t.getChildAt(1)).setText(g.sub());
            CheckBox cb = (CheckBox) r.getChildAt(2);
            cb.setChecked(g.checked);
            loadCover(img, g.albumId);
            r.setOnClickListener(x -> {
                g.checked = !g.checked;
                cb.setChecked(g.checked);
                updateCounters();
            });
            return r;
        }
    }

    private final class TrackAdapter extends BaseAdapter {
        public int getCount() { return shownTracks.size(); }
        public Object getItem(int p) { return shownTracks.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int p, View v, ViewGroup parent) {
            LinearLayout r = (LinearLayout) (v != null ? v : row(false));
            LibTrack tr = shownTracks.get(p);
            LinearLayout t = (LinearLayout) r.getChildAt(1);
            ((TextView) t.getChildAt(0)).setText(tr.title.isEmpty() ? tr.name : tr.title);
            ((TextView) t.getChildAt(1)).setText((tr.artist.isEmpty() ? "" : tr.artist + " • ") + (tr.album.isEmpty() ? tr.folder : tr.album));
            loadCover((ImageView) r.getChildAt(0), tr.albumId);
            r.setOnClickListener(x -> {
                Intent data = new Intent();
                data.setData(tr.uri);
                data.putExtra("name", tr.name);
                setResult(RESULT_OK, data);
                finish();
            });
            return r;
        }
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        art.shutdownNow();
        super.onDestroy();
    }
}
