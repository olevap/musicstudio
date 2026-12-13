"""Correzione dei nomi (stesse regole dell'app Android, NameFixer.java).

- accenti con l'apostrofo: perche' -> perché, E' -> È
- accenti mancanti: perche -> perché, piu -> più
- parole attaccate: LucioBattisti -> Lucio Battisti, Laprimavolta -> La prima volta
- riferimenti superflui: [320 kbps], (Official Video), Remastered 2009, siti web...
"""
import math
import os
import re
import unicodedata

DATI = os.path.join(os.path.dirname(os.path.abspath(__file__)), "dati")

FUNC_IT = set(("il lo la gli le un una uno di del della dello dei degli delle al alla allo ai agli alle da dal dalla dai "
               "in nel nella nei con per su sul sulla tra fra che non mi ti si ci vi ne ma come se tu io lui lei noi voi "
               "mio mia tuo tua suo sua me te e o a i l d all dell nell sull dall coll quell quest").split())
FUNC_EN = set(("the an of and to in on at for with my your you me is it we be by from this that our his her a i no not all "
               "so do up out").split())
ELIDE = {"l", "d", "all", "dell", "nell", "sull", "dall", "coll", "quell", "quest"}
KEEP_APOS = {"po", "mo", "va", "da", "di", "fa", "sta", "be", "to", "ve", "ca", "pie", "fe"}
APOS = "'’`´"

L = r"[^\W\d_]"  # una lettera (Unicode)
APOS_ACCENT = re.compile(r"(?<!" + L + r")(" + L + r"*[aeiouAEIOU])[" + APOS + r"](?!" + L + r")")
LETTERS = re.compile(L + r"+")
WORD_DIGITS = re.compile(r"(?<=" + L + L + L + r")(?=\d{2,}(?!" + L + r"))")


def strip(s):
    return "".join(c for c in unicodedata.normalize("NFD", s) if not unicodedata.combining(c))


def match_case(model, a):
    if len(model) > 1 and model == model.upper() and model != model.lower():
        return a.upper()
    if model[:1].isupper():
        return a[:1].upper() + a[1:]
    return a


def camel_split(s):
    out = []
    word_start = 0
    for i, c in enumerate(s):
        if not c.isalpha():
            word_start = i + 1
        if (i > 0 and c.isupper() and s[i - 1].islower() and i + 1 < len(s) and s[i + 1].islower()):
            left = s[word_start:i]
            if len(left) >= 2 and left not in ("Mc", "Mac"):
                out.append(" ")
                word_start = i
        out.append(c)
    return "".join(out)


# ---------------------------------------------------------------- riferimenti superflui
JUNK_WORDS = (r"\d{2,4}\s*k(?:bps|bit/s|bit)?\b|kbps|vbr|cbr|v0|v2|mp3|flac|wav|m4a|aac|ogg|alac|ape|wma|lossless|hi-?res|"
              r"(?:16|24|32)\s*-?\s*bits?|\d{2,3}(?:[.,]\d)?\s*khz|cd\s*-?\s*rip|vinyl\s*-?\s*rip|web\s*-?\s*(?:dl|rip)|\brip\b|torrent|"
              r"www\.|https?://|\.(?:com|net|org|it|info|ru|to)\b|official|ufficiale|video\s*clip|videoclip|music\s*video|\bvideo\b|"
              r"\baudio\b|lyrics?|testo|visuali[sz]er|\bhd\b|\bhq\b|\b[48]k\b|1080p|720p|full\s*album|album\s*completo|"
              r"remaster(?:ed)?|rimasterizzat\w*|free\s*download|download|uploaded|ripped|\bby\s+\w+\s*$|vevo|topic|explicit")
JUNK_GROUP = re.compile(r"\s*[\(\[\{][^\)\]\}]*?(?:" + JUNK_WORDS + r")[^\)\]\}]*[\)\]\}]", re.I)
JUNK_TAIL = re.compile(r"\s*[-_|~]+\s*(?:(?:19|20)\d{2}\s*)?(?:" + JUNK_WORDS + r")(?:[^-|]*)$", re.I)
JUNK_END = re.compile(r"(?:\s+(?:\d{2,4}\s*kbps|\d{3}k|mp3|flac|wav|m4a|aac|ogg|alac|lossless|hi-?res|24\s*bit|16\s*bit|cd\s*rip|web|hq|hd))+\s*$", re.I)
URLS = re.compile(r"(?:https?://|www\.)\S+|\S+\.(?:com|net|org|info|ru|to)\b|@\w+", re.I)
EMPTY_GROUP = re.compile(r"\s*[\(\[\{]\s*[\)\]\}]")
SPACES = re.compile(r"[_\s]+")
EDGES = re.compile(r"^[\s\-–|~.,;:]+|[\s\-–|~,;:]+$")


def clean_refs(s):
    """Toglie bitrate, formati, qualità, siti, "Official Video", "Remastered"... Tiene anno, edizioni e CD1."""
    if s is None:
        return ""
    out = s
    for _ in range(3):
        before = out
        out = JUNK_GROUP.sub("", out)
        out = URLS.sub(" ", out)
        out = JUNK_TAIL.sub("", out)
        out = JUNK_END.sub("", out)
        out = EMPTY_GROUP.sub("", out)
        out = SPACES.sub(" ", out).strip()
        out = EDGES.sub("", out)
        if out == before:
            break
    return out if out else s.strip()


