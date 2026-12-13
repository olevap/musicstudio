"""Correzione dei nomi per il lavoro a lotti (come NameCorrector.java):
online (se eseguito) > brano simile della collezione > dizionario, con pulizia dei riferimenti superflui."""
import threading

from .namefix import NameFixer, clean_refs, key

TITLE, ARTIST, ALBUM = 0, 1, 2
KINDS = ("Titolo", "Artista", "Album")
SRC_DICT, SRC_LIB, SRC_WEB, SRC_CLEAN = "dizionario", "libreria", "online", "pulizia"


class Change:
    def __init__(self, kind, src, dst, source):
        self.kind, self.src, self.dst, self.source = kind, src, dst, source

    @property
    def id(self):
        return "%d|%s" % (self.kind, self.src)


def quality(v):
    q = 0
    lower = upper = False
    for ch in v:
        if ch == " ":
            q += 2
        elif ch in "'’":
            q += 2
        elif ch == "_":
            q -= 4
        elif ch in "àèéìòóùÀÈÉÌÒÓÙ":
            q += 3
        lower |= ch.islower()
        upper |= ch.isupper()
    if lower and upper:
        q += 2
    if upper and not lower and len(v) > 3:
        q -= 3
    return q


class Corrector:
    def __init__(self):
        self.split = self.accents = self.library = self.clean = True
        self.fixer = None
        self.index = [{}, {}, {}]
        self.indexed_full = False
        self.web = {}
        self.rejected = set()
        self.cache = {}
        self.lock = threading.Lock()

    def load(self):
        self.fixer = NameFixer()

    def ready(self):
        return self.fixer is not None

    def index_collection(self, albums):
        """Indice dei nomi scritti meglio, da tag e nomi della collezione caricata, più le forme
        corrette col dizionario ("LUCIOBATTISTI" trova "Lucio Battisti" da "LucioBattisti" di un altro album)."""
        values = [set(), set(), set()]
        for al in albums:
            values[ALBUM].add(al.title)
            values[ARTIST].add(al.artist)
            for t in al.tracks:
                values[TITLE].add(t.tags.get("title", ""))
                values[TITLE].add(t.guess_title)
                values[ARTIST].add(t.tags.get("artist", ""))
                values[ARTIST].add(t.guess_artist)
                values[ALBUM].add(t.tags.get("album", ""))
        idx = [{}, {}, {}]
        for kind in (TITLE, ARTIST, ALBUM):
            for v in values[kind]:
                self._add(idx, kind, v)
                if self.fixer is not None and v:
                    self._add(idx, kind, self.fixer.fix(clean_refs(v), True, True, kind == ARTIST), True)
        with self.lock:
            self.index = idx
            self.indexed_full = self.fixer is not None
            self.cache.clear()

    @staticmethod
    def _add(idx, kind, v, from_dict=False):
        """Tiene per ogni chiave la forma scritta meglio; from_dict = forma ottenuta col dizionario."""
        v = (v or "").strip()
        if not v:
            return
        k = key(v)
        if len(k) < 4:
            return
        old = idx[kind].get(k)
        if old is None or quality(v) > quality(old[0]):
            idx[kind][k] = (v, from_dict)

    def invalidate(self):
        with self.lock:
            self.cache.clear()

    def change(self, s, kind):
        if not s or not s.strip():
            return None
        ck = (kind, s)
        with self.lock:
            if ck in self.cache:
                return self.cache[ck]
        c = self._compute(s, kind)
        with self.lock:
            self.cache[ck] = c
        return c

    def correct(self, s, kind):
        c = self.change(s, kind)
        return s if c is None or c.id in self.rejected else c.dst

    def _compute(self, s, kind):
        w = self.web.get((kind, s))
        if w and w != s:
            return Change(kind, s, w, SRC_WEB)
        base = clean_refs(s) if self.clean else s
        c = self._correct_only(base, kind)
        if c is None:
            return None if base == s else Change(kind, s, base, SRC_CLEAN)
        return Change(kind, s, c.dst, c.source if base == s else SRC_CLEAN + " + " + c.source)

    def _correct_only(self, s, kind):
        if self.library:
            k = key(s)
            hit = self.index[kind].get(k) if len(k) >= 4 else None
            if hit and hit[0] != s and quality(hit[0]) > quality(s):
                return Change(kind, s, hit[0], SRC_DICT if hit[1] else SRC_LIB)
        f = self.fixer
        if f is not None and (self.split or self.accents):
            fixed = f.fix(s, self.split, self.accents, kind == ARTIST)
            if fixed != s:
                return Change(kind, s, fixed, SRC_DICT)
        return None

    def put_web(self, kind, src, dst):
        with self.lock:
            self.web[(kind, src)] = dst
            self.cache.pop((kind, src), None)

    def suspicious(self, s):
        t = (s or "").strip()
        if len(t) < 4:
            return False
        if "_" in t or (" " not in t and len(t) >= 8) or t == t.lower() or t == t.upper():
            return True
        c = self.change(t, TITLE)
        return c is not None and SRC_DICT in c.source

    def changes_for(self, names):
        out = {}
        for kind, s in names:
            c = self.change(s, kind)
            if c is not None:
                out[c.id] = c
        return list(out.values())
