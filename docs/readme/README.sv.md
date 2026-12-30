# FlashNAS Mobile

FlashNAS gör din hemdator till en NAS. Välj album på din iPhone eller Android-telefon så säkerhetskopieras bilderna och videorna till en mapp som du väljer på datorn. Du kan öppna originalfilerna direkt i filhanteraren.

<a name="install"></a>

**[Ladda ner](https://flashnas.tech/sv/download/)** · [Officiell webbplats](https://flashnas.tech/sv/) · [▶ Se introduktionsfilmen om FlashNAS](https://flashnas.tech/sv/#overview) · [Videoguider](https://flashnas.tech/sv/tutorials/)

<p align="center"><a href="https://flashnas.tech/sv/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <strong>Svenska</strong> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Hitta i kodarkivet](#map) · [Bygg FlashNAS från källkoden](#development) · [License · Licens](#license)

<a name="map"></a>

## Hitta i kodarkivet

Mobilapparna delar logiken för säkerhetskopiering via Kotlin Multiplatform. Android- och iOS-apparna använder respektive plattforms egna gränssnitt och system-API:er för att komma åt bilder. Programvaran för värddatorn har en separat licens. Dess källkod ingår inte i det här kodförrådet.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Följ ett foto genom säkerhetskopieringen

1. **Välj album** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Öppna bildbiblioteket** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Planera och kör säkerhetskopieringen** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Katalogernas innehåll

- **Plattformsspecifika gränssnitt** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Delad logik** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Plattforms-API:er** [`platform-sdk/`](../../platform-sdk/)
- **Medföljande miniappar** [`miniapps/README.md`](../../miniapps/README.md) Anslutning & åtkomst · Hämtningar · Kameror · Hantering · Nätdelning · Synkroniseringsutrymme
- **Byggskript och indata** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Beroendeversioner** [`native/locks/`](../../native/locks/)

### Dokumentation

[Design](../../docs/design.md) · [Acceptanstester](../../docs/acceptance.md) · [Bidra](../../CONTRIBUTING.md) · [Avtal för bidragsgivare](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Bygg FlashNAS från källkoden

[Bygg FlashNAS från källkoden](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android och iOS använder samma källkod för klienten och samma app-ID, `tech.flashnas.client`. Den officiella CI-tjänsten väljer en behörighet som redan är registrerad i molnet och lägger till motsvarande uppgifter för målversionen. Skyddade tjänster kräver tillhörande behörighet. Hela klienten kan byggas lokalt.

Bygg först på en Mac med Apple-chip innan du öppnar projektet. Välj hela Xcode och låt Go välja verktygskedja. Första bygget hämtar låsta beroenden.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

För en enda plattform ersätter du `both` med `android` eller `ios`.

### Byggresultat

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Kör och testa

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

För installation på en enhet väljer du ett team och en etableringsprofil i Xcode som stöder detta app-ID.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Medföljande miniappar**

```sh
yarn --cwd miniapps test
```

Redigera originalen i `client/source/` och kör `python3.12 tools/prepare_client.py` för att skapa filer som saknas. Skriptet stannar om lokala filer skiljer sig från originalen.

Öppna utvecklingsmiljön efter första bygget.

<a name="license"></a>

## License · Licens

**FlashNAS-kod** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Du får använda, ändra och distribuera FlashNAS Mobiles egen kod även kommersiellt. Tillhandahåll motsvarande källkod enligt licensen vid distribution. Om din ändrade version stöder interaktion via nätverk ska du tydligt erbjuda alla som interagerar med den på distans kostnadsfri tillgång till motsvarande källkod.

**[Kommersiell licens](../../COMMERCIAL.md)** AGPL tillåter kommersiell användning. Kontakta oss om du behöver andra villkor för integration i sluten programvara, förinstallation eller OEM-distribution.

**[Varumärkespolicy](../../TRADEMARK.md)** Varumärkespolicyn gäller för namnet och logotypen för FlashNAS. Tredjepartskomponenter har egna licenser.

[Licens för källkoden](../../LICENSE) · [Tredjepartskomponenter](../../THIRD-PARTY.md) · [Bidra](../../CONTRIBUTING.md) · [Avtal för bidragsgivare](../../CLA.md) · [Rapportera ett säkerhetsproblem](../../SECURITY.md)
