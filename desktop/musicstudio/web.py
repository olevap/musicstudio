"""MusicBrainz: solo come ultima fase, con tempi massimi; se non risponde restano i dati locali."""
import json
import re
import socket
import urllib.parse
import urllib.request

from .namefix import key, similarity

UA = "MusicStudioDesktop/2.10 (https://github.com/olevap/musicstudio)"
PUNCT = re.compile(r"[^\w\s']", re.U)


def _get(url, timeout=6):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))


def online(timeout=3):
    try:
        socket.create_connection(("musicbrainz.org", 443), timeout=timeout).close()
        return True
    except OSError:
        return False


class SimilarSong:
    def __init__(self, title, artist, sim):
        self.title, self.artist, self.similarity = title, artist, sim


def similar_song(artist, original, candidate):
    """Brano più somigliante su MusicBrainz (titolo originale o già corretto); None se non c'è un brano sicuro."""
    words = PUNCT.sub(" ", candidate or original).lower().strip()
    if not words:
        return None
    a = (artist or "").replace('"', "").strip()
    aq = PUNCT.sub(" ", a).strip()
    q = "recording:(%s)" % words + (" AND artist:(%s)" % aq if aq else "")
    data = _get("https://musicbrainz.org/ws/2/recording/?query=%s&fmt=json&limit=8" % urllib.parse.quote(q))
    best = None
    for r in data.get("recordings", []):
        title = (r.get("title") or "").strip()
        ac = r.get("artist-credit") or []
        who = ac[0].get("name", "") if ac else ""
        sim = max(similarity(title, original), similarity(title, candidate) if candidate else 0)
        if a:
            if similarity(who, a) < 0.6 and key(a) not in key(who) and key(who) not in key(a):
                continue
        elif sim < 0.95:
            continue
        if sim >= 0.85 and (best is None or sim > best.similarity):
            best = SimilarSong(title, who, sim)
    return best


def search_release(artist, album):
    """Album su MusicBrainz: (titolo, artista, anno) o None."""
    if not album:
        return None
    q = 'release:"%s"' % album.replace('"', "") + (' AND artist:"%s"' % artist.replace('"', "") if artist else "")
    data = _get("https://musicbrainz.org/ws/2/release/?query=%s&fmt=json&limit=1" % urllib.parse.quote(q))
    rel = data.get("releases") or []
    if not rel or rel[0].get("score", 0) < 85:
        return None
    r = rel[0]
    ac = r.get("artist-credit") or []
    date = r.get("date") or ""
    year = date[:4] if re.match(r"\d{4}", date) else ""
    return r.get("title", ""), ac[0].get("name", "") if ac else "", year
