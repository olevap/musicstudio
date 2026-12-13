# MusicStudio 2.6.8 — Mastering Suite per Android

Suite nativa Java/Android: misura **BS.1770-4 LUFS** con gate EBU R128, LRA e picco reale 4x, normalizzazione singola e batch per album, EQ 5 bande, rinomina dei file, tag e copertine (MusicBrainz + Cover Art Archive), lettura link **Spotify**. Grafica dal template Dark DSP in `template_kit/`.

## Novità 2.6.8
- Dati locali prima di tutto: tag del file (anche la copertina incorporata nello Studio), nomi e cartelle.
- Web (MusicBrainz) e Spotify solo come ultima fase e con un tempo massimo (9-15 s): se non rispondono la chiamata viene chiusa e restano i dati locali; senza connessione non si prova nemmeno.
- Organizza e rinomina: interruttore "Ultima fase: completa dal web" che riempie solo artista e anno mancanti dell'album; dopo 2 mancate risposte il web non viene più chiamato in quella elaborazione.

## Novità 2.6.7
- Due sezioni separate nella schermata principale: "Organizza e rinomina" (nomi, numerazione, tag; nessuna analisi audio) e "Normalizzazione audio" (misura LUFS e master M4A; gli originali non vengono toccati).
- La misura LUFS gira in un servizio in un processo separato (":misura"), un brano alla volta a bassa priorità, con notifica di avanzamento: se un file manda in crash il decodificatore l'app resta aperta, il file viene segnato "non leggibile" e si riprende dal successivo.
- Errori gravi durante l'elaborazione non chiudono più l'app (il brano viene segnato con ! ambra).

## Novità 2.6.6
- Album Batch in 4 passi numerati: 1 Musica, 2 Brani, 3 Opzioni, 4 Avvia, con barra dei passi (azzurro = attuale, verde ✓ = fatto) e pulsanti Indietro/Avanti.
- Libreria musicale interna (MediaStore): vista Cartelle o Album (tag), ricerca, copertine, "Seleziona tutti"; usata anche da FILE LOCALE e dallo Studio. Il gestore file resta come alternativa.
- Indicatori per brano: ● corallo da misurare, rotella in corso, ● azzurro pronto, ✓ verde fatto, ! ambra errore; contatori da fare/fatti/errori e riquadro verde a fine rinomina.
- Brani della libreria: una sola conferma di Android per modificarli (Android 11+); senza permesso si possono esportare solo i master.

## Novità 2.6.5
- Nessun blocco con librerie grandi (provato il caso di 398 album / 1818 brani): album aggiunti in un colpo solo e preparati in background, misure senza doppioni, elenco aggiornato al massimo ogni 0,4 s.
- Misure LUFS salvate su disco: un brano già misurato non viene ridecodificato (si rimisura solo se il file cambia).
- Si misurano solo i brani selezionati; l'elaborazione parte quando tutte le misure sono pronte.
- Album distinti per cartella (due "CD1" in artisti diversi non si mescolano); artista dalla cartella superiore ("Artista/Album"); cartelle "1972 - Album" con l'anno nel tag e non come artista.

## Novità 2.6.4
- Album Batch: pulsante "+ LIBRERIA" che cerca gli album nelle sottocartelle e apre la finestra "Album da correggere" con la spunta "Seleziona tutti".
- Più album insieme: Album Gain, numerazione, cartella di uscita e playlist separati per ogni album; artista e titolo dal nome della cartella ("Artista - Album"); un unico report CSV.
- Casella "Seleziona tutto" sopra l'elenco dei brani.

## Novità 2.6.3 (verifica del codice 2.6.2)
- Misura LUFS corretta: filtro K per canale (prima un solo filtro sui campioni interlacciati), coefficienti per ogni frequenza di campionamento, brano intero (prima solo i primi 3 minuti), gate relativo -10 LU, LRA reale (prima fisso a 11 LU), decodifica PCM float.
- Effetti audio (EQ, limitatore, guadagno) attivati all'avvio del lettore: prima la sessione audio iniziale non li faceva mai partire; DynamicsProcessing su 2 canali.
- Anteprima: guadagno anche negativo; l'interruttore permette il confronto A/B.
- Render M4A: stesso EQ dell'anteprima, limitatore look-ahead al posto del clipper morbido, timeout 20 minuti; file salvati in Musica/MusicStudio (playlist accanto ai master, report CSV in Documenti/MusicStudio).
- Rinomina: non toglie più numeri che fanno parte del nome ("50 Cent"); album con numerazione e titoli corretti nei nomi e nei tag; media album pesata sulla durata.
- Tag con jaudiotagger in modalità Android (niente arresti per classi java.awt mancanti).
- Tema, pulsanti e testi come il template; margini per le barre di sistema (Android 15+); icona.

## Compilazione
- GitHub Actions: ogni push compila l'APK, lo carica come artefatto e lo pubblica nelle Release.
- Android Studio: JDK 17, AGP 8.10.1 (Gradle 8.11.1), compile/target SDK 36, minSdk 26.

## Correzione nomi (2.9.0)
- Parole attaccate (LucioBattisti → Lucio Battisti, Laprimavolta → La prima volta), accenti con apostrofo o mancanti (perche' → perché, citta → città).
- Confronto con i brani simili della libreria del telefono e, su richiesta, con MusicBrainz: il nome scritto meglio sovrascrive quello del file e dei tag.
- Dizionari in `app/src/main/assets/nomi/`, generati con `tools/build_dizionari.py` dalle liste di frequenza FrequencyWords di Hermit Dave (licenza MIT, dati OpenSubtitles).

## Organizza (2.10.0)
- Pulsante rosso ▶ ORGANIZZA in "Organizza e rinomina": cartelle per artista e poi album ("Artista/Album (Anno)" o "Artista - Album (Anno)").
- Brani della libreria: i file si spostano in Musica/Artista/Album; cartelle del gestore file: la cartella dell'album si rinomina e si sposta sotto l'artista, le vecchie cartelle vuote si eliminano.
- Pulizia dei riferimenti superflui (bitrate, formato, Remastered, Official Video, siti…) in titoli, album e cartelle; titolo senza il nome dell'artista ripetuto.
