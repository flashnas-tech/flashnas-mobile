<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

把手机里的照片和视频备份到家里的硬盘。在电脑上安装 FlashNAS 主机，再用 iPhone 或安卓手机连接，选好来源相册和保存位置。家人可以分别备份自己的相册，也可以共享选中的文件夹。

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">下载</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hans/#walkthrough">操作图解</a> &nbsp;·&nbsp; <a href="#development">快速编译</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hans/">官网</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">第三方组件</a></p>

<p align="center"><a href="../../README.md">English</a> · <strong>简体中文</strong> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **社区版源码**
>
> 社区版通过局域网连接自己的 NAS，使用主机上的账号和权限。[AGPL-3.0-only](../../LICENSE) · [商业授权](../../COMMERCIAL.md#zh-hans)

<p align="center"><a href="#first-photo">保存到电脑的第一张照片</a> · <a href="#features">功能</a> · <a href="#install">安装与更新</a> · <a href="#map">仓库地图</a> · <a href="#community">交流与反馈</a></p>

<a name="first-photo"></a>

## 第一张照片，备份到哪里了？

1. **在电脑上安装** Windows 选 x64 安装包。Apple 芯片 Mac 打开 DMG，把应用拖进「应用程序」。新建时选空的系统目录，等到「服务运行中」。照片保存位置稍后在手机上选。
2. **连接主机** 手机和电脑先连上同一个家庭网络。用手机相机扫「APP 下载码」安装应用，再打开 FlashNAS，选择「扫描二维码」，扫电脑上的「连接码」。第一次设置时，创建管理员账号并设置个人文件夹。已有账号可直接登录。
3. **选相册，核对第一张** 在「我的 → 相册备份」允许照片访问，选好来源相册和保存位置，点「立即备份」。完成后，用访达或文件资源管理器打开目标文件夹里的原件。

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="访达展示意大利海岸照片 IMG_0428.jpg，右侧为该文件的信息。" width="100%"></a></p>

> **手机上删了一张照片，硬盘上还在吗？**
>
> 照片备份完成后，从 iPhone 相册里删除它，NAS 上的副本仍会保留。打开备份目录就能找回来。

[看照片存到哪里](https://flashnas.tech/zh-Hans/#get-photo) · [主机设置](https://flashnas.tech/help/server-desktop/zh/) · [手机使用手册](https://flashnas.tech/help/mobile-client/zh/)

<a name="features"></a>

## 功能

### 手机相册备份

- **下一张还要自己传吗？** 开启「自动备份」后，不用每次点「立即备份」。手机系统允许 App 运行、满足你选的 Wi-Fi 或充电条件时，新照片就会自动传过去。电脑关机或睡眠时无法接收。
- 在页面查看已完成和总数，也可以点击右上角“备份记录”查看具体任务。需要暂停时点“暂停”，之后点“继续”。
- 硬盘里的「去年夏天」文件夹，选一下就能建成相册，原文件还在原处。手机上精心挑出来的「全家最喜欢的十张」，备份后也能按相册找到。
- **换了手机，动态照片还能保留吗？** FlashNAS 能识别 iPhone 实况照片和受支持的安卓动态照片。兼容的安卓动态照片下载到 iPhone 后，可以作为一张实况照片保存到系统相册。具体支持取决于机型和拍摄应用。 这里的动态照片指带有短视频的照片，和 GIF 动画是两种格式。

<details>
<summary><strong>照片存放位置 · 备份条件</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="备份完成与保存位置 · 英文界面" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="来源相册与 Wi-Fi · 中文界面" width="44%"></a></p>

备份完成与保存位置 · 英文界面 · 来源相册与 Wi-Fi · 中文界面

</details>

### 分享文件和传输任务

- 每人用自己的 NAS 账号，照片备份到各自的个人文件夹。想让家人一起看，就把选好的照片放进共享文件夹，只给指定的人开权限。
- 打开「文件」，进入目标文件夹，点「新增 → 上传文件」。选好文件后查看任务记录，完成后再从目标目录打开。
- 在文件列表长按并勾选文件，点「下载」。Android 用户可以在文件管理器的「下载」中找到文件。若系统弹出位置选择器，按提示选择保存位置。
- 点击文件页顶部的传输图标，或打开“我的 → 任务记录”，查看每个文件的进度和结果。暂停的任务可以继续，失败的任务可以重试。

<details>
<summary><strong>SMB 文件共享 · WebDAV</strong></summary>

1. 在 FlashNAS 的网络共享页确认 SMB 已启用，记下主机地址和共享名称。
2. Mac 在访达按 ⌘K，填入 SMB 地址。Windows 在文件资源管理器地址栏输入共享路径。
3. 用自己的 NAS 账号登录。家人打开同一共享目录，能看到哪些文件由各自权限决定。

在手机 App 打开“更多 → 网络共享”，找到 WebDAV，复制完整地址。先让手机、访问文件的电脑和 NAS 连接同一个家庭网络。

</details>

### 全文搜索

只记得文件里的一句话？输入“末班渡轮”，就能找到行程笔记里的那一段。FlashNAS 在自己的硬盘上为支持的文档建立全文索引。

文件和相册页的搜索用来找 NAS 内容；“更多”里的搜索用来找功能。没有找到时，先缩短关键词再试，例如只搜“旅行”而不输入完整文件名。

### 目录同步

- 按提示让 FlashNAS 下载并安装同步组件，等待组件就绪。
- **选择支持的 Android 文件夹和 NAS 文件夹。两端在线时，修改和删除都会双向同步。**
- iPhone 可以备份相册。同步仅限系统允许访问且已授权的文件夹，后台运行受系统限制。

### 远程下载

- 在手机客户端打开远程下载，添加下载链接。
- 选好保存位置再提交。主机接到任务后，手机可以退出，主机需保持联网。
- 在任务列表查看进度，按需暂停或恢复；完成后从目标目录打开文件。

<details>
<summary><strong>在任务列表查看进度</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="远程下载" width="60%"></a></p>

</details>

### 摄像头录像

从实时画面切到那一刻的录像。

- 在主机可访问的网络里添加兼容摄像头，确认视频流可用，例如 RTSP。
- 选择录像目录和策略，保持主机与摄像头在线，录像写到自己的硬盘。
- 在手机上选择摄像头、日期和时间，回看已有片段。可保留多久取决于可用空间和码率。
- 门口的录像可以从「全部照片」里收起来。想回看时，打开录像相册就能找到。

<details>
<summary><strong>查看已保存的录像片段</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="摄像头录像" width="60%"></a></p>

</details>

### 连接与账号

- 在电脑上复制连接链接，或从信任的人那里收到链接。在手机连接页选择粘贴，核对显示的设备。
- 用该 NAS 的账号登录。如果提示设备身份不符，请停止并与设备所有者核对，不要在陌生设备上输入密码。

<a name="remote"></a>

## 在外面怎么连家里的 NAS？

主机接手下载任务，出门访问文件还需要一条能连回家里的网络。

- **官方版** 如果已经在用 Tailscale，让手机能通过自己的 Tailscale 网络访问 NAS，再在 App 里连接它的地址。也可以在主机上打开 P2P，先在家里用手机登录一次。出门后，两端的 IPv6 地址可达且网络允许互通，就能点对点直连。远程访问时主机需保持在线。
- ngrok 是可选的第三方转发服务，需要独立账号。使用前请核对隐私条款、流量额度和费用。

<a name="privacy"></a>

## 安全与隐私

- 照片通过家里的局域网直接写进硬盘。完成首次设置后，即使外网断了或 FlashNAS 官网打不开，只要手机和电脑在家里还能互相连接，就能继续备份、读取文件。
- 清理手机前，先在电脑上打开原件，确认照片完整。备份不会自动清理手机空间。重要照片建议在另一块硬盘上再留一份。
- 也可以导出日志，在本机检查并去掉私人信息，再决定是否随邮件发送给支持人员。仅导出不会发送。

[隐私政策](https://flashnas.tech/zh-Hans/privacy/) · [授权条款](https://flashnas.tech/zh-Hans/terms/)

<a name="install"></a>

## 安装与更新

Windows x64 或 Apple 芯片 Mac。首次启动需联网准备组件。接收照片时，保持电脑唤醒、服务运行，硬盘在线。

**[官方安装包](https://github.com/flashnas-tech/flashnas-releases)** 从最新发行说明里选择适合设备的安装包、商店或 TestFlight 入口。

- **手机应用** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS 主机** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### 更新与校验

社区版请从源码重新编译，遇到问题可通过官网联系。

- **NAS 主机** 打开电脑端“更多 → 软件更新”，等待检查完成。页面会列出已安装版本和可更新的版本。 需要更新时，先等待手机正在上传或备份的任务完成，再点击“更新并重启”。页面会显示下载和安装进度。
- **官方版 · Android APK** 在手机打开“我的 → 设置 → 关于”，点击“检查更新”。 发现新版本后，查看版本和更新说明，点击“下载更新”。等待下载完成。
- 校验失败请停止安装。通过商店或 TestFlight 安装的版本，请在原渠道更新。

<a name="cost"></a>

### NAS 主机 · 30 天试用 · 一次买断

- 首位管理员的个人文件夹可用后，试用自动开始。本机记录起止时间，当前为 30 天，以 NAS 显示的截止时间为准。到期不自动扣费。
- 每份永久许可仅限同时在一台 NAS 上使用所购兼容版本。
- 试用期满且没有有效许可时，写入受限。已保存的文件仍可按权限读取和导出，您仍可导入有效证书。

[价格](https://flashnas.tech/zh-Hans/pricing/) · [授权条款](https://flashnas.tech/zh-Hans/terms/)

<a name="why"></a>

## 我们为什么要这么做？

我们是 FlashNAS 的开发者。最早写这个软件，是想用好家里现成的电脑和硬盘。

家里的硬盘还有空间，同步的文件、手机里的照片、摄像头的录像，都能放进来。

装一个应用，在已有硬盘上选个文件夹。硬盘不用格式化，也不用配容器或虚拟机，电脑照常用。

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="观看伙伴短片" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">观看伙伴短片</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hans/#walkthrough">操作图解 · 6</a></p>

<a name="compare"></a>

## 家里的文件，放在哪里合适？

|  | 专用 NAS | 云盘 | FlashNAS |
| --- | --- | --- | --- |
| 用什么硬件 | 专用机箱和硬盘 | 服务商提供存储 | 已有设备和硬盘 |
| 怎么开始 | 初始化设备和存储 | 登录服务 | 装应用，选文件夹 |
| 文件存在哪 | 家里的 NAS 硬盘 | 服务商的服务器 | 自己选的硬盘目录 |
| 持续费用 | 电费、硬盘及可选服务 | 按容量和套餐计费 | 主机电费与硬盘，无 FlashNAS 订阅费 |

FlashNAS 专注备份、共享、同步与录像。虚拟机、容器商店和多盘 RAID 管理由你已有的系统和工具负责。

<a name="community"></a>

## 交流与反馈

**官方版** 在手机上打开「我的 → 联系我们」。写下发生时间、操作和提示，例如备份停在哪张照片。

**社区版** [联系我们](https://flashnas.tech/zh-Hans/support/)

请勿公开连接码、日志原件或私人照片。涉及安全的问题请通过官网私下报告。

[报告安全问题](../../SECURITY.md#zh-hans)

<p align="center"><a href="https://flashnas.tech/zh-Hans/support/">联系我们</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### 合作与第三方组件

媒体处理用 FFmpeg，目录同步用 Syncthing，远程下载用 Gopeed，摄像头视频流用 go2rtc。FlashNAS 做的是账号、权限、文件操作和界面，把这些工具接进同一套家庭存储体验。

[联系我们](https://flashnas.tech/zh-Hans/support/) · [第三方许可](https://flashnas.tech/zh-Hans/licenses/) · [第三方组件](../../THIRD-PARTY.md)

<a name="development"></a>

## 编译社区版客户端

社区版通过局域网连接自己的 NAS，应用标识为 `tech.flashnas.community`。

先在 Apple 芯片 Mac 上完成首次构建，再打开工程。选用完整 Xcode，允许 Go 自动选择工具链。首次构建会下载锁定的依赖。

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

只编译一个平台时，把 `both` 换成 `android` 或 `ios`。

### 构建产物

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 运行与测试

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

在 Xcode 里选择开发团队、可用的应用标识和设备，再用自己的证书运行。

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**随包小程序**

```sh
yarn --cwd miniapps test
```

修改社区版专用文件时，编辑 `community/source/` 中的 `.in` 原件，再执行 `python3.12 community/setup.py`。

首次构建后再打开 IDE。

<a name="map"></a>

## 仓库地图

### 从一张照片读懂备份

1. **选择相册** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **规划并执行备份** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **访问系统相册** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### 目录分工

- **平台界面** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **共享逻辑** [`shared/`](../../shared/) · Kotlin Multiplatform
- **平台接口** [`platform-sdk/`](../../platform-sdk/)
- **随包小程序** [`miniapps/README.md`](../../miniapps/README.md) 连接与访问 · 远程下载 · 摄像头 · 管理 · 网络共享 · 同步空间
- **构建脚本与输入** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **依赖版本** [`native/locks/`](../../native/locks/)

### 文档

[设计](../design.md) · [验收](../acceptance.md) · [贡献指南](../../CONTRIBUTING.md#zh-hans) · [贡献者授权协议](../../CLA.md#zh-hans) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/zh-Hans/">官网</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/zh/">主机设置</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/zh/">手机使用手册</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/zh-Hans/support/">联系我们</a></p>

### 排查从哪下手

- **快速编译** 先检查工具版本和 SDK 路径。若生成文件存在本地改动，请先保留这些改动。
- **连接与账号** 也可以选择直接输入地址，照抄 NAS 显示的完整地址，包括协议和端口。名称只用于辨认设备，不能代替地址。
- **手机相册备份** 按需要选择“仅 Wi-Fi”和“仅充电”。开启“仅 Wi-Fi”时要连接 Wi-Fi 才能传输；“仅充电”只限制自动备份。
- **软件更新** 如无新版本，无需操作。更新失败时，在诊断页查看原因并按需导出日志。不必重新初始化 NAS。

<a name="license"></a>

## License · 使用许可

**自有代码** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

你可以使用、修改、分发 FlashNAS Mobile 自有代码，也可以商用。分发程序时请按协议提供对应源码。若你修改后的版本支持网络交互，请向所有与它远程交互的用户显著提供免费获取该版本对应源码的途径。

**[商业授权](../../COMMERCIAL.md#zh-hans)** 遵守 AGPL 即可商用。闭源集成、设备预装或 OEM 定制如需其他条款，欢迎洽谈。

**[品牌使用政策](../../TRADEMARK.md#zh-hans)** FlashNAS 名称和标志的使用遵循品牌使用政策。第三方组件遵循各自的许可。

[源码许可](../../LICENSE) · [第三方组件](../../THIRD-PARTY.md) · [贡献指南](../../CONTRIBUTING.md#zh-hans) · [贡献者授权协议](../../CLA.md#zh-hans) · [报告安全问题](../../SECURITY.md#zh-hans)
