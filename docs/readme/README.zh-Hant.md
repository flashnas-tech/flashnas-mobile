# FlashNAS Mobile

FlashNAS 把家裡的電腦變成 NAS。你可以用 iPhone 或 Android 手機管理檔案、瀏覽相簿、播放影音、備份照片和影片，也能管理網路共享、同步和攝影機。檔案會存在你指定的電腦資料夾中。

<a name="install"></a>

**[下載](https://flashnas.tech/zh-Hant/download/)** · [官方網站](https://flashnas.tech/zh-Hant/) · [▶ 觀看 FlashNAS 介紹影片](https://flashnas.tech/zh-Hant/#overview) · [教學影片](https://flashnas.tech/zh-Hant/tutorials/)

<p align="center"><a href="https://flashnas.tech/zh-Hant/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <strong>繁體中文</strong> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[儲存庫導覽](#map) · [從原始碼建置 FlashNAS](#development) · [License · 使用授權](#license)

## 使用同一份原始碼建置

官方行動版安裝套件與本機建置均使用同一份完整的用戶端原始碼。若要建置特定發行版本，請簽出對應的標籤，並依照該標籤中的說明操作。主機軟體獨立授權，原始碼未收錄於本儲存庫。

[從原始碼建置 FlashNAS](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**雲端授權** 官方版本在建置時會加入與該版本相符的授權資料，供應用程式發送受保護的雲端請求，例如從手機提交意見回饋。自行建置無需這些資料。連線至自己的 NAS 時，用戶端功能與帳號權限規則均與官方版本相同。

**應用程式簽署** 儲存庫未包含官方發行版的簽署金鑰或憑證。請使用自己的簽署憑證簽署應用程式後再安裝。Android 就地更新需要相容的簽章，在 iOS 實體裝置上安裝還需要相符的佈建描述檔。

<a name="map"></a>

## 儲存庫導覽

Android 和 iOS 版採用原生介面，透過 Kotlin Multiplatform 共用裝置連線、帳號、檔案與媒體、傳輸任務及備份邏輯。六個內建小程式透過用戶端介面存取主機功能。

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
  K -.-> Q["ClientCloud · 雲端授權"]
```

### 目錄分工

- **原生介面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共用邏輯** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **平台介面** [`platform-sdk/`](../../platform-sdk/)
- **隨附小程式** [`miniapps/README.md`](../../miniapps/README.md) [連線與存取](../../miniapps/src/Access.svelte) · [遠端下載](../../miniapps/src/Downloads.svelte) · [攝影機](../../miniapps/src/Nvr.svelte) · [網路共享](../../miniapps/src/Network.svelte) · [管理](../../miniapps/src/Management.svelte) · [同步空間](../../miniapps/src/Sync.svelte)
- **建置腳本與輸入** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **相依套件版本** [`native/locks/`](../../native/locks/)

### 文件

[設計](../../docs/design.md) · [驗收](../../docs/acceptance.md) · [貢獻指南](../../CONTRIBUTING.md) · [貢獻者授權協議](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## 從原始碼建置 FlashNAS

先在配備 Apple 晶片的 Mac 上完成首次建置，再開啟專案。選用完整的 Xcode，允許 Go 自動選擇工具鏈。首次建置會下載鎖定版本的相依套件。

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

若只建置一個平台，請將 `both` 改為 `android` 或 `ios`。

### 建置產物

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 執行與測試

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

若要安裝到裝置，請在 Xcode 選擇支援此識別碼的開發團隊及描述檔。

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**隨附小程式**

```sh
yarn --cwd miniapps test
```

請編輯 `client/source/` 下的原始檔，再執行 `python3.12 tools/prepare_client.py` 補齊缺少的檔案。若本機檔案內容不同，指令碼會停止。

首次建置後再開啟 IDE。

<a name="license"></a>

## License · 使用授權

**自有程式碼** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

你可以使用、修改、散布 FlashNAS Mobile 自有程式碼，也可以商用。散布程式時請依條款提供對應原始碼。若修改版支援網路互動，請醒目地向所有與該版本遠端互動的使用者提供免費取得對應原始碼的途徑。

**[商業授權](../../COMMERCIAL.md)** 遵守 AGPL 即可商用。若閉源整合、裝置預載或 OEM 客製需要其他條款，歡迎洽談。

**[品牌使用政策](../../TRADEMARK.md)** FlashNAS 名稱與標誌的使用須遵循品牌使用政策。第三方元件遵循各自的授權條款。

[原始碼授權](../../LICENSE) · [第三方元件](../../THIRD-PARTY.md) · [貢獻指南](../../CONTRIBUTING.md) · [貢獻者授權協議](../../CLA.md) · [回報安全問題](../../SECURITY.md)
