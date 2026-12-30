# FlashNAS Mobile

FlashNAS 把家里的电脑变成 NAS。用 iPhone 或 Android 手机管理文件、浏览相册、播放影音、备份照片和视频，还能管理网络共享、同步和摄像头。文件保存在你指定的电脑文件夹里。

<a name="install"></a>

**[下载](https://flashnas.tech/zh-Hans/download/)** · [官网](https://flashnas.tech/zh-Hans/) · [▶ 观看 FlashNAS 介绍视频](https://flashnas.tech/zh-Hans/#overview) · [视频教程](https://flashnas.tech/zh-Hans/tutorials/)

<p align="center"><a href="https://flashnas.tech/zh-Hans/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <strong>简体中文</strong> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[仓库地图](#map) · [从源码构建 FlashNAS](#development) · [License · 使用许可](#license)

## 从同一份源码构建

官方移动端安装包和本地构建使用同一份完整的客户端源码。要构建某个发行版本，请检出该版对应的标签并按标签内的说明操作。主机软件单独授权，源码不在本仓库中。

[从源码构建 FlashNAS](../../client/README.md#zh-hans) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**云端授权** 官方构建会注入与版本匹配的授权材料（build material），用于提交手机反馈等受保护的云端请求。开发者无需这些材料就能编译完整客户端。连接自己的 NAS 时，本地功能和账号权限规则与官方版相同。

**应用签名** 仓库不含官方发行签名密钥或证书。自行安装时请使用自己的签名。Android 覆盖升级需要兼容的签名，iOS 真机安装还需要匹配的描述文件。

<a name="map"></a>

## 仓库地图

Android 和 iOS 使用原生界面。Kotlin Multiplatform 共享设备连接、账号、文件与媒体、传输任务和备份逻辑。六个随包小程序通过客户端接口访问主机功能。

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
  K -.-> Q["ClientCloud · 云端授权"]
```

### 目录分工

- **平台界面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共享逻辑** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **平台接口** [`platform-sdk/`](../../platform-sdk/)
- **随包小程序** [`miniapps/README.md`](../../miniapps/README.md) [连接与访问](../../miniapps/src/Access.svelte) · [远程下载](../../miniapps/src/Downloads.svelte) · [摄像头](../../miniapps/src/Nvr.svelte) · [网络共享](../../miniapps/src/Network.svelte) · [管理](../../miniapps/src/Management.svelte) · [同步空间](../../miniapps/src/Sync.svelte)
- **构建脚本与输入** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **依赖版本** [`native/locks/`](../../native/locks/)

### 文档

[设计](../design.md) · [验收](../acceptance.md) · [贡献指南](../../CONTRIBUTING.md#zh-hans) · [贡献者授权协议](../../CLA.md#zh-hans) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## 从源码构建 FlashNAS

先在 Apple 芯片 Mac 上完成首次构建，再打开工程。选用完整 Xcode，允许 Go 自动选择工具链。首次构建会下载锁定的依赖。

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

只编译一个平台时，把 `both` 换成 `android` 或 `ios`。

### 构建产物

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 运行与测试

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

如需安装到设备，请在 Xcode 选择支持该应用标识的开发团队和描述文件。

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**随包小程序**

```sh
yarn --cwd miniapps test
```

请编辑 `client/source/` 下的原件，再执行 `python3.12 tools/prepare_client.py` 补齐缺失文件。若本机文件内容不同，脚本会停止。

首次构建后再打开 IDE。

<a name="license"></a>

## License · 使用许可

**自有代码** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

你可以使用、修改、分发 FlashNAS Mobile 自有代码，也可以商用。分发程序时请按协议提供对应源码。若你修改后的版本支持网络交互，请向所有与它远程交互的用户显著提供免费获取该版本对应源码的途径。

**[商业授权](../../COMMERCIAL.md#zh-hans)** 遵守 AGPL 即可商用。闭源集成、设备预装或 OEM 定制如需其他条款，欢迎洽谈。

**[品牌使用政策](../../TRADEMARK.md#zh-hans)** FlashNAS 名称和标志的使用遵循品牌使用政策。第三方组件遵循各自的许可。

[源码许可](../../LICENSE) · [第三方组件](../../THIRD-PARTY.md) · [贡献指南](../../CONTRIBUTING.md#zh-hans) · [贡献者授权协议](../../CLA.md#zh-hans) · [报告安全问题](../../SECURITY.md#zh-hans)
