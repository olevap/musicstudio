package it.musicmatch.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaMetadataRetriever;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    static final String VERSION = "2.7";

    // ---------- stato ----------
    static class Track { final Uri uri; final String name; Track(Uri u, String n) { uri = u; name = n; } }
    interface TrackAction { void run(Track t); }

    MediaController player;
    ListenableFuture<MediaController> connection;
    ArrayList<Track> tracks = new ArrayList<>();
    int current = -1;
    volatile int generation = 0;
    Uri tree;
    final Handler h = new Handler(Looper.getMainLooper());
    String page = "players";
    boolean scanning = false;

    // ---------- palette del template ----------
    int cDeep, cMain, cCard, cInput, cHover, cBorder, cText, cMuted, cAccent, cAccentSoft, cGood, cWarn, cBad, cOnAccent, cOrig, gA, gB;
    boolean lightBars;

    void palette() {
        if (dark()) {
            cDeep = 0xff15181e; cMain = 0xff1d2129; cCard = 0xff232832; cInput = 0xff181b22; cHover = 0xff2b313e;
            cBorder = 0xff313744; cText = 0xffe6e9ef; cMuted = 0xff8b94a5; cAccent = 0xff21a7aa; cAccentSoft = 0x3321a7aa; cGood = 0xff54d5ae;
        } else {
            cDeep = 0xffe2eeee; cMain = 0xfff0f7f7; cCard = Color.WHITE; cInput = 0xfff6faf9; cHover = 0xffe1f0ef;
            cBorder = 0xffcbdedd; cText = 0xff183536; cMuted = 0xff526e70; cAccent = 0xff087f83; cAccentSoft = 0x29087f83; cGood = 0xff16866b;
        }
        cWarn = 0xffb57a18; cBad = 0xffd94343; cOnAccent = Color.WHITE; cOrig = cMuted; gA = 0xff087f83; gB = 0xff29b9ad; lightBars = !dark();
    }

    /** Palette "Dark DSP" della schermata Gemini (pagina Normalizzazione). */
    void dspPalette() {
        cDeep = 0xff0e1318; cMain = 0xff0e1318; cCard = 0xff161d24; cInput = 0xff232d37; cHover = 0xff1f2933; cBorder = 0xff28333f;
        cText = 0xfff0f4f8; cMuted = 0xff8b99a8; cAccent = 0xff29e7ff; cAccentSoft = 0x2629e7ff; cGood = 0xff4be3a8;
        cWarn = 0xffffb547; cBad = 0xffff6b5b; cOnAccent = 0xff0e1318; cOrig = 0xffff6b5b; gA = 0xff0fb5d0; gB = 0xff29e7ff; lightBars = false;
    }

    @SuppressWarnings("deprecation")
    void applyWindowColors() {
        getWindow().setStatusBarColor(cDeep);
        getWindow().setNavigationBarColor(cDeep);
        View d = getWindow().getDecorView();
        int f = d.getSystemUiVisibility();
        f = lightBars ? f | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : f & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        d.setSystemUiVisibility(f);
    }

    boolean dark() { return getSharedPreferences("audio", 0).getBoolean("dark", false); }

    // ---------- viste principali ----------
    LinearLayout root;
    FrameLayout workspace;
    TextView now, timeText, statusText, tabSub, trackName, playBtn;
    SeekBar seek;
    BaseAdapter libAdapter;

    // monitor
    Ring mRing; Bar mBar; Chart mChart;
    TextView mPhase, mSummary, mCurrent, mAction, statLive, statAvg, statCount, statEta;
    TextView[] stepNum = new TextView[4], stepNote = new TextView[4];
    Bar[] stepBar = new Bar[4];
    LinearLayout[] stepCard = new LinearLayout[4];

    // ---------- helper grafici ----------
    int dp(float n) { return (int) (n * getResources().getDisplayMetrics().density + .5f); }

    GradientDrawable shape(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    Drawable ripple(Drawable content, int color) { return new RippleDrawable(ColorStateList.valueOf(color), content, null); }

    TextView label(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    TextView kicker(String s) {
        TextView t = label(s, 10, cAccent, true);
        t.setLetterSpacing(.16f);
        return t;
    }

    /** style: 0 normale, 1 primario, 2 piatto (menu) */
    TextView button(String s, int style, Runnable r) {
        TextView t = label(s, 14, style == 1 ? cOnAccent : cText, style == 1);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine();
        if (style == 2) {
            t.setPadding(dp(10), dp(6), dp(10), dp(6));
            t.setBackground(ripple(shape(0x00000000, 0, 8), cHover));
        } else {
            t.setPadding(dp(14), dp(9), dp(14), dp(9));
            t.setBackground(ripple(style == 1 ? shape(cAccent, 0, 9) : shape(cCard, cBorder, 9), style == 1 ? 0x44ffffff : cHover));
        }
        t.setOnClickListener(v -> r.run());
        return t;
    }

    LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }

    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }

    LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(shape(cCard, cBorder, 16));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        c.setElevation(dp(1));
        return c;
    }

    View divider() { View v = new View(this); v.setBackgroundColor(cBorder); return v; }

    /** Disposizione a capo automatico per i pulsanti (come flex-wrap). */
    static class Flow extends ViewGroup {
        final int gap;
        Flow(Context c, int gap) { super(c); this.gap = gap; }

        @Override protected void onMeasure(int ws, int hs) {
            int max = MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED ? (1 << 29) : MeasureSpec.getSize(ws);
            int x = 0, y = 0, rowH = 0, width = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                v.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int w = v.getMeasuredWidth(), hh = v.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += rowH + gap; rowH = 0; }
                x += w + gap;
                rowH = Math.max(rowH, hh);
                width = Math.max(width, x - gap);
            }
            setMeasuredDimension(resolveSize(width, ws), resolveSize(y + rowH, hs));
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l, x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                int w = v.getMeasuredWidth(), hh = v.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += rowH + gap; rowH = 0; }
                v.layout(x, y, x + w, y + hh);
                x += w + gap;
                rowH = Math.max(rowH, hh);
            }
        }
    }

    /** Barra di avanzamento arrotondata con sfumatura verde acqua. */
    class Bar extends View {
        float value; final int heightDp;
        Bar(int heightDp) { super(MainActivity.this); this.heightDp = heightDp; }
        void set(float v) { value = Float.isNaN(v) ? 0 : Math.max(0, Math.min(1, v)); invalidate(); }

        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(MeasureSpec.getSize(ws), dp(heightDp)); }

        @Override protected void onDraw(Canvas c) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float r = getHeight() / 2f;
            p.setColor(cBorder);
            c.drawRoundRect(0, 0, getWidth(), getHeight(), r, r, p);
            if (value > 0) {
                float w = Math.max(getHeight(), getWidth() * value);
                p.setShader(new LinearGradient(0, 0, Math.max(1, w), 0, gA, gB, Shader.TileMode.CLAMP));
                c.drawRoundRect(0, 0, w, getHeight(), r, r, p);
            }
        }
    }

    /** Anello percentuale del monitor. */
    class Ring extends View {
        float value;
        Ring() { super(MainActivity.this); }
        void set(float v) { value = Float.isNaN(v) ? 0 : Math.max(0, Math.min(1, v)); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float s = dp(7), w = getWidth(), hh = getHeight();
            RectF r = new RectF(s / 2, s / 2, w - s / 2, hh - s / 2);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s);
            p.setColor(cBorder);
            c.drawArc(r, 0, 360, false, p);
            p.setColor(cAccent);
            p.setStrokeCap(Paint.Cap.ROUND);
            if (value > 0) c.drawArc(r, -90, 360 * value, false, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(cText);
            p.setTextSize(dp(17));
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(Math.round(value * 100) + "%", w / 2, hh / 2 - (p.descent() + p.ascent()) / 2, p);
        }
    }

    /** Grafico "Andamento reale · brani/s". */
    class Chart extends View {
        Chart() { super(MainActivity.this); }

        @Override protected void onDraw(Canvas c) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float w = getWidth(), hh = getHeight();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            p.setColor(cMuted);
            p.setAlpha(60);
            p.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(4)}, 0));
            for (int i = 1; i <= 3; i++) c.drawLine(0, hh * i / 4f, w, hh * i / 4f, p);
            p.setPathEffect(null);
            int n = rates.size();
            if (n < 2) return;
            float max = .01f;
            for (float r : rates) max = Math.max(max, r);
            max *= 1.15f;
            Path line = new Path(), area = new Path();
            for (int i = 0; i < n; i++) {
                float x = w * i / (n - 1), y = hh * (1 - rates.get(i) / max);
                if (i == 0) { line.moveTo(x, y); area.moveTo(x, hh); }
                line.lineTo(x, y);
                area.lineTo(x, y);
            }
            area.lineTo(w, hh);
            area.close();
            Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
            f.setColor(cAccent);
            f.setAlpha(46);
            c.drawPath(area, f);
            p.setColor(cAccent);
            p.setAlpha(255);
            p.setStrokeWidth(dp(2));
            c.drawPath(line, p);
        }
    }

    // ---------- ciclo di vita ----------
    @Override public void onCreate(Bundle b) {
        setTheme(dark() ? R.style.StudioDark : R.style.Studio);
        super.onCreate(b);
        palette();
        root = column();
        root.setBackgroundColor(cDeep);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(), i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        setContentView(root);
        connection = new MediaController.Builder(this, new SessionToken(this, new ComponentName(this, PlaybackService.class))).buildAsync();
        connection.addListener(() -> {
            try {
                player = connection.get();
                player.addListener(new Player.Listener() {
                    @Override public void onMediaItemTransition(MediaItem item, int reason) { sync(); }
                    @Override public void onIsPlayingChanged(boolean p) { updatePlayButton(); }
                });
                sync();
                updatePlayButton();
            } catch (Exception e) {
                message("Lettore non disponibile");
            }
        }, h::post);
        String saved = getPreferences(0).getString("tree", null);
        if (saved != null) { tree = Uri.parse(saved); scan(); } else render();
        handleShare(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleShare(i);
    }

    // ---------- 2.6: link Spotify condivisi ----------
    String spotifyId, spotifyTitle;

    /** "Condividi" da Spotify: legge il titolo e cerca il brano nella libreria locale. */
    void handleShare(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        String text = i.getStringExtra(Intent.EXTRA_TEXT);
        i.setAction(Intent.ACTION_MAIN); // non ripetere se l'attività viene ricreata
        String id = OnlineTags.spotifyTrackId(text);
        if (id == null) { message("Il testo condiviso non contiene un brano Spotify"); return; }
        message("Leggo il brano da Spotify…");
        new Thread(() -> {
            String title;
            try {
                title = OnlineTags.spotifyTitle(id);
            } catch (Exception e) {
                title = "";
            }
            String t = title;
            runOnUiThread(() -> {
                spotifyId = id;
                spotifyTitle = t;
                if (!scanning) showSpotifyMatches();
            });
        }).start();
    }

    void showSpotifyMatches() {
        if (spotifyId == null || isFinishing()) return;
        String id = spotifyId, title = spotifyTitle;
        spotifyId = null;
        ArrayList<Integer> found = new ArrayList<>();
        ArrayList<Double> scores = new ArrayList<>();
        if (!title.isEmpty()) {
            String key = SmartText.key(title);
            for (int i = 0; i < tracks.size(); i++) {
                String name = tracks.get(i).name;
                double sc = Math.max(SmartText.similarity(title, NameCleaner.split(NameCleaner.clean(name, false))[1]), SmartText.similarity(title, name));
                if (key.length() >= 3 && SmartText.key(name).contains(key)) sc = Math.max(sc, 0.95);
                if (sc < 0.6) continue;
                int pos = 0;
                while (pos < scores.size() && scores.get(pos) >= sc) pos++;
                found.add(pos, i);
                scores.add(pos, sc);
            }
        }
        while (found.size() > 6) { found.remove(6); scores.remove(6); }
        String head = title.isEmpty() ? "Brano Spotify" : "Da Spotify: " + title;
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(head)
                .setNeutralButton("Apri in Spotify", (d, w) -> openSpotify(id))
                .setNegativeButton("Chiudi", null);
        if (found.isEmpty()) {
            b.setMessage(tracks.isEmpty() ? "Scegli prima la cartella della musica per cercare il brano nella libreria."
                    : "Il brano non è nella libreria di questa cartella.");
        } else {
            String[] items = new String[found.size()];
            for (int i = 0; i < items.length; i++) items[i] = tracks.get(found.get(i)).name + "  (" + Math.round(scores.get(i) * 100) + "%)";
            b.setItems(items, (d, w) -> {
                int index = found.get(w);
                Track t = tracks.get(index);
                new AlertDialog.Builder(this).setTitle(t.name).setItems(new String[]{"Riproduci", "Normalizza (LUFS)", "Strumenti…"}, (d2, k) -> {
                    if (k == 0) start(index); else if (k == 1) startNorm(t.uri, t.name); else tools(t);
                }).show();
            });
        }
        b.show();
    }

    void openSpotify(String id) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("spotify:track:" + id)));
        } catch (Exception e) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/track/" + id))); }
            catch (Exception e2) { message("Nessuna app per aprire Spotify"); }
        }
    }

    @Override protected void onStart() { super.onStart(); h.removeCallbacks(tick); h.post(tick); }

    @Override protected void onStop() { h.removeCallbacks(tick); super.onStop(); }

    @Override protected void onDestroy() {
        generation++;
        h.removeCallbacks(tick);
        if (connection != null) MediaController.releaseFuture(connection);
        cancelMic = true;
        cancelIndex = true;
        normCancel = true;
        albumCancel = true;
        super.onDestroy();
    }

    void message(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }

    // ---------- interfaccia ----------
    void render() {
        if (page.equals("normalizza")) dspPalette(); else palette();
        applyWindowColors();
        updateBack();
        root.removeAllViews();
        root.setBackgroundColor(cDeep);
        albumBar = null; albumStatusView = null; albumRunBtn = null;
        mRing = null; libAdapter = null; trackName = null; now = null; timeText = null; seek = null; playBtn = null;
        statusText = null; tabSub = null; normPreviewBtn = null; normExportBtn = null;
        if (page.equals("normalizza")) { buildNormalizeScreen(); return; }

        // barra dei menu
        LinearLayout menubar = column();
        menubar.setBackgroundColor(cDeep);
        menubar.setPadding(dp(14), dp(8), dp(8), dp(2));
        LinearLayout head = row();
        TextView title = label("🎛 MusicStudio • " + VERSION, 16, cText, true);
        head.addView(title, lp(0, -2, 1));
        TextView engine = label(indexing ? "Indicizzazione…" : "Motore locale pronto", 11, cMuted, false);
        engine.setPadding(dp(6), 0, dp(6), 0);
        head.addView(engine);
        menubar.addView(head);
        HorizontalScrollView menuScroll = new HorizontalScrollView(this);
        menuScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout menu = row();
        menu.addView(button("File", 2, this::fileMenu));
        menu.addView(button("Cambia cartella", 2, this::choose));
        menu.addView(button("Librerie Offline", 2, () -> show("archivi")));
        menu.addView(button("Tema", 2, this::toggleTheme));
        menu.addView(button("Strumenti", 2, () -> show("strumenti")));
        menu.addView(button("Audio", 2, this::audioSettings));
        menuScroll.addView(menu);
        menubar.addView(menuScroll);
        root.addView(menubar);
        root.addView(divider(), lp(-1, dp(1)));

        // schede
        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setBackgroundColor(cDeep);
        LinearLayout tabs = row();
        boolean toolsTab = page.equals("strumenti") || page.equals("normalizza") || page.equals("album"), playerTab = page.equals("lettore");
        tabs.addView(tab("Players", !toolsTab && !playerTab, () -> show("players")));
        tabs.addView(tab("Strumenti Audio & ID3", toolsTab, () -> show("strumenti")));
        View sub = tab(currentLabel("Nessun brano"), playerTab, () -> show("lettore"));
        tabSub = (TextView) ((LinearLayout) sub).getChildAt(0);
        if (!playerTab) tabSub.setTextColor(cMuted);
        tabs.addView(sub);
        tabScroll.addView(tabs);
        root.addView(tabScroll);
        root.addView(divider(), lp(-1, dp(1)));

        // corpo: barra laterale + area di lavoro
        LinearLayout body = row();
        body.setGravity(Gravity.TOP);
        ScrollView railScroll = new ScrollView(this);
        railScroll.setVerticalScrollBarEnabled(false);
        railScroll.setBackgroundColor(cDeep);
        LinearLayout rail = column();
        rail.setPadding(dp(4), dp(6), dp(4), dp(6));
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        rail.addView(railButton("💿", "Players", page.equals("players"), () -> show("players")));
        rail.addView(railButton("🗄", "Libreria", page.equals("libreria"), () -> show("libreria")));
        rail.addView(railButton("📁", "Cartella", false, this::favorites));
        rail.addView(railButton("📚", "Archivi", page.equals("archivi"), () -> show("archivi")));
        rail.addView(railButton("✎", "ID3 Tag", false, this::manualAll));
        rail.addView(railButton("🖼", "Cover", false, () -> pickTrack("Copertina per", true, this::askCover)));
        rail.addView(railButton("⇄", "Rinomina", false, this::batchRename));
        rail.addView(railButton("✨", "Batch", false, this::indexFolder));
        rail.addView(railButton("🎚", "Audio", false, this::audioSettings));
        rail.addView(railButton("🔊", "LUFS", page.equals("normalizza"), () -> show("normalizza")));
        rail.addView(railButton("💿", "Album", page.equals("album"), () -> show("album")));
        rail.addView(railButton("💾", "Salva", false, () -> catalogFile(true)));
        rail.addView(railButton("◐", "Tema", false, this::toggleTheme));
        railScroll.addView(rail);
        body.addView(railScroll, lp(dp(62), -1));
        View railLine = divider();
        body.addView(railLine, lp(dp(1), -1));
        workspace = new FrameLayout(this);
        workspace.setBackgroundColor(cMain);
        body.addView(workspace, lp(0, -1, 1));
        root.addView(body, lp(-1, 0, 1));

        switch (page) {
            case "libreria": buildLibrary(); break;
            case "archivi": buildArchives(); break;
            case "strumenti": buildTools(); break;
            case "lettore": buildPlayer(); break;
            case "normalizza": buildNormalize(); break;
            case "album": buildAlbum(); break;
            default: buildStudio();
        }

        // barra del lettore
        root.addView(divider(), lp(-1, dp(1)));
        LinearLayout pb = column();
        pb.setBackgroundColor(cCard);
        pb.setPadding(dp(10), dp(8), dp(12), dp(2));
        LinearLayout controls = row();
        controls.addView(roundButton("⏮", false, () -> step(-1)), margins(lp(dp(42), dp(42)), 0, 0, 6, 0));
        playBtn = roundButton(player != null && player.isPlaying() ? "Ⅱ" : "▶", true, this::toggle);
        controls.addView(playBtn, margins(lp(dp(46), dp(46)), 0, 0, 6, 0));
        controls.addView(roundButton("⏭", false, () -> step(1)), margins(lp(dp(42), dp(42)), 0, 0, 10, 0));
        LinearLayout info = column();
        now = label(currentLabel("Seleziona un brano"), 14, cText, true);
        now.setSingleLine();
        now.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(now);
        timeText = label("0:00 / 0:00", 12, cMuted, false);
        info.addView(timeText);
        info.setOnClickListener(v -> show("lettore"));
        controls.addView(info, lp(0, -2, 1));
        pb.addView(controls);
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setProgressTintList(ColorStateList.valueOf(cAccent));
        seek.setThumbTintList(ColorStateList.valueOf(cAccent));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(cBorder));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user && player != null && player.getDuration() > 0)
                    try { player.seekTo(player.getDuration() * p / 1000L); } catch (Exception ignored) {}
            }
        });
        pb.addView(seek);
        root.addView(pb);

        // barra di stato
        statusText = label("", 11, cMuted, false);
        statusText.setSingleLine();
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusText.setBackgroundColor(cDeep);
        statusText.setPadding(dp(12), dp(5), dp(12), dp(5));
        root.addView(statusText, lp(-1, -2));
        updateStatus();
    }

    String prevPage = "players";
    Object backCallback;
    boolean backRegistered;

    void show(String p) {
        if (p.equals("normalizza") && !page.equals("normalizza")) prevPage = page;
        if (prevPage.equals("normalizza")) prevPage = "players";
        page = p;
        render();
    }

    void updateBack() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        boolean want = page.equals("normalizza");
        if (want == backRegistered) return;
        if (backCallback == null) backCallback = (android.window.OnBackInvokedCallback) () -> show(prevPage);
        if (want) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, (android.window.OnBackInvokedCallback) backCallback);
        else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((android.window.OnBackInvokedCallback) backCallback);
        backRegistered = want;
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (page.equals("normalizza")) show(prevPage); else super.onBackPressed();
    }

    View tab(String text, boolean active, Runnable r) {
        LinearLayout t = column();
        TextView l = label(text, 13, active ? cText : cMuted, active);
        l.setSingleLine();
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setMaxWidth(dp(220));
        l.setPadding(dp(14), dp(11), dp(14), dp(9));
        t.addView(l);
        View line = new View(this);
        line.setBackgroundColor(active ? cAccent : 0);
        t.addView(line, lp(-1, dp(2)));
        t.setBackground(ripple(shape(active ? cMain : cDeep, 0, 0), cHover));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    View railButton(String icon, String text, boolean active, Runnable r) {
        LinearLayout b = column();
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, dp(7), 0, dp(7));
        TextView i = label(icon, 18, active ? cAccent : cText, false);
        i.setGravity(Gravity.CENTER);
        b.addView(i);
        TextView t = label(text, 10, active ? cAccent : cMuted, active);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine();
        b.addView(t);
        b.setBackground(ripple(shape(active ? cHover : 0x00000000, 0, 12), cHover));
        b.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams p = lp(dp(54), -2);
        p.bottomMargin = dp(3);
        b.setLayoutParams(p);
        return b;
    }

    TextView roundButton(String s, boolean primary, Runnable r) {
        TextView t = label(s, primary ? 18 : 16, primary ? cOnAccent : cText, true);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(primary ? cAccent : cInput);
        if (!primary) g.setStroke(dp(1), cBorder);
        t.setBackground(ripple(g, primary ? 0x44ffffff : cHover));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    ScrollView page(LinearLayout content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        content.setPadding(dp(12), dp(14), dp(12), dp(20));
        s.addView(content);
        workspace.addView(s, new FrameLayout.LayoutParams(-1, -1));
        return s;
    }

    TextView heading(String s) { TextView t = label(s, 24, cText, true); t.setPadding(0, 0, 0, dp(10)); return t; }

    String folderName() {
        if (tree == null) return "Nessuna cartella selezionata";
        return DocumentsContract.getTreeDocumentId(tree).replaceFirst("^primary:", "Memoria interna/");
    }

    String currentLabel(String fallback) {
        if (player != null && player.getCurrentMediaItem() != null && player.getCurrentMediaItem().mediaMetadata.title != null)
            return player.getCurrentMediaItem().mediaMetadata.title.toString();
        return current >= 0 && current < tracks.size() ? tracks.get(current).name : fallback;
    }

    void updateStatus() {
        if (statusText == null) return;
        String s = scanning ? "Scansione cartella…" : tracks.size() + " brani in libreria • " + folderName();
        if (indexing) s = "Indicizzazione " + monDone + " / " + monTotal + " • " + s;
        if (normBusy) s = "Normalizzazione " + Math.round(normProgress * 100) + "% • " + s;
        if (albumBusy) s = "Album " + Math.round(albumProgress * 100) + "% • " + s;
        statusText.setText(s);
    }

    // ---------- pagina Players (Studio musicale) ----------
    void buildStudio() {
        LinearLayout c = column();
        c.addView(heading("Studio musicale"));
        Flow chips = new Flow(this, dp(8));
        chips.addView(button("📚 Librerie Offline", 0, () -> show("archivi")));
        chips.addView(button("↗ Elabora brano", 0, this::smartMenu));
        chips.addView(button("↗ Elabora playlist", 0, this::indexFolder));
        chips.addView(button("＋ Aggiungi cartella", 1, this::choose));
        c.addView(chips, margins(lp(-1, -2), 0, 0, 0, 14));

        LinearLayout panel = card();
        panel.addView(kicker("MONITOR ATTIVITÀ"));
        panel.addView(label("Indicizzazione catalogo", 17, cText, true), margins(lp(-2, -2), 0, 2, 0, 10));
        Flow actions = new Flow(this, dp(8));
        mAction = button(indexing ? "Interrompi" : "Avvia controllo", 1, () -> { if (indexing) { cancelIndex = true; mAction.setText("Interruzione…"); } else indexFolder(); });
        actions.addView(mAction);
        actions.addView(button("✎ Modifica manuale complessiva", 1, this::manualAll));
        panel.addView(actions);

        LinearLayout overview = row();
        overview.setPadding(0, dp(14), 0, dp(10));
        mRing = new Ring();
        overview.addView(mRing, margins(lp(dp(76), dp(76)), 0, 0, 12, 0));
        LinearLayout main = column();
        mPhase = label("", 15, cText, true);
        main.addView(mPhase);
        mSummary = label("", 12, cMuted, false);
        main.addView(mSummary, margins(lp(-2, -2), 0, 4, 0, 8));
        mBar = new Bar(12);
        main.addView(mBar, lp(-1, -2));
        overview.addView(main, lp(0, -2, 1));
        panel.addView(overview);

        String[] names = {"01 · Analisi", "02 · Verifica", "03 · Salvataggio catalogo", "04 · Errori"};
        for (int i = 0; i < 4; i++) {
            LinearLayout s = column();
            s.setPadding(dp(12), dp(10), dp(12), dp(10));
            s.addView(label(names[i], 12, cText, true));
            stepNum[i] = label("—", 22, i == 3 ? cBad : cAccent, true);
            s.addView(stepNum[i], margins(lp(-2, -2), 0, 4, 0, 4));
            stepBar[i] = new Bar(9);
            s.addView(stepBar[i], lp(-1, -2));
            stepNote[i] = label("In attesa", 12, cMuted, false);
            s.addView(stepNote[i], margins(lp(-2, -2), 0, 6, 0, 0));
            stepCard[i] = s;
            panel.addView(s, margins(lp(-1, -2), 0, 0, 0, 8));
        }

        LinearLayout grid = column();
        LinearLayout r1 = row(), r2 = row();
        statLive = metric(r1, "VELOCITÀ LIVE", true);
        statAvg = metric(r1, "MEDIA / PICCO", false);
        statCount = metric(r2, "ELABORATI / TOTALI", true);
        statEta = metric(r2, "TEMPO RIMANENTE (STIMA)", false);
        grid.addView(r1);
        grid.addView(r2, margins(lp(-1, -2), 0, 8, 0, 0));
        panel.addView(grid, margins(lp(-1, -2), 0, 4, 0, 8));

        LinearLayout chartBox = column();
        chartBox.setBackground(shape(cInput, cBorder, 12));
        chartBox.setPadding(dp(10), dp(10), dp(10), dp(10));
        chartBox.addView(label("ANDAMENTO REALE · brani/s", 11, cMuted, false));
        mChart = new Chart();
        chartBox.addView(mChart, margins(lp(-1, dp(96)), 0, 6, 0, 0));
        panel.addView(chartBox);
        mCurrent = label("", 12, cMuted, false);
        panel.addView(mCurrent, margins(lp(-2, -2), 0, 8, 0, 0));
        panel.addView(label("Verifica: riferimenti già presenti nel catalogo e invariati. Salvataggio: impronte nel catalogo offline, i file originali non vengono modificati.", 11, cMuted, false), margins(lp(-2, -2), 0, 6, 0, 0));
        c.addView(panel);
        page(c);
        refreshMonitor();
    }

    TextView metric(LinearLayout row, String title, boolean first) {
        LinearLayout m = column();
        m.setBackground(shape(cInput, cBorder, 12));
        m.setPadding(dp(10), dp(9), dp(10), dp(9));
        m.addView(label(title, 10, cMuted, false));
        TextView v = label("—", 20, cText, true);
        v.setSingleLine();
        m.addView(v);
        row.addView(m, margins(lp(0, -2, 1), first ? 0 : 4, 0, first ? 4 : 0, 0));
        return v;
    }

    void refreshMonitor() {
        updateStatus();
        if (mRing == null) return;
        float total = Math.max(1, monTotal);
        mRing.set(monTotal == 0 ? 0 : monDone / total);
        mBar.set(monTotal == 0 ? 0 : monDone / total);
        mPhase.setText(monitorState);
        mSummary.setText(monDone + " / " + monTotal + " brani elaborati");
        mAction.setText(indexing ? (cancelIndex ? "Interruzione…" : "Interrompi") : "Avvia controllo");
        int[] values = {monDone, monSkipped, monSaved, monErrors};
        String[] notes = {
                indexing ? "In corso" : monTotal > 0 && monDone >= monTotal ? "Completata" : monitorState,
                "Riferimenti invariati saltati",
                "Nuove impronte nel catalogo",
                monErrors == 0 ? "Nessun errore" : "File non decodificabili"};
        for (int i = 0; i < 4; i++) {
            stepNum[i].setText(i == 0 ? monDone + " / " + monTotal : String.valueOf(values[i]));
            stepBar[i].set(monTotal == 0 ? 0 : values[i] / total);
            stepNote[i].setText(notes[i]);
            boolean active = indexing && i == 0;
            stepCard[i].setBackground(shape(cCard, active ? cAccent : cBorder, 12));
        }
        stepNum[3].setTextColor(monErrors > 0 ? cBad : cGood);
        long elapsed = monStart == 0 ? 0 : SystemClock.elapsedRealtime() - monStart;
        float avg = elapsed > 0 ? monDone * 1000f / elapsed : 0;
        float live = rates.isEmpty() ? 0 : rates.get(rates.size() - 1);
        statLive.setText(monDone == 0 ? "—" : String.format(Locale.ITALY, "%.2f/s", live));
        statAvg.setText(monDone == 0 ? "—" : String.format(Locale.ITALY, "%.2f / %.2f", avg, peak));
        statCount.setText(monDone + " / " + monTotal);
        statEta.setText(indexing && avg > 0 ? duration((long) ((monTotal - monDone) / avg * 1000)) : "—");
        mCurrent.setText(monFile.isEmpty() ? "Nessun brano elaborato" : "Ultimo brano: " + monFile);
        mChart.invalidate();
    }

    static String duration(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    // ---------- pagina Libreria ----------
    void buildLibrary() {
        LinearLayout c = column();
        c.setPadding(dp(12), dp(14), dp(12), 0);
        c.addView(heading("Libreria"));
        LinearLayout info = row();
        TextView where = label("📁 " + folderName(), 12, cMuted, false);
        where.setSingleLine();
        where.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(where, lp(0, -2, 1));
        info.addView(button("Aggiorna", 0, () -> { if (tree != null) { stop(); scan(); } else choose(); }));
        c.addView(info, margins(lp(-1, -2), 0, 0, 0, 10));
        if (tracks.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(label(scanning ? "Scansione in corso…" : "Nessun brano", 16, cText, true));
            empty.addView(label("Scegli una cartella con la musica: verranno lette anche le sottocartelle.", 13, cMuted, false), margins(lp(-2, -2), 0, 4, 0, 12));
            if (!scanning) empty.addView(button("＋ Scegli cartella", 1, this::choose), lp(-2, -2));
            c.addView(empty);
            workspace.addView(c, new FrameLayout.LayoutParams(-1, -1));
            return;
        }
        EditText search = new EditText(this);
        search.setSingleLine();
        search.setHint("🔍  Cerca brani");
        search.setTextSize(14);
        search.setTextColor(cText);
        search.setHintTextColor(cMuted);
        search.setBackground(shape(cInput, cBorder, 10));
        search.setPadding(dp(12), dp(10), dp(12), dp(10));
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        c.addView(search, margins(lp(-1, -2), 0, 0, 0, 6));
        TextView hint = label("Tocca per ascoltare • pressione lunga per gli strumenti del brano", 11, cMuted, false);
        c.addView(hint, margins(lp(-2, -2), 2, 0, 0, 4));
        ArrayList<Integer> shown = new ArrayList<>();
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, dp(4), 0, dp(12));
        libAdapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int p) { return tracks.get(shown.get(p)); }
            public long getItemId(int p) { return shown.get(p); }
            public View getView(int p, View v, ViewGroup parent) {
                if (v == null) v = trackRow();
                int idx = shown.get(p);
                Track t = tracks.get(idx);
                boolean playing = idx == current;
                LinearLayout r = (LinearLayout) v;
                TextView icon = (TextView) r.getChildAt(0);
                LinearLayout texts = (LinearLayout) r.getChildAt(1);
                TextView name = (TextView) texts.getChildAt(0), meta = (TextView) texts.getChildAt(1);
                int dot = t.name.lastIndexOf('.');
                name.setText(dot > 0 ? t.name.substring(0, dot) : t.name);
                name.setTextColor(playing ? cAccent : cText);
                String ext = dot > 0 ? t.name.substring(dot + 1).toUpperCase(Locale.ROOT) : "AUDIO";
                meta.setText(playing ? ext + " • in riproduzione" : ext);
                icon.setText(playing ? "▶" : "♫");
                r.setBackground(ripple(shape(playing ? cHover : 0x00000000, 0, 12), cHover));
                return v;
            }
        };
        list.setAdapter(libAdapter);
        Runnable fill = () -> {
            shown.clear();
            String q = SmartText.key(search.getText().toString());
            String raw = search.getText().toString();
            for (int i = 0; i < tracks.size(); i++)
                if (q.isEmpty() || SmartText.key(tracks.get(i).name).contains(q) || SmartText.similarity(tracks.get(i).name, raw) > .75)
                    shown.add(i);
            libAdapter.notifyDataSetChanged();
        };
        fill.run();
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
            public void onTextChanged(CharSequence s, int a, int b, int d) { fill.run(); }
            public void afterTextChanged(Editable e) {}
        });
        list.setOnItemClickListener((a, v, p, id) -> start(shown.get(p)));
        list.setOnItemLongClickListener((a, v, p, id) -> { tools(tracks.get(shown.get(p))); return true; });
        c.addView(list, lp(-1, 0, 1));
        workspace.addView(c, new FrameLayout.LayoutParams(-1, -1));
    }

    View trackRow() {
        LinearLayout r = row();
        r.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView icon = label("♫", 16, cAccent, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(shape(cAccentSoft, 0, 10));
        r.addView(icon, margins(lp(dp(40), dp(40)), 0, 0, 12, 0));
        LinearLayout texts = column();
        TextView name = label("", 14, cText, false);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        texts.addView(label("", 11, cMuted, false));
        r.addView(texts, lp(0, -2, 1));
        r.setLayoutParams(new ListView.LayoutParams(-1, -2));
        return r;
    }

    // ---------- pagine Archivi e Strumenti ----------
    void buildArchives() {
        LinearLayout c = column();
        c.addView(heading("Librerie offline"));
        LinearLayout stat = card();
        stat.addView(kicker("CATALOGO INTELLIGENTE"));
        TextView count = label("Conteggio riferimenti…", 17, cText, true);
        stat.addView(count, margins(lp(-2, -2), 0, 4, 0, 4));
        stat.addView(label("Impronte AudioPrint sperimentali dei primi 59 secondi e dizionario delle correzioni. Tutto resta sul telefono.", 12, cMuted, false));
        c.addView(stat, margins(lp(-1, -2), 0, 0, 0, 12));
        new Thread(() -> {
            String text;
            try (Catalog cat = new Catalog(this)) { cat.migrate(this); text = cat.count() + " riferimenti nel catalogo"; }
            catch (Exception e) { text = "Catalogo non leggibile"; }
            String t = text;
            runOnUiThread(() -> count.setText(t));
        }).start();
        tiles(c, new String[][]{
                {"🔎", "Riconosci brano", "Cerca nel catalogo per testo e audio"},
                {"✨", "Indicizza cartella", "Aggiunge i brani della cartella corrente"},
                {"🎙", "Ascolta dal microfono", "Fino a 12 secondi, confronto offline"},
                {"≋", "Duplicati acustici", "Brani con impronta simile (soglia 90%)"},
                {"📖", "Dizionario", "Insegna una correzione permanente"},
                {"⤓", "Esporta catalogo", "Salva impronte e dizionario in JSON"},
                {"⤒", "Importa catalogo", "Unisce un catalogo JSON esportato"}},
                new Runnable[]{this::smartMenu, this::indexFolder, this::microphone, this::duplicates, this::teach, () -> catalogFile(true), () -> catalogFile(false)});
        page(c);
    }

    void buildTools() {
        LinearLayout c = column();
        c.addView(heading("Strumenti Audio & ID3"));
        c.addView(label("Le modifiche ai tag creano sempre una copia: l'originale non viene toccato.", 12, cMuted, false), margins(lp(-2, -2), 0, -4, 0, 12));
        tiles(c, new String[][]{
                {"🔊", "Normalizzazione LUFS", "Misura EBU R128 e crea una copia normalizzata"},
                {"💿", "Mastering album", "Tutto l'album normalizzato, con playlist e report"},
                {"🎚", "Equalizzatore e audio", "Bassi, medi, alti, guadagno, ReplayGain"},
                {"✎", "Metadati MP3", "Titolo, artista, album, anno, ricerca online"},
                {"🖼", "Copertina MP3", "Inserisce un'immagine JPEG o PNG"},
                {"⧉", "Rinomina copia", "Salva il brano con un altro nome"},
                {"📈", "Analizza volume", "Livello RMS e attenuazione per brano"},
                {"ℹ", "Leggi metadati", "Titolo, artista, durata, bitrate"},
                {"⇄", "Rinomina gruppo", "Artista - Titolo dai tag, con anteprima"},
                {"🧽", "Pulisci nomi file", "Toglie (Official Video), [320kbps], link, con anteprima"},
                {"↶", "Annulla rinomina", "Ripristina i nomi dell'ultimo gruppo"},
                {"☰", "Modifica complessiva", "Filtra e apri l'editor di ogni MP3"},
                {"🧹", "Pulisci cache", "Libera la cache, il catalogo resta"}},
                new Runnable[]{
                        () -> show("normalizza"),
                        () -> show("album"),
                        this::audioSettings,
                        () -> pickTrack("Metadati di", true, this::metadata),
                        () -> pickTrack("Copertina per", true, this::askCover),
                        () -> pickTrack("Copia di", false, this::askCopyName),
                        () -> pickTrack("Volume di", false, this::analyzeVolume),
                        () -> pickTrack("Metadati di", false, this::readTags),
                        this::batchRename, this::cleanNames, this::undoRename, this::manualAll, this::clearCache});
        page(c);
    }

    void tiles(LinearLayout parent, String[][] items, Runnable[] actions) {
        LinearLayout r = null;
        for (int i = 0; i < items.length; i++) {
            if (i % 2 == 0) { r = row(); r.setGravity(Gravity.TOP); parent.addView(r, margins(lp(-1, -2), 0, 0, 0, 8)); }
            LinearLayout t = column();
            t.setPadding(dp(12), dp(12), dp(12), dp(12));
            t.setBackground(ripple(shape(cCard, cBorder, 14), cHover));
            t.setMinimumHeight(dp(112));
            TextView icon = label(items[i][0], 22, cAccent, false);
            t.addView(icon);
            t.addView(label(items[i][1], 14, cText, true), margins(lp(-2, -2), 0, 6, 0, 2));
            t.addView(label(items[i][2], 12, cMuted, false));
            Runnable a = actions[i];
            t.setOnClickListener(v -> a.run());
            r.addView(t, margins(lp(0, -1, 1), i % 2 == 0 ? 0 : 4, 0, i % 2 == 0 ? 4 : 0, 0));
        }
        if (items.length % 2 == 1 && r != null) r.addView(new View(this), margins(lp(0, 1, 1), 4, 0, 0, 0));
    }

    // ---------- pagina Lettore ----------
    void buildPlayer() {
        LinearLayout c = column();
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView disc = label("♫", 80, Color.WHITE, false);
        disc.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xff29b9ad, 0xff087f83});
        bg.setShape(GradientDrawable.OVAL);
        disc.setBackground(bg);
        disc.setElevation(dp(6));
        c.addView(disc, margins(lp(dp(200), dp(200)), 0, 24, 0, 20));
        trackName = label(currentLabel("Nessun brano"), 20, cText, true);
        trackName.setGravity(Gravity.CENTER);
        c.addView(trackName, lp(-1, -2));
        TextView where = label(folderName(), 12, cMuted, false);
        where.setGravity(Gravity.CENTER);
        c.addView(where, margins(lp(-1, -2), 0, 4, 0, 18));
        Flow actions = new Flow(this, dp(8));
        actions.addView(button("🎚 Equalizzatore", 0, this::audioSettings));
        actions.addView(button("🗄 Libreria", 0, () -> show("libreria")));
        if (current >= 0) actions.addView(button("⋯ Strumenti brano", 0, () -> tools(tracks.get(current))));
        c.addView(actions, lp(-2, -2));
        page(c);
    }

    // ---------- pagina Normalizzazione ----------
    Uri normUri;
    String normName = "", normStatus = "", normResult = "", normAfterKey = "";
    LoudMeter.Stats normBefore, normAfter;
    boolean normBusy;
    volatile boolean normCancel;
    float normProgress;
    int normScroll;
    Bar normBar;
    TextView normStatusView, normPreviewBtn, normExportBtn;

    SharedPreferences np() { return getSharedPreferences("norm", 0); }
    int normMode() { return np().getInt("mode", 0); }
    float normTarget() { return np().getFloat("target", -14f); }
    boolean normTP() { return np().getBoolean("tp", true); }
    boolean normLimiter() { return np().getBoolean("limiter", true); }
    boolean normDual() { return np().getBoolean("dual", true); }
    boolean normEnhance() { return np().getBoolean("enhance", false); }
    int normFormat() { return np().getInt("format", Loudness.M4A); }
    double ceilingDb() { return normTP() ? -1.0 : -0.1; }
    float limiterCeiling() { return normTP() ? -1.5f : -0.3f; }
    String normKey() { return normMode() + "|" + normTarget() + "|" + normTP() + "|" + normLimiter() + "|" + normDual() + "|" + normEnhance(); }
    boolean normMeasured() { return normAfter != null && normAfterKey.equals(normKey()); }

    static String f1(double v) { return String.format(Locale.ITALY, "%.1f", v); }
    static String s1(double v) { return String.format(Locale.ITALY, "%+.1f", v); }

    double normGain() {
        LoudMeter.Stats s = normBefore;
        if (s == null) return 0;
        double peak = normTP() ? s.truePeak : s.samplePeak;
        double g;
        if (normMode() == 1) g = ceilingDb() - peak;
        else {
            if (s.silent()) return 0;
            g = normTarget() - s.integrated;
            if (!normLimiter()) g = Math.min(g, ceilingDb() - peak);
        }
        return Math.max(-40, Math.min(30, g));
    }

    boolean normCapped() {
        LoudMeter.Stats s = normBefore;
        return s != null && normMode() == 0 && !normLimiter() && !s.silent() && normTarget() - s.integrated > normGain() + 0.05;
    }

    /** Forma d'onda originale e normalizzata (stima o misura del risultato). */
    class Wave extends View {
        Wave() { super(MainActivity.this); }

        @Override protected void onDraw(Canvas c) {
            float hh = getHeight(), gap = dp(8), lane = (hh - gap) / 2f;
            float[] env = normBefore == null ? null : normBefore.envelope;
            lane(c, 0, lane, env, 1f, false, cOrig, "Originale");
            boolean measured = normMeasured();
            lane(c, lane + gap, lane, measured ? normAfter.envelope : env, measured ? 1f : (float) Math.pow(10, normGain() / 20), !measured,
                    cAccent, measured ? "Normalizzata · misurata" : "Normalizzata · stima");
        }

        void lane(Canvas c, float top, float h, float[] env, float g, boolean predict, int color, String title) {
            float w = getWidth(), mid = top + h / 2, scale = h / 2 * 0.86f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(cInput);
            c.drawRoundRect(0, top, w, top + h, dp(8), dp(8), p);
            Paint d = new Paint(Paint.ANTI_ALIAS_FLAG);
            d.setStyle(Paint.Style.STROKE);
            d.setStrokeWidth(dp(1));
            d.setColor(cMuted);
            d.setAlpha(90);
            d.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(4)}, 0));
            float ceil = (float) Math.pow(10, ceilingDb() / 20) * scale;
            c.drawLine(0, mid - ceil, w, mid - ceil, d);
            c.drawLine(0, mid + ceil, w, mid + ceil, d);
            if (env != null && env.length > 0) {
                float bw = w / env.length, lim = (float) Math.pow(10, limiterCeiling() / 20);
                for (int i = 0; i < env.length; i++) {
                    float v = env[i] * g;
                    boolean over = false;
                    if (predict) {
                        if (normLimiter()) v = Math.min(v, lim);
                        else if (v > 1f) { over = true; v = 1f; }
                    }
                    p.setColor(over ? cBad : color);
                    float y = Math.max(dp(.5f), Math.min(1f, v) * scale);
                    c.drawRect(i * bw, mid - y, i * bw + Math.max(1, bw - 1), mid + y, p);
                }
            }
            p.setColor(cMuted);
            p.setTextSize(dp(10));
            c.drawText(title, dp(8), top + dp(13), p);
        }
    }

    /** Scala orizzontale: valore prima (tacca), dopo (barra) e riferimento. */
    class Level extends View {
        final double min, max;
        final Double before, after, marker;

        Level(double min, double max, Double before, Double after, Double marker) {
            super(MainActivity.this);
            this.min = min; this.max = max; this.before = before; this.after = after; this.marker = marker;
        }

        @Override protected void onMeasure(int ws, int hs) { setMeasuredDimension(MeasureSpec.getSize(ws), dp(34)); }

        float x(double v) { return (float) (getWidth() * (Math.max(min, Math.min(max, v)) - min) / (max - min)); }

        @Override protected void onDraw(Canvas c) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float top = dp(6), bh = dp(10), r = bh / 2;
            p.setColor(cBorder);
            c.drawRoundRect(0, top, getWidth(), top + bh, r, r, p);
            if (after != null && after > min) {
                boolean over = marker != null && after > marker + 0.05 && max > 0;
                if (over) p.setColor(cBad);
                else p.setShader(new LinearGradient(0, 0, Math.max(1, x(after)), 0, gA, gB, Shader.TileMode.CLAMP));
                c.drawRoundRect(0, top, Math.max(bh, x(after)), top + bh, r, r, p);
                p.setShader(null);
            }
            if (before != null && before > min) {
                p.setColor(cOrig);
                float b = x(before);
                c.drawRect(b - dp(1.5f), top - dp(4), b + dp(1.5f), top + bh + dp(4), p);
            }
            if (marker != null) {
                p.setColor(cText);
                float t = x(marker);
                c.drawRect(t - dp(1), top - dp(5), t + dp(1), top + bh + dp(5), p);
            }
            p.setColor(cMuted);
            p.setTextSize(dp(9));
            double step = (max - min) > 30 ? 10 : 5;
            for (double v = Math.ceil(min / step) * step; v <= max + 1e-9; v += step) {
                String s = String.valueOf((int) v);
                float tw = p.measureText(s), px = Math.max(0, Math.min(getWidth() - tw, x(v) - tw / 2));
                c.drawText(s, px, top + bh + dp(16), p);
            }
        }
    }

    double afterIntegrated() {
        if (normMeasured()) return normAfter.integrated;
        return normBefore == null || normBefore.silent() ? -70 : normBefore.integrated + normGain();
    }

    TextView chip(String s, boolean on, Runnable r) {
        TextView t = label(s, 13, on ? cAccent : cText, on);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setBackground(ripple(on ? shape(cAccentSoft, cAccent, 18) : shape(cCard, cBorder, 18), cHover));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    Switch switchRow(String text, boolean on, java.util.function.Consumer<Boolean> change) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setTextColor(cText);
        s.setTextSize(14);
        s.setChecked(on);
        s.setPadding(0, dp(6), 0, dp(6));
        s.setOnCheckedChangeListener((b, v) -> change.accept(v));
        return s;
    }

    void setNorm(String key, Object v) {
        SharedPreferences.Editor e = np().edit();
        if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof Float) e.putFloat(key, (Float) v);
        else e.putInt(key, (Integer) v);
        e.apply();
        render();
    }

    void buildNormalizeScreen() {
        LinearLayout top = row();
        top.setPadding(dp(4), dp(6), dp(4), dp(6));
        top.addView(iconButton("←", () -> show(prevPage)), lp(dp(48), dp(48)));
        LinearLayout titles = column();
        TextView t1 = label("Studio Normalizzazione Audio", 18, cText, true);
        t1.setSingleLine();
        t1.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(t1);
        titles.addView(label("Template & Elaborazione DSP", 12, cMuted, false));
        top.addView(titles, margins(lp(0, -2, 1), 4, 0, 0, 0));
        top.addView(iconButton("⋮", this::normMenu), lp(dp(48), dp(48)));
        root.addView(top);
        workspace = new FrameLayout(this);
        workspace.setBackgroundColor(cMain);
        root.addView(workspace, lp(-1, 0, 1));
        buildNormalize();

        // barra delle azioni in basso
        root.addView(divider(), lp(-1, dp(1)));
        LinearLayout bar = row();
        bar.setBackgroundColor(cCard);
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));
        normPreviewBtn = button(previewLabel(), 0, () -> {
            if (normPlaying()) toggle(); else previewNorm();
        });
        normPreviewBtn.setPadding(dp(10), dp(13), dp(10), dp(13));
        normPreviewBtn.setBackground(ripple(shape(0x00000000, cAccent, 12), cHover));
        normPreviewBtn.setTextColor(cAccent);
        bar.addView(normPreviewBtn, margins(lp(0, -2, 1), 0, 0, 6, 0));
        normExportBtn = button(exportLabel(), 1, () -> {
            if (normBusy) { normCancel = true; normStatus = "Interruzione…"; refreshNormProgress(); } else exportNorm();
        });
        normExportBtn.setPadding(dp(10), dp(13), dp(10), dp(13));
        normExportBtn.setBackground(ripple(shape(cAccent, 0, 12), 0x33000000));
        bar.addView(normExportBtn, margins(lp(0, -2, 1), 6, 0, 0, 0));
        root.addView(bar);
    }

    boolean normPlaying() {
        return player != null && player.isPlaying() && normUri != null && player.getCurrentMediaItem() != null
                && normUri.toString().equals(player.getCurrentMediaItem().mediaId);
    }

    String previewLabel() { return normPlaying() ? "❚❚  Pausa" : "▶  Anteprima"; }

    String exportLabel() { return normBusy ? "■  Interrompi " + Math.round(normProgress * 100) + "%" : "⤓  Esporta"; }

    TextView iconButton(String s, Runnable r) {
        TextView t = label(s, 22, cText, false);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0x00000000);
        t.setBackground(ripple(g, cHover));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    void normMenu() {
        new AlertDialog.Builder(this).setItems(new String[]{"Scegli un brano della libreria", "Apri un file dal telefono", "Torna a MusicStudio"}, (d, i) -> {
            if (i == 0) chooseNormFile(); else if (i == 1) openNormFile(); else show(prevPage);
        }).show();
    }

    /** Icona "equalizzatore" come nella scheda file del codice Gemini. */
    class EqIcon extends View {
        EqIcon() { super(MainActivity.this); }

        @Override protected void onDraw(Canvas c) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(cMuted);
            float w = getWidth(), h = getHeight(), bw = w / 9f;
            float[] hs = {.35f, .7f, .5f, .9f, .45f};
            for (int i = 0; i < 5; i++) {
                float x = w * .2f + i * bw * 1.4f, bh = h * .55f * hs[i];
                c.drawRoundRect(x, h / 2 - bh / 2, x + bw * .8f, h / 2 + bh / 2, bw / 2, bw / 2, p);
            }
        }
    }

    LinearLayout section(String icon, String title, String subtitle) {
        LinearLayout c = card();
        LinearLayout head = row();
        TextView i = label(icon, 16, cAccent, true);
        i.setGravity(Gravity.CENTER);
        i.setBackground(shape(cAccentSoft, 0, 9));
        head.addView(i, margins(lp(dp(32), dp(32)), 0, 0, 10, 0));
        LinearLayout t = column();
        t.addView(label(title, 15, cText, true));
        if (subtitle != null) t.addView(label(subtitle, 12, cMuted, false));
        head.addView(t, lp(0, -2, 1));
        c.addView(head, margins(lp(-1, -2), 0, 0, 0, 10));
        return c;
    }

    View segmented(String[] items, int selected, java.util.function.IntConsumer pick) {
        LinearLayout s = row();
        s.setBackground(shape(cInput, cBorder, 12));
        s.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < items.length; i++) {
            int k = i;
            TextView t = label(items[i], 13, i == selected ? cAccent : cMuted, i == selected);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(9), 0, dp(9));
            t.setBackground(ripple(i == selected ? shape(cAccentSoft, cAccent, 10) : shape(0x00000000, 0, 10), cHover));
            t.setOnClickListener(v -> pick.accept(k));
            s.addView(t, lp(0, -2, 1));
        }
        return s;
    }

    View settingRow(String title, String desc, boolean on, java.util.function.Consumer<Boolean> change) {
        LinearLayout r = row();
        r.setPadding(0, dp(8), 0, dp(8));
        LinearLayout t = column();
        t.addView(label(title, 14, cText, false));
        if (desc != null) t.addView(label(desc, 12, cMuted, false));
        r.addView(t, lp(0, -2, 1));
        Switch s = new Switch(this);
        s.setChecked(on);
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[]{cAccent, 0xffb8c2cc}));
        s.setTrackTintList(new ColorStateList(states, new int[]{cAccentSoft | 0x55000000, cBorder}));
        s.setOnCheckedChangeListener((b, v) -> change.accept(v));
        r.addView(s, margins(lp(-2, -2), 10, 0, 0, 0));
        r.setOnClickListener(v -> s.toggle());
        return r;
    }

    void buildNormalize() {
        LinearLayout c = column();
        LoudMeter.Stats s = normBefore;

        // 1. scheda file
        LinearLayout file = row();
        file.setBackground(ripple(shape(cCard, cBorder, 14), cHover));
        file.setPadding(dp(12), dp(12), dp(12), dp(12));
        View eq = new EqIcon();
        eq.setBackground(shape(cInput, 0, 10));
        file.addView(eq, margins(lp(dp(42), dp(42)), 0, 0, 12, 0));
        LinearLayout names = column();
        TextView name = label(normUri == null ? "Nessun file selezionato" : normName, 15, cText, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        names.addView(name);
        String details = s == null ? (normUri == null ? "Tocca per scegliere un brano" : normBusy ? "Analisi in corso…" : "Misura non disponibile")
                : f1(s.sampleRate / 1000.0) + " kHz • " + (s.channels == 1 ? "Mono" : s.channels == 2 ? "Stereo" : s.channels + " canali") + " • " + duration((long) (s.seconds() * 1000));
        names.addView(label(details, 12, cMuted, false));
        file.addView(names, lp(0, -2, 1));
        file.addView(label("Cambia", 12, cAccent, true), margins(lp(-2, -2), 8, 0, 0, 0));
        file.setOnClickListener(v -> chooseNormFile());
        c.addView(file, margins(lp(-1, -2), 0, 0, 0, 12));

        // 2. forma d'onda comparativa
        LinearLayout wc = section("〰", "Forma d'onda", normMeasured() ? "Originale e copia esportata" : "Originale e anteprima del risultato");
        LinearLayout legend = row();
        legend.addView(legendDot(cOrig, "Originale"));
        legend.addView(legendDot(cAccent, normMeasured() ? "Normalizzata" : "Normalizzata (stima)"), margins(lp(-2, -2), 14, 0, 0, 0));
        wc.addView(legend, margins(lp(-1, -2), 0, 0, 0, 8));
        wc.addView(new Wave(), lp(-1, dp(180)));
        normBar = null;
        normStatusView = null;
        if (normBusy) {
            normBar = new Bar(6);
            normBar.set(normProgress);
            wc.addView(normBar, margins(lp(-1, -2), 0, 12, 0, 0));
        }
        if (normBusy || !normStatus.isEmpty()) {
            normStatusView = label(normStatus + (normBusy ? " " + Math.round(normProgress * 100) + "%" : ""), 12, normBusy ? cMuted : cBad, false);
            wc.addView(normStatusView, margins(lp(-2, -2), 0, 6, 0, 0));
        }
        c.addView(wc, margins(lp(-1, -2), 0, 0, 0, 12));

        // 3. controlli di normalizzazione
        LinearLayout cc = section("◎", "Normalizzazione", "Obiettivo e limite di picco");
        cc.addView(segmented(new String[]{"Loudness (LUFS)", "Picco"}, normMode(), k -> setNorm("mode", k)), margins(lp(-1, -2), 0, 0, 0, 10));
        if (normMode() == 0) {
            LinearLayout tr = row();
            tr.addView(label("Obiettivo", 14, cMuted, false), lp(0, -2, 1));
            TextView tv = label(f1(normTarget()) + " LUFS", 20, cAccent, true);
            tr.addView(tv);
            cc.addView(tr);
            SeekBar sb = new SeekBar(this);
            sb.setMax(50);
            sb.setProgress(Math.round((normTarget() + 30) * 2));
            sb.setProgressTintList(ColorStateList.valueOf(cAccent));
            sb.setThumbTintList(ColorStateList.valueOf(cAccent));
            sb.setProgressBackgroundTintList(ColorStateList.valueOf(cBorder));
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar b) {}
                public void onStopTrackingTouch(SeekBar b) { setNorm("target", b.getProgress() / 2f - 30); }
                public void onProgressChanged(SeekBar b, int v, boolean u) { tv.setText(f1(v / 2f - 30) + " LUFS"); }
            });
            cc.addView(sb, margins(lp(-1, -2), 0, 6, 0, 8));
            Flow presets = new Flow(this, dp(8));
            float[] values = {-23f, -16f, -14f};
            String[] labels = {"−23 EBU R128", "−16 Podcast", "−14 Streaming"};
            for (int i = 0; i < 3; i++) { float v = values[i]; presets.addView(chip(labels[i], normTarget() == v, () -> setNorm("target", v))); }
            cc.addView(presets, margins(lp(-1, -2), 0, 0, 0, 4));
        } else {
            cc.addView(label("Porta il picco più alto a " + (normTP() ? "−1,0 dBTP" : "−0,1 dBFS") + " senza cambiare la dinamica.", 13, cMuted, false), margins(lp(-2, -2), 0, 0, 0, 4));
        }
        cc.addView(settingRow("Picco reale", "Tetto a −1 dBTP con sovracampionamento 4x (spento: −0,1 dBFS)", normTP(), v -> setNorm("tp", v)));
        if (s != null) {
            LinearLayout gr = row();
            gr.setBackground(shape(cInput, cBorder, 10));
            gr.setPadding(dp(12), dp(10), dp(12), dp(10));
            gr.addView(label("Guadagno da applicare", 13, cMuted, false), lp(0, -2, 1));
            gr.addView(label(s1(normGain()) + " dB", 17, cAccent, true));
            cc.addView(gr, margins(lp(-1, -2), 0, 6, 0, 0));
            if (normCapped())
                cc.addView(label("Senza limitatore l'obiettivo non si raggiunge: il guadagno è ridotto per non superare il picco.", 12, cWarn, false), margins(lp(-2, -2), 0, 6, 0, 0));
            if (s.silent()) cc.addView(label("Il brano è troppo silenzioso o corto per la misura in LUFS.", 12, cWarn, false), margins(lp(-2, -2), 0, 6, 0, 0));
        }
        c.addView(cc, margins(lp(-1, -2), 0, 0, 0, 12));

        // 4. motore DSP
        LinearLayout dc = section("⚙", "Motore DSP", "Elaborazione applicata alla copia");
        dc.addView(settingRow("Limitatore", "Look-ahead 5 ms, rilascio 80 ms: alza il volume senza tagliare i picchi", normLimiter(), v -> setNorm("limiter", v)));
        dc.addView(settingRow("Enhancer", "+2 dB sopra 8 kHz per più brillantezza (solo nella copia)", normEnhance(), v -> setNorm("enhance", v)));
        dc.addView(settingRow("Doppio passaggio", "Misura il risultato e corregge il guadagno prima di scrivere", normDual(), v -> setNorm("dual", v)));
        dc.addView(label("Formato della copia", 12, cMuted, false), margins(lp(-2, -2), 0, 8, 0, 6));
        dc.addView(segmented(new String[]{"M4A AAC 256k", "WAV 16 bit"}, normFormat() == Loudness.M4A ? 0 : 1, k -> setNorm("format", k == 0 ? Loudness.M4A : Loudness.WAV)));
        dc.addView(label("MP3 non disponibile: Android non ha un codificatore MP3. Il WAV conserva tutta la qualità ma occupa circa 10 MB al minuto.", 11, cMuted, false), margins(lp(-2, -2), 0, 8, 0, 0));
        c.addView(dc, margins(lp(-1, -2), 0, 0, 0, 12));

        // 5. misuratori
        LinearLayout mc = section("▤", "Misuratori", "EBU R128 / ITU-R BS.1770");
        boolean measured = normMeasured();
        double g = normGain();
        boolean lim = normLimiter();
        LoudMeter.Stats a = measured ? normAfter : null;
        double tpAfter = s == null ? -120 : a != null ? a.truePeak : lim ? Math.min(s.truePeak + g, ceilingDb()) : Math.min(s.truePeak + g, 0);
        mc.addView(meterRow("Loudness integrato", s == null ? null : s.integrated, s == null ? null : afterIntegrated(), -40, 0, normMode() == 0 ? (double) normTarget() : null, "LUFS"));
        mc.addView(meterRow("Picco reale", s == null ? null : s.truePeak, s == null ? null : tpAfter, -20, 3, ceilingDb(), "dBTP"), margins(lp(-1, -2), 0, 10, 0, 10));
        tableRow(mc, "", "Prima", measured ? "Dopo" : "Dopo (stima)", true);
        if (s == null) tableRow(mc, "Nessuna misura", "—", "—", false);
        else {
            tableRow(mc, "Integrato (LUFS)", f1(s.integrated), f1(afterIntegrated()), false);
            tableRow(mc, "Picco reale (dBTP)", f1(s.truePeak), (a == null && lim ? "≤ " : "") + f1(tpAfter), false);
            tableRow(mc, "Picco campione (dBFS)", f1(s.samplePeak), a != null ? f1(a.samplePeak) : f1(Math.min(s.samplePeak + g, lim ? limiterCeiling() : 0)), false);
            tableRow(mc, "Intervallo LRA (LU)", f1(s.lra), a != null ? f1(a.lra) : f1(s.lra), false);
            tableRow(mc, "Max breve termine (LUFS)", f1(s.maxShort), a != null ? f1(a.maxShort) : f1(s.maxShort + g), false);
            if (a != null && a.clipped > 0 && !lim) tableRow(mc, "Campioni tagliati", "—", String.valueOf(a.clipped), false);
        }
        c.addView(mc, margins(lp(-1, -2), 0, 0, 0, 12));

        // 6. ascolto nel lettore
        if (normUri != null && s != null) {
            LinearLayout pc = section("🎧", "Ascolto", "Anteprima nel lettore di MusicStudio");
            String key = "lufs:" + normUri;
            SharedPreferences ap = getSharedPreferences("audio", 0);
            boolean on = ap.contains(key);
            if (on && Math.abs(ap.getFloat(key, 0) - (float) g) > 0.01f) ap.edit().putFloat(key, (float) g).apply();
            pc.addView(settingRow("Applica il guadagno (A/B)", "Attivalo e disattivalo mentre ascolti per confrontare. Limitatore ed Enhancer valgono solo per la copia.", on, v -> {
                if (v) ap.edit().putFloat(key, (float) normGain()).apply(); else ap.edit().remove(key).apply();
            }));
            c.addView(pc, margins(lp(-1, -2), 0, 0, 0, 12));
        }
        if (!normResult.isEmpty()) c.addView(label(normResult, 13, cAccent, false), margins(lp(-2, -2), 2, 0, 2, 12));

        ScrollView sv = page(c);
        c.setPadding(dp(16), dp(8), dp(16), dp(16));
        int y = normScroll;
        sv.post(() -> sv.scrollTo(0, y));
        sv.setOnScrollChangeListener((v, x, ny, ox, oy) -> normScroll = ny);
    }

    View legendDot(int color, String text) {
        LinearLayout r = row();
        View d = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        d.setBackground(g);
        r.addView(d, margins(lp(dp(8), dp(8)), 0, 0, 6, 0));
        r.addView(label(text, 12, cMuted, false));
        return r;
    }

    View meterRow(String title, Double before, Double after, double min, double max, Double marker, String unit) {
        LinearLayout r = column();
        LinearLayout head = row();
        head.addView(label(title, 13, cText, false), lp(0, -2, 1));
        head.addView(label(after == null ? "—" : f1(after) + " " + unit, 15, cAccent, true));
        r.addView(head);
        Level l = new Level(min, max, before, after, marker);
        r.addView(l, margins(lp(-1, -2), 0, 4, 0, 0));
        return r;
    }

    void tableRow(LinearLayout parent, String name, String before, String after, boolean header) {
        LinearLayout r = row();
        r.setPadding(0, dp(7), 0, dp(7));
        r.addView(label(name, 13, header ? cMuted : cText, false), lp(0, -2, 1));
        TextView b = label(before, 13, header ? cMuted : cText, header);
        b.setGravity(Gravity.END);
        r.addView(b, lp(dp(78), -2));
        TextView a = label(after, 13, header ? cMuted : cAccent, true);
        a.setGravity(Gravity.END);
        r.addView(a, lp(dp(96), -2));
        parent.addView(r);
        if (!header) return;
        parent.addView(divider(), lp(-1, dp(1)));
    }

    void refreshNormProgress() {
        if (normBar != null) normBar.set(normProgress);
        if (normStatusView != null) normStatusView.setText(normStatus + (normBusy ? " " + Math.round(normProgress * 100) + "%" : ""));
        if (normExportBtn != null) normExportBtn.setText(exportLabel());
        updateStatus();
    }

    void chooseNormFile() {
        if (normBusy) { message("Attendi la fine dell'operazione"); return; }
        if (tracks.isEmpty()) { openNormFile(); return; }
        String[] names = new String[tracks.size()];
        for (int i = 0; i < names.length; i++) names[i] = tracks.get(i).name;
        new AlertDialog.Builder(this).setTitle("Brano da normalizzare")
                .setItems(names, (d, i) -> startNorm(tracks.get(i).uri, tracks.get(i).name))
                .setNeutralButton("Altro file…", (d, w) -> openNormFile())
                .setNegativeButton("Chiudi", null).show();
    }

    void openNormFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("audio/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, 31);
    }

    String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{"_display_name"}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {}
        String s = u.getLastPathSegment();
        return s == null ? "audio" : s.substring(s.lastIndexOf('/') + 1);
    }

    void startNorm(Uri u, String name) {
        if (normBusy) { message("Attendi la fine dell'operazione"); return; }
        normUri = u;
        normName = name;
        normBefore = null;
        normAfter = null;
        normResult = "";
        normBusy = true;
        normCancel = false;
        normProgress = 0;
        normStatus = "Analisi del brano…";
        show("normalizza");
        new Thread(() -> {
            try {
                LoudMeter.Stats st = analyzeCached(u, f -> { normProgress = f; runOnUiThread(this::refreshNormProgress); return !normCancel; });
                runOnUiThread(() -> { normBefore = st; normBusy = false; normStatus = ""; if (!isFinishing()) { if (page.equals("normalizza")) render(); else updateStatus(); } });
            } catch (Exception e) {
                String m = e instanceof Loudness.Cancelled ? "Analisi interrotta" : "Analisi non riuscita: " + e.getMessage();
                runOnUiThread(() -> { normBusy = false; normStatus = m; if (!isFinishing()) { if (page.equals("normalizza")) render(); else message(m); } });
            }
        }).start();
    }

    void previewNorm() {
        if (normUri == null || normBefore == null) { message("Scegli prima un brano"); return; }
        getSharedPreferences("audio", 0).edit().putFloat("lufs:" + normUri, (float) normGain()).apply();
        int index = -1;
        for (int i = 0; i < tracks.size(); i++) if (tracks.get(i).uri.equals(normUri)) { index = i; break; }
        if (index >= 0) start(index);
        else if (player != null) {
            player.setMediaItem(new MediaItem.Builder().setUri(normUri).setMediaId(normUri.toString())
                    .setMediaMetadata(new MediaMetadata.Builder().setTitle(normName).build()).build());
            player.prepare();
            player.play();
            sync();
        }
        message("Anteprima con " + s1(normGain()) + " dB. Usa l'interruttore per il confronto A/B.");
        render();
    }

    void exportNorm() {
        if (normUri == null || normBefore == null) { message("Scegli prima un brano"); return; }
        if (normBefore.silent() && normMode() == 0) { message("Brano troppo silenzioso per la normalizzazione in LUFS"); return; }
        boolean m4a = normFormat() == Loudness.M4A;
        int dot = normName.lastIndexOf('.');
        String base = dot > 0 ? normName.substring(0, dot) : normName;
        String suffix = normMode() == 0 ? " - norm " + f1(normTarget()).replace(",", ".") + " LUFS" : " - norm picco";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.setType(m4a ? "audio/mp4" : "audio/x-wav");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_TITLE, base + suffix + (m4a ? ".m4a" : ".wav"));
        startActivityForResult(i, 32);
    }

    void runExport(Uri dest) {
        if (normBusy || normUri == null) return;
        Uri src = normUri;
        int format = normFormat();
        boolean lim = normLimiter(), dual = normDual(), enh = normEnhance(), tpMode = normTP(), loudMode = normMode() == 0;
        double peakTarget = ceilingDb();
        float ceil = lim ? limiterCeiling() : 0f;
        double target = normTarget();
        String key = normKey();
        double startGain = normGain();
        normBusy = true;
        normCancel = false;
        normProgress = 0;
        normResult = "";
        normStatus = dual ? "Passaggio 1 di 2: verifica" : "Elaborazione e scrittura";
        render();
        new Thread(() -> {
            File tmp = new File(getCacheDir(), "normalizzato" + (format == Loudness.M4A ? ".m4a" : ".wav"));
            try {
                double g = startGain;
                if (dual) {
                    LoudMeter.Stats test = Loudness.process(this, src, g, lim, ceil, enh, null, format, f -> { normProgress = f / 2; runOnUiThread(this::refreshNormProgress); return !normCancel; });
                    double pk = tpMode ? test.truePeak : test.samplePeak, ng;
                    if (loudMode) {
                        ng = test.silent() ? g : g + (target - test.integrated);
                        if (!lim) ng = Math.min(ng, g + (peakTarget - pk));
                    } else ng = g + (peakTarget - pk);
                    g = Math.max(-40, Math.min(30, ng));
                    normStatus = "Passaggio 2 di 2: scrittura";
                }
                double gain = g;
                LoudMeter.Stats after = Loudness.process(this, src, gain, lim, ceil, enh, tmp, format, f -> { normProgress = dual ? .5f + f / 2 : f; runOnUiThread(this::refreshNormProgress); return !normCancel; });
                try (InputStream in = new java.io.FileInputStream(tmp); OutputStream out = getContentResolver().openOutputStream(dest, "wt")) {
                    if (out == null) throw new Exception("Destinazione non scrivibile");
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                String text = "Copia salvata: " + f1(after.integrated) + " LUFS, picco reale " + f1(after.truePeak) + " dBTP, guadagno " + s1(gain) + " dB"
                        + (after.clipped > 0 && !lim ? ", " + after.clipped + " campioni tagliati" : "")
                        + (format == Loudness.M4A ? ". Misura sul segnale prima della codifica AAC." : ".");
                runOnUiThread(() -> {
                    normAfter = after;
                    normAfterKey = key;
                    normBusy = false;
                    normStatus = "";
                    normResult = text;
                    if (!isFinishing()) { if (page.equals("normalizza")) render(); else message("Copia normalizzata salvata"); }
                });
            } catch (Exception e) {
                try { DocumentsContract.deleteDocument(getContentResolver(), dest); } catch (Exception ignored) {}
                String m = e instanceof Loudness.Cancelled ? "Esportazione interrotta" : "Esportazione non riuscita: " + e.getMessage();
                runOnUiThread(() -> { normBusy = false; normStatus = m; if (!isFinishing()) { if (page.equals("normalizza")) render(); else message(m); } });
            } finally {
                tmp.delete();
            }
        }).start();
    }


    // ---------- 2.7: cache delle misure ----------
    /** File di cache per un brano: chiave = URI + dimensione + data di modifica (un file modificato viene rimisurato). */
    File statsFile(Uri u) {
        String stamp = fileStamp(u);
        if (stamp == null) return null;
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1").digest((u + "|" + stamp).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format(Locale.ROOT, "%02x", x));
            File dir = new File(getFilesDir(), "misure");
            dir.mkdirs();
            return new File(dir, b + ".bin");
        } catch (Exception e) {
            return null;
        }
    }

    /** Misura EBU R128 con cache: un brano già misurato non viene più decodificato. */
    LoudMeter.Stats analyzeCached(Uri u, Loudness.Progress p) throws Exception {
        File f = statsFile(u);
        if (f != null && f.isFile()) {
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(f)))) {
                LoudMeter.Stats st = LoudMeter.Stats.read(in);
                p.update(1f);
                return st;
            } catch (Exception e) {
                f.delete(); // cache vecchia o danneggiata: si rimisura
            }
        }
        LoudMeter.Stats st = Loudness.analyze(this, u, p);
        if (f != null) {
            File tmp = new File(f.getPath() + ".tmp");
            try (java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(tmp)))) {
                st.write(out);
            } catch (Exception e) {
                tmp.delete();
            }
            if (tmp.isFile() && !tmp.renameTo(f)) tmp.delete();
        }
        return st;
    }

    // ---------- 2.6: mastering album in blocco ----------
    /** Brano dell'album: misura prima, guadagno scelto, misura dopo, nome di uscita. */
    static final class AlbumItem {
        final Track track;
        LoudMeter.Stats before, after;
        double gain;
        String status = "In attesa", outName = "";
        AlbumItem(Track t) { track = t; }
    }

    final ArrayList<AlbumItem> albumItems = new ArrayList<>();
    volatile boolean albumBusy, albumCancel;
    volatile float albumProgress;
    String albumStatus = "", albumReport = "";
    Bar albumBar;
    TextView albumStatusView, albumRunBtn;

    SharedPreferences ap() { return getSharedPreferences("album", 0); }
    int albumMode() { return ap().getInt("mode", 0); }            // 0 album, 1 brano per brano
    float albumTarget() { return ap().getFloat("target", -14f); }
    boolean albumLimiter() { return ap().getBoolean("limiter", true); }
    boolean albumNumber() { return ap().getBoolean("number", true); }
    boolean albumClean() { return ap().getBoolean("clean", true); }
    int albumFormat() { return ap().getInt("format", Loudness.M4A); }
    static final int ALBUM_REPLAYGAIN = 2; // copie MP3 identiche con tag ReplayGain, senza ricodifica
    boolean albumRG() { return albumFormat() == ALBUM_REPLAYGAIN; }
    float[] albumFrac = new float[0];

    void setAlbum(String key, Object v) {
        SharedPreferences.Editor e = ap().edit();
        if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof Float) e.putFloat(key, (Float) v);
        else e.putInt(key, (Integer) v);
        e.apply();
        computeAlbumGains();
        render();
    }

    /** Loudness integrato dell'album: gate EBU R128 calcolato su tutti i blocchi dei brani insieme. */
    static double albumLoudness(java.util.List<AlbumItem> items) {
        ArrayList<float[]> blocks = new ArrayList<>();
        for (AlbumItem it : items) if (it.before != null && !it.before.silent()) blocks.add(it.before.blocks);
        if (blocks.isEmpty()) return Double.NaN;
        double l = LoudMeter.integrated(blocks); // EBU R128 sull'album intero, come un unico programma
        return l <= -69.9 ? Double.NaN : l;
    }

    /** Guadagni: in modalità album uno solo per tutti (le differenze fra brani restano), altrimenti uno per brano. */
    void computeAlbumGains() {
        double target = albumTarget(), album = albumLoudness(albumItems);
        boolean lim = albumLimiter();
        double maxPeak = -120;
        for (AlbumItem it : albumItems) if (it.before != null && !it.before.silent()) maxPeak = Math.max(maxPeak, it.before.truePeak);
        double albumGain = Double.isNaN(album) ? 0 : target - album;
        if (!lim) albumGain = Math.min(albumGain, -1.0 - maxPeak); // senza limitatore nessun picco sopra -1 dBTP
        for (AlbumItem it : albumItems) {
            if (it.before == null || it.before.silent()) { it.gain = 0; continue; }
            double g = albumMode() == 0 ? albumGain : target - it.before.integrated;
            if (!lim && albumMode() == 1) g = Math.min(g, -1.0 - it.before.truePeak);
            it.gain = Math.max(-30, Math.min(20, g));
        }
        for (int i = 0; i < albumItems.size(); i++) albumItems.get(i).outName = albumOutName(albumItems.get(i).track.name, i + 1);
    }

    String albumOutName(String name, int number) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (albumClean()) { String c = NameCleaner.clean(base, true); if (!c.isEmpty()) base = c; }
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_");
        String prefix = albumNumber() ? String.format(Locale.ROOT, "%02d - ", number) : "";
        String ext = albumRG() ? (dot > 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : ".mp3") : albumFormat() == Loudness.M4A ? ".m4a" : ".wav";
        return prefix + base + ext;
    }

    void chooseAlbumTracks() {
        if (albumBusy) { message("Attendi la fine dell'operazione"); return; }
        if (tracks.isEmpty()) { message("Scegli prima una cartella con l'album"); return; }
        String[] names = new String[tracks.size()];
        boolean[] checked = new boolean[tracks.size()];
        java.util.HashSet<Uri> already = new java.util.HashSet<>();
        for (AlbumItem it : albumItems) already.add(it.track.uri);
        for (int i = 0; i < names.length; i++) { names[i] = tracks.get(i).name; checked[i] = already.isEmpty() || already.contains(tracks.get(i).uri); }
        new AlertDialog.Builder(this).setTitle("Brani dell'album")
                .setMultiChoiceItems(names, checked, (d, i, v) -> checked[i] = v)
                .setPositiveButton("Analizza", (d, w) -> {
                    ArrayList<Track> chosen = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) chosen.add(tracks.get(i));
                    analyzeAlbum(chosen);
                })
                .setNeutralButton("Tutti", (d, w) -> analyzeAlbum(new ArrayList<>(tracks)))
                .setNegativeButton("Annulla", null).show();
    }

    void analyzeAlbum(ArrayList<Track> chosen) {
        if (chosen.isEmpty()) { message("Nessun brano scelto"); return; }
        albumItems.clear();
        for (Track t : chosen) albumItems.add(new AlbumItem(t));
        albumReport = "";
        int threads = Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1));
        runAlbumJob("Analisi", threads, (it, i, n) -> {
            it.before = analyzeCached(it.track.uri, f -> albumStep(i, n, f));
            it.status = it.before.silent() ? "Silenzioso, escluso" : f1(it.before.integrated) + " LUFS";
        }, () -> { computeAlbumGains(); albumStatus = "Analisi completata: scegli le opzioni ed esporta"; });
    }

    interface AlbumWork { void run(AlbumItem it, int index, int total) throws Exception; }

    long albumUiTime;

    /** Avanzamento di un brano; con più brani in parallelo l'avanzamento totale è la media. */
    boolean albumStep(int i, int n, float f) {
        float[] fr = albumFrac;
        if (i < fr.length) fr[i] = f;
        float sum = 0;
        for (float v : fr) sum += v;
        albumProgress = fr.length == 0 ? 0 : sum / fr.length;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - albumUiTime > 120) { albumUiTime = now; runOnUiThread(this::refreshAlbumProgress); } // non intasare la UI
        return !albumCancel;
    }

    /** Esegue un lavoro su ogni brano con [threads] thread in parallelo, con avanzamento e interruzione. */
    void runAlbumJob(String what, int threads, AlbumWork work, Runnable done) {
        albumBusy = true;
        albumCancel = false;
        albumProgress = 0;
        albumStatus = what + "…";
        ArrayList<AlbumItem> items = new ArrayList<>(albumItems);
        albumFrac = new float[items.size()];
        show("album");
        new Thread(() -> {
            java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(), errors = new java.util.concurrent.atomic.AtomicInteger(),
                    finished = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable worker = () -> {
                int i;
                while (!albumCancel && (i = next.getAndIncrement()) < items.size()) {
                    AlbumItem it = items.get(i);
                    albumStatus = what + " " + (finished.get() + 1) + " di " + items.size() + ": " + it.track.name;
                    try {
                        work.run(it, i, items.size());
                    } catch (Loudness.Cancelled e) {
                        stopped.set(true);
                    } catch (Exception e) {
                        errors.incrementAndGet();
                        it.status = "Errore: " + e.getMessage();
                    }
                    albumStep(i, items.size(), 1f);
                    finished.incrementAndGet();
                }
            };
            Thread[] pool = new Thread[Math.max(1, Math.min(threads, items.size()))];
            for (int k = 0; k < pool.length; k++) { pool[k] = new Thread(worker, "album-" + k); pool[k].start(); }
            for (Thread t : pool) try { t.join(); } catch (InterruptedException ignored) {}
            int err = errors.get();
            boolean stop = stopped.get() || albumCancel;
            runOnUiThread(() -> {
                albumBusy = false;
                if (stop) albumStatus = what + " interrotta";
                else { done.run(); if (err > 0) albumStatus += " (" + err + " errori)"; }
                if (!isFinishing()) { if (page.equals("album")) render(); else message(albumStatus); }
            });
        }).start();
    }

    void refreshAlbumProgress() {
        if (albumBar != null) albumBar.set(albumProgress);
        if (albumStatusView != null) albumStatusView.setText(albumStatus + (albumBusy ? " • " + Math.round(albumProgress * 100) + "%" : ""));
        if (albumRunBtn != null) albumRunBtn.setText(albumBusy ? "■  Interrompi" : "⤓  Esporta album");
        updateStatus();
    }

    void exportAlbum() {
        if (albumItems.isEmpty() || albumItems.get(0).before == null) { message("Analizza prima i brani"); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        message("Scegli o crea la cartella in cui salvare l'album");
        startActivityForResult(i, 41);
    }

    void runAlbumExport(Uri treeUri) {
        try { getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (Exception ignored) {}
        Uri dir = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri));
        computeAlbumGains();
        boolean rg = albumRG();
        int format = albumFormat();
        boolean lim = albumLimiter();
        float ceil = lim ? -1.5f : 0f; // come nella normalizzazione singola: picco reale finale entro -1 dBTP
        double album = albumLoudness(albumItems);
        String mode = rg ? "ReplayGain (senza ricodifica)" : albumMode() == 0 ? "album" : "brano per brano";
        float target = albumTarget();
        // ReplayGain 2.0: riferimento -18 LUFS; picco album = massimo picco reale dei brani
        double albumPeak = -120;
        for (AlbumItem it : albumItems) if (it.before != null) albumPeak = Math.max(albumPeak, it.before.truePeak);
        double albumPeakDb = albumPeak;
        int total = albumItems.size();
        boolean number = albumNumber();
        for (AlbumItem it : albumItems) it.after = null;
        runAlbumJob("Esportazione", rg ? 2 : 1, (it, i, n) -> {
            if (it.before == null || it.before.silent()) { it.status = "Saltato (silenzioso)"; return; }
            if (rg && !it.track.name.toLowerCase(Locale.ROOT).endsWith(".mp3")) { it.status = "Saltato: ReplayGain solo per MP3"; return; }
            File tmp = new File(getCacheDir(), "album_" + i + (format == Loudness.M4A ? ".m4a" : ".wav"));
            Uri dest = null;
            try {
                String mime = rg ? "audio/mpeg" : format == Loudness.M4A ? "audio/mp4" : "audio/x-wav";
                if (rg) {
                    Map<String, String> tags = new HashMap<>();
                    tags.put("TXXX:REPLAYGAIN_TRACK_GAIN", String.format(Locale.US, "%+.2f dB", -18 - it.before.integrated));
                    tags.put("TXXX:REPLAYGAIN_TRACK_PEAK", String.format(Locale.US, "%.6f", Math.pow(10, it.before.truePeak / 20)));
                    if (!Double.isNaN(album)) {
                        tags.put("TXXX:REPLAYGAIN_ALBUM_GAIN", String.format(Locale.US, "%+.2f dB", -18 - album));
                        tags.put("TXXX:REPLAYGAIN_ALBUM_PEAK", String.format(Locale.US, "%.6f", Math.pow(10, albumPeakDb / 20)));
                    }
                    if (number) tags.put("TRCK", (i + 1) + "/" + total);
                    dest = DocumentsContract.createDocument(getContentResolver(), dir, mime, it.outName);
                    if (dest == null) throw new Exception("Impossibile creare il file");
                    try (InputStream in = getContentResolver().openInputStream(it.track.uri); OutputStream out = getContentResolver().openOutputStream(dest, "wt")) {
                        if (in == null || out == null) throw new Exception("Accesso negato");
                        Id3.update(in, out, tags, null, null); // audio copiato byte per byte, cambia solo il tag
                    }
                    it.after = it.before;
                    it.status = "ReplayGain brano " + tags.get("TXXX:REPLAYGAIN_TRACK_GAIN");
                } else {
                    it.after = Loudness.process(this, it.track.uri, it.gain, lim, ceil, false, tmp, format, f -> albumStep(i, n, f));
                    dest = DocumentsContract.createDocument(getContentResolver(), dir, mime, it.outName);
                    if (dest == null) throw new Exception("Impossibile creare il file");
                    try (InputStream in = new java.io.FileInputStream(tmp); OutputStream out = getContentResolver().openOutputStream(dest, "wt")) {
                        if (out == null) throw new Exception("Cartella non scrivibile");
                        Id3.copy(in, out);
                    }
                    it.status = f1(it.after.integrated) + " LUFS • " + f1(it.after.truePeak) + " dBTP";
                }
                // se un file con quel nome esisteva già, Android ne crea uno con un altro nome: la playlist usa quello vero
                String real = displayName(dest);
                if (real != null && !real.isEmpty() && !real.equals("audio")) it.outName = real;
            } catch (Exception e) {
                it.after = null;
                if (dest != null) try { DocumentsContract.deleteDocument(getContentResolver(), dest); } catch (Exception ignored) {}
                throw e;
            } finally {
                tmp.delete();
            }
        }, () -> {
            String files = writeAlbumExtras(dir, album, mode, target, rg);
            int ok = 0;
            for (AlbumItem it : albumItems) if (it.after != null) ok++;
            albumStatus = ok + " brani esportati" + files;
        });
    }

    /** Playlist M3U8 e report CSV (separatore ";" per Excel italiano) nella cartella dell'album. */
    String writeAlbumExtras(Uri dir, double album, String mode, float target, boolean rg) {
        StringBuilder m3u = new StringBuilder("#EXTM3U\n");
        StringBuilder csv = new StringBuilder(rg ? "\uFEFFN.;File originale;File esportato;LUFS;Picco reale (dBTP);ReplayGain brano (dB)\n"
                : "\uFEFFN.;File originale;File esportato;LUFS prima;Picco reale prima (dBTP);Guadagno (dB);LUFS dopo;Picco reale dopo (dBTP)\n");
        int n = 0;
        for (int i = 0; i < albumItems.size(); i++) {
            AlbumItem it = albumItems.get(i);
            if (it.after == null) continue;
            n++;
            String title = it.outName.replaceAll("\\.(m4a|wav|mp3)$", "").replaceFirst("^\\d{2} - ", "");
            m3u.append("#EXTINF:").append(Math.round(it.after.seconds())).append(',').append(title).append('\n').append(it.outName).append('\n');
            csv.append(i + 1).append(';').append(csvCell(it.track.name)).append(';').append(csvCell(it.outName)).append(';')
                    .append(f1(it.before.integrated)).append(';').append(f1(it.before.truePeak)).append(';');
            if (rg) csv.append(s1(-18 - it.before.integrated)).append('\n');
            else csv.append(s1(it.gain)).append(';').append(f1(it.after.integrated)).append(';').append(f1(it.after.truePeak)).append('\n');
        }
        if (n == 0) return "";
        csv.append("\nModalità;").append(mode).append("\nObiettivo;").append(rg ? "-18,0 LUFS (ReplayGain 2.0)" : f1(target) + " LUFS").append("\nLoudness album prima;")
                .append(Double.isNaN(album) ? "—" : f1(album)).append(" LUFS");
        if (rg && !Double.isNaN(album)) csv.append("\nReplayGain album;").append(s1(-18 - album)).append(" dB");
        csv.append("\nMusicStudio;").append(VERSION).append('\n');
        boolean a = writeText(dir, "audio/x-mpegurl", "playlist.m3u8", m3u.toString());
        boolean b = writeText(dir, "text/csv", "report loudness.csv", csv.toString());
        albumReport = (a ? "playlist.m3u8" : "") + (a && b ? " e " : "") + (b ? "report loudness.csv" : "");
        return albumReport.isEmpty() ? "" : ", con " + albumReport;
    }

    static String csvCell(String s) { return s.contains(";") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s; }

    boolean writeText(Uri dir, String mime, String name, String text) {
        try {
            Uri u = DocumentsContract.createDocument(getContentResolver(), dir, mime, name);
            if (u == null) return false;
            try (OutputStream out = getContentResolver().openOutputStream(u, "wt")) {
                if (out == null) return false;
                out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    void albumItemMenu(AlbumItem it) {
        if (albumBusy) return;
        new AlertDialog.Builder(this).setTitle(it.track.name).setItems(new String[]{"Ascolta", "Escludi dal mastering", "Sposta in alto"}, (d, k) -> {
            int pos = albumItems.indexOf(it);
            if (k == 0) {
                for (int i = 0; i < tracks.size(); i++) if (tracks.get(i).uri.equals(it.track.uri)) { start(i); break; }
                return;
            }
            if (k == 1) albumItems.remove(it);
            else if (pos > 0) { albumItems.remove(pos); albumItems.add(pos - 1, it); }
            computeAlbumGains();
            render();
        }).setNegativeButton("Chiudi", null).show();
    }

    void buildAlbum() {
        LinearLayout c = column();
        c.addView(heading("Mastering album"));
        c.addView(label("Misura ogni brano (EBU R128) e salva copie normalizzate in una cartella, con playlist e report. Gli originali non vengono toccati.",
                12, cMuted, false), margins(lp(-2, -2), 0, -4, 0, 12));

        // brani
        LinearLayout files = section("💿", "Brani", albumItems.isEmpty() ? "Scegli i brani dalla cartella corrente"
                : albumItems.size() + " brani • tocca un brano per ascoltarlo, escluderlo o spostarlo");
        files.addView(button(albumItems.isEmpty() ? "Scegli i brani…" : "Cambia brani…", 0, this::chooseAlbumTracks), lp(-1, -2));
        c.addView(files, margins(lp(-1, -2), 0, 0, 0, 10));

        // impostazioni
        LinearLayout opt = section("🎚", "Obiettivo e modalità", null);
        Flow chips = new Flow(this, dp(6));
        float[] targets = {-14f, -16f, -18f, -23f};
        String[] tnames = {"Streaming −14", "Apple / podcast −16", "Classica −18", "Broadcast −23"};
        for (int i = 0; i < targets.length; i++) {
            float tv = targets[i];
            chips.addView(chip(tnames[i], Math.abs(albumTarget() - tv) < 0.01, () -> setAlbum("target", tv)));
        }
        opt.addView(chips, margins(lp(-1, -2), 0, 0, 0, 10));
        opt.addView(segmented(new String[]{"Album (stesso guadagno)", "Brano per brano"}, albumMode(), k -> setAlbum("mode", k)), margins(lp(-1, -2), 0, 0, 0, 6));
        opt.addView(label(albumMode() == 0 ? "Le differenze di volume fra i brani restano quelle volute dall'artista."
                : "Ogni brano viene portato all'obiettivo: utile per raccolte di brani diversi.", 12, cMuted, false), margins(lp(-1, -2), 0, 0, 0, 8));
        int fsel = albumRG() ? 2 : albumFormat() == Loudness.M4A ? 0 : 1;
        opt.addView(segmented(new String[]{"M4A", "WAV", "ReplayGain"}, fsel, k -> setAlbum("format", k == 0 ? Loudness.M4A : k == 1 ? Loudness.WAV : ALBUM_REPLAYGAIN)), margins(lp(-1, -2), 0, 0, 0, 4));
        if (albumRG()) opt.addView(label("Solo MP3: copie identiche all'originale (nessuna perdita di qualità) con i tag ReplayGain brano e album, "
                + "riferimento −18 LUFS. Il volume lo regola il lettore (in MusicStudio: Audio → ReplayGain). Obiettivo e limitatore non servono.", 12, cMuted, false), margins(lp(-1, -2), 0, 0, 0, 6));
        opt.addView(settingRow("Limitatore picco reale", "Tetto −1 dBTP; senza, il guadagno viene ridotto per non superarlo", albumLimiter(), v -> setAlbum("limiter", v)));
        opt.addView(settingRow("Numera i brani", "01 - , 02 - … nell'ordine della lista", albumNumber(), v -> setAlbum("number", v)));
        opt.addView(settingRow("Pulisci i nomi", "Toglie (Official Video), [320kbps], link e mette le iniziali maiuscole", albumClean(), v -> setAlbum("clean", v)));
        c.addView(opt, margins(lp(-1, -2), 0, 0, 0, 10));

        // riepilogo e brani
        if (!albumItems.isEmpty()) {
            LinearLayout sum = section("📊", "Riepilogo", null);
            double album = albumLoudness(albumItems);
            sum.addView(label("Loudness album: " + (Double.isNaN(album) ? "—" : f1(album) + " LUFS")
                    + (albumRG() ? "   •   ReplayGain album: " + (Double.isNaN(album) ? "—" : s1(-18 - album) + " dB") : "   •   Obiettivo: " + f1(albumTarget()) + " LUFS"), 13, cText, true));
            for (AlbumItem it : albumItems) {
                LinearLayout r = column();
                r.setPadding(0, dp(8), 0, dp(8));
                TextView n = label(it.outName.isEmpty() ? it.track.name : it.outName, 13, cText, false);
                n.setSingleLine();
                n.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                r.addView(n);
                String line = it.before == null ? it.status
                        : f1(it.before.integrated) + " LUFS • " + f1(it.before.truePeak) + " dBTP • guadagno " + s1(it.gain) + " dB"
                        + (it.after != null ? "  →  " + it.status : it.before.silent() ? " • escluso" : "");
                r.addView(label(line, 12, it.after != null ? cAccent : cMuted, false));
                r.setBackground(ripple(shape(0x00000000, 0, 8), cHover));
                r.setOnClickListener(v -> albumItemMenu(it));
                sum.addView(r);
                sum.addView(divider(), lp(-1, dp(1)));
            }
            if (!albumReport.isEmpty()) sum.addView(label("Salvati anche: " + albumReport, 12, cGood, false), margins(lp(-1, -2), 0, 8, 0, 0));
            c.addView(sum, margins(lp(-1, -2), 0, 0, 0, 10));
        }

        // avanzamento e azione
        albumStatusView = label("", 12, cMuted, false);
        c.addView(albumStatusView, margins(lp(-1, -2), 0, 4, 0, 6));
        albumBar = new Bar(8);
        c.addView(albumBar, margins(lp(-1, -2), 0, 0, 0, 10));
        albumRunBtn = button("", 1, () -> {
            if (albumBusy) { albumCancel = true; albumStatus = "Interruzione…"; refreshAlbumProgress(); } else exportAlbum();
        });
        c.addView(albumRunBtn, lp(-1, -2));
        refreshAlbumProgress();
        page(c);
    }

    // ---------- lettore ----------
    void sync() {
        if (player == null) return;
        MediaItem item = player.getCurrentMediaItem();
        current = -1;
        if (item != null)
            for (int j = 0; j < tracks.size(); j++)
                if (tracks.get(j).uri.toString().equals(item.mediaId)) { current = j; break; }
        String label = item != null && item.mediaMetadata.title != null ? item.mediaMetadata.title.toString() : (current >= 0 ? tracks.get(current).name : null);
        if (now != null) now.setText(label != null ? label : "Seleziona un brano");
        if (trackName != null) trackName.setText(label != null ? label : "Nessun brano");
        if (tabSub != null) tabSub.setText(label != null ? label : "Nessun brano");
        if (libAdapter != null) libAdapter.notifyDataSetChanged();
    }

    void updatePlayButton() {
        if (playBtn != null) playBtn.setText(player != null && player.isPlaying() ? "Ⅱ" : "▶");
        if (normPreviewBtn != null) normPreviewBtn.setText(previewLabel());
    }

    void stop() { if (player != null) { player.stop(); player.clearMediaItems(); } current = -1; }

    void start(int i) {
        if (i < 0 || i >= tracks.size() || player == null) return;
        ArrayList<MediaItem> list = new ArrayList<>();
        for (Track t : tracks)
            list.add(new MediaItem.Builder().setUri(t.uri).setMediaId(t.uri.toString())
                    .setMediaMetadata(new MediaMetadata.Builder().setTitle(t.name).build()).build());
        current = i;
        player.setMediaItems(list, i, 0);
        player.prepare();
        player.play();
        sync();
    }

    void step(int d) {
        if (player != null && player.getMediaItemCount() > 0) { if (d > 0) player.seekToNextMediaItem(); else player.seekToPreviousMediaItem(); }
        else if (!tracks.isEmpty()) start(0);
    }

    void toggle() {
        if (player == null) return;
        if (player.getMediaItemCount() == 0) { start(0); return; }
        if (player.isPlaying()) player.pause(); else player.play();
    }

    final Runnable tick = new Runnable() {
        public void run() {
            if (player != null && seek != null) {
                long d = player.getDuration(), p = player.getCurrentPosition();
                if (d > 0) { seek.setProgress((int) (1000L * p / d)); timeText.setText(duration(p) + " / " + duration(d)); }
                else timeText.setText(duration(Math.max(0, p)) + " / 0:00");
            }
            h.postDelayed(this, 500);
        }
    };

    // ---------- cartelle ----------
    void choose() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (tree != null) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, tree);
        startActivityForResult(i, 10);
    }

    void fileMenu() {
        new AlertDialog.Builder(this).setTitle("File").setItems(new String[]{"Scegli cartella", "Cartelle preferite", "Aggiorna libreria", "Esporta catalogo", "Importa catalogo"}, (d, i) -> {
            if (i == 0) choose();
            else if (i == 1) favorites();
            else if (i == 2) { if (tree != null) { stop(); scan(); } else choose(); }
            else catalogFile(i == 3);
        }).show();
    }

    void toggleTheme() {
        if (indexing || recording || renaming || normBusy) { message("Attendi la fine delle operazioni"); return; }
        getSharedPreferences("audio", 0).edit().putBoolean("dark", !dark()).apply();
        recreate();
    }

    @Override protected void onActivityResult(int r, int c, Intent d) {
        super.onActivityResult(r, c, d);
        if (c != RESULT_OK || d == null || d.getData() == null) return;
        if (r == 51 || r == 52) { transferCatalog(d.getData(), r == 51); return; }
        if (r == 21) { saveCopy(d.getData()); return; }
        if (r == 22) { pickCover(d.getData()); return; }
        if (r == 32) { runExport(d.getData()); return; }
        if (r == 41) { runAlbumExport(d.getData()); return; }
        if (r == 31) {
            Uri u = d.getData();
            try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            startNorm(u, displayName(u));
            return;
        }
        if (r == 10) {
            Uri next = d.getData();
            try { getContentResolver().takePersistableUriPermission(next, d.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)); }
            catch (Exception e) { message("Accesso non permanente"); }
            tree = next;
            remember(next);
            getPreferences(0).edit().putString("tree", tree.toString()).apply();
            stop();
            page = "libreria";
            scan();
        }
    }

    void scan() {
        int token = ++generation;
        Uri source = tree;
        tracks.clear();
        scanning = true;
        render();
        new Thread(() -> {
            ArrayList<Track> result = new ArrayList<>();
            String error = null;
            try { walk(source, DocumentsContract.getTreeDocumentId(source), result, new HashSet<>(), token); }
            catch (Exception e) { error = e.getMessage(); }
            final String err = error;
            runOnUiThread(() -> {
                if (token != generation || isFinishing()) return;
                scanning = false;
                tracks = result;
                tracks.sort(Comparator.comparing(t -> t.name.toLowerCase(Locale.ROOT)));
                sync();
                render();
                if (err != null) message("Accesso non riuscito: cambia cartella");
                showSpotifyMatches();
            });
        }).start();
    }

    void walk(Uri base, String id, ArrayList<Track> out, Set<String> seen, int token) {
        if (token != generation || !seen.add(id)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(base, id);
        try (Cursor c = getContentResolver().query(children, new String[]{"document_id", "_display_name", "mime_type"}, null, null, null)) {
            if (c == null) return;
            while (token == generation && c.moveToNext()) {
                String k = c.getString(0), n = c.getString(1), m = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(m)) walk(base, k, out, seen, token);
                else if ((m != null && m.startsWith("audio/")) || (n != null && n.toLowerCase(Locale.ROOT).matches(".*\\.(mp3|flac|wav|ogg|opus|m4a|aac|wma)$")))
                    out.add(new Track(DocumentsContract.buildDocumentUriUsingTree(base, k), n));
            }
        }
    }

    void remember(Uri u) {
        Set<String> set = new HashSet<>(getPreferences(0).getStringSet("favorites", Collections.emptySet()));
        set.add(u.toString());
        getPreferences(0).edit().putStringSet("favorites", set).apply();
    }

    void favorites() {
        ArrayList<String> items = new ArrayList<>(getPreferences(0).getStringSet("favorites", Collections.emptySet()));
        Collections.sort(items);
        String[] labels = new String[items.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = DocumentsContract.getTreeDocumentId(Uri.parse(items.get(i))).replaceFirst("^primary:", "Memoria interna/");
        new AlertDialog.Builder(this).setTitle("Cartelle preferite").setItems(labels, (d, i) -> {
            stop();
            tree = Uri.parse(items.get(i));
            getPreferences(0).edit().putString("tree", tree.toString()).apply();
            page = "libreria";
            scan();
        }).setPositiveButton("Aggiungi cartella", (d, w) -> choose()).setNegativeButton("Chiudi", null).show();
    }

    // ---------- audio ----------
    void audioSettings() {
        SharedPreferences p = getSharedPreferences("audio", 0);
        LinearLayout l = column();
        l.setPadding(dp(20), dp(8), dp(20), dp(8));
        Switch enabled = new Switch(this);
        enabled.setText("Equalizzatore");
        enabled.setChecked(p.getBoolean("eq", false));
        l.addView(enabled);
        String[] keys = {"bass", "mid", "treble", "gain"};
        String[] labels = {"Bassi", "Medi", "Alti", "Guadagno manuale (non ReplayGain)"};
        SeekBar[] sliders = new SeekBar[4];
        for (int i = 0; i < 4; i++) {
            final int k = i;
            TextView label = label(labels[i], 14, cText, false);
            label.setPadding(0, dp(10), 0, 0);
            l.addView(label);
            SeekBar b = new SeekBar(this);
            b.setMax(i == 3 ? 6 : 24);
            int offset = i == 3 ? 0 : 12;
            b.setProgress(p.getInt(keys[i], 0) + offset);
            label.setText(labels[i] + ": " + (b.getProgress() - offset) + " dB");
            b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar s) {}
                public void onStopTrackingTouch(SeekBar s) {}
                public void onProgressChanged(SeekBar s, int v, boolean user) { label.setText(labels[k] + ": " + (v - (k == 3 ? 0 : 12)) + " dB"); }
            });
            sliders[i] = b;
            l.addView(b);
        }
        Spinner presets = new Spinner(this);
        presets.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"Personalizzato", "Neutro", "Rock", "Voce", "Jazz"}));
        l.addView(presets);
        presets.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> a) {}
            public void onItemSelected(AdapterView<?> a, View v, int pos, long id) {
                int[][] values = {{0, 0, 0}, {0, 0, 0}, {5, -2, 4}, {-3, 5, 1}, {3, 1, 3}};
                if (pos > 0) { for (int j = 0; j < 3; j++) sliders[j].setProgress(12 + values[pos][j]); enabled.setChecked(true); }
            }
        });
        Switch rg = new Switch(this);
        rg.setText("ReplayGain dai tag");
        rg.setChecked(p.getBoolean("replaygain", false));
        l.addView(rg);
        Switch rgAlbum = new Switch(this);
        rgAlbum.setText("ReplayGain: guadagno album (se presente)");
        rgAlbum.setChecked(p.getBoolean("rgAlbum", false));
        l.addView(rgAlbum);
        Switch theme = new Switch(this);
        theme.setText("Tema scuro");
        theme.setChecked(dark());
        l.addView(theme);
        ScrollView s = new ScrollView(this);
        s.addView(l);
        new AlertDialog.Builder(this).setTitle("Audio e aspetto").setView(s).setMessage("Gli effetti dipendono dal dispositivo; il guadagno può causare distorsione.")
                .setPositiveButton("Salva", (d, w) -> {
                    boolean changed = theme.isChecked() != dark();
                    SharedPreferences.Editor e = p.edit().putBoolean("eq", enabled.isChecked()).putBoolean("dark", theme.isChecked()).putBoolean("replaygain", rg.isChecked()).putBoolean("rgAlbum", rgAlbum.isChecked());
                    for (int i = 0; i < 4; i++) e.putInt(keys[i], sliders[i].getProgress() - (i == 3 ? 0 : 12));
                    e.apply();
                    if (changed) {
                        if (indexing || recording || renaming) message("Il tema cambierà al prossimo avvio");
                        else recreate();
                    }
                })
                .setNeutralButton("Azzera", (d, w) -> p.edit().putBoolean("eq", false).putBoolean("replaygain", false).putInt("bass", 0).putInt("mid", 0).putInt("treble", 0).putInt("gain", 0).apply())
                .setNegativeButton("Annulla", null).show();
    }

    // ---------- strumenti brano ----------
    Track pending;
    Map<String, String> changes;
    byte[] cover;
    String coverMime;

    void pickTrack(String title, boolean mp3Only, TrackAction action) {
        ArrayList<Track> list = new ArrayList<>();
        for (Track t : tracks) if (!mp3Only || t.name.toLowerCase(Locale.ROOT).endsWith(".mp3")) list.add(t);
        if (list.isEmpty()) { message(tracks.isEmpty() ? "Scegli prima una cartella" : "Nessun MP3 nella cartella"); return; }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = list.get(i).name;
        new AlertDialog.Builder(this).setTitle(title + "…").setItems(names, (d, i) -> action.run(list.get(i))).setNegativeButton("Chiudi", null).show();
    }

    void tools(Track t) {
        new AlertDialog.Builder(this).setTitle(t.name)
                .setItems(new String[]{"Rinomina copia", "Modifica metadati MP3", "Inserisci copertina MP3", "Analizza volume (RMS)", "Leggi metadati audio", "Normalizza (LUFS)"}, (d, i) -> {
                    if (i == 5) { startNorm(t.uri, t.name); return; }
                    if (i == 3) { analyzeVolume(t); return; }
                    if (i == 4) { readTags(t); return; }
                    if (i == 0) { askCopyName(t); return; }
                    if (!t.name.toLowerCase(Locale.ROOT).endsWith(".mp3")) { message("Modifica tag disponibile solo per MP3"); return; }
                    if (i == 1) metadata(t); else askCover(t);
                }).setNegativeButton("Chiudi", null).show();
    }

    void askCopyName(Track t) {
        pending = t; changes = null; cover = null;
        EditText e = new EditText(this);
        e.setText(t.name);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e);
        new AlertDialog.Builder(this).setTitle("Nome della copia").setView(box)
                .setPositiveButton("Salva copia", (x, y) -> destination(e.getText().toString())).setNegativeButton("Annulla", null).show();
    }

    void askCover(Track t) {
        pending = t; changes = null; cover = null;
        Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        in.setType("image/*");
        in.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(in, 22);
    }

    void readTags(Track t) {
        new Thread(() -> {
            String result;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(this, t.uri);
                int[] keys = {MediaMetadataRetriever.METADATA_KEY_TITLE, MediaMetadataRetriever.METADATA_KEY_ARTIST, MediaMetadataRetriever.METADATA_KEY_ALBUM, MediaMetadataRetriever.METADATA_KEY_DURATION, MediaMetadataRetriever.METADATA_KEY_BITRATE};
                String[] labels = {"Titolo", "Artista", "Album", "Durata (ms)", "Bitrate"};
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < keys.length; i++) {
                    String v = r.extractMetadata(keys[i]);
                    b.append(labels[i]).append(": ").append(v == null ? "—" : v).append("\n");
                }
                result = b.toString();
            } catch (Exception e) {
                result = e.toString();
            } finally {
                try { r.release(); } catch (Exception ignored) {}
            }
            String report = result;
            runOnUiThread(() -> new AlertDialog.Builder(this).setTitle(t.name).setMessage(report).setPositiveButton("Chiudi", null).show());
        }).start();
    }

    void analyzeVolume(Track t) {
        message("Analisi del volume in corso…");
        new Thread(() -> {
            try {
                double db = VolumeScan.read(this, t.uri);
                float factor = (float) Math.pow(10, Math.max(-30, Math.min(0, -18 - db)) / 20);
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Analisi RMS (non LUFS)")
                        .setMessage(String.format(Locale.ITALY, "Livello %.1f dBFS. Attenuazione proposta %.1f dB. Applicata solo a questo file.", db, 20 * Math.log10(factor)))
                        .setPositiveButton("Salva attenuazione", (d, w) -> getSharedPreferences("audio", 0).edit().putFloat("rms:" + t.uri, factor).apply())
                        .setNegativeButton("Chiudi", null).show());
            } catch (Exception e) {
                runOnUiThread(() -> message(e.toString()));
            }
        }).start();
    }

    String[] readMeta(Track t) {
        String[] values = new String[4];
        Arrays.fill(values, "");
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, t.uri);
            int[] k = {MediaMetadataRetriever.METADATA_KEY_TITLE, MediaMetadataRetriever.METADATA_KEY_ARTIST, MediaMetadataRetriever.METADATA_KEY_ALBUM, MediaMetadataRetriever.METADATA_KEY_YEAR};
            for (int i = 0; i < 4; i++) { String v = r.extractMetadata(k[i]); if (v != null) values[i] = v; }
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
        return values;
    }

    void metadata(Track t) {
        String[] labels = {"Titolo", "Artista", "Album", "Anno"}, ids = {"TIT2", "TPE1", "TALB", "TYER"};
        String[] values = readMeta(t);
        if (values[0].isEmpty() && values[1].isEmpty()) { // senza tag: proposta dal nome del file pulito
            String[] parts = NameCleaner.split(NameCleaner.clean(t.name, true));
            values[1] = parts[0];
            values[0] = parts[1];
        }
        LinearLayout l = column();
        l.setPadding(dp(20), dp(8), dp(20), 0);
        EditText[] fields = new EditText[4];
        for (int i = 0; i < 4; i++) {
            TextView cap = label(labels[i], 12, cMuted, false);
            l.addView(cap);
            fields[i] = new EditText(this);
            fields[i].setHint(labels[i]);
            fields[i].setText(values[i]);
            l.addView(fields[i]);
        }
        TextView info = label("«Cerca online» usa MusicBrainz e Cover Art Archive: compila i campi e aggiunge la copertina alla copia.", 12, cMuted, false);
        l.addView(info, margins(lp(-1, -2), 0, 6, 0, 0));
        byte[][] found = new byte[1][];
        String[] foundMime = new String[1];
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Metadati MP3").setView(l).setPositiveButton("Salva copia", (d, w) -> {
            pending = t;
            cover = found[0];
            coverMime = foundMime[0];
            changes = new HashMap<>();
            for (int i = 0; i < 4; i++) changes.put(ids[i], fields[i].getText().toString());
            destination(t.name);
        }).setNeutralButton("Cerca online", null).setNegativeButton("Annulla", null).create();
        dlg.setOnShowListener(x -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            // il pulsante non chiude il dialogo: la ricerca compila i campi sul posto
            String title = fields[0].getText().toString(), artist = fields[1].getText().toString();
            if (title.trim().isEmpty()) { message("Scrivi almeno il titolo"); return; }
            v.setEnabled(false);
            info.setText("Ricerca su MusicBrainz…");
            new Thread(() -> {
                String msg;
                OnlineTags.Result r = null;
                try {
                    r = OnlineTags.lookup(artist, title);
                    msg = r == null ? "Nessun risultato abbastanza simile: controlla titolo e artista" : null;
                } catch (Exception e) {
                    msg = "Ricerca non riuscita: " + e.getMessage();
                }
                OnlineTags.Result res = r;
                String m = msg;
                runOnUiThread(() -> {
                    v.setEnabled(true);
                    if (res == null) { info.setText(m); return; }
                    String[] got = {res.title, res.artist, res.album, res.year};
                    for (int i = 0; i < 4; i++) if (!got[i].isEmpty()) fields[i].setText(got[i]);
                    found[0] = res.cover;
                    foundMime[0] = res.coverMime;
                    info.setText("Trovato su MusicBrainz (affidabilità " + res.score + "%). "
                            + (res.cover != null ? "Copertina " + res.cover.length / 1024 + " KB: sarà inserita nella copia." : "Nessuna copertina disponibile.")
                            + " Controlla i campi prima di salvare.");
                });
            }).start();
        }));
        dlg.show();
    }

    // ---------- 2.6: pulizia nomi file ----------
    void cleanNames() {
        if (renaming) return;
        if (tracks.isEmpty()) { message("Scegli prima una cartella"); return; }
        ArrayList<Track> selected = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        java.util.HashSet<String> taken = new java.util.HashSet<>();
        for (Track t : tracks) taken.add(t.name.toLowerCase(Locale.ROOT));
        for (Track t : tracks) {
            String n = NameCleaner.clean(t.name, true);
            if (n.isEmpty() || n.equals(t.name) || t.name.lastIndexOf('.') < 0) continue;
            if (!n.toLowerCase(Locale.ROOT).equals(t.name.toLowerCase(Locale.ROOT)) && taken.contains(n.toLowerCase(Locale.ROOT))) {
                int dot = n.lastIndexOf('.');
                String base = dot > 0 ? n.substring(0, dot) : n, ext = dot > 0 ? n.substring(dot) : "";
                int k = 2;
                while (taken.contains((base + " (" + k + ")" + ext).toLowerCase(Locale.ROOT))) k++;
                n = base + " (" + k + ")" + ext;
            }
            taken.add(n.toLowerCase(Locale.ROOT));
            selected.add(t);
            names.add(n);
        }
        if (selected.isEmpty()) { message("I nomi sono già puliti"); return; }
        String[] preview = new String[names.size()];
        boolean[] checked = new boolean[names.size()];
        Arrays.fill(checked, true);
        for (int i = 0; i < preview.length; i++) preview[i] = selected.get(i).name + "\n→ " + names.get(i);
        new AlertDialog.Builder(this).setTitle("Pulizia nomi (" + names.size() + ")").setMultiChoiceItems(preview, checked, (d, i, v) -> checked[i] = v)
                .setPositiveButton("Rinomina", (d, w) -> applyRename(selected, names, checked)).setNegativeButton("Annulla", null).show();
    }

    void destination(String name) {
        if (name.trim().isEmpty() || name.contains("/") || name.contains("\\")) { message("Nome non valido"); return; }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        String type = null;
        try { if (pending != null) type = getContentResolver().getType(pending.uri); } catch (Exception ignored) {}
        i.setType(type != null ? type : "application/octet-stream");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, 21);
    }

    void pickCover(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            cover = readLimit(in, 8 * 1024 * 1024);
            coverMime = getContentResolver().getType(u);
            if (!"image/jpeg".equals(coverMime) && !"image/png".equals(coverMime)) throw new Exception("Usa JPEG o PNG");
            destination(pending.name);
        } catch (Exception e) {
            message(e.getMessage());
        }
    }

    static byte[] readLimit(InputStream in, int max) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (b.size() + n > max) throw new Exception("File troppo grande");
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }

    void saveCopy(Uri dest) {
        Track t = pending;
        Map<String, String> m = changes;
        byte[] image = cover;
        String mime = coverMime;
        if (t == null) return;
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(t.uri); OutputStream out = getContentResolver().openOutputStream(dest, "wt")) {
                if (in == null || out == null) throw new Exception("Accesso negato");
                if (m != null || image != null) Id3.update(in, out, m, image, mime); else Id3.copy(in, out);
                runOnUiThread(() -> message("Copia salvata"));
            } catch (Exception e) {
                runOnUiThread(() -> message("Errore: " + e.getMessage()));
            }
        }).start();
    }

    void clearCache() {
        if (indexing || renaming || recording) { message("Attendi la fine delle operazioni"); return; }
        long freed = 0;
        File[] files = getCacheDir().listFiles();
        if (files != null) for (File f : files) if (f.isFile()) { long n = f.length(); if (f.delete()) freed += n; }
        message("Cache liberata: " + freed + " byte. Catalogo conservato.");
    }

    // ---------- rinomina ----------
    boolean renaming = false;

    void batchRename() {
        if (renaming) return;
        if (tracks.isEmpty()) { message("Scegli prima una cartella"); return; }
        ArrayList<Track> list = new ArrayList<>(tracks);
        message("Lettura dei tag in corso…");
        new Thread(() -> {
            ArrayList<Track> selected = new ArrayList<>();
            ArrayList<String> names = new ArrayList<>();
            try (Catalog c = new Catalog(this)) {
                for (Track t : list) {
                    String[] m = readMeta(t);
                    if (m[0].isEmpty() || m[1].isEmpty() || t.name.lastIndexOf('.') < 0) continue;
                    String n = (c.normalize(m[1]) + " - " + c.normalize(m[0])).replaceAll("[/:*?<>|\\\\\"]", "_") + t.name.substring(t.name.lastIndexOf('.'));
                    if (!n.equals(t.name)) { selected.add(t); names.add(n); }
                }
            } catch (Exception e) {
                runOnUiThread(() -> message(e.toString()));
                return;
            }
            runOnUiThread(() -> {
                if (selected.isEmpty()) { message("Nessuna modifica proposta"); return; }
                String[] preview = new String[names.size()];
                boolean[] checked = new boolean[names.size()];
                Arrays.fill(checked, true);
                for (int i = 0; i < preview.length; i++) preview[i] = selected.get(i).name + " → " + names.get(i);
                new AlertDialog.Builder(this).setTitle("Anteprima rinomina").setMultiChoiceItems(preview, checked, (d, i, v) -> checked[i] = v)
                        .setPositiveButton("Applica", (d, w) -> applyRename(selected, names, checked)).setNegativeButton("Annulla", null).show();
            });
        }).start();
    }

    void applyRename(ArrayList<Track> list, ArrayList<String> names, boolean[] checked) {
        if (renaming) return;
        renaming = true;
        stop();
        new Thread(() -> {
            org.json.JSONArray log = new org.json.JSONArray();
            int fail = 0;
            for (int i = 0; i < list.size(); i++) {
                if (!checked[i]) continue;
                Track t = list.get(i);
                try {
                    Uri u = DocumentsContract.renameDocument(getContentResolver(), t.uri, names.get(i));
                    if (u == null) throw new Exception();
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("uri", u.toString());
                    o.put("old", t.name);
                    log.put(o);
                    getPreferences(0).edit().putString("undo", log.toString()).commit();
                } catch (Exception e) {
                    fail++;
                }
            }
            int f = fail;
            runOnUiThread(() -> { renaming = false; message(log.length() + " rinominati, " + f + " errori"); scan(); });
        }).start();
    }

    void undoRename() {
        if (renaming) return;
        new AlertDialog.Builder(this).setTitle("Ripristina nomi originali?").setPositiveButton("Ripristina", (d, w) -> {
            renaming = true;
            stop();
            new Thread(() -> {
                org.json.JSONArray remaining = new org.json.JSONArray();
                try {
                    org.json.JSONArray a = new org.json.JSONArray(getPreferences(0).getString("undo", "[]"));
                    for (int i = a.length() - 1; i >= 0; i--) {
                        org.json.JSONObject o = a.getJSONObject(i);
                        try {
                            if (DocumentsContract.renameDocument(getContentResolver(), Uri.parse(o.getString("uri")), o.getString("old")) == null) throw new Exception();
                        } catch (Exception e) {
                            remaining.put(o);
                        }
                    }
                    getPreferences(0).edit().putString("undo", remaining.toString()).commit();
                } catch (Exception e) {
                    runOnUiThread(() -> message(e.toString()));
                }
                runOnUiThread(() -> { renaming = false; message("Ripristino: " + remaining.length() + " non riusciti"); if (tree != null) scan(); });
            }).start();
        }).setNegativeButton("Annulla", null).show();
    }

    void manualAll() {
        if (tracks.isEmpty()) { message("Scegli prima una cartella"); return; }
        ArrayList<Track> list = new ArrayList<>(tracks);
        LinearLayout l = column();
        l.setPadding(dp(16), dp(8), dp(16), 0);
        EditText filter = new EditText(this);
        filter.setHint("Filtra brani");
        l.addView(filter);
        ListView lv = new ListView(this);
        l.addView(lv, lp(-1, dp(340)));
        ArrayList<Track> shown = new ArrayList<>();
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        lv.setAdapter(a);
        Runnable fill = () -> {
            shown.clear();
            a.clear();
            String q = SmartText.key(filter.getText().toString());
            for (Track t : list) if (SmartText.key(t.name).contains(q)) { shown.add(t); a.add(t.name); }
        };
        fill.run();
        filter.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int x, int y, int z) {}
            public void onTextChanged(CharSequence s, int x, int y, int z) { fill.run(); }
            public void afterTextChanged(Editable e) {}
        });
        lv.setOnItemClickListener((v, row, pos, id) -> {
            Track t = shown.get(pos);
            if (t.name.toLowerCase(Locale.ROOT).endsWith(".mp3")) metadata(t); else message("Modifica tag disponibile solo per MP3");
        });
        new AlertDialog.Builder(this).setTitle("Modifica manuale complessiva").setView(l).setPositiveButton("Chiudi", null).show();
    }

    // ---------- catalogo ----------
    void duplicates() {
        message("Ricerca duplicati in corso…");
        new Thread(() -> {
            try (Catalog c = new Catalog(this)) {
                String report = c.duplicates();
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Possibili duplicati acustici").setMessage(report).setPositiveButton("Chiudi", null).show());
            } catch (Exception e) {
                runOnUiThread(() -> message(e.toString()));
            }
        }).start();
    }

    void catalogFile(boolean export) {
        Intent i = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        i.setType("application/json");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (export) i.putExtra(Intent.EXTRA_TITLE, "MusicStudio_catalogo.json");
        startActivityForResult(i, export ? 51 : 52);
    }

    void transferCatalog(Uri u, boolean export) {
        new Thread(() -> {
            try (Catalog c = new Catalog(this)) {
                if (export) {
                    try (OutputStream o = getContentResolver().openOutputStream(u, "wt")) { o.write(c.exportJson().getBytes(StandardCharsets.UTF_8)); }
                } else {
                    try (InputStream in = getContentResolver().openInputStream(u)) { c.importJson(new String(readLimit(in, 64 * 1024 * 1024), StandardCharsets.UTF_8)); }
                }
                runOnUiThread(() -> { message(export ? "Catalogo esportato" : "Catalogo importato"); if (page.equals("archivi")) render(); });
            } catch (Exception e) {
                runOnUiThread(() -> message(e.toString()));
            }
        }).start();
    }

    void smartMenu() {
        pickTrack("Brano da riconoscere", false, t -> smartTrack(t, new ArrayList<>(tracks)));
    }

    void smartTrack(Track t, ArrayList<Track> list) {
        new AlertDialog.Builder(this).setTitle(t.name)
                .setItems(new String[]{"Indicizza come riferimento offline", "Cerca nel catalogo offline (testo e audio)", "Confronta audio con un altro brano"}, (d, i) -> {
                    if (i == 2) {
                        String[] names = new String[list.size()];
                        for (int j = 0; j < names.length; j++) names[j] = list.get(j).name;
                        new AlertDialog.Builder(this).setTitle("Confronta con…").setItems(names, (x, j) -> {
                            message("Confronto in corso…");
                            new Thread(() -> {
                                try {
                                    double score = AudioPrint.compare(AudioPrint.read(this, t.uri), AudioPrint.read(this, list.get(j).uri));
                                    runOnUiThread(() -> message("Somiglianza acustica sperimentale: " + Math.round(score * 100) + "%"));
                                } catch (Exception e) {
                                    runOnUiThread(() -> message(e.toString()));
                                }
                            }).start();
                        }).show();
                    } else smartCatalog(t, i == 0);
                }).show();
    }

    String referenceLabel(Track t) {
        String[] m = readMeta(t);
        return m[0].isEmpty() ? t.name : (m[1].isEmpty() ? m[0] : m[1] + " - " + m[0]);
    }

    void teach() {
        LinearLayout l = column();
        l.setPadding(dp(20), dp(8), dp(20), 0);
        EditText a = new EditText(this), b = new EditText(this);
        a.setHint("Testo errato");
        b.setHint("Testo corretto");
        l.addView(a);
        l.addView(b);
        new AlertDialog.Builder(this).setTitle("Correzione permanente").setView(l).setPositiveButton("Salva", (d, w) -> {
            String x = a.getText().toString(), y = b.getText().toString();
            if (SmartText.key(x).isEmpty() || y.trim().isEmpty()) return;
            new Thread(() -> {
                try (Catalog c = new Catalog(this)) { c.learn(x, y); runOnUiThread(() -> message("Correzione salvata")); }
                catch (Exception e) { runOnUiThread(() -> message(e.toString())); }
            }).start();
        }).setNegativeButton("Annulla", null).show();
    }

    // ---------- indicizzazione con monitor ----------
    boolean indexing = false;
    volatile boolean cancelIndex = false;
    int monDone, monTotal, monSaved, monSkipped, monErrors;
    long monStart;
    float peak;
    String monitorState = "In attesa", monFile = "";
    final ArrayList<Float> rates = new ArrayList<>();
    final ArrayDeque<Long> stamps = new ArrayDeque<>();

    void indexFolder() {
        if (indexing) { show("players"); return; }
        if (tracks.isEmpty()) { message("Scegli prima una cartella"); return; }
        ArrayList<Track> list = new ArrayList<>(tracks);
        new AlertDialog.Builder(this).setTitle("Indicizza " + list.size() + " brani")
                .setMessage("Usa come riferimenti i nomi e i tag attuali: verifica prima che siano corretti. Nessun file verrà modificato.")
                .setPositiveButton("Avvia", (d, w) -> {
                    indexing = true;
                    cancelIndex = false;
                    beginMonitor(list.size());
                    show("players");
                    new Thread(() -> {
                        int ok = 0, skip = 0, fail = 0, done = 0;
                        String error = "";
                        try (Catalog c = new Catalog(this)) {
                            c.migrate(this);
                            for (Track t : list) {
                                if (cancelIndex) break;
                                try {
                                    String stamp = fileStamp(t.uri);
                                    if (c.fresh(t.uri.toString(), stamp)) skip++;
                                    else { c.put(t.uri.toString(), referenceLabel(t), AudioPrint.read(this, t.uri)); c.stamp(t.uri.toString(), stamp); ok++; }
                                } catch (Exception e) {
                                    fail++;
                                }
                                int n = ++done;
                                final int a = ok, b = skip, f = fail;
                                runOnUiThread(() -> updateMonitor(n, list.size(), a, b, f, t.name));
                            }
                        } catch (Exception e) {
                            error = e.toString();
                        }
                        String report = ok + " nuovi, " + skip + " già presenti, " + fail + " errori. " + error;
                        runOnUiThread(() -> {
                            indexing = false;
                            monitorState = cancelIndex ? "Interrotto" : "Terminato";
                            if (!isFinishing()) { refreshMonitor(); message(report); }
                        });
                    }).start();
                }).setNegativeButton("Annulla", null).show();
    }

    void smartCatalog(Track t, boolean save) {
        message("Analisi offline in corso…");
        new Thread(() -> {
            try (Catalog c = new Catalog(this)) {
                c.migrate(this);
                String label = referenceLabel(t);
                int[] fp = AudioPrint.read(this, t.uri);
                if (save) {
                    c.put(t.uri.toString(), label, fp);
                    runOnUiThread(() -> message("Riferimento salvato"));
                } else {
                    List<String> results = c.search(t.uri.toString(), label, fp);
                    String report = results.isEmpty() ? "Nessun altro riferimento disponibile" : String.join("\n\n", results);
                    runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Riscontri da verificare").setMessage(report).setPositiveButton("Chiudi", null).show());
                }
            } catch (Exception e) {
                runOnUiThread(() -> message("Analisi non riuscita: " + e.getMessage()));
            }
        }).start();
    }

    String fileStamp(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{"_size", "last_modified", "_display_name"}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0) && !c.isNull(1) && c.getLong(1) > 0)
                return c.getLong(0) + ":" + c.getLong(1) + ":" + c.getString(2);
        } catch (Exception ignored) {}
        return null;
    }

    void beginMonitor(int total) {
        monDone = monSaved = monSkipped = monErrors = 0;
        monTotal = total;
        monStart = SystemClock.elapsedRealtime();
        rates.clear();
        stamps.clear();
        peak = 0;
        monitorState = "Analisi audio in corso";
        monFile = "";
    }

    void updateMonitor(int done, int total, int saved, int skipped, int errors, String file) {
        monDone = done; monTotal = total; monSaved = saved; monSkipped = skipped; monErrors = errors; monFile = file;
        long t = SystemClock.elapsedRealtime();
        stamps.addLast(t);
        while (stamps.size() > 6) stamps.removeFirst();
        float live = stamps.size() >= 2 ? (stamps.size() - 1) * 1000f / Math.max(1, stamps.peekLast() - stamps.peekFirst()) : done * 1000f / Math.max(1, t - monStart);
        rates.add(live);
        if (rates.size() > 60) rates.remove(0);
        peak = Math.max(peak, live);
        refreshMonitor();
    }

    // ---------- microfono ----------
    boolean recording = false;
    volatile boolean cancelMic = false;

    void microphone() {
        if (recording) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 61);
            return;
        }
        new AlertDialog.Builder(this).setTitle("Riconoscimento offline")
                .setMessage("Registra fino a 12 secondi. Il confronto riguarda i primi 59 secondi dei riferimenti. Nessun audio viene salvato.")
                .setPositiveButton("Ascolta", (d, w) -> capture()).setNegativeButton("Annulla", null).show();
    }

    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        super.onRequestPermissionsResult(r, p, g);
        if (r == 61 && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) microphone();
    }

    void capture() {
        if (recording) return;
        recording = true;
        cancelMic = false;
        if (player != null) player.pause();
        ProgressDialog dialog = new ProgressDialog(this);
        dialog.setMessage("Ascolto e confronto offline…");
        dialog.setCancelable(false);
        dialog.setButton(DialogInterface.BUTTON_NEGATIVE, "Interrompi", (d, w) -> cancelMic = true);
        dialog.show();
        new Thread(() -> {
            String result;
            AudioRecord rec = null;
            try {
                int size = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (size <= 0) throw new Exception("Microfono non compatibile con 8 kHz");
                rec = new AudioRecord(MediaRecorder.AudioSource.MIC, 8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(size, 4096));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new Exception("Microfono non disponibile");
                short[] pcm = new short[96000];
                int n = 0;
                rec.startRecording();
                while (n < pcm.length && !cancelMic) {
                    int k = rec.read(pcm, n, Math.min(1024, pcm.length - n));
                    if (k <= 0) throw new Exception("Lettura microfono fallita");
                    n += k;
                }
                rec.stop();
                if (cancelMic) result = "Interrotto";
                else try (Catalog c = new Catalog(this)) { result = c.microphone(AudioPrint.pcm(pcm)); }
            } catch (Exception e) {
                result = e.toString();
            } finally {
                if (rec != null) rec.release();
            }
            String report = result;
            runOnUiThread(() -> {
                recording = false;
                dialog.dismiss();
                if (!isFinishing() && !cancelMic)
                    new AlertDialog.Builder(this).setTitle("Candidati dal microfono").setMessage(report + "\n\nCandidati sperimentali, da verificare.").setPositiveButton("Chiudi", null).show();
            });
        }).start();
    }
}
