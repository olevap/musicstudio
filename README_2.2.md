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
