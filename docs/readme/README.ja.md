<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS は家庭用 NAS ソフトウェアです。パソコンにインストールし、ドライブ上のフォルダを選ぶと、家族の iPhone や Android スマートフォンから自宅の Wi-Fi 経由で写真や動画を直接バックアップできます。専用の NAS 機器もクラウドアカウントも不要です。

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">ダウンロード</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/ja/#walkthrough">図解ガイド</a> &nbsp;·&nbsp; <a href="#development">クイックビルド</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/ja/">ウェブサイト</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">サードパーティ製コンポーネント</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <strong>日本語</strong> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **コミュニティ版のソースコード**
>
> このリポジトリには Android・iOS 向けコミュニティ版クライアントのソースコードのみが含まれます。NAS ホストは別途インストールしてください。ご自分の NAS に接続するには、その NAS のアカウントと権限が必要です。[AGPL-3.0-only](../../LICENSE) · [商用ライセンス](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">パソコンに保存した最初の写真</a> · <a href="#features">機能</a> · <a href="#install">インストールと更新</a> · <a href="#map">リポジトリの構成</a> · <a href="#community">コミュニティとフィードバック</a></p>

<a name="first-photo"></a>

## 最初の写真はどこに保存される？

1. **パソコンにインストール** Windows は x64 を選びます。Apple シリコン搭載 Mac は DMG を開いてアプリを「アプリケーション」にドラッグします。新規の場合は空のシステムフォルダを選び、サービスの起動を待ちます。写真の保存先は後でスマホから選びます。
2. **2 つのコードを使い分ける** 未インストールなら Mac の「アプリ入手用 QR」をスマホのカメラで読み取ります。インストール後は同じネットワークに接続し、Mac の「接続コード」を FlashNAS APP の「QR コードをスキャン」で読み取ります。初回は管理者アカウントと個人フォルダを作成します。既存の方はログインします。
3. **アルバムをバックアップ** 「私 → アルバムバックアップ」で写真へのアクセスを許可し、アルバムと保存先を選んで「今すぐバックアップ」をタップ。完了後に Finder またはエクスプローラーで原本を開きます。

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="Finder で IMG_0428.jpg の詳細を表示。" width="100%"></a></p>

> **iPhone で写真を削除すると？**
>
> バックアップ完了後に iPhone のアルバムから写真を削除しても、NAS のバックアップフォルダにはコピーが残ります。

[写真の保存先を見る](https://flashnas.tech/ja/#get-photo) · [ホストの設定](https://flashnas.tech/help/server-desktop/ja/) · [スマホの使い方](https://flashnas.tech/help/mobile-client/ja/)

<a name="features"></a>

## 機能

### 写真のバックアップ

- **次の写真は？** 「自動バックアップ」を有効にします。スマホがアプリの実行を許可し、Wi-Fi や充電の条件を満たすと転送されます。電源オフやスリープ中のパソコンは受信できません。
- ページで完了数と総数を確認できます。また、右上の"バックアップ記録"をクリックして具体的なタスクを確認できます。一時停止する場合は"一時停止"をクリックし、その後"再開"をクリックします。
- ドライブの「去年の夏」フォルダを、元の写真を移動せずにアルバムにできます。スマホの「家族のお気に入り」もバックアップ後にまとめて見られます。
- **動きのある写真はどうなりますか？** iPhone の Live Photos と対応する Android のモーションフォトを認識します。対応形式なら iPhone の写真アプリに Live Photo として保存できます。機種やカメラアプリにより異なります。 モーションフォトは静止画と短い動画の組み合わせで、GIF アニメとは形式が異なります。

<details>
<summary><strong>写真の保存先 · バックアップ条件</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="保存先 · 英語画面" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="アルバムと Wi-Fi · 中国語画面" width="44%"></a></p>

保存先 · 英語画面 · アルバムと Wi-Fi · 中国語画面

</details>

### ファイル共有と転送

- 一人ずつ自分の NAS アカウントで個人フォルダにバックアップします。一緒に見たい写真だけを共有フォルダに入れ、アクセスできる人を指定します。
- 保存先を開き「ファイル → 追加 → ファイルのアップロード」でファイルを選びます。転送履歴を確認し、保存先で開きます。
- 携帯電話へのダウンロード：ファイルリストでファイルを長押しして選択状態にし、必要なファイルを勾选し、"ダウンロード"をクリックします。Android ではダウンロードが完了すると、携帯電話のファイル管理アプリの"ダウンロード"フォルダで見つかります。保存場所を選択するシステム要件には、指示に従って選択してください。
- ファイルページの上部の転送アイコンをクリックするか、"私 → タスク記録"を開き、各ファイルの進捗と結果を確認します。一時停止されたタスクは再開でき、失敗したタスクは再試行できます。

<details>
<summary><strong>SMB ファイル共有 · WebDAV</strong></summary>

1. ネットワーク共有で SMB が有効か確認し、ホストのアドレスと共有名を控えます。
2. Mac は Finder で ⌘K を押して SMB アドレスを入力します。Windows はエクスプローラーのアドレスバーに共有パスを入力します。
3. 自分の NAS アカウントでログインします。開けるファイルは各自の権限で決まります。

スマホアプリで「もっと → ネットワーク共有」を開き、WebDAV を見つけて完全なアドレスをコピーします。まず、スマホ、ファイルにアクセスするコンピュータ、NAS を同じ家庭ネットワークに接続します。

</details>

### 全文検索

FlashNAS が対応する書類の索引をパソコン内で作成します。英語の例で「last ferry」と検索すると旅程表の該当箇所が見つかります。

ファイルとアルバムページの検索は NAS コンテンツを検索するために使用されます。「もっと」内の検索は機能を検索するために使用されます。結果が見つからない場合は、キーワードを短くして再度試してください。例：完全なファイル名を入力せずに「旅行」とだけ検索します。

### フォルダ同期

- FlashNAS の案内に従って同期コンポーネントをダウンロードしてインストールし、準備が整うまで待ちます。
- **Android の対応フォルダと NAS のフォルダを選びます。両方がオンラインのとき、変更や削除が双方向に反映されます。**
- iPhone のアルバムをバックアップできます。同期できるのは OS が許可し、ユーザーがアクセスを認めたフォルダに限ります。バックグラウンドでの動作は OS によって制限されます。

### リモートダウンロード

- スマホのリモートダウンロードにリンクを追加します。
- 保存先を選んで送信します。NAS が受け付けたらアプリを閉じても構いません。ホストはオンラインにします。
- 一覧で進捗を確認し、必要に応じて一時停止や再開をします。完了後に保存先で開きます。

<details>
<summary><strong>リモートダウンロード</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="リモートダウンロード" width="60%"></a></p>

</details>

### カメラ管理

ライブ映像から録画へ。

- ホストから接続できる対応カメラを追加し、RTSP などの映像を確認します。
- 録画先とスケジュールを選び、ホストとカメラをオンラインにします。
- スマホでカメラと日時を指定して再生します。保存期間は空き容量やビットレートで変わります。
- 玄関カメラの録画をすべての写真から非表示にしても、専用のアルバムから見られます。

<details>
<summary><strong>カメラ管理</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="カメラ管理" width="60%"></a></p>

</details>

### 接続とアカウント

- コンピュータ上で接続リンクをコピーするか、信頼できる人から入手してください。スマートフォンの接続画面で「貼り付け」を選択し、表示されるデバイスを確認してください。
- そのNASのアカウントでサインインしてください。デバイスIDが一致しない場合は、操作を中止し、所有者に確認してください。見覚えのないデバイスにパスワードを入力しないでください。

<a name="remote"></a>

## 自宅の外からアクセスするには？

ダウンロードはホストに任せられます。外出先でファイルを開くには、自宅の NAS に接続できるネットワークが必要です。

- **公式版** Tailscale をお使いの場合は、ご自身の Tailscale ネットワークでスマートフォンから NAS に接続できることを確認し、アプリでそのアドレスに接続します。直接接続する場合はパソコンで P2P をオンにし、自宅の Wi-Fi で一度ログインします。外出先と自宅のネットワークが IPv6 で相互に通信できることが条件です。パソコンはスリープさせず、ネットワークに接続しておいてください。
- ngrok は任意の外部中継サービスです。別アカウントが必要です。プライバシー条件、転送量の上限、料金をご確認ください。

<a name="privacy"></a>

## セキュリティとプライバシー

- 初期設定後はインターネットや FlashNAS のサイトにつながらなくても、自宅の機器同士が通信できればバックアップやファイル閲覧ができます。
- スマホを整理する前にパソコンで原本を確認してください。バックアップではスマホの写真は消えません。大切なものは別にも保存してください。
- ログを書き出し、端末上で確認して個人情報を取り除いてから、サポート宛てのメールに添付するかどうかを決めることもできます。書き出すだけでは送信されません。

[プライバシー](https://flashnas.tech/ja/privacy/) · [利用規約](https://flashnas.tech/ja/terms/)

<a name="install"></a>

## インストールと更新

Windows x64 または Apple シリコン搭載 Mac が必要です。初期設定はネットに接続します。バックアップ中はスリープさせず、サービスを起動し、ディスクを接続しておきます。

**[公式ダウンロード](https://github.com/flashnas-tech/flashnas-releases)** 最新のリリースノートで、お使いの端末に合うインストーラ、ストア、または TestFlight のリンクを選びます。

- **モバイルアプリ** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS サーバー** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### 更新の確認と検証

コミュニティ版はソースから再ビルドして更新します。お問い合わせは公式サイトからお願いします。

- **NAS サーバー** コンピュータの「その他 → ソフトウェア更新」を開き、チェック完了を待ってください。ページにはインストール済みバージョンと更新可能なバージョンがリストされます。 更新が必要な場合は、まず携帯電話のアップロードまたはバックアップ作業が完了しているのを待ち、その後「更新して再起動」をクリックしてください。ページにはダウンロードとインストールの進捗が表示されます。
- **公式版 · Android APK** 「私 → 設定 → について」を開き、「更新の確認」をクリックします。 新しいバージョンが見つかった場合、バージョンと更新説明を確認し、「アップデートをダウンロード」をクリックします。ダウンロードが完了するのを待ちます。
- 検証に失敗した場合はインストールを中止してください。ストア版と TestFlight 版は入手先から更新します。

<a name="cost"></a>

### NAS サーバー · 30 日間無料 · 買い切り

- 最初の管理者の個人フォルダが使えるようになると試用が自動で始まります。開始と終了は NAS 内に記録されます。現在の期間は 30 日間です。期限は NAS でご確認ください。自動課金はありません。
- 永久ライセンスごとに、購入した互換性のあるバージョンを同時に使用できる NAS は 1 台です。
- 試用終了時に有効なライセンスがなければ書き込みが制限されます。権限の範囲内で既存ファイルの閲覧と書き出し、有効な証明書の読み込みは引き続き可能です。

[価格](https://flashnas.tech/ja/pricing/) · [利用規約](https://flashnas.tech/ja/terms/)

<a name="why"></a>

## FlashNAS を作った理由

自宅にあるパソコンとディスクを活用するために FlashNAS を開発しました。

自宅のドライブには、書類や写真、映像を保存できる空き容量がありました。

アプリをインストールしてフォルダを選択。ドライブの初期化や OS の入れ替え、コンテナの設定は不要です。パソコンは普段どおり使えます。

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="仲間の動画を見る" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">仲間の動画を見る</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/ja/#walkthrough">図解ガイド · 6</a></p>

<a name="compare"></a>

## 家族のファイルをどこに保存する？

|  | 専用 NAS | クラウドストレージ | FlashNAS |
| --- | --- | --- | --- |
| 機器 | 専用筐体とドライブ | 事業者のストレージ | 手持ちのパソコンとドライブ |
| 準備 | 専用機を設定 | サービスにログイン | アプリを入れてフォルダを選択 |
| 保存場所 | NAS 内のドライブ | 事業者のサーバー | 自分のドライブ内のフォルダ |
| 維持費 | 電気代、ドライブ、オプション | 契約プランによる | 電気代とドライブ代。FlashNAS の月額料金なし |

FlashNAS は日常のファイル保存に適しています。仮想マシン、コンテナ、RAID の管理には引き続き専用のツールをお使いください。

<a name="community"></a>

## コミュニティとフィードバック

**公式版** スマートフォンで「私 → お問い合わせ」を開きます。発生時刻、操作内容、表示されたメッセージを記入します。例えば、どの写真でバックアップが止まったかをお知らせください。

**コミュニティ版** [サポート](https://flashnas.tech/ja/support/)

接続コード、生のログ、個人の写真は公開しないでください。セキュリティの問題は公式サイトから非公開でご報告ください。

[セキュリティ問題の報告](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/ja/support/">サポート</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### 提携とサードパーティ製ソフトウェア

メディア (FFmpeg) · 同期 (Syncthing) · ダウンロード (Gopeed) · カメラ (go2rtc)

[サポート](https://flashnas.tech/ja/support/) · [オープンソース](https://flashnas.tech/ja/licenses/) · [サードパーティ製コンポーネント](../../THIRD-PARTY.md)

<a name="development"></a>

## コミュニティ版のビルド

コミュニティ版は LAN 内の自分の NAS に接続します。アプリ ID は `tech.flashnas.community` です。

Apple シリコン搭載の Mac で一度ビルドしてからプロジェクトを開きます。完全版の Xcode を選び、Go のツールチェーン自動選択を有効にします。初回は固定バージョンの依存関係を取得します。

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

片方だけをビルドするには `both` を `android` または `ios` に変更します。

### ビルドの出力先

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 実行とテスト

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

Xcode でチーム、利用可能なバンドル ID と端末を選択し、自分の開発用証明書で実行します。

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**同梱ミニアプリ**

```sh
yarn --cwd miniapps test
```

コミュニティ版固有の変更は `community/source/` 内の `.in` ファイルを編集し、`python3.12 community/setup.py` を実行します。

初回ビルド後に IDE を開きます。

<a name="map"></a>

## リポジトリの構成

### 写真のバックアップ処理をたどる

1. **アルバムを選ぶ** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **バックアップを計画・実行する** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **写真ライブラリにアクセスする** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### ディレクトリの役割

- **ネイティブ画面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共通ロジック** [`shared/`](../../shared/) · Kotlin Multiplatform
- **プラットフォーム API** [`platform-sdk/`](../../platform-sdk/)
- **同梱ミニアプリ** [`miniapps/README.md`](../../miniapps/README.md) 接続とアクセス · ダウンロード · カメラ · 管理 · ネットワーク共有 · 同期スペース
- **ビルドスクリプトと入力** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **依存関係のバージョン** [`native/locks/`](../../native/locks/)

### ドキュメント

[設計](../../docs/design.md) · [受け入れテスト](../../docs/acceptance.md) · [貢献ガイド](../../CONTRIBUTING.md) · [貢献者ライセンス契約](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/ja/">ウェブサイト</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/ja/">ホストの設定</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/ja/">スマホの使い方</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/ja/support/">サポート</a></p>

### トラブルシューティング

- **クイックビルド** ツールのバージョンと SDK のパスを確認し、生成ファイルへの変更を保存してください。
- **接続とアカウント** 代わりに、NASに表示されている完全なアドレス（プロトコルとポートを含む）を入力してください。名前はデバイスを識別するために役立ちますが、アドレスの代わりにはなりません。
- **写真のバックアップ** "Wi-Fiのみ"と"充電中のみ"を必要に応じて選択します。"Wi-Fiのみ"をオンにすると、Wi-Fi に接続していないと転送できません。"充電中のみ"は自動バックアップのみを制限します。
- **ソフトウェアの更新** 更新が利用できない場合は、操作は不要です。更新が失敗した場合は、「診断」を確認し、必要に応じてログをエクスポートしてください。NASを再度初期化する必要はありません。

<a name="license"></a>

## License · ライセンス

**FlashNAS のコード** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

FlashNAS Mobile 独自のコードは、商用を含めて利用、改変、再配布できます。配布時にはライセンスの定めに従い、対応するソースを提供してください。改変版がネットワーク経由の対話に対応する場合、リモートで対話するすべての利用者に、対応するソースを無償で入手する方法を目立つ形で提示してください。

**[商用ライセンス](../../COMMERCIAL.md)** AGPL を守れば商用利用できます。非公開製品への組み込み、プリインストール、OEM 向けに別の条件が必要な場合はご相談ください。

**[ブランドポリシー](../../TRADEMARK.md)** FlashNAS の名称とロゴにはブランドポリシーが適用されます。第三者のコンポーネントにはそれぞれのライセンスが適用されます。

[ソースコードのライセンス](../../LICENSE) · [サードパーティ製コンポーネント](../../THIRD-PARTY.md) · [貢献ガイド](../../CONTRIBUTING.md) · [貢献者ライセンス契約](../../CLA.md) · [セキュリティ問題の報告](../../SECURITY.md)
