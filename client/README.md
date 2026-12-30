# Build FlashNAS for Android and iOS

[简体中文](#zh-hans) · [Client source](source/) · [Build inputs](paths.json) · [Android dependency sources](dependencies.md) · [License](../LICENSE) · [Notice](../NOTICE) · [Third-party notices](../THIRD-PARTY.md)

Both platforms use the name **FlashNAS** and the identifier `tech.flashnas.client`. Local builds and the official build service use the same source. For an official Android release, check out the matching tag and follow its build guide. Android [5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) uses `client/` and [5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md) uses `android-release/`. The default branch may contain later changes.

## Prepare a clean checkout

Use an Apple silicon Mac with Git, Python 3.12, JDK 21, Node.js 22, Yarn Classic 1.22.22 and Go with toolchain selection enabled. Set `JAVA_HOME` to JDK 21. The native build selects Go 1.27.4. For iOS, select a full Xcode installation with the iOS SDK. For Android, set `ANDROID_HOME` and install platform 35, Build Tools 35.0.0 and 36.0.0, NDK 28.2.13676358 and CMake 3.22.1. Accept the SDK licenses.

Run from the repository root. The build prepares project files automatically.

```sh
python3.12 tools/build_client.py both
```

| Command | Output |
| --- | --- |
| `python3.12 tools/build_client.py android` | `androidApp/build/outputs/apk/debug/androidApp-debug.apk` |
| `python3.12 tools/build_client.py ios` | `build/apple/Build/Products/Debug-iphoneos/*.app` without code signing |
| `python3.12 tools/build_client.py android --unsigned-release` | `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk` |

The first build downloads pinned dependencies and builds the native libraries and embedded mini apps. With populated source and dependency caches, add `--offline`. The unsigned release command builds the ARM64 APK and checks its public package metadata and native libraries.

The local iOS build records the rebuilt native library digest in `native/prepared/ios-lock.json`. Source pins, headers, dependency versions and notices must match the published lock. To work in Xcode after this build, use the [local Xcode command](../README.md#development) to pass `FLASH_IOS_LOCAL_NATIVE_LOCK=1`. Delivery builds require the published library digest.

To prepare files without compiling or downloading dependencies, run `python3.12 tools/prepare_client.py`. For each path in [paths.json](paths.json), edit the original under [source/](source/). The script checks the full list before creating missing files. It leaves matching files untouched and stops on differences. Preserve any local edits before preparing a fresh checkout. Other sources live in [shared](../shared/src/), [androidApp](../androidApp/), [iosApp](../iosApp/), [platform-sdk](../platform-sdk/) and [miniapps](../miniapps/).

## Cloud authorization and updates

The official CI pipeline selects an authorization already registered with the cloud service and supplies the shared module with the material for the target version via `FLASH_CLOUD_BUILD_MATERIAL_FILE`. Protected requests such as phone feedback require the matching authorization. The local build command excludes publisher credentials. The full client code, NAS access controls, public update sources and signature verification stay in place. A package name, version, build ID or public verification key alone cannot authorize protected requests.

Android requires a compatible signing identity for upgrades. Use a test device without another installation of FlashNAS. Uninstalling an existing app can remove its local data. For iOS installation, use an appropriate provisioning profile and signing certificate. Keep credentials and generated files out of commits. Before redistributing a modified build, review the [trademark policy](../TRADEMARK.md).

To sign an unsigned APK locally, set `KEYSTORE` to your own keystore path and let the Android tools prompt for passwords.

```sh
tools="$ANDROID_HOME/build-tools/36.0.0"
apk="androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk"
"$tools/zipalign" -P 16 -f 4 "$apk" aligned.apk
"$tools/apksigner" sign --ks "$KEYSTORE" --out local.apk aligned.apk
"$tools/apksigner" verify --verbose local.apk
```

## Modification notice

On 2026-12-28 FlashNAS Tech updated backup identity, album recovery, the Android test update location and the embedded mini app selection. On 2026-12-29 the client adopted one source tree and updated photo backup network settings and status reporting. FlashNAS Mobile's own code is available under [AGPL-3.0-only](../LICENSE) unless a file states otherwise. Third-party components retain their own licenses.

<a id="zh-hans"></a>

## 从源码构建 FlashNAS

Android 和 iOS 均使用名称 **FlashNAS** 和安装标识 `tech.flashnas.client`。本地与官方 CI 使用同一份源码。构建已发布的 Android 版本时，请检出对应标签并按该版本的指南操作。[5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) 使用 `client/`，[5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md) 使用 `android-release/`。默认分支可能包含发布后的改动。

### 准备和构建

在 Apple 芯片 Mac 上安装 Git、Python 3.12、JDK 21、Node.js 22、Yarn Classic 1.22.22 和支持自动选择工具链的 Go。设置 `JAVA_HOME`，原生构建使用 Go 1.27.4。iOS 需要带 iOS SDK 的完整 Xcode。Android 需要设置 `ANDROID_HOME`，安装平台 35、Build Tools 35.0.0 和 36.0.0、NDK 28.2.13676358、CMake 3.22.1 并接受 SDK 许可。

在干净的仓库根目录执行 `python3.12 tools/build_client.py both`。只构建一端时，把 `both` 换为 `android` 或 `ios`。执行 `python3.12 tools/build_client.py android --unsigned-release` 可生成未签名的 ARM64 APK，并检查公开身份信息和原生库。产物路径见上表。首次构建需要下载锁定的依赖并编译原生库和随包小程序。缓存齐全后可加 `--offline`。

本机重建的 iOS 原生库摘要记录在 `native/prepared/ios-lock.json`。源码、头文件、依赖版本和许可声明仍须与仓库锁文件一致。构建后用[本地 Xcode 命令](../docs/readme/README.zh-Hans.md#development)传入 `FLASH_IOS_LOCAL_NATIVE_LOCK=1`。正式交付仍需匹配仓库锁定的原生库摘要。

构建会自动准备工程。只准备文件时执行 `python3.12 tools/prepare_client.py`，无需下载依赖。[清单](paths.json)所列文件只修改 [source/](source/) 下的原件。脚本先检查全部路径，只补齐缺失文件，已有相同文件保持原样。如有差异则停止，请先保留本地修改，再用干净的工作目录构建。

### 云端授权与更新

官方 CI 选择已由云端登记的授权，通过 `FLASH_CLOUD_BUILD_MATERIAL_FILE` 向共享模块注入对应版本的授权材料。手机反馈等受保护请求需要云端核验。本地构建命令排除发行方凭据，保留完整代码、NAS 权限控制、公开更新源和验签逻辑。仅有包名、版本号、BuildID 或公开验签密钥无法取得受保护服务的授权。

Android 覆盖升级要求签名兼容。请在未安装 FlashNAS 的测试机上验证，卸载已有应用可能清除本地数据。可按上文使用自己的密钥签名并校验 APK。安装到 iOS 设备需匹配的描述文件和签名证书。请勿提交凭据和生成文件，分发修改版前请阅读[品牌政策](../TRADEMARK.md#zh-hans)。

**修改声明**　FlashNAS Tech 于 2026 年 12 月 28 日更新备份身份、相册恢复、Android 测试更新地址和内嵌小程序选择。12 月 29 日统一客户端源码，调整相册备份网络设置和状态显示。项目自有代码除另有声明外采用 [AGPL-3.0-only](../LICENSE)。请保留[项目声明](../NOTICE)及[第三方许可](../THIRD-PARTY.md#zh-hans)。
