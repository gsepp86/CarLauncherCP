# Car Launcher CP

🇬🇧 [English version](README.en.md)

Launcher per autoradio Android: un'unica schermata "da plancia" con velocità GPS,
radio FM, due scorciatoie musicali, telefono, navigatore, app in evidenza e tema
colore selezionabile. Il tema predefinito è il rosso, ma l'accento dell'interfaccia
si cambia al volo. Testi grandi, tutti in stampatello, e icone colorate, pensati per
essere letti mentre si guida.

#### Se vuoi sostenere il mio lavoro, premi il pulsante qui sotto per donare una somma a tua scelta. 
#### Ti ringrazio se lo farai! 😉

<a href="https://paypal.me/PeppeCP"><img src="https://img.shields.io/badge/Donate-PayPal-blue.svg?logo=paypal&style=for-the-badge" alt="Donate via PayPal" width="220"></a>


![Schermata principale](screenshots/launcher.png)

## Funzioni

- **Velocità oraria** — tachimetro circolare con velocità GPS in km/h e velocità massima
  raggiunta. Senza fix il quadrante mostra `--`. A macchina ferma il valore resta esattamente
  **0**: la velocità dichiarata dal GPS non viene mai creduta da sola, perché il ricevitore da
  fermo inventa anche 20-30 km/h. Il launcher misura lo spazio davvero percorso negli ultimi
  secondi, ne toglie il rumore del fix e, se l'auto non si è spostata, segna **0**; mediana
  sulle ultime letture, limite alla velocità dichiarata e isteresi completano il filtro. Se il
  fix sparisce la velocità non resta congelata sull'ultimo valore. Il permesso di posizione
  viene chiesto una sola volta, al primo avvio: se l'autoradio accende il GPS qualche istante
  dopo l'accensione dell'auto, o lo perde durante l'avviamento del motore, il launcher lo
  riaggancia da solo senza chiedere nulla.
- **Dati dall'auto (CAN)** — se l'autoradio ha il modulo CAN, sotto al tachimetro compaiono in
  due colonne tutti i valori che l'auto espone: **chilometri del tragitto** e **totali**, livello
  di **benzina** e **metano**, **autonomia**, **consumi** in L/100 km, **giri motore**,
  **temperatura del liquido di raffreddamento**, **temperatura esterna** e **tensione della
  batteria**. Vengono mostrati solo i dati realmente ricevuti, al massimo otto per non rubare
  spazio al quadrante: sulle autoradio che non trasmettono questi valori la riga resta nascosta,
  senza numeri inventati.
- **Tasti grandi** — le cinque scorciatoie (Radio, Musica BT, Musica, Telefono, Navigatore)
  sono quadrati che coincidono con la propria icona: il disegno occupa tutta la larghezza del
  tasto, senza riquadro interno, con il nome in basso e **nessuna scritta sotto**. La placca si
  illumina solo sul tasto della sorgente che sta suonando (per esempio **Musica**), così si
  capisce a colpo d'occhio cosa è in ascolto invece di avere sempre la Radio accesa.
