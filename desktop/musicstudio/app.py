"""MusicStudio Desktop (Debian / Linux Mint): Organizza e rinomina, Normalizzazione audio."""
import csv
import io
import json
import math
import os
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor

import gi

gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gdk, GLib, Gtk, Pango  # noqa: E402

from . import VERSION, audio, organize, web  # noqa: E402
from .corrector import ALBUM, ARTIST, KINDS, SRC_CLEAN, SRC_DICT, SRC_LIB, SRC_WEB, TITLE, Corrector  # noqa: E402
from .library import ST_DONE, ST_ERR, ST_MEAS, ST_READY, ST_WAIT, ST_WORK, scan  # noqa: E402
from .namefix import key  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
CONFIG = os.path.join(os.path.expanduser("~/.config/musicstudio"), "impostazioni.json")
CORAL, GREEN, AMBER, CYAN, MUTED, ORANGE = "#FF6B5B", "#1DB954", "#FFB74D", "#29E7FF", "#8B99A8", "#FF8A00"


def esc(s):
    return GLib.markup_escape_text(s or "")


def clock(ms):
    s = max(0, int(ms // 1000))
    return "%d:%02d:%02d" % (s // 3600, s // 60 % 60, s % 60) if s >= 3600 else "%d:%02d" % (s // 60, s % 60)


def music_dir():
    try:
        d = GLib.get_user_special_dir(GLib.UserDirectory.DIRECTORY_MUSIC)
        if d:
            return d
    except Exception:
        pass
    return os.path.expanduser("~/Musica")


def strip_artist_prefix(title, artist):
    if not artist or not title:
        return title
    p = title.split(" - ", 1)
    if len(p) == 2 and p[1].strip() and key(p[0]) == key(artist):
        return p[1].strip()
    return title


class Card(Gtk.Box):
    def __init__(self, title, css="ms-card-title"):
        super().__init__(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        self.get_style_context().add_class("ms-card")
        lab = Gtk.Label(label=title, xalign=0)
        lab.get_style_context().add_class(css)
        self.pack_start(lab, False, False, 0)

    def switch(self, text, active=True):
        row = Gtk.Box(spacing=10)
        lab = Gtk.Label(label=text, xalign=0)
        lab.set_line_wrap(True)
        lab.set_max_width_chars(36)
        sw = Gtk.Switch(active=active, valign=Gtk.Align.CENTER)
        row.pack_start(lab, True, True, 0)
        row.pack_end(sw, False, False, 0)
        self.pack_start(row, False, False, 0)
        return sw

    def note(self, text="", css="ms-muted"):
        lab = Gtk.Label(label=text, xalign=0)
        lab.set_line_wrap(True)
        lab.set_max_width_chars(44)
        lab.get_style_context().add_class(css)
        lab.get_style_context().add_class("ms-small")
        self.pack_start(lab, False, False, 0)
        return lab


class MainWindow(Gtk.ApplicationWindow):
    def __init__(self, app, start_folder=None):
        super().__init__(application=app, title="MusicStudio")
        self.set_default_size(1280, 820)
        self.set_icon_name("musicstudio")
        self.cfg = self._load_cfg()
        self.albums = []
        self.root = None
        self.corrector = Corrector()
        self.mode = self.cfg.get("mode", "rename")
        self.running = False
        self.finished = False
        self.paused = threading.Event()
        self.stopped = threading.Event()
        self.procs = set()
        self.dirty = False
        self.measure_pool = None
        self.measure_gen = 0
        self.times = {}
        self.times_phase = ""
        self.webfix_running = False
        self.webfix_stop = False
        self.rows = {}  # id -> (oggetto, TreeIter)
        self._last = {}
        self._build()
        GLib.timeout_add(500, self._tick)
        threading.Thread(target=self._load_dictionaries, daemon=True).start()
        if start_folder:
            GLib.idle_add(self.load_folder, start_folder)
        elif self.cfg.get("last_folder") and os.path.isdir(self.cfg["last_folder"]):
            self.phase.set_text("Ultima cartella: %s — premi «Apri cartella» per caricarla" % self.cfg["last_folder"])

    # ------------------------------------------------------------------ impostazioni
    def _load_cfg(self):
        try:
            with open(CONFIG, encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return {}

    def _save_cfg(self):
        try:
            c = self.cfg
            c["mode"] = self.mode
            for k, w in self.switches.items():
                c[k] = w.get_active()
            c["target"] = self.spin_target.get_value()
            c["album_gain"] = self.rb_album.get_active()
            c["format"] = self.format()
            c["tree"] = self.rb_tree.get_active()
            c["out_dir"] = self.out_dir
            os.makedirs(os.path.dirname(CONFIG), exist_ok=True)
            with open(CONFIG, "w", encoding="utf-8") as f:
                json.dump(c, f, indent=1)
        except Exception:
            pass

    # ------------------------------------------------------------------ interfaccia
    def _build(self):
        hb = Gtk.HeaderBar(show_close_button=True, title="MusicStudio", subtitle="Desktop %s" % VERSION)
        self.set_titlebar(hb)
        btn_open = Gtk.Button.new_from_icon_name("folder-open-symbolic", Gtk.IconSize.BUTTON)
        btn_open.set_always_show_image(True)
        btn_open.set_label(" Apri cartella")
        btn_open.connect("clicked", self.on_open)
        hb.pack_start(btn_open)
        box = Gtk.Box(spacing=0)
        box.get_style_context().add_class("linked")
        self.btn_mode_rename = Gtk.RadioButton.new_with_label(None, "Organizza e rinomina")
        self.btn_mode_norm = Gtk.RadioButton.new_with_label_from_widget(self.btn_mode_rename, "Normalizzazione audio")
        for b in (self.btn_mode_rename, self.btn_mode_norm):
            b.set_mode(False)
            box.pack_start(b, False, False, 0)
        hb.set_custom_title(box)
        about = Gtk.Button.new_from_icon_name("help-about-symbolic", Gtk.IconSize.BUTTON)
        about.connect("clicked", self.on_about)
        hb.pack_end(about)

        outer = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        self.add(outer)
        paned = Gtk.Paned(orientation=Gtk.Orientation.HORIZONTAL)
        outer.pack_start(paned, True, True, 0)

        # --- elenco brani con le righe arancioni degli album
        left = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, margin=10)
        top = Gtk.Box(spacing=8)
        self.chk_all = Gtk.CheckButton(label="Seleziona tutti", active=True)
        self.chk_all.connect("toggled", self.on_select_all)
        self.lbl_count = Gtk.Label(label="Nessuna musica caricata: premi «Apri cartella»", xalign=0)
        self.lbl_count.get_style_context().add_class("ms-muted")
        btn_clear = Gtk.Button(label="Svuota")
        btn_clear.get_style_context().add_class("ms-dark")
        btn_clear.connect("clicked", self.on_clear)
        top.pack_start(self.chk_all, False, False, 0)
        top.pack_start(self.lbl_count, True, True, 0)
        top.pack_end(btn_clear, False, False, 0)
        left.pack_start(top, False, False, 0)

        self.store = Gtk.TreeStore(str, bool, str, str, str, str, int, bool)
        # 0 id, 1 spunta, 2 nome (markup), 3 stato (markup), 4 simbolo (markup), 5 sfondo, 6 avanzamento album, 7 è album
        self.tree = Gtk.TreeView(model=self.store)
        self.tree.set_headers_visible(True)
        self.tree.set_enable_tree_lines(False)
        r_chk = Gtk.CellRendererToggle()
        r_chk.connect("toggled", self.on_toggle)
        col = Gtk.TreeViewColumn("", r_chk, active=1, cell_background=5)
        self.tree.append_column(col)
        r_name = Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END)
        col = Gtk.TreeViewColumn("Brano → nuovo nome", r_name, markup=2, cell_background=5)
        col.set_expand(True)
        self.tree.append_column(col)
        r_prog = Gtk.CellRendererProgress()
        col_p = Gtk.TreeViewColumn("", r_prog, value=6, visible=7, cell_background=5)
        col_p.set_min_width(90)
        self.tree.append_column(col_p)
        r_stat = Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END)
        col = Gtk.TreeViewColumn("Stato", r_stat, markup=3, cell_background=5)
        col.set_min_width(260)
        col.set_max_width(420)
        col.set_resizable(True)
        self.tree.append_column(col)
        r_sym = Gtk.CellRendererText(xalign=0.5)
        col = Gtk.TreeViewColumn("", r_sym, markup=4, cell_background=5)
        col.set_min_width(34)
        self.tree.append_column(col)
        self.tree.connect("row-activated", self.on_row_activated)
        sc = Gtk.ScrolledWindow()
        sc.add(self.tree)
        left.pack_start(sc, True, True, 0)
        legend = Gtk.Label(xalign=0)
        legend.set_markup("<span size='small' foreground='%s'><span foreground='%s'>●</span> da fare   <span foreground='%s'>◌</span> in corso   "
                          "<span foreground='%s'>●</span> pronto   <span foreground='%s'>✓</span> fatto   <span foreground='%s'>!</span> errore   "
                          "<span foreground='%s'>✎</span> nome corretto   •   doppio clic su un album per modificarlo</span>"
                          % (MUTED, CORAL, CYAN, CYAN, GREEN, AMBER, ORANGE))
        left.pack_start(legend, False, False, 0)
        paned.pack1(left, True, False)

        # --- opzioni
        right_sc = Gtk.ScrolledWindow(hscrollbar_policy=Gtk.PolicyType.NEVER)
        right_sc.set_size_request(400, -1)
        right = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10, margin=10)
        right_sc.add(right)
        paned.pack2(right_sc, False, False)
        self.switches = {}
        c = self.cfg

        self.stack = Gtk.Stack(transition_type=Gtk.StackTransitionType.CROSSFADE)
        self.stack.set_vhomogeneous(False)
        right.pack_start(self.stack, False, False, 0)

        # Organizza e rinomina
        rn = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
        card = Card("NOMI E TAG")
        self.switches["rename"] = card.switch("Rinomina i file (NN - Artista - Titolo)", c.get("rename", True))
        self.switches["tags"] = card.switch("Scrivi i tag: artista, album, numero, anno (e titolo/artista corretti)", c.get("tags", True))
        self.switches["number"] = card.switch("Numera i brani (01 - …)", c.get("number", True))
        self.switches["web"] = card.switch("Ultima fase: completa dal web (MusicBrainz) artista e anno mancanti", c.get("web", True))
        rn.pack_start(card, False, False, 0)

        card = Card("ORGANIZZA CARTELLE", "ms-red-title")
        self.switches["organize"] = card.switch("Rinomina e riordina le cartelle: prima l'artista, poi l'album", c.get("organize", True))
        self.rb_tree = Gtk.RadioButton.new_with_label(None, "Artista / Album (Anno) — una cartella per artista")
        self.rb_flat = Gtk.RadioButton.new_with_label_from_widget(self.rb_tree, "Artista - Album (Anno) — una cartella per album")
        (self.rb_tree if c.get("tree", True) else self.rb_flat).set_active(True)
        card.pack_start(self.rb_tree, False, False, 0)
        card.pack_start(self.rb_flat, False, False, 0)
        dest = Gtk.Box(spacing=6)
        self.lbl_dest = Gtk.Label(xalign=0, ellipsize=Pango.EllipsizeMode.MIDDLE)
        self.lbl_dest.get_style_context().add_class("ms-muted")
        btn_dest = Gtk.Button(label="Cambia…")
        btn_dest.get_style_context().add_class("ms-dark")
        btn_dest.connect("clicked", self.on_choose_dest)
        dest.pack_start(self.lbl_dest, True, True, 0)
        dest.pack_end(btn_dest, False, False, 0)
        card.pack_start(dest, False, False, 0)
        self.lbl_preview = Gtk.Label(xalign=0, selectable=True)
        self.lbl_preview.set_line_wrap(True)
        self.lbl_preview.get_style_context().add_class("ms-preview")
        card.pack_start(self.lbl_preview, False, False, 0)
        self.btn_organize = Gtk.Button(label="▶  ORGANIZZA")
        self.btn_organize.get_style_context().add_class("ms-red")
        self.btn_organize.set_size_request(-1, 44)
        self.btn_organize.connect("clicked", self.on_organize)
        card.pack_start(self.btn_organize, False, False, 4)
        rn.pack_start(card, False, False, 0)
        self.stack.add_named(rn, "rename")

        # Normalizzazione
        nm = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
        card = Card("LOUDNESS (EBU R128)")
        row = Gtk.Box(spacing=8)
        row.pack_start(Gtk.Label(label="Obiettivo", xalign=0), False, False, 0)
        self.spin_target = Gtk.SpinButton.new_with_range(-23, -8, 0.5)
        self.spin_target.set_value(c.get("target", -14.0))
        self.spin_target.set_digits(1)
        row.pack_start(self.spin_target, False, False, 0)
        row.pack_start(Gtk.Label(label="LUFS  (Spotify/YouTube −14, radio/TV −23)", xalign=0), False, False, 0)
        card.pack_start(row, False, False, 0)
        self.rb_album = Gtk.RadioButton.new_with_label(None, "Album Gain: stesso guadagno per tutto l'album")
        self.rb_track = Gtk.RadioButton.new_with_label_from_widget(self.rb_album, "Traccia per traccia")
        (self.rb_album if c.get("album_gain", True) else self.rb_track).set_active(True)
        card.pack_start(self.rb_album, False, False, 0)
        card.pack_start(self.rb_track, False, False, 0)
        self.lbl_avg = card.note("Media album: -- LUFS", "ms-orange")
        card.note("Picco reale massimo −1 dBTP con limitatore a look-ahead. I file originali non vengono modificati.")
        nm.pack_start(card, False, False, 0)
        card = Card("MASTER")
        fmt = c.get("format", "m4a")
        self.rb_m4a = Gtk.RadioButton.new_with_label(None, audio.FORMATS["m4a"][0])
        self.rb_mp3 = Gtk.RadioButton.new_with_label_from_widget(self.rb_m4a, audio.FORMATS["mp3"][0])
        self.rb_flac = Gtk.RadioButton.new_with_label_from_widget(self.rb_m4a, audio.FORMATS["flac"][0])
        {"m4a": self.rb_m4a, "mp3": self.rb_mp3, "flac": self.rb_flac}.get(fmt, self.rb_m4a).set_active(True)
        fr = Gtk.Box(spacing=8)
        for rb in (self.rb_m4a, self.rb_mp3, self.rb_flac):
            fr.pack_start(rb, False, False, 0)
        card.pack_start(fr, False, False, 0)
        self.out_dir = c.get("out_dir") or os.path.join(music_dir(), "MusicStudio")
        orow = Gtk.Box(spacing=6)
        self.lbl_out = Gtk.Label(xalign=0, ellipsize=Pango.EllipsizeMode.MIDDLE)
        self.lbl_out.get_style_context().add_class("ms-muted")
        btn_out = Gtk.Button(label="Cambia…")
        btn_out.get_style_context().add_class("ms-dark")
        btn_out.connect("clicked", self.on_choose_out)
        orow.pack_start(self.lbl_out, True, True, 0)
        orow.pack_end(btn_out, False, False, 0)
        card.pack_start(orow, False, False, 0)
        card.note("Una cartella per album (Artista - Album) con playlist .m3u8 e report CSV.")
        nm.pack_start(card, False, False, 0)
        self.stack.add_named(nm, "normalize")

        # Correzione nomi (vale per entrambe le sezioni)
        card = Card("CORREZIONE NOMI", "ms-orange")
        self.switches["fix_split"] = card.switch("Separa le parole attaccate (LucioBattisti → Lucio Battisti, Laprimavolta → La prima volta)", c.get("fix_split", True))
        self.switches["fix_accents"] = card.switch("Accenti mancanti o con apostrofo (perche' → perché, citta → città)", c.get("fix_accents", True))
        self.switches["fix_similar"] = card.switch("Confronta con i brani simili della collezione e usa il nome scritto meglio", c.get("fix_similar", True))
        self.switches["fix_clean"] = card.switch("Elimina i riferimenti superflui (320 kbps, [FLAC], Remastered, Official Video, siti…)", c.get("fix_clean", True))
        self.lbl_fix = card.note("Caricamento dizionari…", "ms-orange")
        brow = Gtk.Box(spacing=6, homogeneous=True)
        b = Gtk.Button(label="RIVEDI")
        b.get_style_context().add_class("ms-dark")
        b.connect("clicked", self.on_review)
        self.btn_online = Gtk.Button(label="CONFRONTA ONLINE")
        self.btn_online.get_style_context().add_class("ms-dark")
        self.btn_online.connect("clicked", self.on_compare_online)
        brow.pack_start(b, True, True, 0)
        brow.pack_start(self.btn_online, True, True, 0)
        card.pack_start(brow, False, False, 0)
        right.pack_start(card, False, False, 0)

        # --- barra in basso: avanzamento, pausa/stop, avvio
        bottom = Gtk.Box(spacing=10)
        bottom.get_style_context().add_class("ms-bottom")
        info = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        self.phase = Gtk.Label(label="Pronto", xalign=0, ellipsize=Pango.EllipsizeMode.END)
        self.progress = Gtk.ProgressBar()
        self.counts = Gtk.Label(xalign=0)
        info.pack_start(self.phase, False, False, 0)
        info.pack_start(self.progress, False, False, 0)
        info.pack_start(self.counts, False, False, 0)
        bottom.pack_start(info, True, True, 0)
        self.btn_pause = Gtk.Button.new_from_icon_name("media-playback-pause-symbolic", Gtk.IconSize.LARGE_TOOLBAR)
        self.btn_pause.set_tooltip_text("Pausa")
        self.btn_pause.get_style_context().add_class("ms-amber")
        self.btn_pause.set_size_request(56, 46)
        self.btn_pause.connect("clicked", self.on_pause)
        self.btn_stop = Gtk.Button.new_from_icon_name("media-playback-stop-symbolic", Gtk.IconSize.LARGE_TOOLBAR)
        self.btn_stop.set_tooltip_text("Stop")
        self.btn_stop.get_style_context().add_class("ms-stop")
        self.btn_stop.set_size_request(56, 46)
        self.btn_stop.connect("clicked", self.on_stop)
        self.btn_run = Gtk.Button(label="▶  AVVIA")
        self.btn_run.set_size_request(260, 46)
        self.btn_run.connect("clicked", self.on_run)
        bottom.pack_end(self.btn_run, False, False, 0)
        bottom.pack_end(self.btn_stop, False, False, 0)
        bottom.pack_end(self.btn_pause, False, False, 0)
        outer.pack_end(bottom, False, False, 0)

        # segnali
        self.btn_mode_rename.connect("toggled", self.on_mode)
        (self.btn_mode_norm if self.mode == "normalize" else self.btn_mode_rename).set_active(True)
        for k, w in self.switches.items():
            w.connect("notify::active", self.on_option)
        for w in (self.rb_tree, self.rb_album, self.rb_m4a, self.rb_mp3):
            w.connect("toggled", self.on_option)
        self.spin_target.connect("value-changed", self.on_option)
        self.connect("delete-event", self.on_close)
        self.show_all()
        self.stack.set_visible_child_name(self.mode)
        self._update_labels()
        self.update_nav()

    def format(self):
        return "mp3" if self.rb_mp3.get_active() else "flac" if self.rb_flac.get_active() else "m4a"

    def _update_labels(self):
        self.lbl_out.set_text("Cartella: " + self.out_dir)
        self.lbl_dest.set_text("Dentro: " + (self.dest_root() or "la cartella aperta"))

    def dest_root(self):
        return self.cfg.get("dest_root") or self.root

    # ------------------------------------------------------------------ caricamento
    def _load_dictionaries(self):
        self.corrector.load()
        GLib.idle_add(self.ensure_index)
        GLib.idle_add(self.refresh_names)

    def ensure_index(self):
        """Indice della collezione con le forme corrette dal dizionario (appena dizionari e brani sono pronti)."""
        c = self.corrector
        if c.ready() and self.albums and not c.indexed_full:
            albums = self.albums

            def work():
                c.index_collection(albums)
                GLib.idle_add(self.refresh_names)
            threading.Thread(target=work, daemon=True).start()
        return False

    def on_open(self, *_):
        dlg = Gtk.FileChooserDialog(title="Scegli la cartella della musica", parent=self, action=Gtk.FileChooserAction.SELECT_FOLDER)
        dlg.add_buttons("Annulla", Gtk.ResponseType.CANCEL, "Apri", Gtk.ResponseType.OK)
        last = self.cfg.get("last_folder")
        if last and os.path.isdir(last):
            dlg.set_current_folder(last)
        if dlg.run() == Gtk.ResponseType.OK:
            folder = dlg.get_filename()
            dlg.destroy()
            self.load_folder(folder)
        else:
            dlg.destroy()

    def load_folder(self, folder):
        if self.running:
            return False
        self.cancel_measure()
        self.root = folder
        self.cfg["last_folder"] = folder
        self.cfg.pop("dest_root", None)
        self.finished = False
        self.albums = []
        self.store.clear()
        self._last.clear()
        self.rows.clear()
        self.times.clear()
        self.phase.set_text("Lettura di %s…" % folder)
        self.progress.pulse()
        self._update_labels()

        def work():
            def prog(done, total):
                GLib.idle_add(self._scan_progress, done, total)
            albums = scan(folder, prog)
            self.corrector.index_collection(albums)
            GLib.idle_add(self._loaded, albums)
        threading.Thread(target=work, daemon=True).start()
        return False

    def _scan_progress(self, done, total):
        self.phase.set_text("Lettura dei brani: %d / %d" % (done, total))
        self.progress.set_fraction(done / total if total else 0)

    def _loaded(self, albums):
        self.albums = albums
        self.ensure_index()
        self.build_tree()
        n = sum(len(a.tracks) for a in albums)
        self.phase.set_text("%d brani in %d album caricati" % (n, len(albums)) if n else "Nessun brano audio in questa cartella")
        self.progress.set_fraction(0)
        self.refresh_names()
        if self.mode == "normalize":
            self.start_measure()

    def build_tree(self):
        self.store.clear()
        self._last.clear()
        self.rows.clear()
        self._last.clear()
        for al in self.albums:
            ai = self.store.append(None, ["a:" + al.key, True, "", "", "", "#2A1D0C", 0, True])
            self.rows["a:" + al.key] = (al, ai)
            for t in al.tracks:
                ti = self.store.append(ai, ["t:" + t.path, t.selected, "", "", "", None, 0, False])
                self.rows["t:" + t.path] = (t, ti)
        self.tree.expand_all()
        self.update_rows()

    # ------------------------------------------------------------------ nomi
    def album_names(self, al):
        """(album, artista, anno) corretti per un album."""
        c = self.corrector
        artist = al.artist or organize.main_artist([t.tags.get("artist", "") or t.guess_artist for t in al.tracks])
        return c.correct(al.title, ALBUM), c.correct(artist, ARTIST), al.year

    def compute_names(self):
        c = self.corrector
        number = self.switches["number"].get_active()
        for al in self.albums:
            album, aartist, _ = self.album_names(al)
            al.fix_album, al.fix_artist = album, aartist
            n = 0
            for t in al.tracks:
                raw_artist = al.artist or t.guess_artist
                artist = aartist if al.artist else c.correct(t.guess_artist, ARTIST)
                title = strip_artist_prefix(c.correct(t.guess_title, TITLE), artist)
                t.title_fixed = title != t.guess_title
                t.artist_fixed = artist != raw_artist
                if t.selected:
                    n += 1
                    t.track_number = n
                else:
                    t.track_number = 0
                t.tag_artist, t.tag_title = artist, title or "Traccia %d" % (n or 1)
                core = "%s - %s" % (artist, title) if artist and title else (title or "Traccia_%d" % (n or 1))
                prefix = "%02d - " % n if number and t.selected else ""
                t.proposed = organize.safe_file_name(prefix + core) + t.ext

    def names_in_use(self):
        out = []
        for al in self.albums:
            sel = [t for t in al.tracks if t.selected]
            if not sel:
                continue
            out.append((ALBUM, al.title))
            out.append((ARTIST, al.artist))
            for t in sel:
                out.append((TITLE, t.guess_title))
                if not al.artist:
                    out.append((ARTIST, t.guess_artist))
        return out

    def refresh_names(self):
        self.compute_names()
        self.update_fix_summary()
        self.update_preview()
        self.recalc_gains()
        self.update_rows()
        self.update_nav()
        return False

    def update_fix_summary(self):
        if self.webfix_running:
            return
        c = self.corrector
        if not c.ready():
            self.lbl_fix.set_text("Caricamento dizionari…")
            return
        n = {SRC_DICT: 0, SRC_LIB: 0, SRC_WEB: 0, SRC_CLEAN: 0}
        off = 0
        for ch in c.changes_for(self.names_in_use()):
            if ch.id in c.rejected:
                off += 1
            elif SRC_WEB in ch.source:
                n[SRC_WEB] += 1
            elif SRC_LIB in ch.source:
                n[SRC_LIB] += 1
            elif SRC_DICT in ch.source:
                n[SRC_DICT] += 1
            else:
                n[SRC_CLEAN] += 1
        tot = sum(n.values())
        t = ("Nessun nome da correggere" if tot == 0 else "%d correzioni: %d dal dizionario • %d dalla collezione • %d online • %d solo pulizia"
             % (tot, n[SRC_DICT], n[SRC_LIB], n[SRC_WEB], n[SRC_CLEAN]))
        if off:
            t += " (%d escluse)" % off
        self.lbl_fix.set_text(t + "\nI nomi corretti sovrascrivono quelli dei file" + (" e i tag" if self.mode == "rename" and self.switches["tags"].get_active() else ""))

    def update_preview(self):
        if not self.switches["organize"].get_active():
            self.lbl_preview.set_text("Cartelle lasciate come sono")
            return
        tree = self.rb_tree.get_active()
        lines = []
        sel = [al for al in self.albums if any(t.selected for t in al.tracks)]
        root = self.dest_root()
        for al in sel[:8]:
            album, artist, year = self.album_names(al)
            old = os.path.relpath(al.folder, root) if root else al.display
            lines.append("%s\n   → %s" % (old, organize.target_rel(artist, album, year, tree)))
        if len(sel) > 8:
            lines.append("… e altri %d album" % (len(sel) - 8))
        self.lbl_preview.set_text("\n".join(lines) if lines else "Apri una cartella per vedere l'anteprima")

    # ------------------------------------------------------------------ righe
    def update_rows(self):
        now = time.time()
        phase = "R" if (self.running or self.finished) else ("M" if self.mode == "normalize" else "-")
        if phase != self.times_phase:
            self.times.clear()
            self.times_phase = phase
        sel_total = 0
        for al in self.albums:
            ai = self.rows.get("a:" + al.key, (None, None))[1]
            if ai is None:
                continue
            total = done = active = 0
            audio_ms = 0
            for t in al.tracks:
                ti = self.rows["t:" + t.path][1] if ("t:" + t.path) in self.rows else None
                if ti is not None:
                    self._track_row(t, ti)
                if not t.selected:
                    continue
                total += 1
                audio_ms += t.duration_ms
                ok = (not math.isnan(t.lufs) or t.state == ST_ERR) if phase == "M" else t.state in (ST_DONE, ST_ERR)
                if ok:
                    done += 1
                elif t.state in (ST_MEAS, ST_WORK):
                    active += 1
            sel_total += total
            tm = self.times.setdefault(al.key, [0, 0])
            live = phase != "R" or self.running
            complete = total > 0 and done >= total
            if phase != "-":
                if live and not tm[0] and (active or (done and not complete)):
                    tm[0] = now
                if complete and tm[0] and not tm[1]:
                    tm[1] = now
                if not complete:
                    if live:
                        tm[1] = 0
                    elif tm[0] and not tm[1]:
                        tm[1] = now
            self._album_row(al, ai, total, done, audio_ms, tm, phase, now)
        self.lbl_count.set_text("%d brani selezionati in %d album" % (sel_total, sum(1 for a in self.albums if any(t.selected for t in a.tracks)))
                                if self.albums else "Nessuna musica caricata: premi «Apri cartella»")

    def _album_row(self, al, it, total, done, audio_ms, tm, phase, now):
        album, artist, year = getattr(al, "fix_album", al.title), getattr(al, "fix_artist", al.artist), al.year
        name = "▸ %s" % (album or al.name) + ("  —  %s" % artist if artist else "") + (" (%s)" % year if year else "")
        music = " • %s di musica" % clock(audio_ms) if audio_ms else ""
        measure = phase == "M"
        verb = "Misura" if measure else "Esportazione" if self.mode == "normalize" else "Organizzazione"
        past = "Misurato" if measure else "Esportato" if self.mode == "normalize" else "Fatto"
        if total == 0:
            st = "Nessun brano selezionato"
        elif phase == "-":
            st = "%d brani%s" % (total, music)
        elif not tm[0]:
            st = ("Già misurato" if measure else past) if done >= total else "In attesa • %d brani%s" % (total, music)
            if done >= total and measure:
                st += music
        elif tm[1] and done < total:
            st = "Interrotto dopo %s • %d di %d brani" % (clock((tm[1] - tm[0]) * 1000), done, total)
        elif tm[1]:
            el = (tm[1] - tm[0]) * 1000
            st = "%s in %s • %.1f s a brano%s" % (past, clock(el), el / 1000 / max(1, total), music)
        else:
            el = (now - tm[0]) * 1000
            st = "%s in corso • %s trascorsi" % (verb, clock(el))
            if done:
                st += " • ~%s rimasti" % clock(el * (total - done) / done)
        sel = all(t.selected for t in al.tracks)
        self._set(it, [1, 2, 3, 4, 6], [sel, "<b><span foreground='%s'>%s</span></b>  <span foreground='%s'>%d/%d</span>"
                                             % (ORANGE, esc(name), ORANGE, done, total),
                                             "<span foreground='#FFC27A' size='small'>%s</span>" % esc(st), "",
                                             int(100 * done / total) if total else 0])

    def _track_row(self, t, it):
        new = t.proposed
        if self.mode == "normalize":
            new = os.path.splitext(t.proposed)[0] + audio.FORMATS[self.format()][1]
        fixed = "  <span foreground='%s'>✎</span>" % ORANGE if (t.title_fixed or t.artist_fixed) else ""
        name = "%s\n<span foreground='%s' size='small'>→ %s</span>%s" % (esc(t.name), AMBER, esc(new), fixed)
        status = t.status
        if self.mode == "normalize" and not math.isnan(t.lufs):
            status = "%.1f LUFS • TP %.1f • %+.1f dB" % (t.lufs, t.true_peak, t.gain) + ("" if t.state in (ST_READY, ST_MEAS) else " • " + t.status)
        color = GREEN if t.state == ST_DONE else AMBER if t.state == ST_ERR else MUTED
        if not t.selected:
            sym = "<span foreground='%s'>–</span>" % MUTED
        elif t.state == ST_DONE:
            sym = "<span foreground='%s'>✓</span>" % GREEN
        elif t.state == ST_ERR:
            sym = "<span foreground='%s'><b>!</b></span>" % AMBER
        elif t.state in (ST_MEAS, ST_WORK):
            sym = "<span foreground='%s'>◌</span>" % CYAN
        elif t.state == ST_READY:
            sym = "<span foreground='%s'>●</span>" % CYAN
        else:
            sym = "<span foreground='%s'>●</span>" % CORAL
        self._set(it, [1, 2, 3, 4], [t.selected, name if t.selected else "<span alpha='50%%'>%s</span>" % name,
                                          "<span foreground='%s' size='small'>%s</span>" % (color, esc(status)), sym])

    def _set(self, it, cols, vals):
        """Aggiorna una riga solo se è cambiata (migliaia di brani restano fluidi)."""
        path = self.store.get_string_from_iter(it)
        k = tuple(vals)
        if self._last.get(path) == k:
            return
        self._last[path] = k
        self.store.set(it, cols, vals)

    def _tick(self):
        if self.dirty or self.running or self.measure_pool is not None or any(t[0] and not t[1] for t in self.times.values()):
            self.dirty = False
            self.recalc_gains()
            self.update_rows()
            self.update_nav()
        return True

    # ------------------------------------------------------------------ selezione
    def on_toggle(self, renderer, path):
        if self.running:
            return
        rid = self.store[path][0]
        obj = self.rows[rid][0]
        if rid.startswith("a:"):
            val = not all(t.selected for t in obj.tracks)
            for t in obj.tracks:
                t.selected = val
        else:
            obj.selected = not obj.selected
        self.after_selection()

    def on_select_all(self, chk):
        if self.running:
            return
        for al in self.albums:
            for t in al.tracks:
                t.selected = chk.get_active()
        self.after_selection()

    def after_selection(self):
        self.refresh_names()
        if self.mode == "normalize":
            self.start_measure()

    def on_clear(self, *_):
        if self.running:
            return
        self.cancel_measure()
        self.albums = []
        self.store.clear()
        self._last.clear()
        self.rows.clear()
        self.finished = False
        self.refresh_names()
        self.phase.set_text("Pronto")

    def on_row_activated(self, tree, path, col):
        rid = self.store[path][0]
        if not rid.startswith("a:") or self.running:
            return
        al = self.rows[rid][0]
        dlg = Gtk.Dialog(title="Modifica album", transient_for=self, modal=True)
        dlg.add_buttons("Annulla", Gtk.ResponseType.CANCEL, "Applica", Gtk.ResponseType.OK)
        grid = Gtk.Grid(column_spacing=8, row_spacing=8, margin=12)
        entries = []
        for i, (lab, val) in enumerate((("Artista", al.artist), ("Album", al.title), ("Anno", al.year))):
            grid.attach(Gtk.Label(label=lab, xalign=0), 0, i, 1, 1)
            e = Gtk.Entry(text=val or "", width_chars=40)
            grid.attach(e, 1, i, 1, 1)
            entries.append(e)
        note = Gtk.Label(label="Cartella: " + al.folder, xalign=0, wrap=True)
        note.get_style_context().add_class("ms-muted")
        grid.attach(note, 0, 3, 2, 1)
        dlg.get_content_area().add(grid)
        dlg.show_all()
        if dlg.run() == Gtk.ResponseType.OK:
            al.artist, al.title, al.year = (e.get_text().strip() for e in entries)
            self.corrector.invalidate()
            self.refresh_names()
        dlg.destroy()

    # ------------------------------------------------------------------ opzioni
    def on_mode(self, *_):
        self.mode = "rename" if self.btn_mode_rename.get_active() else "normalize"
        self.stack.set_visible_child_name(self.mode)
        self.finished = False
        if self.mode == "normalize":
            if not audio.available():
                self.message("FFmpeg non è installato", "Per la normalizzazione serve FFmpeg:\nsudo apt install ffmpeg")
            self.start_measure()
        self.refresh_names()

    def on_option(self, *_):
        c = self.corrector
        c.split = self.switches["fix_split"].get_active()
        c.accents = self.switches["fix_accents"].get_active()
        c.library = self.switches["fix_similar"].get_active()
        c.clean = self.switches["fix_clean"].get_active()
        c.invalidate()
        self.rb_tree.set_sensitive(self.switches["organize"].get_active())
        self.rb_flat.set_sensitive(self.switches["organize"].get_active())
        self.refresh_names()

    def on_choose_dest(self, *_):
        d = self._pick_folder("Cartella dove creare Artista / Album", self.dest_root())
        if d:
            self.cfg["dest_root"] = d
            self._update_labels()
            self.update_preview()

    def on_choose_out(self, *_):
        d = self._pick_folder("Cartella dei master", self.out_dir)
        if d:
            self.out_dir = d
            self._update_labels()

    def _pick_folder(self, title, current):
        dlg = Gtk.FileChooserDialog(title=title, parent=self, action=Gtk.FileChooserAction.SELECT_FOLDER)
        dlg.add_buttons("Annulla", Gtk.ResponseType.CANCEL, "Scegli", Gtk.ResponseType.OK)
        if current and os.path.isdir(current):
            dlg.set_current_folder(current)
        res = dlg.get_filename() if dlg.run() == Gtk.ResponseType.OK else None
        dlg.destroy()
        return res

    def on_about(self, *_):
        d = Gtk.AboutDialog(transient_for=self, modal=True, program_name="MusicStudio Desktop", version=VERSION,
                            comments="Organizza e rinomina, correzione nomi e normalizzazione EBU R128.\nFFmpeg, mutagen, MusicBrainz.",
                            logo_icon_name="musicstudio")
        d.run()
        d.destroy()

    def message(self, title, text, kind=Gtk.MessageType.INFO):
        d = Gtk.MessageDialog(transient_for=self, modal=True, message_type=kind, buttons=Gtk.ButtonsType.OK, text=title)
        d.format_secondary_text(text)
        d.run()
        d.destroy()

    def confirm(self, title, text, ok="Conferma"):
        d = Gtk.MessageDialog(transient_for=self, modal=True, message_type=Gtk.MessageType.QUESTION, buttons=Gtk.ButtonsType.NONE, text=title)
        d.format_secondary_text(text)
        d.add_buttons("Annulla", Gtk.ResponseType.CANCEL, ok, Gtk.ResponseType.OK)
        r = d.run()
        d.destroy()
        return r == Gtk.ResponseType.OK

    # ------------------------------------------------------------------ revisione e confronto online
    def on_review(self, *_):
        c = self.corrector
        if not c.ready():
            return
        changes = c.changes_for(self.names_in_use())
        if not changes:
            self.message("Correzioni", "Nessun nome da correggere")
            return
        dlg = Gtk.Dialog(title="Correzioni (%d)" % len(changes), transient_for=self, modal=True)
        dlg.set_default_size(900, 560)
        dlg.add_buttons("Nessuna", 1, "Annulla", Gtk.ResponseType.CANCEL, "Applica", Gtk.ResponseType.OK)
        st = Gtk.ListStore(bool, str, str, str, str)
        for ch in changes:
            st.append([ch.id not in c.rejected, "%s • %s" % (KINDS[ch.kind], ch.source), ch.src, ch.dst, ch.id])
        tv = Gtk.TreeView(model=st)
        rt = Gtk.CellRendererToggle()
        def flip(r, p):
            st[p][0] = not st[p][0]
        rt.connect("toggled", flip)
        tv.append_column(Gtk.TreeViewColumn("", rt, active=0))
        for i, title in ((1, "Tipo"), (2, "Originale"), (3, "Corretto")):
            r = Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END)
            if i == 3:
                r.set_property("foreground", ORANGE)
            col = Gtk.TreeViewColumn(title, r, text=i)
            col.set_resizable(True)
            col.set_expand(i > 1)
            tv.append_column(col)
        sc = Gtk.ScrolledWindow(vexpand=True)
        sc.add(tv)
        dlg.get_content_area().pack_start(sc, True, True, 0)
        dlg.show_all()
        r = dlg.run()
        if r in (Gtk.ResponseType.OK, 1):
            for row in st:
                if r == 1 or not row[0]:
                    c.rejected.add(row[4])
                else:
                    c.rejected.discard(row[4])
            self.refresh_names()
        dlg.destroy()

    def on_compare_online(self, *_):
        if self.webfix_running:
            self.webfix_stop = True
            return
        if self.running:
            return
        c = self.corrector
        todo, every, seen = [], [], set()
        for al in self.albums:
            for t in al.tracks:
                if not t.selected or not t.guess_title:
                    continue
                artist = al.artist or t.guess_artist
                if (artist, t.guess_title) in seen:
                    continue
                seen.add((artist, t.guess_title))
                row = (artist, t.guess_title, c.correct(t.guess_title, TITLE))
                every.append(row)
                if c.suspicious(t.guess_title):
                    todo.append(row)
        todo = todo or every
        if not todo:
            return
        self.webfix_running, self.webfix_stop = True, False
        self.btn_online.set_label("INTERROMPI")

        def work():
            found = fails = n = 0
            end = None
            for artist, raw, cand in todo:
                if self.webfix_stop:
                    end = "Confronto interrotto"
                    break
                n += 1
                try:
                    s = web.similar_song(artist, raw, cand)
                    fails = 0
                    if s:
                        title = organize.safe_file_name(s.title)
                        if title and title != raw:
                            c.put_web(TITLE, raw, title)
                            found += 1
                        if artist and s.artist and s.artist != artist and key(s.artist) == key(artist):
                            c.put_web(ARTIST, artist, s.artist)
                except Exception:
                    fails += 1
                    if fails >= 2:
                        end = "Il web non risponde: restano le correzioni locali"
                        break
                GLib.idle_add(self.lbl_fix.set_text, "Confronto online: %d / %d • %d brani simili trovati" % (n, len(todo), found))
                time.sleep(1.1)  # MusicBrainz: una richiesta al secondo
            msg = (end + " • " if end else "Confronto online finito • ") + "%d nomi corretti dai brani simili" % found
            GLib.idle_add(self._compare_done, msg)
        threading.Thread(target=work, daemon=True).start()

    def _compare_done(self, msg):
        self.webfix_running = False
        self.btn_online.set_label("CONFRONTA ONLINE")
        self.refresh_names()
        self.phase.set_text(msg)

    # ------------------------------------------------------------------ misura LUFS (in parallelo)
    def start_measure(self):
        if self.mode != "normalize" or self.running or not audio.available():
            return
        todo = [t for al in self.albums for t in al.tracks if t.selected and math.isnan(t.lufs) and t.state != ST_ERR]
        if not todo or self.measure_pool is not None:
            return
        self.measure_gen += 1
        gen = self.measure_gen
        workers = max(1, min(4, (os.cpu_count() or 2) // 2))
        self.measure_pool = ThreadPoolExecutor(max_workers=workers)
        left = [len(todo)]
        lock = threading.Lock()

        def one(t):
            if gen != self.measure_gen:
                return
            t.state = ST_MEAS
            try:
                m = audio.measure(t.path, self.procs)
                t.lufs, t.true_peak, t.lra = m.lufs, m.true_peak, m.lra
                if m.duration_ms:
                    t.duration_ms = m.duration_ms
                t.state, t.status = ST_READY, "Pronto"
            except Exception as e:
                t.state, t.status = ST_ERR, "Non misurato: %s" % e
            with lock:
                left[0] -= 1
                last = left[0] == 0
            if last:
                GLib.idle_add(self._measure_done, gen)

        for t in todo:
            self.measure_pool.submit(one, t)

    def _measure_done(self, gen):
        if gen == self.measure_gen and self.measure_pool is not None:
            self.measure_pool.shutdown(wait=False)
            self.measure_pool = None
        self.dirty = True
        self.start_measure()  # brani selezionati nel frattempo

    def cancel_measure(self):
        self.measure_gen += 1
        if self.measure_pool is not None:
            self.measure_pool.shutdown(wait=False, cancel_futures=True) if sys.version_info >= (3, 9) else self.measure_pool.shutdown(wait=False)
            self.measure_pool = None
        for p in list(self.procs):
            try:
                p.kill()
            except Exception:
                pass
        for al in self.albums:
            for t in al.tracks:
                if t.state == ST_MEAS:
                    t.state = ST_WAIT

    def missing_measures(self):
        if self.mode != "normalize":
            return 0
        return sum(1 for al in self.albums for t in al.tracks if t.selected and math.isnan(t.lufs) and t.state != ST_ERR)

    def recalc_gains(self):
        if self.mode != "normalize":
            return
        target = self.spin_target.get_value()
        avgs = []
        for al in self.albums:
            avg = audio.album_average([(t.lufs, t.duration_ms) for t in al.tracks if t.selected])
            if avg is not None:
                avgs.append(avg)
            for t in al.tracks:
                ref = avg if (self.rb_album.get_active() and avg is not None) else (t.lufs if not math.isnan(t.lufs) else (avg if avg is not None else -20.0))
                t.gain = max(-12.0, min(18.0, target - ref))
        if not avgs:
            self.lbl_avg.set_text("Media album: -- LUFS")
        elif len(avgs) == 1:
            self.lbl_avg.set_text("Media album: %.1f LUFS" % avgs[0])
        else:
            self.lbl_avg.set_text("%d album: da %.1f a %.1f LUFS" % (len(avgs), min(avgs), max(avgs)))

    # ------------------------------------------------------------------ avvio, pausa, stop
    def update_nav(self):
        run = self.running
        self.btn_pause.set_visible(run)
        self.btn_stop.set_visible(run)
        ctx = self.btn_run.get_style_context()
        for cl in ("ms-red", "ms-cyan"):
            ctx.remove_class(cl)
        missing = self.missing_measures()
        organize_on = self.mode == "rename" and self.switches["organize"].get_active()
        if run:
            self.btn_run.set_label("■ ARRESTO IN CORSO…" if self.stopped.is_set() else "⏸ IN PAUSA" if self.paused.is_set() else "ELABORAZIONE IN CORSO…")
            self.btn_run.set_sensitive(False)
            self.btn_pause.set_image(Gtk.Image.new_from_icon_name(
                "media-playback-start-symbolic" if self.paused.is_set() else "media-playback-pause-symbolic", Gtk.IconSize.LARGE_TOOLBAR))
            self.btn_pause.set_tooltip_text("Riprendi" if self.paused.is_set() else "Pausa")
            self.btn_stop.set_sensitive(not self.stopped.is_set())
        else:
            if self.mode == "normalize":
                self.btn_run.set_label("ATTENDI MISURA (%d)" % missing if missing else "▶  ESPORTA I MASTER")
                ctx.add_class("ms-cyan")
            else:
                self.btn_run.set_label("▶  ORGANIZZA" if organize_on else "▶  AVVIA LA RINOMINA")
                ctx.add_class("ms-red" if organize_on else "ms-cyan")
            self.btn_run.set_sensitive(bool(self.albums) and not missing)
        self.btn_organize.set_sensitive(bool(self.albums) and not run)
        sel = [t for al in self.albums for t in al.tracks if t.selected]
        ok = sum(1 for t in sel if t.state == ST_DONE)
        err = sum(1 for t in sel if t.state == ST_ERR)
        self.counts.set_markup("<span foreground='%s'>● %d da fare</span>    <span foreground='%s'>✓ %d fatti</span>    <span foreground='%s'>! %d errori</span>"
                               % (CORAL, len(sel) - ok - err, GREEN, ok, AMBER, err))

    def on_pause(self, *_):
        if not self.running or self.stopped.is_set():
            return
        if self.paused.is_set():
            self.paused.clear()
            self.phase.set_text("▶ Ripresa…")
        else:
            self.paused.set()
            self.phase.set_text("⏸ In pausa: si ferma dopo il brano in corso")
        self.update_nav()

    def on_stop(self, *_):
        if not self.running or self.stopped.is_set():
            return
        if self.confirm("Fermare l'elaborazione?", "Il brano in corso viene completato, gli altri restano come sono. "
                        "Un album fermato a metà non viene spostato.", "Ferma"):
            self.stopped.set()
            self.paused.clear()
            self.phase.set_text("■ Arresto dopo il brano in corso…")
            self.update_nav()

    def checkpoint(self):
        while self.paused.is_set() and not self.stopped.is_set():
            time.sleep(0.25)
        return not self.stopped.is_set()

    def on_organize(self, *_):
        if self.running or not self.albums:
            return
        self.switches["organize"].set_active(True)
        self.btn_mode_rename.set_active(True)
        self.on_run()

    def on_run(self, *_):
        if self.running or not self.albums:
            return
        if self.finished:
            for al in self.albums:
                for t in al.tracks:
                    if t.state in (ST_DONE, ST_ERR, ST_WORK):
                        t.state = ST_READY if not math.isnan(t.lufs) else ST_WAIT
            self.finished = False
        self.compute_names()
        groups = [(al, [t for t in al.tracks if t.selected]) for al in self.albums]
        groups = [(al, l) for al, l in groups if l]
        if not groups:
            self.message("Nessun brano selezionato", "Seleziona almeno un brano.")
            return
        if self.mode == "rename":
            sw = self.switches
            if not (sw["rename"].get_active() or sw["tags"].get_active() or sw["organize"].get_active()):
                self.message("Niente da fare", "Attiva la rinomina, i tag o Organizza cartelle.")
                return
            what = [x for x, k in (("rinomina dei file", "rename"), ("tag", "tags"), ("cartelle Artista/Album", "organize")) if sw[k].get_active()]
            n = sum(len(l) for _, l in groups)
            if not self.confirm("Modificare %d brani in %d album?" % (n, len(groups)),
                                "Operazioni: %s.\nI file originali vengono modificati e spostati." % ", ".join(what),
                                "▶ ORGANIZZA" if sw["organize"].get_active() else "▶ Avvia"):
                return
        else:
            if self.missing_measures():
                return
            try:
                os.makedirs(self.out_dir, exist_ok=True)
            except OSError as e:
                self.message("Cartella dei master non disponibile", str(e), Gtk.MessageType.ERROR)
                return
        self._save_cfg()
        self.paused.clear()
        self.stopped.clear()
        self.running = True
        for _, l in groups:
            for t in l:
                t.state = ST_WAIT if self.mode == "rename" else ST_READY
        self.update_rows()
        self.update_nav()
        target = self._run_rename if self.mode == "rename" else self._run_normalize
        threading.Thread(target=target, args=(groups,), daemon=True).start()

    def _ui(self, phase=None, frac=None):
        def f():
            if phase is not None:
                self.phase.set_text(phase)
            if frac is not None:
                self.progress.set_fraction(frac)
            self.dirty = True
            return False
        GLib.idle_add(f)

    def _run_rename(self, groups):
        sw = {k: w.get_active() for k, w in self.switches.items()}
        tree = self.rb_tree.get_active()
        dest = self.dest_root()
        total = sum(len(l) for _, l in groups)
        done = ok = err = org_ok = org_fail = 0
        web_dead, web_fails = False, 0
        stopped = False
        for ai, (al, tracks) in enumerate(groups, 1):
            if not self.checkpoint():
                stopped = True
                break
            album, artist, year = self.album_names(al)
            label = "Album %d/%d • " % (ai, len(groups)) if len(groups) > 1 else ""
            if sw["web"] and not web_dead and album and (not artist or not year):
                self._ui(label + "Ultima fase: dati mancanti dal web…")
                try:
                    r = web.search_release(artist, album)
                    web_fails = 0
                    if r:
                        artist = artist or r[1]
                        year = year or r[2]
                    time.sleep(1.1)
                except Exception:
                    web_fails += 1
                    web_dead = web_fails >= 2
            complete = True
            for i, t in enumerate(tracks, 1):
                if not self.checkpoint():
                    stopped, complete = True, False
                    break
                t.state = ST_WORK
                self._ui(label + "Brano %d/%d: %s" % (i, len(tracks), t.name))
                try:
                    if sw["tags"]:
                        fields = {"title": t.tag_title, "artist": t.tag_artist, "album": album, "albumartist": artist,
                                  "date": year, "tracknumber": "%d/%d" % (i, len(tracks))}
                        over = {k for k, f in (("title", t.title_fixed), ("artist", t.artist_fixed)) if f}
                        if not organize.write_tags(t.path, fields, over):
                            raise RuntimeError("tag non scritti")
                    if sw["rename"] and t.proposed != t.name:
                        t.path = organize.rename_file(t.path, t.proposed)
                        t.name = os.path.basename(t.path)
                    t.state, t.status = ST_DONE, "Rinominato e taggato" if sw["rename"] and sw["tags"] else "Fatto"
                    ok += 1
                except Exception as e:
                    t.state, t.status = ST_ERR, "Errore: %s" % e
                    err += 1
                done += 1
                self._ui(frac=done / total)
            if sw["organize"] and complete and dest and self.checkpoint():
                self._ui(label + "Organizzazione della cartella…")
                try:
                    whole = all(t.selected for t in al.tracks)
                    new_folder, moved = organize.organize_album(al.folder, [t.path for t in tracks], dest, artist, album, year, tree, whole,
                                                                    self.root)
                    for t in tracks:
                        t.path = moved.get(t.path, t.path)
                        t.name = os.path.basename(t.path)
                    if whole:
                        al.folder = new_folder
                    org_ok += 1
                except Exception as e:
                    org_fail += 1
                    for t in tracks:
                        if t.state == ST_DONE:
                            t.status = "Fatto, cartella non spostata: %s" % e
            if stopped:
                break
        self._finish(groups, ok, err, stopped, extra=(
            ("\nCartelle: %d album %s%s" % (org_ok, "in Artista / Album" if tree else "come Artista - Album",
                                            " • %d non spostati" % org_fail if org_fail else "")) if sw["organize"] else "")
            + ("\nWeb non disponibile: usati i dati locali" if web_dead else ""))

    def _run_normalize(self, groups):
        fmt = self.format()
        ext = audio.FORMATS[fmt][1]
        target = self.spin_target.get_value()
        total = sum(len(l) for _, l in groups)
        done = ok = err = 0
        stopped = False
        report = io.StringIO()
        w = csv.writer(report, delimiter=";")
        w.writerow(["Album", "Traccia", "File_Originale", "Master", "LUFS_Iniziale", "Picco_dBTP", "Guadagno_dB", "Target_LUFS"])
        for ai, (al, tracks) in enumerate(groups, 1):
            if not self.checkpoint():
                stopped = True
                break
            album, artist, year = self.album_names(al)
            sub = organize.safe_dir("%s - %s" % (artist, album) if artist and album else album or al.name)
            folder = os.path.join(self.out_dir, sub)
            os.makedirs(folder, exist_ok=True)
            m3u = ["#EXTM3U"]
            label = "Album %d/%d • " % (ai, len(groups)) if len(groups) > 1 else ""
            for i, t in enumerate(tracks, 1):
                if not self.checkpoint():
                    stopped = True
                    break
                t.state = ST_WORK
                self._ui(label + "Brano %d/%d: %s" % (i, len(tracks), t.name))
                out = os.path.join(folder, os.path.splitext(t.proposed)[0] + ext)
                try:
                    tags = {"title": t.tag_title, "artist": t.tag_artist, "album": album, "album_artist": artist,
                            "date": year, "track": "%d/%d" % (i, len(tracks)),
                            "comment": "MusicStudio %s %.1f LUFS (%+.1f dB)" % (VERSION, target, t.gain)}
                    audio.render(t.path, out, t.gain, fmt, -1.0, tags, self.procs)
                    m3u.append("#EXTINF:%d,%s" % (round(t.duration_ms / 1000) if t.duration_ms else -1,
                                                   "%s - %s" % (t.tag_artist, t.tag_title) if t.tag_artist else t.tag_title))
                    m3u.append(os.path.basename(out))
                    w.writerow([sub, "%02d" % i, t.name, os.path.basename(out), "%.1f" % t.lufs, "%.1f" % t.true_peak, "%+.1f" % t.gain, "%.1f" % target])
                    t.state, t.status = ST_DONE, "Master OK (%+.1f dB)" % t.gain
                    ok += 1
                except Exception as e:
                    t.state, t.status = ST_ERR, "Errore: %s" % e
                    err += 1
                done += 1
                self._ui(frac=done / total)
            with open(os.path.join(folder, "playlist.m3u8"), "w", encoding="utf-8") as f:
                f.write("\n".join(m3u) + "\n")
            if stopped:
                break
        rep = os.path.join(self.out_dir, "MusicStudio report %s.csv" % time.strftime("%Y-%m-%d %H.%M"))
        try:
            with open(rep, "w", encoding="utf-8", newline="") as f:
                f.write(report.getvalue())
        except OSError:
            rep = None
        self._finish(groups, ok, err, stopped, extra="\nMaster in: %s" % self.out_dir + ("\nReport: %s" % os.path.basename(rep) if rep else ""))

    def _finish(self, groups, ok, err, stopped, extra=""):
        not_done = 0
        for _, l in groups:
            for t in l:
                if t.state in (ST_WAIT, ST_READY):
                    not_done += 1
                    t.status = "Fermato: non elaborato"

        def f():
            self.running = False
            self.finished = True
            self.paused.clear()
            n = sum(len(l) for _, l in groups)
            if stopped:
                title = "■ Fermato dall'utente"
            elif err:
                title = "Completato con %d errori" % err
            else:
                title = "✓ Musica organizzata" if self.mode == "rename" and self.switches["organize"].get_active() else "✓ Completato"
            self.phase.set_markup("<b><span foreground='%s'>%s</span></b>" % (GREEN if not err and not stopped else AMBER, esc(title)))
            self.progress.set_fraction(1.0 if not stopped else self.progress.get_fraction())
            text = "%d di %d brani in %d album%s%s" % (ok, n, len(groups), extra,
                                                       "\nFermato: %d brani non elaborati" % not_done if stopped else "")
            self.refresh_names()
            self.update_rows()
            self.update_nav()
            self.message(title, text)
            return False
        GLib.idle_add(f)

    def on_close(self, *_):
        if self.running and not self.confirm("Elaborazione in corso", "Chiudere comunque? Il brano in corso viene interrotto.", "Chiudi"):
            return True
        self.stopped.set()
        self.cancel_measure()
        self._save_cfg()
        return False


class App(Gtk.Application):
    def __init__(self, folder=None, shot=None):
        super().__init__(application_id="it.musicmatch.desktop")
        self.folder, self.shot = folder, shot

    def do_activate(self):
        settings = Gtk.Settings.get_default()
        settings.set_property("gtk-application-prefer-dark-theme", True)
        css = Gtk.CssProvider()
        css.load_from_path(os.path.join(HERE, "style.css"))
        Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        theme = Gtk.IconTheme.get_default()
        theme.append_search_path(os.path.join(HERE, "icone"))
        win = MainWindow(self, self.folder)
        if self.shot:
            def snap():
                w = win.get_window()
                pb = Gdk.pixbuf_get_from_window(w, 0, 0, w.get_width(), w.get_height())
                pb.savev(self.shot, "png", [], [])
                self.quit()
                return False
            GLib.timeout_add(int(os.environ.get("MS_SHOT_DELAY", "4000")), snap)


def main():
    args = sys.argv[1:]
    shot = None
    if "--screenshot" in args:
        i = args.index("--screenshot")
        shot = args[i + 1]
        del args[i:i + 2]
    folder = args[0] if args and os.path.isdir(args[0]) else None
    GLib.set_prgname("musicstudio")
    GLib.set_application_name("MusicStudio")
    app = App(folder, shot)
    return app.run([sys.argv[0]])
