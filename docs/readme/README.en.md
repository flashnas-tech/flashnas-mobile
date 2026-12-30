# FlashNAS Mobile

FlashNAS turns a computer at home into a NAS. Pick albums on your iPhone or Android phone and a folder on your computer. FlashNAS backs up the photos and videos there, so you can open the originals in Finder or File Explorer.

<a name="install"></a>

**[Download](https://flashnas.tech/en/download/)** · [Official website](https://flashnas.tech/en/) · [▶ Watch the FlashNAS overview](https://flashnas.tech/en/#overview) · [Video tutorials](https://flashnas.tech/en/tutorials/)

<p align="center"><a href="https://flashnas.tech/en/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><strong>English</strong> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Repository map](#map) · [Build FlashNAS from source](#development) · [License](#license)

<a name="map"></a>

## Repository map

The mobile apps share backup logic through Kotlin Multiplatform. The Android and iOS apps each use native interfaces and system APIs to access photos. The host software is licensed separately. Its source code is outside this repository.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Follow a photo through backup

1. **Select albums** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Access the photo library** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Plan and run a backup** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Directory guide

- **Native interfaces** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Shared logic** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Platform APIs** [`platform-sdk/`](../../platform-sdk/)
- **Bundled mini apps** [`miniapps/README.md`](../../miniapps/README.md) Connection & access · Downloads · Cameras · Management · Network sharing · Sync space
- **Build scripts and inputs** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Dependency versions** [`native/locks/`](../../native/locks/)

### Documentation

[Design](../../docs/design.md) · [Acceptance checks](../../docs/acceptance.md) · [Contributing](../../CONTRIBUTING.md) · [Contributor agreement](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Build FlashNAS from source

[Build FlashNAS from source](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android and iOS use the same client source and app identifier, `tech.flashnas.client`. The official CI pipeline selects an authorization already registered with the cloud service and injects the material for the target version. Protected services require the corresponding authorization. Local builds include the full client code.

Build once on an Apple silicon Mac before opening the project. Select the full Xcode installation and allow Go to select its toolchain. The first build downloads pinned dependencies.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

For one platform, replace `both` with `android` or `ios`.

### Build outputs

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Run and test

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

For a device installation, select a team and a provisioning profile in Xcode that support this app identifier.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Bundled mini apps**

```sh
yarn --cwd miniapps test
```

Edit the originals in `client/source/`. Run `python3.12 tools/prepare_client.py` to fill missing files. The script stops if local files differ.

Build once before opening the IDE.

<a name="license"></a>

## License

**FlashNAS code** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

You may use, modify and distribute FlashNAS Mobile’s own code, including commercially. Provide Corresponding Source as required when distributing the program. If your modified version supports network interaction, prominently offer all users interacting with it remotely free access to its Corresponding Source.

**[Commercial licensing](../../COMMERCIAL.md)** Commercial use is permitted under the AGPL. Contact us if you need other terms for proprietary integration, preinstallation or OEM distribution.

**[Brand policy](../../TRADEMARK.md)** The FlashNAS name and logo are covered by the brand policy. Third-party components retain their own licenses.

[Source license](../../LICENSE) · [Third-party components](../../THIRD-PARTY.md) · [Contributing](../../CONTRIBUTING.md) · [Contributor agreement](../../CLA.md) · [Report a security issue](../../SECURITY.md)
