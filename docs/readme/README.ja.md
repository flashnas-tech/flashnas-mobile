# FlashNAS Mobile

FlashNAS を使えば、自宅のパソコンが NAS になります。iPhone や Android スマートフォンでアルバムを選ぶと、写真や動画がパソコンの指定したフォルダにバックアップされます。元のファイルはファイルマネージャーで直接開けます。

<a name="install"></a>

**[ダウンロード](https://flashnas.tech/ja/download/)** · [公式サイト](https://flashnas.tech/ja/) · [▶ FlashNAS の紹介動画を見る](https://flashnas.tech/ja/#overview) · [動画チュートリアル](https://flashnas.tech/ja/tutorials/)

<p align="center"><a href="https://flashnas.tech/ja/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <strong>日本語</strong> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[リポジトリの構成](#map) · [ソースから FlashNAS をビルドする](#development) · [License · ライセンス](#license)

<a name="map"></a>

## リポジトリの構成

モバイルアプリは Kotlin Multiplatform でバックアップ処理を共有しています。Android 版と iOS 版はそれぞれのネイティブ UI とシステム API を使って写真にアクセスします。ホストソフトウェアには別のライセンスが適用され、そのソースコードはこのリポジトリには含まれていません。

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### 写真のバックアップ処理をたどる

1. **アルバムを選ぶ** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **写真ライブラリにアクセスする** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **バックアップを計画・実行する** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### ディレクトリの役割

- **ネイティブ画面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共通ロジック** [`shared/`](../../shared/) · Kotlin Multiplatform
- **プラットフォーム API** [`platform-sdk/`](../../platform-sdk/)
- **同梱ミニアプリ** [`miniapps/README.md`](../../miniapps/README.md) 接続とアクセス · ダウンロード · カメラ · 管理 · ネットワーク共有 · 同期スペース
- **ビルドスクリプトと入力** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **依存関係のバージョン** [`native/locks/`](../../native/locks/)

### ドキュメント

[設計](../../docs/design.md) · [受け入れテスト](../../docs/acceptance.md) · [貢献ガイド](../../CONTRIBUTING.md) · [貢献者ライセンス契約](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## ソースから FlashNAS をビルドする

[ソースから FlashNAS をビルドする](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android と iOS は同じクライアントのソースを使い、アプリ ID はどちらも `tech.flashnas.client` です。公式 CI はクラウドに登録済みの認可情報を選択し、対象バージョン用のデータをビルドに組み込みます。保護されたサービスには対応する認証情報が必要です。ローカルでもクライアント全体をビルドできます。

Apple シリコン搭載の Mac で一度ビルドしてからプロジェクトを開きます。完全版の Xcode を選び、Go のツールチェーン自動選択を有効にします。初回は固定バージョンの依存関係を取得します。

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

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
