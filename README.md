# MusicStudio 1.1
Android 8–16 (target 36). Media3 ExoPlayer e MediaSessionService, cartelle SAF preferite, scansione ricorsiva, interfaccia compatta. Nessun permesso Internet dichiarato. Importare in Android Studio con SDK 36 e JDK 17; sincronizzare Gradle e compilare assembleDebug. Le dipendenze Media3 devono essere scaricate durante la build. Progetto non compilato né testato su dispositivo. La ripresa dopo terminazione del processo, editor tag e riconoscimento sono rinviati.

## 1.2
Pressione lunga sul brano o Strumenti: rinomina copia, editor ID3 MP3, copertina JPEG/PNG. Rinomina gruppo modifica i nomi originali dopo conferma, richiede accesso in scrittura; non dispone di annullamento. I tag ID3 con flag speciali o versioni non supportate sono rifiutati. Le copie usano il selettore di destinazione Android. Compilazione e test Android ancora necessari.

1.3: SmartText normalizza Unicode, accenti, spazi e punteggiatura e confronta errori con distanza di edit e trasposizioni. AudioPrint usa MediaCodec e impronte spettrali sperimentali dei primi ~59 secondi. Catalogo locale di riferimenti indicizzati singolarmente, nessun servizio remoto. Risultati da verificare manualmente; non è Chromaprint e non identifica brani assenti dal catalogo. Non collaudato su Android.

## 1.4
Catalogo SQLite, migrazione riferimenti 1.3, indicizzazione cartella corrente con sottocartelle, avanzamento e arresto fra brani, dizionario alias manuale permanente, ricerca top 10 con esclusione del file stesso. I riferimenti già presenti sono saltati (non rileva modifiche successive). Il dizionario agisce sui confronti del catalogo, non riscrive i file. AudioPrint resta sperimentale; Chromaprint non incluso. Nessun APK o test Android effettuato.

## 1.5
Anteprima selettiva rinomina con ripristino ultimo lotto (best effort SAF); dizionario applicato ai tag; ricerca duplicati AudioPrint soglia sperimentale 90%, massimo 1000 riferimenti e 100 risultati; import/export JSON con merge e sostituzione delle chiavi coincidenti. URI importati non concedono accesso ai file. Chromaprint non incluso. Nessuna compilazione Android effettuata.

## 1.6
Microfono facoltativo, PCM in RAM (12 secondi), confronto sperimentale con estratti AudioPrint. Il catalogo contiene solo i primi 59 secondi dei riferimenti; non è un sostituto di Shazam. Migrazione SQLite 1→2 e scansione incrementale tramite dimensione, data e nome; provider senza data affidabile vengono rianalizzati. Chromaprint, equalizzatore, normalizzazione e classificazione live/remix non integrati. Build Android e test dispositivo non eseguiti: SDK assente.

## 1.7
Equalizzatore Android a tre gruppi di frequenze, guadagno manuale 0–6 dB, tema chiaro/scuro. Gli effetti sono applicati nel servizio Media3 e dipendono dal dispositivo. Non sono ReplayGain o LUFS. Chromaprint non incluso; AudioPrint rimane sperimentale. Nessuna compilazione Android eseguita.

## 1.8
ReplayGain: lettura dei tag track gain esposti da Media3 (ID3 TXXX e Vorbis), solo attenuazione; nessuna analisi LUFS o scrittura tag. AudioPrint: precalcolo finestra e coefficienti spettrali, formato impronte invariato. Chromaprint nativo e classificazione remix/live non inclusi. Build Android e test dispositivo non eseguiti.

## 1.9
Preset EQ Neutro/Rock/Voce/Jazz; lettura metadati tramite Android MediaMetadataRetriever (formati dipendenti dal dispositivo); analisi RMS dei primi 60 secondi e attenuazione per URI, previa conferma. Non è LUFS/BS.1770. Non modifica il file. Chromaprint e scrittura tag non MP3 restano da integrare. Nessun build Android eseguito.

## 1.9b – ottimizzazione
- Cache dizionario per ricerca, regex precompilate, percorso rapido per testi identici.
- Riutilizzo buffer PCM e cancellazione cooperativa scansioni obsolete.
- Versione manifest e Gradle allineate. Nessuna modifica schema SQLite o formato fingerprint.
- Test JVM ripetibili: `sh tests/run.sh` (SmartText e conservazione payload ID3 sintetico).
- Non compilato Android: SDK/Gradle assenti. Verificare su dispositivo cambio cartelle durante scansione, migrazione catalogo, playback in background, microfono, rinomina e ripristino, memoria e batteria. Nessun benchmark Android eseguito. Chromaprint e LUFS non implementati.
