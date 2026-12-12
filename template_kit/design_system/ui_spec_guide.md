# MusicStudio 2.6.2 — UI Spec Guide (Dark DSP Theme)

## Palette Colori
- **Sfondo principale:** `#0E1318`
- **Card / Pannelli:** `#161D24` con bordo `1dp` `#28333F` e raggio `14dp`
- **Accento Primario (Cyan DSP):** `#29E7FF`
- **Forma d'onda originale / Media Album:** `#FF6B5B`
- **Esportazione Master / Anteprima Rinomina:** `#FFB74D`
- **Sorgente Spotify:** `#1DB954`

## Schermate Principali
1. **MainActivity (`activity_main.xml`):** Card sorgente attiva con `WaveformView` live, pulsanti `FILE LOCALE` e `LEGGI DA SPOTIFY`, accesso a Studio Singolo e Album Batch, dock inferiore `Media3 ExoPlayer 1.6.1 Engine • Ready` con slider volume in dB.
2. **NormalizzazioneStudioActivity (`activity_normalizzazione_studio.xml`):** Copertina HD + `AUTO-TAG + COVER` (MusicBrainz), doppia forma d'onda comparativa, cursore target BS.1770 LUFS, selettore `EQ 5-Bande` hardware ed esportazione `.m4a`.
3. **AlbumBatchActivity (`activity_album_batch.xml`):** Importazione multipla/cartella, `Album Gain (Coerente)` vs `Traccia per Traccia`, esportazione master `.m4a` + `playlist.m3u8` + `loudness_report.csv`.
