# MusicStudio 2.2 Android
Aprire questa cartella in Android Studio con JDK 17, SDK 36 e Gradle compatibile con AGP 8.10.1 (Gradle 8.11.1). Sincronizzare e usare Build > Generate APKs oppure `gradle assembleDebug`. APK: app/build/outputs/apk/debug/app-debug.apk.
Il template HTML originale è incluso come riferimento, non è una WebView. Il monitor nativo mostra i risultati dell’indicizzazione e un grafico della media cumulativa; non misura tutte le fasi HTML e non si aggiorna mentre il dialogo è aperto. L’editor complessivo consente di filtrare e aprire i singoli editor MP3, non applica modifiche simultanee. La cache pulisce solo i file diretti della cache privata. Il catalogo è preservato. Nessun APK compilato in questo ambiente.
Test locali: `sh tests/run.sh`.

## 2.2.1 – correzioni
- Aggiunto gradle.properties con android.useAndroidX=true (senza, la build con Media3 si ferma).
- Avvio su Android 8.0/8.1: sostituito getMainExecutor() (API 28) con l'Handler principale.
- "Leggi metadati audio" su Android 8–9: MediaMetadataRetriever chiuso con release() invece del try-with-resources (close() esiste solo da API 29).
- Rotazione schermo: l'attività non viene più ricreata, quindi indicizzazione, microfono e dialoghi non si interrompono.
- Pagina Lettore e barra: titolo del brano e pulsante ▶/Ⅱ si aggiornano col lettore, anche riaprendo l'app durante la riproduzione.
- Aggiornamento barra di avanzamento sospeso quando l'app è in background; effetti audio riapplicati solo durante la riproduzione.
- Permesso MODIFY_AUDIO_SETTINGS per equalizzatore e guadagno.
- Copie salvate col tipo MIME del file originale (evita estensioni .bin aggiunte da alcuni gestori file).
- Editor ID3: un campo lasciato vuoto rimuove il tag invece di scrivere un valore vuoto.

## 2.3 – nuova interfaccia dal template
- Interfaccia nativa ridisegnata come il template HTML: barra menu, schede (Players, Strumenti Audio & ID3, brano corrente), barra laterale con icone, colori verde acqua chiaro/scuro.
- Pagina "Studio musicale" con monitor attività che si aggiorna dal vivo: anello percentuale, 4 fasi, velocità live, media/picco, tempo rimanente e grafico brani/s.
- Pagine Libreria (ricerca, brano in riproduzione evidenziato), Librerie offline, Strumenti Audio & ID3 a schede, Lettore.
- Barra del lettore con tempo trascorso, barra di stato, icona dell'app.

## 2.5 – Normalizzazione in stile Gemini
- Pagina Normalizzazione a tutto schermo con la palette "Dark DSP" (azzurro e corallo) del codice Gemini: barra in alto con freccia indietro, schede File, Forma d'onda, Normalizzazione, Motore DSP, Misuratori, Ascolto e barra fissa Anteprima / Esporta.
- Enhancer (+2 dB sopra 8 kHz) nel motore DSP; doppio passaggio anche in modalità picco e senza limitatore.

## 2.6 – Mastering Suite
Funzioni della "Mastering Suite 2.6" riviste e integrate nel motore esistente (misura EBU R128, limitatore a picco reale, esportazione M4A/WAV). Il codice della Suite ricevuto non compilava (barre rovesciate perse nelle espressioni regolari e virgolette rotte) e usava una misura LUFS approssimata: qui si usa LoudMeter.
- **Mastering album** (Strumenti, barra laterale "Album"): sceglie i brani della cartella, misura ognuno, modalità *Album* (un solo guadagno, restano le differenze fra brani) o *Brano per brano*, obiettivo −14/−16/−18/−23 LUFS, limitatore −1 dBTP, numerazione e pulizia nomi. Salva le copie nella cartella scelta con `playlist.m3u8` e `report loudness.csv` (separatore ";"). Il loudness album è la media energetica dei brani pesata sulla durata.
- **Pulisci nomi file**: toglie (Official Video), [HD], 320kbps, link, numeri di traccia e caratteri vietati, mette le iniziali maiuscole; anteprima e ripristino come la rinomina di gruppo. Test in `tests/NameTest.java`.
- **Metadati MP3 → Cerca online**: MusicBrainz e Cover Art Archive compilano titolo, artista, album e anno e aggiungono la copertina alla copia. Se il file non ha tag, i campi partono dal nome del file pulito.
- **Condividi da Spotify**: un link di brano condiviso con MusicStudio ne legge il titolo e lo cerca nella libreria (riproduci, normalizza, strumenti) oppure lo apre in Spotify. L'audio di Spotify non è accessibile: non si può normalizzare né rinominare, quindi login e anteprime della Suite non sono stati inclusi.
- Ora l'app dichiara il permesso Internet, usato solo da "Cerca online" e dai link Spotify, su richiesta.

## 2.7 – miglioramenti al mastering
- **Loudness album vero**: il gate EBU R128 è calcolato su tutti i blocchi dei brani insieme, come se l'album fosse un unico programma (prima era una media pesata). Test: due brani separati danno lo stesso valore del brano unico concatenato.
- **Cache delle misure** (cartella privata "misure"): un brano già analizzato non viene più decodificato, né nel mastering album né nella pagina Normalizzazione. Se il file cambia (dimensione o data), viene rimisurato.
- **Analisi in parallelo** su più brani (fino a 3 alla volta, secondo i core del telefono); avanzamento fluido e aggiornamenti della UI limitati.
- **Modalità ReplayGain** nel mastering album (solo MP3): copie identiche all'originale, senza ricodifica né perdita di qualità, con i tag `REPLAYGAIN_TRACK/ALBUM_GAIN/PEAK` (riferimento −18 LUFS) e il numero di traccia. L'editor ID3 ora gestisce i frame TXXX.
- **Lettore**: ReplayGain brano o album (nuova opzione in Audio) e anche guadagni positivi, limitati dal picco del tag per non saturare.
- **Correzioni**: se nella cartella esiste già un file con lo stesso nome, la playlist ora usa il nome reale creato da Android. Nell'elenco dell'album si può toccare un brano per ascoltarlo, escluderlo o spostarlo.
