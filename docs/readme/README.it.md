# FlashNAS Mobile

FlashNAS trasforma il computer di casa in un NAS. Scegli gli album sul tuo iPhone o telefono Android per salvare una copia delle foto e dei video in una cartella a tua scelta sul computer. Puoi aprire gli originali direttamente dal gestore di file.

<a name="install"></a>

**[Scarica](https://flashnas.tech/it/download/)** · [Sito ufficiale](https://flashnas.tech/it/) · [▶ Guarda il video di presentazione di FlashNAS](https://flashnas.tech/it/#overview) · [Video tutorial](https://flashnas.tech/it/tutorials/)

<p align="center"><a href="https://flashnas.tech/it/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <strong>Italiano</strong> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Mappa del repository](#map) · [Compilare FlashNAS dai sorgenti](#development) · [License · Licenza](#license)

<a name="map"></a>

## Mappa del repository

Le app mobili condividono la logica di backup tramite Kotlin Multiplatform. Le app Android e iOS accedono alle foto usando le interfacce native e le API di sistema delle rispettive piattaforme. Il software host ha una licenza separata. Il suo codice sorgente non è incluso in questo repository.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Il percorso di una foto nel backup

1. **Scegliere gli album** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Accedere alla libreria foto** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Pianificare ed eseguire il backup** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Struttura delle cartelle

- **Interfacce native** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Logica condivisa** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API di piattaforma** [`platform-sdk/`](../../platform-sdk/)
- **Mini app incluse** [`miniapps/README.md`](../../miniapps/README.md) Connessione e accesso · Download · Telecamere · Gestione · Condivisione di rete · Spazio di sincronizzazione
- **Script e file di compilazione** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versioni delle dipendenze** [`native/locks/`](../../native/locks/)

### Documentazione

[Progettazione](../../docs/design.md) · [Test di accettazione](../../docs/acceptance.md) · [Come contribuire](../../CONTRIBUTING.md) · [Accordo per i collaboratori](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Compilare FlashNAS dai sorgenti

[Compilare FlashNAS dai sorgenti](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android e iOS condividono il codice del client e l’identificativo `tech.flashnas.client`. La CI ufficiale seleziona un’autorizzazione già registrata nel cloud e integra i dati per la versione di destinazione. I servizi protetti richiedono la relativa autorizzazione. Puoi compilare il client completo in locale.

Compila su un Mac con chip Apple prima di aprire il progetto. Seleziona Xcode completo e consenti a Go di scegliere gli strumenti. La prima compilazione scarica le dipendenze nelle versioni fissate.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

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
