# FlashNAS Mobile

FlashNAS を使えば、自宅のパソコンが NAS になります。iPhone や Android スマートフォンでファイルの管理、アルバムの閲覧、音楽や動画の再生、写真や動画のバックアップができ、ネットワーク共有、同期、カメラも管理できます。ファイルはパソコンの指定したフォルダに保存されます。

<a name="install"></a>

**[ダウンロード](https://flashnas.tech/ja/download/)** · [公式サイト](https://flashnas.tech/ja/) · [▶ FlashNAS の紹介動画を見る](https://flashnas.tech/ja/#overview) · [動画チュートリアル](https://flashnas.tech/ja/tutorials/)

<p align="center"><a href="https://flashnas.tech/ja/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <strong>日本語</strong> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[リポジトリの構成](#map) · [ソースから FlashNAS をビルドする](#development) · [License · ライセンス](#license)

## 同じソースコードからビルド

公式モバイル版の配布パッケージとローカルビルドは、どちらも同じクライアントのソースコード一式を使用します。特定のリリースをビルドするには、対応するタグをチェックアウトし、そのタグに含まれる手順に従ってください。ホストソフトウェアには別のライセンスが適用され、そのソースコードはこのリポジトリには含まれていません。

[ソースから FlashNAS をビルドする](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**クラウド認可** 公式ビルドには、リリースに対応する認可情報が組み込まれます。アプリはこの情報を、スマートフォンからのフィードバック送信など、保護されたクラウドリクエストに使用します。ご自身でビルドする際に、この情報は不要です。ご自身の NAS に接続するときのクライアント機能とアカウント権限のルールは公式版と同じです。

**アプリの署名** リポジトリには公式リリースの署名鍵や証明書は含まれていません。ご自身の署名資格情報でアプリに署名してからインストールしてください。Android で上書き更新するには互換性のある署名が必要です。iOS の実機にインストールするには、対応するプロビジョニングプロファイルも必要です。

<a name="map"></a>

## リポジトリの構成

Android 版と iOS 版はネイティブ UI を採用しています。デバイス接続、アカウント、ファイルとメディア、転送タスク、バックアップの処理は Kotlin Multiplatform で共有しています。同梱のミニアプリ 6 本はクライアント API を介してホストの機能を利用します。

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
  K -.-> Q["ClientCloud · クラウド認可"]
```

### ディレクトリの役割

- **ネイティブ画面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共通ロジック** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **プラットフォーム API** [`platform-sdk/`](../../platform-sdk/)
- **同梱ミニアプリ** [`miniapps/README.md`](../../miniapps/README.md) [接続とアクセス](../../miniapps/src/Access.svelte) · [ダウンロード](../../miniapps/src/Downloads.svelte) · [カメラ](../../miniapps/src/Nvr.svelte) · [ネットワーク共有](../../miniapps/src/Network.svelte) · [管理](../../miniapps/src/Management.svelte) · [同期スペース](../../miniapps/src/Sync.svelte)
- **ビルドスクリプトと入力** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **依存関係のバージョン** [`native/locks/`](../../native/locks/)

### ドキュメント

[設計](../../docs/design.md) · [受け入れテスト](../../docs/acceptance.md) · [貢献ガイド](../../CONTRIBUTING.md) · [貢献者ライセンス契約](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## ソースから FlashNAS をビルドする

Apple シリコン搭載の Mac で一度ビルドしてからプロジェクトを開きます。完全版の Xcode を選び、Go のツールチェーン自動選択を有効にします。初回は固定バージョンの依存関係を取得します。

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

片方だけをビルドするには `both` を `android` または `ios` に変更します。

### ビルドの出力先

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 実行とテスト

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

実機にインストールする場合は、Xcode でこの ID に対応する開発チームとプロビジョニングプロファイルを選びます。

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**同梱ミニアプリ**

```sh
yarn --cwd miniapps test
```

`client/source/` の元ファイルを編集し、`python3.12 tools/prepare_client.py` で不足分を作成します。既存ファイルと内容が異なる場合は処理が止まります。

初回ビルド後に IDE を開きます。

<a name="license"></a>

## License · ライセンス

**FlashNAS のコード** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

FlashNAS Mobile 独自のコードは、商用を含めて利用、改変、再配布できます。配布時にはライセンスの定めに従い、対応するソースを提供してください。改変版がネットワーク経由の対話に対応する場合、リモートで対話するすべての利用者に、対応するソースを無償で入手する方法を目立つ形で提示してください。

**[商用ライセンス](../../COMMERCIAL.md)** AGPL を守れば商用利用できます。非公開製品への組み込み、プリインストール、OEM 向けに別の条件が必要な場合はご相談ください。

**[ブランドポリシー](../../TRADEMARK.md)** FlashNAS の名称とロゴにはブランドポリシーが適用されます。第三者のコンポーネントにはそれぞれのライセンスが適用されます。

[ソースコードのライセンス](../../LICENSE) · [サードパーティ製コンポーネント](../../THIRD-PARTY.md) · [貢献ガイド](../../CONTRIBUTING.md) · [貢献者ライセンス契約](../../CLA.md) · [セキュリティ問題の報告](../../SECURITY.md)
