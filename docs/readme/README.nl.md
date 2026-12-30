# FlashNAS Mobile

FlashNAS maakt van je computer thuis een NAS. Kies albums op je iPhone of Android-telefoon om een back-up van de foto's en video's te maken in een map naar keuze op je computer. Je kunt de originele bestanden rechtstreeks openen in je bestandsbeheerder.

<a name="install"></a>

**[Downloaden](https://flashnas.tech/nl/download/)** · [Officiële website](https://flashnas.tech/nl/) · [▶ Bekijk de introductievideo van FlashNAS](https://flashnas.tech/nl/#overview) · [Video-instructies](https://flashnas.tech/nl/tutorials/)

<p align="center"><a href="https://flashnas.tech/nl/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <strong>Nederlands</strong> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Wegwijs in de repository](#map) · [FlashNAS bouwen vanuit de broncode](#development) · [License · Licentie](#license)

<a name="map"></a>

## Wegwijs in de repository

De mobiele apps delen de back-uplogica via Kotlin Multiplatform. De Android- en iOS-apps gebruiken de native interfaces en systeem-API’s van hun eigen platform om foto's te openen. De hostsoftware heeft een aparte licentie. De broncode ervan staat niet in deze repository.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Volg een foto tijdens de back-up

1. **Albums kiezen** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Fotobibliotheek openen** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Back-up plannen en uitvoeren** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Mappenstructuur

- **Native schermen** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Gedeelde logica** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Platform-API’s** [`platform-sdk/`](../../platform-sdk/)
- **Meegeleverde mini-apps** [`miniapps/README.md`](../../miniapps/README.md) Verbinding & toegang · Downloads · Camera's · Beheer · Netwerk delen · Synchronisatieruimte
- **Buildscripts en invoer** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versies van afhankelijkheden** [`native/locks/`](../../native/locks/)

### Documentatie

[Ontwerp](../../docs/design.md) · [Acceptatietests](../../docs/acceptance.md) · [Bijdragen](../../CONTRIBUTING.md) · [Bijdragersovereenkomst](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## FlashNAS bouwen vanuit de broncode

[FlashNAS bouwen vanuit de broncode](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android en iOS gebruiken dezelfde broncode voor de client en dezelfde app-ID `tech.flashnas.client`. De officiële CI kiest een autorisatie die al in de cloud is geregistreerd en voegt de bijbehorende gegevens voor de doelversie toe. Beveiligde diensten vereisen de bijbehorende autorisatie. Je kunt de volledige client lokaal bouwen.

Bouw eerst op een Mac met Apple silicon voordat je het project opent. Selecteer de volledige Xcode-installatie en laat Go de toolchain kiezen. De eerste build downloadt vastgelegde afhankelijkheden.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

Vervang `both` door `android` of `ios` voor één platform.

### Buildresultaten

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Starten en testen

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Kies voor installatie op een toestel in Xcode een team en een inrichtingsprofiel die deze app-ID ondersteunen.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Meegeleverde mini-apps**

```sh
yarn --cwd miniapps test
```

Bewerk de originele bestanden in `client/source/`. Voer `python3.12 tools/prepare_client.py` uit om ontbrekende bestanden aan te maken. Het script stopt als lokale bestanden afwijken.

Open de IDE na de eerste build.

<a name="license"></a>

## License · Licentie

**FlashNAS-code** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Je mag de eigen code van FlashNAS Mobile gebruiken, aanpassen en verspreiden, ook voor commerciële doeleinden. Lever de bijbehorende broncode bij verspreiding volgens de licentie. Ondersteunt je gewijzigde versie interactie via een netwerk, bied dan iedereen die er op afstand mee werkt duidelijk zichtbaar gratis toegang tot de bijbehorende broncode.

**[Commerciële licentie](../../COMMERCIAL.md)** De AGPL staat commercieel gebruik toe. Neem contact op als je andere voorwaarden nodig hebt voor integratie in gesloten software, voorinstallatie of OEM-distributie.

**[Merkbeleid](../../TRADEMARK.md)** Voor de naam en het logo van FlashNAS geldt het merkbeleid. Voor onderdelen van derden gelden eigen licenties.

[Broncodelicentie](../../LICENSE) · [Onderdelen van derden](../../THIRD-PARTY.md) · [Bijdragen](../../CONTRIBUTING.md) · [Bijdragersovereenkomst](../../CLA.md) · [Beveiligingsprobleem melden](../../SECURITY.md)
