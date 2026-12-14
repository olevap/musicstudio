"""Tag, rinomina dei file e cartelle Artista/Album."""
import os
import re
import shutil

from .library import AUDIO_EXT, safe_file_name

try:
    import mutagen
except ImportError:
    mutagen = None

EXTRA_EXT = {".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".cue", ".log", ".nfo", ".m3u", ".m3u8", ".txt", ".pdf", ".sfv", ".md5"}


def write_tags(path, fields, overwrite=()):
    """Scrive i campi (title, artist, album, albumartist, date, tracknumber). Quelli in overwrite si scrivono anche
    se il file ne ha già uno; gli altri solo se mancano. True se riuscito."""
    if mutagen is None:
        return False
    try:
        f = mutagen.File(path, easy=True)
        if f is None:
            return False
        if f.tags is None:
            f.add_tags()
        for k, v in fields.items():
            if not v:
                continue
            try:
                have = f.get(k)
            except Exception:
                have = None
            if k in overwrite or not have or k in ("album", "albumartist", "tracknumber"):
                try:
                    f[k] = [v]
                except Exception:
                    pass
        f.save()
        return True
    except Exception:
        return False


def unique_path(path):
    if not os.path.exists(path):
        return path
    base, ext = os.path.splitext(path)
    for i in range(2, 100):
        p = "%s (%d)%s" % (base, i, ext)
        if not os.path.exists(p):
            return p
    return path


def rename_file(path, new_name):
    new_name = safe_file_name(os.path.splitext(new_name)[0]) + os.path.splitext(new_name)[1]
    target = os.path.join(os.path.dirname(path), new_name)
    if os.path.normcase(target) == os.path.normcase(path):
        return path
    if path.lower() == target.lower() and path != target:
        tmp = path + ".rinomina"
        os.rename(path, tmp)
        os.rename(tmp, target)
        return target
    target = unique_path(target)
    os.rename(path, target)
    return target


def safe_dir(s):
    d = re.sub(r"[.\s]+$", "", safe_file_name(s or "")).strip()
    return d or "Senza titolo"


def album_dir(album, year):
    a = safe_dir(album)
    if year and re.fullmatch(r"(19|20)\d{2}", year) and year not in a:
        a += " (%s)" % year
    return a


def target_rel(artist, album, year, tree):
    ar = safe_dir(artist or "Artisti vari")
    return os.path.join(ar, album_dir(album, year)) if tree else safe_dir("%s - %s" % (ar, album_dir(album, year)))


def main_artist(artists):
    """Artista prevalente (almeno il 60% dei brani), altrimenti "Artisti vari"."""
    from .namefix import key
    count, form = {}, {}
    for a in artists:
        if not a or not a.strip():
            continue
        k = key(a)
        count[k] = count.get(k, 0) + 1
        form.setdefault(k, a.strip())
    if not count:
        return ""
    best = max(count, key=count.get)
    return form[best] if count[best] * 10 >= len(artists) * 6 else "Artisti vari"


def _has_audio_subdirs(folder):
    for d, _, names in os.walk(folder):
        if d == folder:
            continue
        if any(os.path.splitext(n)[1].lower() in AUDIO_EXT for n in names):
            return True
    return False


def organize_album(folder, files, root, artist, album, year, tree, whole_album, scan_root=None):
    """Sposta l'album in root/Artista/Album (Anno) (o root/Artista - Album (Anno)).
    Se è la cartella intera dell'album si sposta con copertine e file extra. Restituisce (nuova cartella, {vecchio: nuovo})."""
    target = os.path.join(root, target_rel(artist, album, year, tree))
    moved = {}
    if os.path.normcase(os.path.abspath(target)) == os.path.normcase(os.path.abspath(folder)):
        return target, {f: f for f in files}
    can_move_folder = whole_album and not _has_audio_subdirs(folder) and os.path.normpath(folder) != os.path.normpath(root) \
        and not os.path.abspath(target).startswith(os.path.abspath(folder) + os.sep)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    if can_move_folder and not os.path.exists(target):
        shutil.move(folder, target)
        for f in files:
            moved[f] = os.path.join(target, os.path.relpath(f, folder))
    else:
        os.makedirs(target, exist_ok=True)
        for f in files:
            dst = unique_path(os.path.join(target, os.path.basename(f)))
            shutil.move(f, dst)
            moved[f] = dst
        if whole_album:
            # copertine e file extra dell'album vanno con i brani
            for n in os.listdir(folder):
                p = os.path.join(folder, n)
                if os.path.isfile(p) and os.path.splitext(n)[1].lower() in EXTRA_EXT:
                    dst = os.path.join(target, n)
                    if not os.path.exists(dst):
                        shutil.move(p, dst)
    # le cartelle rimaste vuote si tolgono fino alla cartella aperta (anche se la destinazione è altrove)
    remove_empty_up(folder, scan_root or root)
    return target, moved


def remove_empty_up(folder, root):
    """Elimina le cartelle rimaste vuote risalendo fino a root (esclusa)."""
    root = os.path.abspath(root)
    d = os.path.abspath(folder)
    if not os.path.isdir(d):  # la cartella è stata spostata: si parte da quella sopra
        d = os.path.dirname(d)
    while d.startswith(root + os.sep) and os.path.isdir(d):
        try:
            if os.listdir(d):
                break
            os.rmdir(d)
        except OSError:
            break
        d = os.path.dirname(d)
