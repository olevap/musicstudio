# MusicStudio Desktop (Debian / Ubuntu / Linux Mint)

Versione desktop di MusicStudio, in Python 3 + GTK 3, con FFmpeg e mutagen.

## Installazione
```
sudo apt install ./musicstudio-desktop_2.10.1_all.deb
```
Le dipendenze (python3-gi, gir1.2-gtk-3.0, python3-mutagen, ffmpeg) si installano da sole.
Poi: menu → Audio e video → **MusicStudio**, oppure `musicstudio [cartella]` dal terminale.

## Funzioni
- **Organizza e rinomina**: rinomina dei file (NN - Artista - Titolo), tag, pulsante rosso **ORGANIZZA**
  con cartelle `Artista/Album (Anno)` o `Artista - Album (Anno)`; copertine e file extra seguono l'album, le vecchie cartelle vuote si eliminano.
- **Correzione nomi**: parole attaccate, accenti, brani simili della collezione, confronto online (MusicBrainz), riferimenti superflui; revisione con le spunte.
- **Normalizzazione audio**: misura EBU R128 in parallelo (con cache), Album Gain o traccia per traccia,
  master M4A / MP3 320 / FLAC 24 bit con limitatore (−1 dBTP), playlist .m3u8 e report CSV.
- Righe arancioni per album con avanzamento e tempi; pausa e stop.

## Sviluppo
- Avvio dai sorgenti: `python3 main.py [cartella]`
- Verifiche: `python3 tests/test_namefix.py`
- Pacchetto: `./build_deb.sh` → `build/musicstudio-desktop_<versione>_all.deb`