- **Ripresa all'avvio** — se l'opzione è attiva (lo è di serie, si spegne dal pannello del
  tema, riga **Riproduzione all'avvio**), quando il launcher parte non resta muto: chiede alla
  sessione media attiva di riprendere la traccia che stava suonando e, se nessuna risponde,
  riapre l'ultima app audio usata. Non interviene se qualcosa sta già suonando e non tocca la
  musica quando torni da un'altra app.
- **Schermata di chiamata** — l'autoradio apre il suo telefono a tutto schermo appena una
  chiamata squilla, e lo stesso succede quando il vivavoce Bluetooth prende il microfono per un
  vocale. Quell'app la apre il firmware, e nessun launcher può impedirglielo: quello che il
  launcher può fare è metterci sopra una **schermata di chiamata propria**, a tutto schermo, con
  quello che serve alla guida. Con l'opzione **Schermata di chiamata** attiva nel pannello del
  tema (di serie è spenta) durante una chiamata vedi al centro il **nome del contatto o il
  numero**, lo stato (**Chiamata in arrivo** / **Chiamata in corso**) e i tasti: **Rispondi** e
  **Rifiuta** mentre squilla, poi **Telefono**, **Vivavoce** e il tasto grande rosso **Chiudi e
  torna alla musica**. Sul lato c'è la scheda della traccia che la chiamata ha messo in pausa:
  titolo e artista come nell'intestazione, con il segno animato della pausa e la scritta
  **Chiamata in corso**. Il tasto rosso chiude la chiamata e riapre l'ultima app audio, così non
  torni sulla schermata del telefono dell'autoradio. **Telefono** mette da parte la nostra
  schermata e apre il telefono dell'unità (tastierino e rubriche restano raggiungibili) finché
  la chiamata non finisce. Il vivavoce è l'interruttore dell'unità: se il firmware lo rifiuta
  compare un avviso e restano i comandi dell'autoradio. Se l'autoradio segnala il **tuo stesso
  numero** come chiamante (succede registrando vocali o note audio) il numero non viene
  mostrato: al suo posto compare solo **Chiamata**, senza cifre senza senso. Allo stesso modo un
  titolo di traccia infilato al posto del nome non viene spacciato per un contatto.
  I tasti provano nell'ordine le azioni della notifica di chiamata dell'autoradio (le stesse del
  tendina), l'API di telefonia e infine il tasto dell'auricolare; niente numeri inventati.
  Servono **visualizza sopra le altre app** e **accesso alle notifiche** (il launcher apre da
  solo le due schermate quando attivi l'opzione) e, al primo uso, i permessi **Telefono**, che
  servono a rispondere e chiudere le chiamate che l'autoradio non annuncia con una notifica.
  Un vocale registrato via Bluetooth usa un altro modo audio e non apre la schermata di
  chiamata.
- **Telefono Bluetooth** — nelle impostazioni (pannello del tema, sezione
  **TELEFONO BLUETOOTH**) c'è l'interruttore **Disattiva chiamate (solo musica
  Bluetooth)**. I vocali WhatsApp, col telefono collegato in Bluetooth, passano al
  vivavoce dell'autoradio (audio mono, microfono dell'autoradio) e molte autoradio
  non permettono di disattivare quel profilo dalle impostazioni. Con l'interruttore
  attivo il launcher scollega solo il profilo vivavoce (HFP), lasciando attivo
  l'audio media (A2DP), così i vocali usano microfono e altoparlante del telefono.
  È una scelta **persistente**: niente tasto in home, niente pannello e niente
  timer; resta finché non la spegni, viene riapplicata all'avvio dell'app e, se il
  telefono non è collegato quando la attivi, al suo collegamento (nelle impostazioni
  leggi «in attesa del telefono» e lo stato reale del vivavoce). Finché è attiva le
  telefonate non vanno in vivavoce sull'autoradio; spegnendo l'interruttore il
  vivavoce viene riattivato e ricollegato. Se l'altra app CP ha disattivato il
  vivavoce, il launcher non lo riattiva da solo: lo fa solo se spegni tu
  l'interruttore. Serve il permesso Bluetooth (chiesto quando tocchi
  l'interruttore). Attenzione: scollegare il profilo HFP richiede API di sistema
  che alcuni firmware bloccano alle app normali; in quel caso l'interruttore torna
  indietro e nelle impostazioni trovi una diagnostica (dispositivo, stato
  prima/dopo, errore) invece di un finto successo, e l'audio media non viene
  toccato.
- **Audio telefono nelle casse** — sempre nelle impostazioni, sezione
  **TELEFONO BLUETOOTH**, sotto l'interruttore qui sopra, c'è **Audio telefono
  nelle casse** (attivo di serie, si può spegnere): quando il telefono
  riproduce un vocale o audio Bluetooth, l'autoradio passa da sola alla
  sorgente Bluetooth e poi torna indietro. Serve proprio col vivavoce
  disattivato: i vocali arrivano sul canale musica (A2DP) e senza questo
  passaggio si sentirebbero solo se sei già sulla sorgente Bluetooth. Il
  rilevamento usa l'evento di riproduzione A2DP del sistema, la sessione media
  dell'app Bluetooth e un controllo leggero ogni 3 secondi; la sorgente
  Bluetooth viene individuata da sola (app **Musica BT** configurata o app
  Bluetooth di sistema). A fine audio, dopo qualche secondo di silenzio, torna
  il launcher; se torni tu a mano durante il vocale non forza nulla, e sulla
  sorgente Bluetooth compare solo una piccola pillola **Audio telefono • Torna**
  in basso. Durante una chiamata non commuta. Se anche CarPlayer ha la stessa
  funzione attiva, una sola delle due app gestisce il passaggio (vince quella
  in primo piano): niente doppi cambi sorgente. Nelle impostazioni trovi stato,
  ultimo evento rilevato, sorgente trovata ed esito: se il firmware blocca
  rilevamento o cambio sorgente a un'app normale, la diagnostica lo dice invece
  di fingere un successo.
- **Sincronizzazione con CarPlayer** — i due interruttori qui sopra (**Disattiva
  chiamate** e **Audio telefono nelle casse**) sono condivisi con CarPlayer:
  cambiandoli in una app cambiano anche nell'altra, se è installata e aggiornata;
  con una sola app funzionano in locale come prima. Nelle impostazioni, sotto i
  due interruttori, una riga dice se la sincronizzazione è attiva. Il permesso
  «sopra le altre app» per l'overlay del vocale resta da concedere in ciascuna app.
- **Radio FM** — apre l'app radio del tuo autoradio: viene cercata automaticamente fra i
  pacchetti più diffusi, altrimenti la scegli tu e la scelta viene ricordata.
- **Musica BT** — apre la musica in streaming dal Bluetooth (app di sistema o quella che
  preferisci).
- **Musica** — la cartella della musica sul dispositivo, con un'app scelta liberamente:
  utile per esempio per avere Spotify su un tasto e la musica dalla memoria sull'altro.
  L'ordine dei tasti è Radio, Musica BT, Musica, Telefono, Navigatore.
- **Telefono** — apre il dialer per chiamare in vivavoce.
- **Navigatore** — apre l'app di navigazione scelta fra quelle installate sul sistema
  (Google Maps, Waze, Here, TomTom, Sygic, OsmAnd, Yandex, iGO e altre). Se non ne è
  stata scelta una viene rilevata automaticamente; la scelta resta memorizzata.
- **App in evidenza** — da una a 6 scorciatoie scelte da te, con icona grande e nome in
  stampatello. Con **tre app** la riga resta una sola, quindi le celle sono più alte e icona e
  nome crescono con loro; in quel caso il tasto `+` non compare e la quarta app si aggiunge da
  `Modifica`, accanto al titolo. Con quattro o più app tornano due file, come prima. Tieni
  premuta una scorciatoia per sostituirla o rimuoverla.
- **Volume** — sotto le app in evidenza c'è il cursore del volume multimediale. Accanto mostra
  **lo stesso numero del sistema** (per esempio `10`, non una percentuale), così quello che leggi
  sul launcher è quello che mostra l'autoradio; a volume zero compare `MUTO`. Il cursore segue
  **in tempo reale la manopola**: ascolta il cambio del volume di sistema e lo ricontrolla ogni
  frazione di secondo, quindi si muove anche se giri la ghiera o usi i tasti al volante.
- **Impostazioni di sistema** — in alto, dove prima c'era l'indicatore GPS, un tasto apre direttamente
  le impostazioni Android dell'autoradio (il firmware nasconde l'icona della app Impostazioni).
  I vecchi tasti **muto** e **spegni autoradio** sono stati tolti: su questa unità facevano
  chiudere il launcher, perché il firmware non accetta le chiamate di sistema per il muto e non
  consente alle app di spegnere l'autoradio. Per il muto basta trascinare il cursore del volume
  a zero (`MUTO`); per spegnere c'è il tasto di accensione dell'autoradio.
