# FlashNAS Mobile

FlashNAS macht deinen Computer zu Hause zum NAS. Wähle Alben auf deinem iPhone oder Android-Smartphone aus. Die Fotos und Videos werden in einem Ordner deiner Wahl auf deinem Computer gesichert. Die Originale kannst du direkt im Dateimanager öffnen.

<a name="install"></a>

**[Download](https://flashnas.tech/de/download/)** · [Offizielle Website](https://flashnas.tech/de/) · [▶ FlashNAS im Video kennenlernen](https://flashnas.tech/de/#overview) · [Videoanleitungen](https://flashnas.tech/de/tutorials/)

<p align="center"><a href="https://flashnas.tech/de/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <strong>Deutsch</strong> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Wegweiser zum Repository](#map) · [FlashNAS aus dem Quellcode erstellen](#development) · [License · Lizenz](#license)

<a name="map"></a>

## Wegweiser zum Repository

Die mobilen Apps nutzen Kotlin Multiplatform für die gemeinsame Backup-Logik. Für den Zugriff auf Fotos verwenden die Android- und iOS-Apps die nativen Benutzeroberflächen und System-APIs der jeweiligen Plattform. Die Hostsoftware ist separat lizenziert. Ihr Quellcode ist in diesem Repository nicht enthalten.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Der Weg eines Fotos zur Sicherung

1. **Alben wählen** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Auf die Mediathek zugreifen** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Sicherung planen und ausführen** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Verzeichnisse

- **Native Oberflächen** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Gemeinsame Logik** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Plattform-APIs** [`platform-sdk/`](../../platform-sdk/)
- **Mitgelieferte Mini-Apps** [`miniapps/README.md`](../../miniapps/README.md) Verbindung und Zugriff · Downloads · Kameras · Verwaltung · Netzwerkfreigaben · Synchronisationsordner
- **Build-Skripte und Eingaben** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Abhängigkeitsversionen** [`native/locks/`](../../native/locks/)

### Dokumentation

[Entwurf](../../docs/design.md) · [Abnahmetests](../../docs/acceptance.md) · [Mitwirken](../../CONTRIBUTING.md) · [Vereinbarung für Mitwirkende](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## FlashNAS aus dem Quellcode erstellen

[FlashNAS aus dem Quellcode erstellen](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android und iOS verwenden denselben Client-Quellcode und die App-ID `tech.flashnas.client`. Die offizielle CI wählt eine bereits in der Cloud registrierte Autorisierung aus und bindet die zugehörigen Daten für die Zielversion ein. Geschützte Dienste benötigen die zugehörige Autorisierung. Der vollständige Client lässt sich lokal erstellen.

Erstelle den ersten Build auf einem Mac mit Apple-Chip, bevor du das Projekt öffnest. Wähle das vollständige Xcode und erlaube Go die automatische Toolchain-Auswahl. Der Build lädt festgelegte Abhängigkeiten herunter.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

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
