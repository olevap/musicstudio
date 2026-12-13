"""Verifiche della correzione nomi (stessi casi di tests/NameTest.java dell'app Android)."""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
from musicstudio.namefix import NameFixer, clean_refs  # noqa: E402

f = NameFixer()
CASES = [
    (f.fix("Laprimavolta"), "La prima volta"),
    (f.fix("Perche' l'hai fatto"), "Perché l'hai fatto"),
    (f.fix("E' la pioggia che va"), "È la pioggia che va"),
    (f.fix("un po' di piu"), "un po' di più"),
    (f.fix("Citta vuota"), "Città vuota"),
    (f.fix("Buonanotteallamore"), "Buonanotte all'amore"),
    (f.fix("iloveyou"), "I love you"),
    (f.fix("Takeonme"), "Take on me"),
    (f.fix("LucioBattisti", proper_name=True), "Lucio Battisti"),
    (f.fix("DeGregori", proper_name=True), "De Gregori"),
]
CASES += [(f.fix(s), s) for s in ("Baglioni", "Ligabue", "Albachiara", "McCartney", "iPhone", "AC/DC", "Vasco Rossi", "papa",
                                   "Dell'amore", "Yesterday", "Venditti")]
CASES += [(clean_refs(a), b) for a, b in (
    ("Albachiara (Official Video)", "Albachiara"), ("Vasco Rossi - Albachiara [320 kbps]", "Vasco Rossi - Albachiara"),
    ("Bollicine (1983) [FLAC 24bit 96kHz]", "Bollicine (1983)"), ("Let It Be - Remastered 2009", "Let It Be"),
    ("Hotel California (2013 Remaster)", "Hotel California"), ("Thriller www.musica-free.com", "Thriller"),
    ("Nevermind MP3 320kbps", "Nevermind"), ("Abbey Road (Deluxe Edition)", "Abbey Road (Deluxe Edition)"),
    ("Live at Wembley CD1", "Live at Wembley CD1"), ("99 Luftballons", "99 Luftballons"),
    ("Video Killed the Radio Star", "Video Killed the Radio Star"), ("Sei un mito | Official Audio", "Sei un mito"),
    ("Gli anni [HD] (Testo)", "Gli anni"), ("Discografia completa", "Discografia completa"))]

fails = 0
for got, exp in CASES:
    ok = got == exp
    fails += not ok
    print(("ok   " if ok else "FAIL ") + exp + ("" if ok else "  (ottenuto: %s)" % got))
sys.exit(1 if fails else 0)
