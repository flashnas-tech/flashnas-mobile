<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS è un software per creare un NAS domestico. Installalo sul computer e scegli una cartella sul disco. Tutta la famiglia potrà salvare foto e video da iPhone o Android tramite il Wi-Fi di casa, senza comprare un NAS dedicato o creare un account cloud.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Download</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/it/#walkthrough">Guide illustrate</a> &nbsp;·&nbsp; <a href="#development">Compilazione rapida</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/it/">Sito web</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Componenti di terze parti</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <strong>Italiano</strong> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **Sorgenti della versione community**
>
> Questo repository contiene solo i sorgenti dei client community per Android e iOS. Installa l’host NAS separatamente. Per collegarti al tuo NAS ti servono un account locale e le autorizzazioni necessarie. [AGPL-3.0-only](../../LICENSE) · [Licenza commerciale](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">La prima foto sul disco</a> · <a href="#features">Funzioni</a> · <a href="#install">Installazione e aggiornamenti</a> · <a href="#map">Mappa del repository</a> · <a href="#community">Community e feedback</a></p>

<a name="first-photo"></a>

## Dove finisce la prima foto?

1. **Installa sul computer** Su Windows scegli x64. Su un Mac con chip Apple apri il DMG e trascina l’app in Applicazioni. Per un nuovo sistema scegli una cartella di sistema vuota e attendi l’avvio del servizio. Sceglierai la destinazione delle foto sul telefono.
2. **Scansiona il codice giusto** Se non hai l’app, scegli «QR per il download» sul Mac e usa la fotocamera del telefono. Dopo l’installazione collega i due dispositivi alla stessa rete. Seleziona «Codice di connessione» sul Mac e inquadra il codice con «Scansiona il codice QR» in FlashNAS APP. Crea il primo account amministratore e la sua cartella personale oppure accedi.
3. **Salva un album** In «Me → Backup album» consenti l’accesso, scegli album e destinazione e tocca «Backup ora». Poi apri l’originale nel Finder o in Esplora file.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="Il file IMG_0428.jpg e le sue informazioni nel Finder." width="100%"></a></p>

> **Se elimino una foto dall’iPhone?**
>
> A backup concluso, se elimini una foto dall’album dell’iPhone la copia sul NAS resta nella cartella di backup.

[Dove finiscono le foto?](https://flashnas.tech/it/#get-photo) · [Configura il NAS](https://flashnas.tech/help/server-desktop/it/) · [Guida per smartphone](https://flashnas.tech/help/mobile-client/it/)

<a name="features"></a>

## Funzioni

### Backup delle foto

- **E la prossima foto?** Attiva «Backup automatico». Le nuove foto vengono inviate quando il telefono consente di eseguire l’app e sono rispettate le condizioni di Wi-Fi o ricarica. Il computer spento o in stop non riceve file.
- Nella pagina controlla completato e totale, oppure clicca in alto a destra su "Registri di backup" per visualizzare i dettagli del compito. Per sospendere, clicca su "Pausa", successivamente clicca su "Riprendi".
- Usa la cartella “Estate scorsa” come album senza spostare gli originali. Dopo il backup anche le foto di “Preferite di famiglia” restano insieme.
- **Che cosa succede alle foto in movimento?** FlashNAS riconosce le Live Photo e i formati compatibili di foto in movimento Android. Una foto Android compatibile può essere salvata come Live Photo su iPhone. Dipende dal telefono e dall’app fotocamera. Le foto in movimento abbinano una foto a un breve video. Le GIF animate hanno un formato diverso.

<details>
<summary><strong>Posizione delle foto · Condizione di backup</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Destinazione · Interfaccia inglese" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Album e Wi-Fi · Interfaccia cinese" width="44%"></a></p>

Destinazione · Interfaccia inglese · Album e Wi-Fi · Interfaccia cinese

</details>

### Condivisione e trasferimento di file

- Ognuno usa il proprio account NAS e salva le foto nella cartella personale. Metti gli scatti che vuoi mostrare in una cartella condivisa e scegli chi può aprirla.
- Apri la cartella di destinazione e scegli il file con «File → Aggiungi → Carica file». Controlla la cronologia e apri il file nella nuova posizione.
- Scarica sul telefono: tieni premuto un file nell'elenco file per entrare in modalità selezione, segna i file necessari e clicca "Scarica". Dopo il download su Android, puoi trovarlo nella sezione "Scarica" dell'app di gestione file del telefono; quando il sistema richiede di scegliere la posizione di salvataggio, segui le istruzioni.
- Clicca l'icona di trasferimento nella parte superiore della pagina file, oppure apri "Me → Registri dei compiti" per visualizzare lo stato e il risultato di ogni file. I task in pausa possono essere ripresi, i task falliti possono essere riprovati.

<details>
<summary><strong>Condivisione SMB · WebDAV</strong></summary>

1. Nella condivisione in rete verifica che SMB sia attivo. Annota l’indirizzo del computer e il nome della condivisione.
2. Sul Mac premi ⌘K nel Finder e inserisci l’indirizzo SMB. In Windows inserisci il percorso nella barra degli indirizzi di Esplora file.
3. Accedi con l’account NAS. Ogni familiare vede i file in base ai propri permessi.

Apri "Altro → Condivisione di rete" nell'app mobile, individua WebDAV e copia l'indirizzo completo. Assicurati prima che il telefono, il computer che accede ai file e il NAS siano connessi alla stessa rete domestica.

</details>

### Ricerca nel testo

FlashNAS indicizza sul computer i documenti compatibili. Cerca “last ferry” nell’esempio in inglese per trovare il passaggio nell’itinerario.

La ricerca nelle pagine File e Album serve a trovare il contenuto del NAS; la ricerca in "Altro" serve a trovare le funzioni. Se non vengono trovati risultati, prova prima a abbreviare le parole chiave, ad esempio cercando solo "Viaggio" senza inserire il nome completo del file.

### Sincronizza cartelle

- Quando richiesto, lascia che FlashNAS scarichi e installi il componente di sincronizzazione. Attendi che sia pronto.
- **Scegli una cartella Android supportata e una sul NAS. Se entrambi sono online, modifiche ed eliminazioni valgono in entrambe le direzioni.**
- Su iPhone puoi eseguire il backup degli album. Si sincronizzano solo le cartelle supportate dal sistema e autorizzate da te. Il sistema limita l’esecuzione in background.

### Download remoti

- Aggiungi il link ai download remoti sul telefono.
- Scegli la destinazione e invia la richiesta. Quando il NAS la accetta, puoi chiudere l’app. Lascia il computer online.
- Controlla il progresso, sospendi o riprendi il download e apri il file completato nella cartella scelta.

<details>
<summary><strong>Download remoti</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Download remoti" width="60%"></a></p>

</details>

### Telecamere

Dalla diretta alla registrazione.

- Aggiungi una telecamera compatibile raggiungibile dal computer. Controlla il flusso, ad esempio RTSP.
- Scegli la cartella e gli orari. Lascia online telecamera e computer.
- Sul telefono scegli telecamera, data e ora. La durata di conservazione dipende anche da spazio e bitrate.
- Tieni le riprese dell’ingresso in un album dedicato, fuori dalla vista di tutte le foto.

<details>
<summary><strong>Telecamere</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Telecamere" width="60%"></a></p>

</details>

### Connessione e account

- Copia il link di connessione sul computer o ottienilo da una persona di cui ti fidi. Scegli Incolla nella schermata di connessione del telefono e verifica il dispositivo mostrato.
- Accedi con il tuo account per quel NAS. Se l'identità del dispositivo non corrisponde, fermati e verifica con il proprietario. Non inserire la tua password su un dispositivo sconosciuto.

<a name="remote"></a>

## Come accedo fuori casa?

L’host si occupa del download. Per aprire i file fuori casa serve anche una connessione al NAS di casa.

- **App ufficiale** Se usi già Tailscale, verifica che il telefono raggiunga il NAS sulla tua rete Tailscale e collegati al suo indirizzo dall’app. Per la connessione diretta, attiva il P2P sul computer e accedi una volta dal Wi-Fi di casa. Quando sei fuori, le due reti devono poter comunicare tramite IPv6. Tieni il computer connesso e disattiva la sospensione.
- ngrok è un servizio di inoltro facoltativo di terze parti con un account separato. Controlla privacy, limiti di traffico e costi.

<a name="privacy"></a>

## Sicurezza e privacy

- Dopo la configurazione puoi fare il backup e aprire file anche se Internet o il sito di FlashNAS non sono disponibili. Basta che i dispositivi comunichino sulla rete locale.
- Prima di liberare spazio apri l’originale sul computer. Il backup lascia le foto sul telefono. Conserva un’altra copia separata dei file importanti.
- Puoi anche esportare i registri, esaminarli sul dispositivo e rimuovere i dati privati prima di decidere se allegarli a un’email all’assistenza. La sola esportazione non invia nulla.

[Privacy](https://flashnas.tech/it/privacy/) · [Condizioni](https://flashnas.tech/it/terms/)

<a name="install"></a>

## Installazione e aggiornamenti

Usa Windows x64 o un Mac con chip Apple. La prima configurazione richiede Internet. Tieni il computer attivo, il servizio in esecuzione e il disco collegato.

**[Download ufficiali](https://github.com/flashnas-tech/flashnas-releases)** Nelle note dell’ultima versione scegli il programma di installazione o il link allo store o a TestFlight per il tuo dispositivo.

- **App mobile** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **Server NAS** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Verifica degli aggiornamenti

Ricompila la versione della community per aggiornarla. Per assistenza usa il sito.

- **Server NAS** Apri "Altro → Aggiornamenti" sul computer, attendi il completamento dell'ispezione. La pagina elenca la versione installata e le versioni aggiornabili. Quando è necessario un aggiornamento, attendi prima che i task di caricamento o backup sul telefono siano completi, poi clicca su "Aggiorna e riavvia". La pagina mostrerà il progresso di download e installazione.
- **App ufficiale · Android APK** Apri su smartphone "Me → Impostazioni → Informazioni" e clicca su "Controlla aggiornamenti". Dopo aver trovato una nuova versione, consulta la versione e le note di aggiornamento, poi clicca su "Scarica aggiornamento". Aspetta il completamento del download.
- Se la verifica non riesce, interrompi l’installazione. Se hai usato uno store o TestFlight, aggiorna dallo stesso canale.

<a name="cost"></a>

### Server NAS · Prova di 30 giorni · Acquisto unico

- La prova inizia automaticamente quando la cartella personale del primo amministratore è pronta. Il NAS salva le date in locale. Attualmente dura 30 giorni. Controlla la scadenza sul NAS. Nessun addebito automatico.
- Ogni licenza perpetua copre la versione compatibile acquistata su un solo NAS alla volta.
- Al termine della prova, senza una licenza valida, la scrittura è limitata. Puoi ancora leggere ed esportare i file esistenti in base ai tuoi permessi e importare un certificato valido.

[Prezzo](https://flashnas.tech/it/pricing/) · [Condizioni](https://flashnas.tech/it/terms/)

<a name="why"></a>

## Perché abbiamo creato FlashNAS

Abbiamo creato FlashNAS per usare il computer e i dischi che avevamo già a casa.

Sui nostri dischi c’era ancora spazio per documenti, foto e riprese.

Installa l’app e scegli una cartella. Continua a usare il computer senza formattare il disco, cambiare sistema o configurare container.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Guarda il filmato" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Guarda il filmato</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/it/#walkthrough">Guide illustrate · 6</a></p>

<a name="compare"></a>

## Dove tenere i file di famiglia?

|  | NAS dedicato | Spazio cloud | FlashNAS |
| --- | --- | --- | --- |
| Hardware | Unità dedicata e dischi | Spazio del fornitore | Computer e disco che hai già |
| Configurazione | Configurare il dispositivo | Accedere al servizio | Installare l’app e scegliere una cartella |
| Posizione dei file | Dischi del NAS | Server del fornitore | Cartella sul tuo disco |
| Costi ricorrenti | Energia, dischi e opzioni | In base al piano | Energia e dischi, senza abbonamento FlashNAS |

FlashNAS è pensato per l’archiviazione quotidiana. Continua a usare i tuoi strumenti per gestire macchine virtuali, container e RAID.

<a name="community"></a>

## Community e feedback

**App ufficiale** Sul telefono apri «Me → Contattaci». Indica quando si è verificato il problema, cosa hai fatto e quale messaggio è apparso. Ad esempio, specifica a quale foto si è interrotto il backup.

**Versione community** [Assistenza](https://flashnas.tech/it/support/)

Non pubblicare codici di connessione, log integrali o foto personali. Segnala in privato i problemi di sicurezza tramite il sito.

[Segnala un problema di sicurezza](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/it/support/">Assistenza</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Collaborazioni e componenti di terze parti

Contenuti multimediali (FFmpeg) · Sincronizzazione (Syncthing) · Download (Gopeed) · Videocamere (go2rtc)

[Assistenza](https://flashnas.tech/it/support/) · [Open source](https://flashnas.tech/it/licenses/) · [Componenti di terze parti](../../THIRD-PARTY.md)

<a name="development"></a>

## Compilare il client della community

La versione della community si collega al tuo NAS tramite la rete locale. Il suo ID applicazione è `tech.flashnas.community`.

Compila su un Mac con chip Apple prima di aprire il progetto. Seleziona Xcode completo e consenti a Go di scegliere gli strumenti. La prima compilazione scarica le dipendenze nelle versioni fissate.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

Per una sola piattaforma sostituisci `both` con `android` o `ios`.

### Risultati della compilazione

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Avvio e test

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

In Xcode scegli il team, un ID bundle disponibile e un dispositivo. Usa il tuo certificato di sviluppo.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Mini app incluse**

```sh
yarn --cwd miniapps test
```

Per modificare i file della versione community, intervieni sugli originali `.in` in `community/source/` ed esegui `python3.12 community/setup.py`.

Apri l’IDE dopo la prima compilazione.

<a name="map"></a>

## Mappa del repository

### Il percorso di una foto nel backup

1. **Scegliere gli album** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Pianificare ed eseguire il backup** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Accedere alla libreria foto** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Struttura delle cartelle

- **Interfacce native** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Logica condivisa** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API di piattaforma** [`platform-sdk/`](../../platform-sdk/)
- **Mini app incluse** [`miniapps/README.md`](../../miniapps/README.md) Connessione e accesso · Download · Telecamere · Gestione · Condivisione di rete · Spazio di sincronizzazione
- **Script e file di compilazione** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Versioni delle dipendenze** [`native/locks/`](../../native/locks/)

### Documentazione

[Progettazione](../../docs/design.md) · [Test di accettazione](../../docs/acceptance.md) · [Come contribuire](../../CONTRIBUTING.md) · [Accordo per i collaboratori](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/it/">Sito web</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/it/">Configura il NAS</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/it/">Guida per smartphone</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/it/support/">Assistenza</a></p>

### Risoluzione dei problemi

- **Compilazione rapida** Verifica le versioni degli strumenti e i percorsi dell’SDK. Conserva le modifiche locali ai file generati.
- **Connessione e account** In alternativa, inserisci l'indirizzo completo mostrato dal NAS, incluso il protocollo e la porta. Il nome ti aiuta a riconoscere il dispositivo e non può sostituire l'indirizzo.
- **Backup delle foto** Seleziona a seconda delle necessità "Solo Wi-Fi" e "Solo ricarica". Quando si attiva "Solo Wi-Fi" è necessario connettersi a Wi-Fi per il trasferimento; "Solo ricarica" limita solo il backup automatico.
- **Aggiornamenti software** Se non è disponibile alcun aggiornamento, non è necessaria alcuna azione. Se l'aggiornamento fallisce, controlla Diagnostica ed esporta i log se necessario. Non devi inizializzare di nuovo il NAS.

<a name="license"></a>

## License · Licenza

**Codice FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Puoi usare, modificare e distribuire il codice di FlashNAS Mobile anche per scopi commerciali. In caso di distribuzione, fornisci il sorgente corrispondente secondo la licenza. Se la versione modificata consente interazioni in rete, offri in modo ben visibile a tutti gli utenti che interagiscono da remoto l’accesso gratuito al sorgente corrispondente.

**[Licenza commerciale](../../COMMERCIAL.md)** L’AGPL consente l’uso commerciale. Contattaci per condizioni diverse in caso di integrazioni proprietarie, preinstallazione o distribuzione OEM.

**[Politica sui marchi](../../TRADEMARK.md)** La politica sui marchi disciplina l’uso del nome e del logo di FlashNAS. I componenti di terze parti mantengono le loro licenze.

[Licenza del codice sorgente](../../LICENSE) · [Componenti di terze parti](../../THIRD-PARTY.md) · [Come contribuire](../../CONTRIBUTING.md) · [Accordo per i collaboratori](../../CLA.md) · [Segnala un problema di sicurezza](../../SECURITY.md)
