"""Misura EBU R128 e master normalizzati con FFmpeg."""
import json
import math
import os
import re
import shutil
import subprocess
import threading

FFMPEG = shutil.which("ffmpeg") or "ffmpeg"
CACHE = os.path.join(os.path.expanduser("~/.cache/musicstudio"), "misure.json")
_lock = threading.Lock()
_cache = None

FORMATS = {
    "m4a": ("M4A AAC 256 kbps", ".m4a", ["-c:a", "aac", "-b:a", "256k"]),
    "mp3": ("MP3 320 kbps", ".mp3", ["-c:a", "libmp3lame", "-b:a", "320k", "-id3v2_version", "3"]),
    "flac": ("FLAC 24 bit", ".flac", ["-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24"]),
}


def available():
    return shutil.which("ffmpeg") is not None


def _stamp(path):
    st = os.stat(path)
    return "%s|%d|%d" % (path, st.st_size, int(st.st_mtime))


def _load_cache():
    global _cache
    if _cache is None:
        try:
            with open(CACHE, encoding="utf-8") as f:
                _cache = json.load(f)
        except Exception:
            _cache = {}
    return _cache


def _save_cache():
    try:
        os.makedirs(os.path.dirname(CACHE), exist_ok=True)
        tmp = CACHE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(_cache, f)
        os.replace(tmp, CACHE)
    except Exception:
        pass


class Measure:
    def __init__(self, lufs, lra, true_peak, duration_ms):
        self.lufs, self.lra, self.true_peak, self.duration_ms = lufs, lra, true_peak, duration_ms


def measure(path, procs=None):
    """Loudness integrata (LUFS), LRA e picco reale (dBTP) con il filtro ebur128 di FFmpeg. Usa la cache su disco."""
    try:
        k = _stamp(path)
    except OSError as e:
        raise RuntimeError("file non leggibile: %s" % e)
    with _lock:
        c = _load_cache().get(k)
    if c:
        return Measure(*c)
    cmd = [FFMPEG, "-nostdin", "-hide_banner", "-nostats", "-i", path, "-map", "0:a:0", "-vn",
           "-af", "ebur128=peak=true:framelog=quiet", "-f", "null", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, errors="replace")
    if procs is not None:
        procs.add(p)
    try:
        err = p.communicate()[1]
    finally:
        if procs is not None:
            procs.discard(p)
    if p.returncode != 0:
        raise RuntimeError(_last_error(err))
    summary = err[err.rfind("Summary:"):] if "Summary:" in err else err
    i = re.search(r"I:\s*(-?[\d.]+|-inf)\s*LUFS", summary)
    lra = re.search(r"LRA:\s*(-?[\d.]+)\s*LU\b", summary)
    tp = re.search(r"True peak:\s*Peak:\s*(-?[\d.]+|-inf)\s*dBFS", summary, re.S)
    dur = re.search(r"Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)", err)
    if not i:
        raise RuntimeError("misura non riuscita")
    lufs = -70.0 if i.group(1) == "-inf" else max(-70.0, float(i.group(1)))
    peak = -120.0 if not tp or tp.group(1) == "-inf" else float(tp.group(1))
    ms = int((int(dur.group(1)) * 3600 + int(dur.group(2)) * 60 + float(dur.group(3))) * 1000) if dur else 0
    res = (lufs, float(lra.group(1)) if lra else 0.0, peak, ms)
    with _lock:
        _load_cache()[k] = res
        _save_cache()
    return Measure(*res)


def _last_error(err):
    lines = [l for l in (err or "").splitlines() if l.strip()]
    return lines[-1][:200] if lines else "errore di FFmpeg"


def album_average(values):
    """Media energetica pesata sulla durata: [(lufs, durata_ms)]."""
    num = den = 0.0
    for lufs, ms in values:
        if lufs is None or math.isnan(lufs):
            continue
        w = ms if ms > 0 else 1.0
        num += w * 10 ** (lufs / 10)
        den += w
    return 10 * math.log10(num / den) if num > 0 else None


def render(src, dst, gain_db, fmt, ceiling_db=-1.0, tags=None, procs=None):
    """Master: guadagno + limitatore a look-ahead (tetto ceiling_db), nel formato scelto. Copia anche la copertina."""
    label, ext, codec = FORMATS[fmt]
    # margine sotto il tetto: l'AAC sfora di più dopo la codifica
    lim = 10 ** ((ceiling_db - (1.3 if fmt == "m4a" else 0.5)) / 20)
    af = "volume=%.2fdB,alimiter=limit=%.5f:attack=5:release=80:level=disabled" % (gain_db, max(0.0625, min(1.0, lim)))
    tmp = dst + ".part" + ext
    cmd = [FFMPEG, "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", src, "-map", "0:a:0"]
    keep_cover = fmt in ("mp3", "flac", "m4a")
    if keep_cover:
        cmd += ["-map", "0:v?", "-c:v", "copy", "-disposition:v", "attached_pic"]
    cmd += ["-af", af] + codec + ["-map_metadata", "0"]
    for k, v in (tags or {}).items():
        if v:
            cmd += ["-metadata", "%s=%s" % (k, v)]
    if fmt == "m4a":
        cmd += ["-movflags", "+faststart"]
    cmd.append(tmp)
    p = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, errors="replace")
    if procs is not None:
        procs.add(p)
    try:
        err = p.communicate()[1]
    finally:
        if procs is not None:
            procs.discard(p)
    if p.returncode != 0 and keep_cover:
        # alcune copertine non si possono copiare in quel formato: si riprova senza
        i = cmd.index("0:v?")
        del cmd[i - 1:i + 5]
        p = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, errors="replace")
        err = p.stderr
    if p.returncode != 0:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise RuntimeError(_last_error(err))
    os.replace(tmp, dst)
    return dst
