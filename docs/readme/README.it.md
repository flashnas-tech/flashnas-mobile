# FlashNAS Mobile

FlashNAS trasforma il computer di casa in un NAS. Da iPhone o da un telefono Android puoi gestire i file, sfogliare gli album, riprodurre musica e video, eseguire il backup di foto e video e gestire condivisioni di rete, sincronizzazione e videocamere. I file vengono salvati in una cartella a tua scelta sul computer.

<a name="install"></a>

**[Scarica](https://flashnas.tech/it/download/)** · [Sito ufficiale](https://flashnas.tech/it/) · [▶ Guarda il video di presentazione di FlashNAS](https://flashnas.tech/it/#overview) · [Video tutorial](https://flashnas.tech/it/tutorials/)

<p align="center"><a href="https://flashnas.tech/it/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <strong>Italiano</strong> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Mappa del repository](#map) · [Compilare FlashNAS dai sorgenti](#development) · [License · Licenza](#license)

## Compilare dallo stesso codice sorgente

I pacchetti di installazione ufficiali per dispositivi mobili e le build locali utilizzano lo stesso codice sorgente completo del client. Per compilare una versione specifica, esegui il checkout del tag corrispondente e segui le istruzioni che contiene. Il software host ha una licenza separata. Il suo codice sorgente non è incluso in questo repository.

[Compilare FlashNAS dai sorgenti](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Autorizzazione delle richieste cloud** Le build ufficiali includono dati di autorizzazione specifici per ciascuna versione. L’app li usa per le richieste cloud protette, ad esempio per inviare feedback dal telefono. Puoi compilare l’app senza questi dati. Quando ti connetti al tuo NAS, le funzionalità del client e le regole sui permessi degli account sono le stesse della versione ufficiale.

**Firma dell’app** Il repository non contiene le chiavi o i certificati di firma delle versioni ufficiali. Firma l’app con le tue credenziali prima di installarla. Su Android, per aggiornare un’installazione esistente serve una firma compatibile. Su iOS, per installare l’app su un dispositivo fisico serve anche un profilo di provisioning corrispondente.

<a name="map"></a>

## Mappa del repository

Le app Android e iOS usano interfacce native. Con Kotlin Multiplatform condividono la logica per le connessioni ai dispositivi, gli account, i file e i contenuti multimediali, le attività di trasferimento e i backup. Sei mini app incluse accedono alle funzioni dell’host tramite l’API del client.

```mermaid
flowchart TD
  A["Android · androidApp"] --> K["Kotlin Multiplatform · shared"]
  I["iOS · iosApp"] --> K
  M["miniapps · Svelte"] --> B["mobile/miniapp"]
  B --> K
  K --> C["client · app"]
  K --> F["fs · media"]
  K --> T["task · backup"]
  K --> P["protocol · MobileClient"]
  P --> N["FlashNAS Host"]
  K -.-> Q["ClientCloud · Autorizzazione delle richieste cloud"]
```

### Struttura delle cartelle

- **Interfacce native** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Logica condivisa** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **API di piattaforma** [`platform-sdk/`](../../platform-sdk/)
- **Mini app incluse** [`miniapps/README.md`](../../miniapps/README.md) [Connessione e accesso](../../miniapps/src/Access.svelte) · [Download](../../miniapps/src/Downloads.svelte) · [Telecamere](../../miniapps/src/Nvr.svelte) · [Condivisione di rete](../../miniapps/src/Network.svelte) · [Gestione](../../miniapps/src/Management.svelte) · [Spazio di sincronizzazione](../../miniapps/src/Sync.svelte)
- **Script e file di compilazione** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versioni delle dipendenze** [`native/locks/`](../../native/locks/)

### Documentazione

[Progettazione](../../docs/design.md) · [Test di accettazione](../../docs/acceptance.md) · [Come contribuire](../../CONTRIBUTING.md) · [Accordo per i collaboratori](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Compilare FlashNAS dai sorgenti

Compila su un Mac con chip Apple prima di aprire il progetto. Seleziona Xcode completo e consenti a Go di scegliere gli strumenti. La prima compilazione scarica le dipendenze nelle versioni fissate.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

**Android 5.0.4 · ARM64 · `--unsigned-release`**

```sh
git clone --branch android-v5.0.4 --single-branch https://github.com/flashnas-tech/flashnas-mobile.git flashnas-5.0.4
cd flashnas-5.0.4
python3.12 tools/build_client.py android --unsigned-release
```

`androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk`

**`main` · Android + iOS · Debug**

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

Per una sola piattaforma sostituisci `both` con `android` o `ios`.

### Risultati della compilazione

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Avvio e test

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Per installare l’app sul dispositivo, scegli in Xcode un team e un profilo di provisioning compatibili con questo identificativo.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Mini app incluse**

```sh
yarn --cwd miniapps test
```

Modifica gli originali in `client/source/` ed esegui `python3.12 tools/prepare_client.py` per creare i file mancanti. Lo script si ferma se i file locali sono diversi.

Apri l’IDE dopo la prima compilazione.

<a name="license"></a>

## License · Licenza

**Codice FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Puoi usare, modificare e distribuire il codice di FlashNAS Mobile anche per scopi commerciali. In caso di distribuzione, fornisci il sorgente corrispondente secondo la licenza. Se la versione modificata consente interazioni in rete, offri in modo ben visibile a tutti gli utenti che interagiscono da remoto l’accesso gratuito al sorgente corrispondente.

**[Licenza commerciale](../../COMMERCIAL.md)** L’AGPL consente l’uso commerciale. Contattaci per condizioni diverse in caso di integrazioni proprietarie, preinstallazione o distribuzione OEM.

**[Politica sui marchi](../../TRADEMARK.md)** La politica sui marchi disciplina l’uso del nome e del logo di FlashNAS. I componenti di terze parti mantengono le loro licenze.

[Licenza del codice sorgente](../../LICENSE) · [Componenti di terze parti](../../THIRD-PARTY.md) · [Come contribuire](../../CONTRIBUTING.md) · [Accordo per i collaboratori](../../CLA.md) · [Segnala un problema di sicurezza](../../SECURITY.md)