class NameFixer:
    def __init__(self, folder=DATI):
        self.it = self._ranks(os.path.join(folder, "parole_it.txt"))
        self.en = self._ranks(os.path.join(folder, "parole_en.txt"))
        self.accents = {}
        with open(os.path.join(folder, "accenti.txt"), encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split(" ", 1)
                if len(p) == 2:
                    self.accents[p[0]] = p[1].strip()

    @staticmethod
    def _ranks(path):
        m = {}
        with open(path, encoding="utf-8") as f:
            r = 0
            for line in f:
                w = line.strip()
                if w and w not in m:
                    r += 1
                    m[w] = r
        return m

    def known(self, word):
        k = strip(word.lower())
        return k in self.it or k in self.en

    def fix(self, s, split=True, accents=True, proper_name=False):
        if not s:
            return s or ""
        out = s
        if accents:
            out = self._apostrophe_accents(out)
        if split:
            out = camel_split(out)
            out = WORD_DIGITS.sub(" ", out)
            if not proper_name:
                out = self._glued_split(out)
        if accents:
            out = self._missing_accents(out)
        return out

    # ---------------------------------------------------------------- accenti
    def _apostrophe_accents(self, s):
        def rep(m):
            w = m.group(1)
            low = w.lower()
            if low in KEEP_APOS:
                return m.group(0)
            return match_case(w, self._accented_form(low))
        return APOS_ACCENT.sub(rep, s)

    def _accented_form(self, low):
        a = self.accents.get(low)
        if a:
            return a
        last, head = low[-1], low[:-1]
        acc = {"a": "à", "i": "ì", "o": "ò", "u": "ù"}.get(last)
        if acc is None:
            acc = "é" if (low.endswith("che") or low in ("ne", "se") or (low.endswith("tre") and len(low) > 3)) else "è"
        return head + acc

    def _missing_accents(self, s):
        def rep(m):
            w = m.group(0)
            low = w.lower()
            if low != strip(low):
                return w
            a = self.accents.get(low)
            followed = m.end() < len(s) and s[m.end()] in APOS
            return match_case(w, a) if a and not followed else w
        return LETTERS.sub(rep, s)

    # ---------------------------------------------------------------- parole attaccate
    def _glued_split(self, s):
        def rep(m):
            w = m.group(0)
            if m.end() < len(s) and s[m.end()] in APOS:
                return w
            r = self.split_word(w)
            return w if r is None else r
        return LETTERS.sub(rep, s)

    def split_word(self, w):
        if len(w) < 7:
            return None
        key = strip(w.lower())
        if len(key) != len(w) or key in self.it or key in self.en:
            return None
        best, best_it, best_cost = None, False, 0.0
        for lang in (0, 1):
            d = self.it if lang == 0 else self.en
            func = FUNC_IT if lang == 0 else FUNC_EN
            p = self._segment(key, d, func, lang == 0)
            if not p or len(p) < 2 or len(p[-1]) < 2:
                continue
            has_func = any(x in func for x in p)
            all_common = all(d.get(x) is not None and d[x] <= 3000 for x in p)
            if not has_func and not all_common:
                continue
            if lang == 0 and not self._elision_ok(p):
                continue
            cost = sum(math.log((d.get(x) or 50) + 1) for x in p)
            if best is None or len(p) < len(best) or (len(p) == len(best) and cost < best_cost):
                best, best_it, best_cost = p, lang == 0, cost
        if best is None:
            return None
        out = []
        pos = 0
        upper = len(w) > 1 and w == w.upper()
        for i, part in enumerate(best):
            piece = w[pos:pos + len(part)]
            pos += len(part)
            if not upper:
                piece = (piece[:1].upper() + piece[1:].lower()) if i == 0 and w[0].isupper() else piece.lower()
            if not best_it and piece.lower() == "i":
                piece = "I"
            out.append(piece)
            if i < len(best) - 1:
                out.append("'" if best_it and part in ELIDE else " ")
        return "".join(out)

    @staticmethod
    def _elision_ok(p):
        for i, x in enumerate(p):
            if x not in ELIDE:
                continue
            needs_vowel = x in ("l", "d")
            next_vowel = i + 1 < len(p) and p[i + 1][0] in "aeiouh"
            if needs_vowel and not next_vowel:
                return False
            if not needs_vowel and not next_vowel and x not in ("all", "quest", "quell"):
                return False
        return True

    @staticmethod
    def _segment(t, d, func, italian):
        n = len(t)
        inf = float("inf")
        best = [inf] * (n + 1)
        back = [0] * (n + 1)
        best[0] = 0.0
        for j in range(1, n + 1):
            for i in range(max(0, j - 18), j):
                if best[i] == inf:
                    continue
                w = t[i:j]
                f = w in func
                r = d.get(w)
                if r is None and not (f and italian and w in ELIDE):
                    continue
                if len(w) < 2 and not f:
                    continue
                if not f and (len(w) < 3 or r > 8000):
                    continue
                c = best[i] + math.log((50 if r is None else r) + 1) + 3
                if c < best[j]:
                    best[j] = c
                    back[j] = i
        if best[n] == inf:
            return None
        out = []
        j = n
        while j > 0:
            out.insert(0, t[back[j]:j])
            j = back[j]
        return out


def key(s):
    """Chiave di confronto: minuscole, senza accenti, spazi e punteggiatura (come SmartText.key)."""
    s = strip(unicodedata.normalize("NFKD", s or "").lower())
    return "".join(c for c in s if c.isalnum())


def similarity(a, b):
    """Somiglianza 0..1 (Damerau-Levenshtein sulle chiavi), come SmartText.similarity."""
    a, b = key(a), key(b)
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    p = list(range(len(b) + 1))
    r = p[:]
    for i in range(1, len(a) + 1):
        q = [i] + [0] * len(b)
        for j in range(1, len(b) + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            q[j] = min(q[j - 1] + 1, p[j] + 1, p[j - 1] + cost)
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                q[j] = min(q[j], r[j - 2] + 1)
        r, p = p, q
    return 1.0 - p[len(b)] / max(len(a), len(b))