- **Orologio e data** — ora bianca molto grande con accanto la data per esteso, per
  esempio `domenica 22 novembre`, e subito dopo le barre dell'equalizzatore, che si muovono
  **solo mentre qualcosa sta suonando** e restano ferme a volume spento.
  Dietro l'orologio salgono sottili linee colorate, su una banda che resta alta quanto
  l'intestazione; la stessa animazione chiude l'interfaccia in basso, in una striscia
  sottile a filo schermo, così il corpo centrale ha più spazio.
- **Brano in riproduzione** — accanto a ora e data compare quello che sta suonando: il titolo
  e l'artista della traccia, oppure la stazione della radio. Il launcher legge la **sessione
  media** dell'app in ascolto, che porta il titolo anche quando la sua notifica scrive solo il
  nome dell'app (capita alla radio FM e a diversi player), e usa la notifica come ripiego per i
  player vecchi. Al primo avvio una finestra chiede l'**accesso alle notifiche**, l'unico
  permesso che Android concede per leggere quello che suona: si apre la schermata di sistema e
  basta attivare l'interruttore di «Car Launcher CP». Più tardi si può riaprire toccando la
  scritta. Senza quel permesso, o se un'app non espone né sessione né titolo, la riga mostra il
  nome dell'app in ascolto.
- **Tutte le app** — il tasto in alto a destra apre una griglia a due colonne che occupa
  quasi tutto lo schermo: celle grandi, icona e nome leggibili, ricerca con filtro anche
  sulle lettere accentate. Tocco sull'icona = app a tutto schermo.
- **Comandi musicali** — i tre comandi (`‹` indietro, pausa/riproduci, `›` avanti) stanno
  **sotto al tachimetro**, larghi quanto la card e alti 78 dp: si schiacciano senza guardare,
  anche in curva. Mandano i tasti multimediali di sistema all'app che sta suonando in quel
  momento: pausa e cambio traccia funzionano con qualunque player (radio FM, Spotify,
  YouTube Music, podcast) senza aprire l'app.
