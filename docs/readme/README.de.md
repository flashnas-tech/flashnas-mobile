# FlashNAS Mobile

FlashNAS macht deinen Computer zu Hause zum NAS. Auf deinem iPhone oder Android-Smartphone kannst du Dateien verwalten, Alben durchsehen, Musik und Videos abspielen, Fotos und Videos sichern sowie Netzwerkfreigaben, Synchronisierung und Kameras verwalten. Deine Dateien liegen in einem Ordner deiner Wahl auf dem Computer.

<a name="install"></a>

**[Download](https://flashnas.tech/de/download/)** · [Offizielle Website](https://flashnas.tech/de/) · [▶ FlashNAS im Video kennenlernen](https://flashnas.tech/de/#overview) · [Videoanleitungen](https://flashnas.tech/de/tutorials/)

<p align="center"><a href="https://flashnas.tech/de/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <strong>Deutsch</strong> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Wegweiser zum Repository](#map) · [FlashNAS aus dem Quellcode erstellen](#development) · [License · Lizenz](#license)

## Aus demselben Quellcode bauen

Die offiziellen Installationspakete der mobilen Apps und lokale Builds verwenden denselben vollständigen Client-Quellcode. Um eine bestimmte Version zu bauen, checke das zugehörige Tag aus und folge der dort enthaltenen Anleitung. Die Hostsoftware ist separat lizenziert. Ihr Quellcode ist in diesem Repository nicht enthalten.

[FlashNAS aus dem Quellcode erstellen](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Autorisierung für Cloud-Anfragen** Offizielle Builds enthalten versionsspezifische Autorisierungsdaten. Die App verwendet sie für geschützte Cloud-Anfragen, etwa beim Senden von Feedback über das Smartphone. Für eigene Builds benötigen Sie diese Daten nicht. Bei der Verbindung mit Ihrem eigenen NAS stehen dieselben Clientfunktionen zur Verfügung und es gelten dieselben Kontoberechtigungen wie in der offiziellen Version.

**App-Signierung** Das Repository enthält weder die Signaturschlüssel noch die Zertifikate der offiziellen Releases. Signieren Sie die App vor der Installation mit Ihren eigenen Anmeldedaten für die Codesignatur. Unter Android erfordert die Aktualisierung einer vorhandenen Installation eine kompatible Signatur. Für die Installation auf einem physischen iOS-Gerät benötigen Sie zusätzlich ein passendes Provisioning-Profil.

<a name="map"></a>

## Wegweiser zum Repository

Die Android- und iOS-Apps verwenden native Benutzeroberflächen. Über Kotlin Multiplatform teilen sie sich die Logik für Geräteverbindungen, Konten, Dateien und Medien, Übertragungsaufgaben und Backups. Sechs mitgelieferte Mini-Apps greifen über die Client-API auf Hostfunktionen zu.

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
  K -.-> Q["ClientCloud · Autorisierung für Cloud-Anfragen"]
```

### Verzeichnisse

- **Native Oberflächen** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Gemeinsame Logik** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **Plattform-APIs** [`platform-sdk/`](../../platform-sdk/)
- **Mitgelieferte Mini-Apps** [`miniapps/README.md`](../../miniapps/README.md) [Verbindung und Zugriff](../../miniapps/src/Access.svelte) · [Downloads](../../miniapps/src/Downloads.svelte) · [Kameras](../../miniapps/src/Nvr.svelte) · [Netzwerkfreigaben](../../miniapps/src/Network.svelte) · [Verwaltung](../../miniapps/src/Management.svelte) · [Synchronisationsordner](../../miniapps/src/Sync.svelte)
- **Build-Skripte und Eingaben** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Abhängigkeitsversionen** [`native/locks/`](../../native/locks/)

### Dokumentation

[Entwurf](../../docs/design.md) · [Abnahmetests](../../docs/acceptance.md) · [Mitwirken](../../CONTRIBUTING.md) · [Vereinbarung für Mitwirkende](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## FlashNAS aus dem Quellcode erstellen

Erstelle den ersten Build auf einem Mac mit Apple-Chip, bevor du das Projekt öffnest. Wähle das vollständige Xcode und erlaube Go die automatische Toolchain-Auswahl. Der Build lädt festgelegte Abhängigkeiten herunter.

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

Für nur eine Plattform ersetze `both` durch `android` oder `ios`.

### Build-Ergebnisse

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Starten und testen

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Wähle für die Installation in Xcode ein Team und ein Bereitstellungsprofil für diese App-ID.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Mitgelieferte Mini-Apps**

```sh
yarn --cwd miniapps test
```

Bearbeite die Originale in `client/source/`. Mit `python3.12 tools/prepare_client.py` ergänzt du fehlende Dateien. Bei abweichenden lokalen Dateien hält das Skript an.

Öffne die IDE nach dem ersten Build.

<a name="license"></a>

## License · Lizenz

**FlashNAS-Code** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Du darfst den eigenen Code von FlashNAS Mobile auch gewerblich nutzen, ändern und weitergeben. Stelle bei der Weitergabe den zugehörigen Quellcode gemäß Lizenz bereit. Unterstützt deine geänderte Version die Interaktion über ein Netzwerk, biete allen, die aus der Ferne mit ihr interagieren, gut sichtbar kostenlosen Zugriff auf den zugehörigen Quellcode an.

**[Kommerzielle Lizenz](../../COMMERCIAL.md)** Die AGPL erlaubt gewerbliche Nutzung. Für andere Bedingungen bei proprietärer Integration, Vorinstallation oder OEM-Vertrieb kontaktiere uns.

**[Markenrichtlinie](../../TRADEMARK.md)** Für den Namen und das Logo von FlashNAS gilt die Markenrichtlinie. Für Drittsoftware gelten eigene Lizenzen.

[Quellcodelizenz](../../LICENSE) · [Drittanbieterkomponenten](../../THIRD-PARTY.md) · [Mitwirken](../../CONTRIBUTING.md) · [Vereinbarung für Mitwirkende](../../CLA.md) · [Sicherheitsproblem melden](../../SECURITY.md)
