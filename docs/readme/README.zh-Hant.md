<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS 是一套家用 NAS 軟體。在電腦上安裝後，選好硬碟上的資料夾，全家人的 iPhone 和 Android 手機就能透過家裡的 Wi-Fi 直接把照片和影片備份進去。不必另買 NAS 主機，也不用註冊雲端帳號。

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">下載</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hant/#walkthrough">操作圖解</a> &nbsp;·&nbsp; <a href="#development">快速建置</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hant/">官網</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">第三方元件</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <strong>繁體中文</strong> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **社群版原始碼**
>
> 這個儲存庫只提供 Android 和 iOS 用戶端的社群版原始碼。NAS 主機軟體須另行安裝，連線到自己的 NAS 仍須使用本機帳號並取得權限。[AGPL-3.0-only](../../LICENSE) · [商業授權](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">存進電腦的第一張照片</a> · <a href="#features">功能</a> · <a href="#install">安裝與更新</a> · <a href="#map">儲存庫導覽</a> · <a href="#community">交流與回饋</a></p>

<a name="first-photo"></a>

## 第一張照片備份到哪裡了？

1. **在電腦安裝** Windows 選 x64。Apple 晶片 Mac 開啟 DMG，把程式拖到「應用程式」。新建時選空的系統目錄，等服務啟動。照片存放位置稍後在手機上選。
2. **分清兩種 QR 碼** 尚未安裝？在 Mac 選「APP 下載碼」，用手機相機掃描。安裝後讓兩端連上同一網路。Mac 選「連線碼」，手機在 FlashNAS APP 選「掃描 QR 碼」掃描連線碼。首次使用請建立管理員帳號並設定個人資料夾，已有帳號可直接登入。
3. **備份一個相簿** 到「我 → 相簿備份」，允許存取照片，選來源相簿和目的地，點「立即備份」。完成後用 Finder 或檔案總管開啟原始檔。

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="Finder 顯示 IMG_0428.jpg 與檔案資訊。" width="100%"></a></p>

> **在 iPhone 上刪除照片會怎樣？**
>
> 照片完成備份後，從 iPhone 相簿刪除不會移除 NAS 上的副本。可到備份資料夾找回。

[看看照片存在哪裡](https://flashnas.tech/zh-Hant/#get-photo) · [主機設定](https://flashnas.tech/help/server-desktop/zh-Hant/) · [手機使用手冊](https://flashnas.tech/help/mobile-client/zh-Hant/)

<a name="features"></a>

## 功能

### 照片備份

- **下一張怎麼辦？** 開啟「自動備份」。手機允許 App 執行且符合 Wi-Fi 或充電設定時就會傳送新照片。電腦關機或睡眠時無法接收。
- 在頁面查看已完成和總數，也可以點擊右上角「備份記錄」查看具體任務。需要暫停時點「暫停」，之後點「繼續」。
- 將硬碟上「去年夏天」的資料夾設為相簿，原檔留在原處。手機的「全家最愛」備份後也能一起瀏覽。
- **換了手機，動態相片還能保留嗎？** FlashNAS 可辨識 iPhone 原況照片與支援的 Android 動態相片。相容的 Android 動態相片下載到 iPhone 後，可存為系統相簿中的一張原況照片。支援程度依機型及拍攝程式而異。 動態照片包含一張相片和一段短片，與 GIF 動畫的格式不同。

<details>
<summary><strong>照片儲存位置 · 備份條件</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="備份目的地 · 英文介面" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="相簿與 Wi-Fi · 簡體中文介面" width="44%"></a></p>

備份目的地 · 英文介面 · 相簿與 Wi-Fi · 簡體中文介面

</details>

### 檔案分享與傳輸

- 每個人用自己的 NAS 帳號備份到個人資料夾。想一起看時，把挑好的照片放進共用資料夾，再指定誰能開啟。
- 先開啟目的資料夾，用「檔案 → 新增 → 上傳檔案」選檔。查看傳輸紀錄，完成後在目的地開啟。
- 下載到手機：在檔案列表中長按一個檔案進入選擇狀態，勾選需要的檔案，點擊「下載」。Android 下載完成後，可在手機檔案管理軟體的「下載」中找到；系統要求選擇保存位置時，按提示選擇。
- 點擊檔案頁頂部的傳輸圖示，或開啟「我 → 任務記錄」，查看每個檔案的進度與結果。暫停的任務可以繼續，失敗的任務可以重試。

<details>
<summary><strong>SMB 檔案共享 · WebDAV</strong></summary>

1. 在網路共享頁面確認 SMB 已啟用，記下主機位址與共用名稱。
2. Mac 在 Finder 按 ⌘K 輸入 SMB 位址。Windows 在檔案總管的網址列輸入共用路徑。
3. 用自己的 NAS 帳號登入。每位家人能存取的檔案取決於各自的權限。

在手機 App 中開啟「更多 → 網路共享」，找到 WebDAV，複製完整網址。先讓手機、存取檔案的電腦和 NAS 連接在同一個家庭網路。

</details>

### 全文搜尋

FlashNAS 在本機為支援的文件建立索引。在簡體中文範例搜尋「末班渡轮」，就能找到行程中的那一段。

檔案與相簿頁的搜尋用來找 NAS 內容；「更多」裡的搜尋用來找功能。找不到時，先縮短關鍵詞再試，例如只搜「旅行」而不輸入完整檔案名。

### 資料夾同步

- 依照 FlashNAS 提示下載並安裝同步元件，等候就緒。
- **選取支援的 Android 資料夾與 NAS 目錄。雙方在線時，修改和刪除都會雙向同步。**
- iPhone 可備份相簿。同步僅限系統允許存取且已授權的資料夾，背景執行受系統限制。

### 遠端下載

- 在手機開啟遠端下載，新增連結。
- 選取目的地並送出。NAS 接收工作後可關閉 App，主機需保持在線。
- 在工作清單看進度、暫停或繼續。完成後到目的地開啟檔案。

<details>
<summary><strong>遠端下載</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="遠端下載" width="60%"></a></p>

</details>

### 攝影機管理

從即時影像回到錄影現場。

- 加入主機能連線的相容攝影機，確認 RTSP 等串流可用。
- 設定錄影資料夾和排程。保持主機與攝影機在線。
- 在手機選擇攝影機、日期與時間回放。保留時間受可用空間和位元率影響。
- 門口攝影機的錄影可保留在專屬相簿，不必混入所有照片。

<details>
<summary><strong>攝影機管理</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="攝影機管理" width="60%"></a></p>

</details>

### 連線與帳號

- 在電腦上複製連線連結，或從您信任的人處取得。在手機的連線畫面選擇「貼上」，並檢查顯示的裝置。
- 使用該 NAS 的帳號登入。若裝置身分不符，請停止操作並與擁有者確認。請勿在不熟悉的裝置上輸入密碼。

<a name="remote"></a>

## 出門在外如何連回家中的 NAS？

主機可以接手下載工作。出門後要存取檔案，還需要能連回家中 NAS 的網路。

- **官方版** 如果你已經使用 Tailscale，請確認手機能透過自己的 Tailscale 網路存取 NAS，然後在 App 中連線至該位址。若要使用 P2P 直連，請在主機上開啟 P2P，先用手機連上家裡的 Wi-Fi 登入一次。外出時，兩端的 IPv6 網路必須能互通，主機也要保持喚醒並連網。
- ngrok 是選用的第三方轉送服務，需要獨立帳號。請先核對隱私條款、流量限制和費用。

<a name="privacy"></a>

## 安全與隱私

- 完成初次設定後，只要家裡的裝置能互通，即使網際網路中斷或官網無法開啟，也能在區域網路內備份和開啟檔案。
- 清理手機前請先在電腦開啟原始檔。備份不會自動清除手機照片。重要檔案請另存一份。
- 也可以匯出記錄檔，在本機檢查並移除私人資訊，再決定是否附在給客服的電子郵件中。僅匯出不會傳送。

[隱私權政策](https://flashnas.tech/zh-Hant/privacy/) · [使用條款](https://flashnas.tech/zh-Hant/terms/)

<a name="install"></a>

## 安裝與更新

使用 Windows x64 或搭載 Apple 晶片的 Mac。第一次要連網準備元件。備份時保持電腦喚醒、服務執行、硬碟連接。

**[官方安裝檔](https://github.com/flashnas-tech/flashnas-releases)** 在最新發行說明中選擇適合裝置的安裝檔、商店或 TestFlight 連結。

- **用戶端** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS 服務端** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### 檢查與驗證更新

社群版請從原始碼重新建置，若需協助請透過官網聯絡。

- **NAS 服務端** 開啟電腦端「更多 → 軟體更新」，等待檢查完成。頁面會列出已安裝版本和可更新的版本。 需要更新時，先等待手機正在上傳或備份的任務完成，再點擊「更新並重新啟動」。頁面會顯示下載和安裝進度。
- **官方版 · Android APK** 在手機開啟「我 → 設定 → 關於」，點擊「檢查更新」。 發現新版本後，查看版本和更新說明，點擊「下載更新」。等待下載完成。
- 驗證失敗請停止安裝。透過商店或 TestFlight 安裝的版本，請從原管道更新。

<a name="cost"></a>

### NAS 服務端 · 免費試用 30 天 · 一次買斷

- 首位管理員的個人資料夾可用後，試用自動開始。本機記錄起訖時間，目前為 30 天，以 NAS 顯示的截止時間為準。到期不自動收費。
- 每份永久授權僅限同時在一台 NAS 上使用所購相容版本。
- 試用期滿且沒有有效授權時，寫入受限。已儲存的檔案仍可依權限讀取與匯出，您仍可匯入有效憑證。

[定價](https://flashnas.tech/zh-Hant/pricing/) · [使用條款](https://flashnas.tech/zh-Hant/terms/)

<a name="why"></a>

## 我們為何開發 FlashNAS

我們開發 FlashNAS，是想善用家中現有的電腦和硬碟。

家裡的硬碟還有空間，放得下照片、文件和錄影。

安裝應用程式並選擇資料夾，無須格式化、換系統或設定容器。電腦照常使用。

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="觀看夥伴短片" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">觀看夥伴短片</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hant/#walkthrough">操作圖解 · 6</a></p>

<a name="compare"></a>

## 家裡的檔案放哪裡？

|  | 專用 NAS | 雲端硬碟 | FlashNAS |
| --- | --- | --- | --- |
| 硬體 | 另購機箱和硬碟 | 服務商提供儲存空間 | 現有電腦和硬碟 |
| 設定 | 設定專用設備 | 登入服務 | 安裝應用程式並選取資料夾 |
| 檔案位置 | NAS 內的硬碟 | 服務商的伺服器 | 硬碟上的指定資料夾 |
| 後續費用 | 電費、硬碟與選用服務 | 依儲存方案計費 | 主機電費與硬碟，FlashNAS 不收月費 |

FlashNAS 專注於日常儲存。虛擬機器、容器與 RAID 請繼續使用原有工具管理。

<a name="community"></a>

## 交流與回饋

**官方版** 在手機開啟「我 → 聯絡我們」。說明發生時間、操作步驟與提示，例如備份停在哪張照片。

**社群版** [支援](https://flashnas.tech/zh-Hant/support/)

請勿公開連線碼、原始記錄或私人照片。安全問題請透過官網私下回報。

[回報安全問題](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/zh-Hant/support/">支援</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### 合作與第三方元件

媒體 (FFmpeg) · 同步 (Syncthing) · 下載 (Gopeed) · 攝影機 (go2rtc)

[支援](https://flashnas.tech/zh-Hant/support/) · [開源授權](https://flashnas.tech/zh-Hant/licenses/) · [第三方元件](../../THIRD-PARTY.md)

<a name="development"></a>

## 編譯社群版用戶端

社群版透過區域網路連線至自己的 NAS，應用程式識別碼為 `tech.flashnas.community`。

先在配備 Apple 晶片的 Mac 上完成首次建置，再開啟專案。選用完整的 Xcode，允許 Go 自動選擇工具鏈。首次建置會下載鎖定版本的相依套件。

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

若只建置一個平台，請將 `both` 改為 `android` 或 `ios`。

### 建置產物

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 執行與測試

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

在 Xcode 選擇開發團隊、可用的套件識別碼及裝置，再使用自己的開發憑證執行。

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**隨附小程式**

```sh
yarn --cwd miniapps test
```

修改社群版專用檔案時，請編輯 `community/source/` 下的 `.in` 原檔，然後執行 `python3.12 community/setup.py`。

首次建置後再開啟 IDE。

<a name="map"></a>

## 儲存庫導覽

### 從一張照片瞭解備份

1. **選擇相簿** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **規劃及執行備份** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **存取系統相簿** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### 目錄分工

- **原生介面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共用邏輯** [`shared/`](../../shared/) · Kotlin Multiplatform
- **平台介面** [`platform-sdk/`](../../platform-sdk/)
- **隨附小程式** [`miniapps/README.md`](../../miniapps/README.md) 連線與存取 · 遠端下載 · 攝影機 · 管理 · 網路共享 · 同步空間
- **建置腳本與輸入** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **相依套件版本** [`native/locks/`](../../native/locks/)

### 文件

[設計](../../docs/design.md) · [驗收](../../docs/acceptance.md) · [貢獻指南](../../CONTRIBUTING.md) · [貢獻者授權協議](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/zh-Hant/">官網</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/zh-Hant/">主機設定</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/zh-Hant/">手機使用手冊</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hant/support/">支援</a></p>

### 疑難排解

- **快速建置** 請先檢查工具版本和 SDK 路徑，並保留對產生檔案所做的本機變更。
- **連線與帳號** 或者，輸入 NAS 顯示的完整位址，包括通訊協定與連接埠。名稱有助於辨識裝置，但無法取代位址。
- **照片備份** 按需要選擇「僅 Wi-Fi」和「僅充電」。開啟「僅 Wi-Fi」時要連接 Wi-Fi 才能傳輸；「僅充電」只限制自動備份。
- **軟體更新** 若沒有可用的更新，則無需進行任何操作。若更新失敗，請檢查「診斷」，必要時匯出記錄檔。您不需要重新初始化 NAS。

<a name="license"></a>

## License · 使用授權

**自有程式碼** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

你可以使用、修改、散布 FlashNAS Mobile 自有程式碼，也可以商用。散布程式時請依條款提供對應原始碼。若修改版支援網路互動，請醒目地向所有與該版本遠端互動的使用者提供免費取得對應原始碼的途徑。

**[商業授權](../../COMMERCIAL.md)** 遵守 AGPL 即可商用。若閉源整合、裝置預載或 OEM 客製需要其他條款，歡迎洽談。

**[品牌使用政策](../../TRADEMARK.md)** FlashNAS 名稱與標誌的使用須遵循品牌使用政策。第三方元件遵循各自的授權條款。

[原始碼授權](../../LICENSE) · [第三方元件](../../THIRD-PARTY.md) · [貢獻指南](../../CONTRIBUTING.md) · [貢獻者授權協議](../../CLA.md) · [回報安全問題](../../SECURITY.md)
