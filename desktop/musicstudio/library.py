"""Lettura della musica: cartelle, tag, album (come la versione Android)."""
import math
import os
import re
import unicodedata

try:
    import mutagen
except ImportError:  # il pacchetto .deb lo installa; senza, si usano solo i nomi dei file
    mutagen = None

AUDIO_EXT = {".mp3", ".flac", ".m4a", ".mp4", ".aac", ".ogg", ".oga", ".opus", ".wav", ".wma", ".ape", ".wv",
             ".aiff", ".aif", ".dsf", ".dff", ".mpc", ".tta", ".alac"}

# ---------------------------------------------------------------- pulizia di base (AggressiveRenamer)
JUNK_BRACKETS = re.compile(r"\s*[\(\[\{][^\)\]\}]*?(official|video|audio|lyric|lyrics|visualizer|hd|4k|8k|hq|320\s*kbps|256\s*kbps|"
                           r"192\s*kbps|128\s*kbps|mp3|flac|wav|m4a|free\s*download|rip|www\.|https?://|topic|vevo)[^\)\]\}]*[\)\]\}]", re.I)
TRAILING_JUNK = re.compile(r"\s*[-_|]+\s*(official\s*(video|audio)|lyrics?|hd|4k|320kbps|128kbps|topic|vevo).*$", re.I)
URL_PATTERN = re.compile(r"(https?://|www\.)\S+", re.I)
MULTI_SPACE = re.compile(r"[_\s]+")
ILLEGAL = re.compile(r'[\\/:*?"<>|]')
LEADING_TRACK_NUM = re.compile(r"^(?:\d{1,3}\s*[._-]+\s*|0\d\s+)")
EDGE_PUNCT = re.compile(r"^[\-.\s]+|[\-.\s]+$")
HYPHEN_SPACING = re.compile(r"\s*-\s*")


def _camel(w):
    return any(w[i].isupper() and w[i - 1].islower() for i in range(1, len(w)))


def title_case(s):
    out = []
    for w in s.split(" "):
        if not w:
            continue
        if w == "-":
            out.append("-")
        elif len(w) <= 3 and w == w.upper():
            out.append(w)
        elif _camel(w):
            out.append(w[:1].upper() + w[1:])
        else:
            out.append(w[:1].upper() + w[1:].lower())
    return " ".join(out)


def sanitize(raw, force_title_case=True):
    if raw is None:
        return ""
    s = URL_PATTERN.sub("", raw)
    s = JUNK_BRACKETS.sub("", s)
    s = TRAILING_JUNK.sub("", s)
    s = ILLEGAL.sub(" ", s)
    s = unicodedata.normalize("NFC", s)
    s = MULTI_SPACE.sub(" ", s).strip()
    s = LEADING_TRACK_NUM.sub("", s)
    s = EDGE_PUNCT.sub("", s)
    s = HYPHEN_SPACING.sub(" - ", s)
    if force_title_case and s:
        s = title_case(s)
    return s


def safe_file_name(raw):
    s = ILLEGAL.sub(" ", raw or "")
    s = "".join(c for c in s if unicodedata.category(c) != "Cc")
    s = MULTI_SPACE.sub(" ", s).strip()
    s = re.sub(r"^[.\s]+|[.\s]+$", "", s)
    return s[:150].strip()


# cartelle generiche che non sono un artista
GENERIC = {"download", "downloads", "scaricati", "musica", "music", "mp3", "flac", "album", "albums", "varie", "various",
           "variousartists", "artistivari", "compilation", "compilations", "nuovacartella", "newfolder", "audio", "brani",
           "canzoni", "cd", "torrent", "desktop", "documenti", "documents", "home", "media", "sdcard"}


def key_of(s):
    s = unicodedata.normalize("NFKD", s or "").lower()
    return "".join(c for c in s if c.isalnum())


# ---------------------------------------------------------------- modello
ST_WAIT, ST_MEAS, ST_READY, ST_WORK, ST_DONE, ST_ERR = range(6)


class Track:
    def __init__(self, path):
        self.path = path
        self.name = os.path.basename(path)
        self.ext = os.path.splitext(self.name)[1].lower() or ".mp3"
        self.selected = True
        self.state = ST_WAIT
        self.status = "Da fare"
        self.lufs = math.nan
        self.true_peak = math.nan
        self.lra = math.nan
        self.gain = 0.0
        self.duration_ms = 0
        self.tags = {}
        self.track_no = 0
        self.proposed = self.name
        self.tag_title = ""
        self.tag_artist = ""
        self.title_fixed = self.artist_fixed = False
        self.track_number = 0
        base = os.path.splitext(self.name)[0]
        cleaned = sanitize(base, False)
        parts = re.split(r"\s*-\s*", cleaned, maxsplit=1)
        if len(parts) == 2:
            self.guess_artist, self.guess_title = sanitize(parts[0]), sanitize(parts[1])
        else:
            self.guess_artist, self.guess_title = "", sanitize(cleaned)

    def use_tags(self):
        t = self.tags
        base = os.path.splitext(self.name)[0]
        title, artist = t.get("title", ""), t.get("artist", "")
        if title.strip() and title.strip().lower() != base.strip().lower():
            self.guess_title = sanitize(title)
            if artist.strip():
                self.guess_artist = sanitize(artist)