- **Tema colore** — 11 accenti (Rosso, Corallo, Arancio, Ambra, Verde, Turchese, Blu,
  Indaco, Viola, Magenta, Ghiaccio). Il colore viene applicato a sfondo, tachimetro,
  bordi e card, e resta memorizzato.
- **Lingua** — interfaccia in **italiano** o **inglese**, scelta dal pannello del tema
  (riga `Lingua`). Anche date e dialoghi seguono la lingua scelta.
- **Tasti principali** — cinque tasti grandi (Radio, Musica BT, Musica, Telefono,
  Navigatore) disposti in fila su schermo orizzontale e in griglia su verticale, più alti che
  larghi, con icone grandi e ognuna sulla propria placca colorata. Solo il tasto della
  sorgente in ascolto resta illuminato; le app in evidenza hanno icone più grandi e titolo
  in stampatello.

Tieni premuto un tasto (Radio, Musica BT, Musica, Navigatore) per cambiare l'app collegata
senza passare dal pannello delle impostazioni.

![Tutte le app](screenshots/tutte-le-app.png)

![Tema colore](screenshots/tema-colore.png)

## Installazione

1. Scarica `CarLauncherCP-1.22.0.apk` dalla sezione **Releases**.
2. Copiala sul dispositivo (chiavetta USB, ADB, ecc.) e installala, abilitando
   l'installazione da origini sconosciute se richiesto.
3. Al primo avvio concede il permesso **Posizione** (serve solo per la velocità GPS).
   Se lo neghi, il launcher funziona lo stesso e il tachimetro mostra `--`.
4. Per usarlo come home: **Impostazioni → App → App predefinite → Home → Car Launcher CP**.
   L'activity dichiara già il category `HOME`, quindi compare fra i launcher disponibili.

L'APK nella release è firmato con la chiave di debug del progetto: va bene per il
sideload sul proprio autoradio, non per la pubblicazione su Play Store. Per una
firma tua crea un keystore e un file `keystore.properties` nella radice del progetto
(entrambi esclusi da git):

```properties
storeFile=/percorso/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## Costruzione

Requisiti: JDK 17, Android SDK con platform 34 e build-tools 34.

```bash
./gradlew assembleDebug    # APK di debug
./gradlew assembleRelease  # APK di release
```

Gli APK finiscono in `app/build/outputs/apk/`.

## Anteprima del design

`preview/index.html` è una riproduzione statica dell'interfaccia (HTML/CSS, font
Rajdhani) utile per provare i colori senza installare l'app: si apre direttamente
nel browser, senza build. Non fa parte dell'APK.

## Struttura

```
app/src/main/java/com/carlaunchercp/
  MainActivity.java      schermata principale e layout a tasti quadrati
  SpeedGaugeView.java    tachimetro disegnato su Canvas
  Speedometer.java       velocità GPS filtrata (fermo, isteresi, fix scaduto)
  CanBusReader.java      km e carburanti dal CAN dell'autoradio (broadcast e proprietà)
  TileView.java          tasto quadrato (icona colorata, titolo, sottotitolo)
  EqualizerBarsView.java barre animate accanto a orologio e data
  SmokeView.java         linee sottili animate dietro l'orologio e in basso
  MediaKeys.java         pausa e cambio traccia per l'app che sta suonando
  NowPlaying.java        titolo della traccia o stazione, letto dalla sessione e dalle notifiche
  NowPlayingService.java listener delle notifiche multimediali
  MediaSessions.java     lettura del titolo e dell'artista dalla sessione media attiva
  LauncherApp.java       avvio: chiede una volta l'accesso alle notifiche
  ThemePanel.java        pannello tema, lingua, chiamate, telefono Bluetooth e app collegate
  Vocali.java            interruttore persistente vivavoce HFP (solo musica Bluetooth)
  BtAudio.java           audio telefono nelle casse: sorgente Bluetooth automatica e ritorno
  CallWatch.java         schermata di chiamata a tutto schermo, sopra ogni finestra
  CallWatchService.java   legge le notifiche di chiamata dell'autoradio
  PausedAudioView.java   segno animato dell'audio in pausa, nella scheda della traccia
  AppPickerDialog.java   elenco app con ricerca (scelta app dei tasti)
  AllAppsDialog.java     griglia "Tutte le app" a due colonne a tutto schermo
  LauncherActions.java   intent per radio, musica, telefono, navigazione
  ThemePalette.java      palette degli accenti
  LocaleHelper.java      applicazione della lingua italiana/inglese
  Prefs.java             preferenze
  Ui.java                helper di stile
  CarBackgroundView.java sfondo con bagliori dell'accento
app/src/main/res/values/    testi inglesi
app/src/main/res/values-it/ testi italiani
```
