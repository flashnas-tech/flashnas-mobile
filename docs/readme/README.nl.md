# FlashNAS Mobile

FlashNAS maakt van je computer thuis een NAS. Op je iPhone of Android-telefoon kun je bestanden beheren, albums bekijken, muziek en video's afspelen en back-ups maken van foto's en video's. Ook kun je netwerkshares, synchronisatie en camera's beheren. Je bestanden staan in een map naar keuze op je computer.

<a name="install"></a>

**[Downloaden](https://flashnas.tech/nl/download/)** · [Officiële website](https://flashnas.tech/nl/) · [▶ Bekijk de introductievideo van FlashNAS](https://flashnas.tech/nl/#overview) · [Video-instructies](https://flashnas.tech/nl/tutorials/)

<p align="center"><a href="https://flashnas.tech/nl/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <strong>Nederlands</strong> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Wegwijs in de repository](#map) · [FlashNAS bouwen vanuit de broncode](#development) · [License · Licentie](#license)

## Bouwen vanuit dezelfde broncode

De officiële mobiele installatiepakketten en lokale builds gebruiken dezelfde volledige broncode van de client. Wil je een specifieke release bouwen, check dan de bijbehorende tag uit en volg de instructies die daarin staan. De hostsoftware heeft een aparte licentie. De broncode ervan staat niet in deze repository.

[FlashNAS bouwen vanuit de broncode](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Autorisatie voor cloudverzoeken** Officiële builds bevatten autorisatiegegevens die bij de betreffende versie horen. De app gebruikt deze gegevens voor beveiligde cloudverzoeken, bijvoorbeeld wanneer je feedback verstuurt vanaf je telefoon. Je kunt de app zelf bouwen zonder deze gegevens. Als je verbinding maakt met je eigen NAS, zijn de clientfuncties en de regels voor accountrechten hetzelfde als in de officiële versie.

**De app ondertekenen** De repository bevat geen ondertekeningssleutels of certificaten van de officiële releases. Onderteken de app voor installatie met je eigen ondertekeningsgegevens. Op Android is voor het bijwerken van een bestaande installatie een compatibele handtekening vereist. Voor installatie op een fysiek iOS-apparaat heb je ook een bijbehorend provisioningprofiel nodig.

<a name="map"></a>

## Wegwijs in de repository

De Android- en iOS-apps gebruiken native interfaces. Via Kotlin Multiplatform delen ze de logica voor apparaatverbindingen, accounts, bestanden en media, overdrachtstaken en back-ups. Zes meegeleverde mini-apps gebruiken de client-API om toegang te krijgen tot hostfuncties.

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
  K -.-> Q["ClientCloud · Autorisatie voor cloudverzoeken"]
```

### Mappenstructuur

- **Native schermen** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Gedeelde logica** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **Platform-API’s** [`platform-sdk/`](../../platform-sdk/)
- **Meegeleverde mini-apps** [`miniapps/README.md`](../../miniapps/README.md) [Verbinding & toegang](../../miniapps/src/Access.svelte) · [Downloads](../../miniapps/src/Downloads.svelte) · [Camera's](../../miniapps/src/Nvr.svelte) · [Netwerk delen](../../miniapps/src/Network.svelte) · [Beheer](../../miniapps/src/Management.svelte) · [Synchronisatieruimte](../../miniapps/src/Sync.svelte)
- **Buildscripts en invoer** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versies van afhankelijkheden** [`native/locks/`](../../native/locks/)

### Documentatie

[Ontwerp](../../docs/design.md) · [Acceptatietests](../../docs/acceptance.md) · [Bijdragen](../../CONTRIBUTING.md) · [Bijdragersovereenkomst](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## FlashNAS bouwen vanuit de broncode

Bouw eerst op een Mac met Apple silicon voordat je het project opent. Selecteer de volledige Xcode-installatie en laat Go de toolchain kiezen. De eerste build downloadt vastgelegde afhankelijkheden.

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