class Album:
    def __init__(self, folder, root):
        self.folder = folder
        self.key = folder
        self.name = os.path.basename(folder) or folder
        parent = os.path.dirname(folder)
        # la cartella scelta non fa da artista; quelle sotto sì ("Artista/Album")
        n = os.path.normpath
        self.parent = "" if n(folder) == n(root) or n(parent) == n(root) else os.path.basename(parent)
        self.tracks = []
        self.title = self.artist = self.year = ""
        self.display = self.name

    def describe(self):
        """Titolo, artista e anno dal nome della cartella (e dalla cartella sopra), poi dai tag."""
        clean = sanitize(self.name)
        p = re.split(r"\s+-\s+", clean, maxsplit=1)
        title, artist, year = clean, "", ""
        if len(p) == 2:
            if re.fullmatch(r"(19|20)\d{2}", p[0]):
                year, title = p[0], p[1]
            else:
                artist, title = p[0], p[1]
        m = re.search(r"[\(\[]((19|20)\d{2})[\)\]]", title)
        if not year and m:
            year = m.group(1)
        if not artist and self.parent and key_of(self.parent) not in GENERIC:
            artist = sanitize(self.parent)
        tags = [t.tags for t in self.tracks]
        album_tag = _most_common([t.get("album", "") for t in tags])
        aa_tag = _most_common([t.get("albumartist", "") for t in tags]) or _most_common([t.get("artist", "") for t in tags], 0.6)
        year_tag = _most_common([t.get("date", "")[:4] for t in tags])
        # i tag dell'album hanno la precedenza sui nomi delle cartelle
        if album_tag:
            title = sanitize(album_tag)
        if aa_tag:
            artist = sanitize(aa_tag)
        if not year and year_tag and re.fullmatch(r"(19|20)\d{2}", year_tag):
            year = year_tag
        if year:  # l'anno va nel nome della cartella una sola volta: "Album (1970)"
            title = re.sub(r"\s*[\(\[]%s[\)\]]" % year, "", title).strip() or title
        self.title, self.artist, self.year = title, artist, year
        self.display = (self.parent + " › " if self.parent else "") + self.name


def _most_common(values, share=0.5):
    vals = [v.strip() for v in values if v and v.strip()]
    if not vals:
        return ""
    count = {}
    for v in vals:
        count[v] = count.get(v, 0) + 1
    best = max(count, key=count.get)
    return best if count[best] >= share * len(values) else ""


def read_tags(path):
    out = {}
    dur = 0
    if mutagen is None:
        return out, dur
    try:
        f = mutagen.File(path, easy=True)
        if f is None:
            return out, dur
        if f.info is not None and getattr(f.info, "length", 0):
            dur = int(f.info.length * 1000)
        for k in ("title", "artist", "album", "albumartist", "date", "tracknumber"):
            v = f.get(k) if f.tags is not None else None
            if v:
                out[k] = str(v[0]).strip()
    except Exception:
        pass
    return out, dur


def scan(root, progress=None, stop=None):
    """Album = cartelle con brani audio, sotto root (anche root stessa)."""
    albums = []
    files = []
    for d, dirs, names in os.walk(root):
        dirs.sort(key=str.lower)
        aud = sorted([n for n in names if os.path.splitext(n)[1].lower() in AUDIO_EXT and not n.startswith(".")], key=str.lower)
        if aud:
            files.append((d, aud))
    total = sum(len(a) for _, a in files)
    done = 0
    for d, aud in files:
        if stop and stop():
            break
        al = Album(d, root)
        for n in aud:
            t = Track(os.path.join(d, n))
            t.tags, t.duration_ms = read_tags(t.path)
            tn = t.tags.get("tracknumber", "")
            m = re.match(r"\d+", tn)
            t.track_no = int(m.group()) if m else 0
            t.use_tags()
            al.tracks.append(t)
            done += 1
            if progress and done % 20 == 0:
                progress(done, total)
        al.tracks.sort(key=lambda x: (x.track_no or 9999, x.name.lower()))
        al.describe()
        albums.append(al)
    if progress:
        progress(done, total)
    albums.sort(key=lambda a: a.display.lower())
    return albums
