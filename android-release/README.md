# FlashNAS Mobile 5.0.1 for Android ARM64

[简体中文](#zh-hans) · [Client source](source/) · [Dependency sources](dependencies.md) · [License](../LICENSE) · [Notice](../NOTICE) · [Third-party notices](../THIRD-PARTY.md)

Use the **full commit linked from the release** to build the Android client for version 5.0.1 (501). The app ID is `tech.flashnas.client` and the minimum Android version is 8.0 (API 26). The reference APK, `flashnas-5.0.1-android-arm64.apk`, has SHA-256 `e65f2b100ad27393e4404dfafdb73845407a609f1323f7fb53068ce48d59c4ab`.

## Build an unsigned APK

Start with a fresh checkout. Use a separate directory for the [community client](../README.md#development), which has its own app ID and stays the default for community builds.

1. On an Apple silicon Mac, install Git, Python 3.12, JDK 21, Node.js 22, Yarn Classic 1.22.22 and Go with toolchain selection enabled. Set `JAVA_HOME` to the JDK. The native build selects Go 1.27.4.
2. Set `ANDROID_HOME` to the Android SDK directory. In SDK Manager install platform 35, Build Tools 35.0.0 and 36.0.0, NDK 28.2.13676358 and CMake 3.22.1. Accept the SDK licenses.
3. From the repository root, run the following commands. Paste the full commit ID from the release when prompted.

```sh
printf 'Release commit: '
read -r revision
git switch --detach "$revision" && python3.12 android-release/build_android.py
```

The first build downloads the pinned native sources, Go modules, Yarn packages, Gradle 9.3.1 and Maven dependencies. The script builds the ARM64 libraries and embedded mini apps, generates the public application identity and runs `:androidApp:assembleRelease`. The output is `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk`.

Use `--prepare-only` to inspect the local source inputs without downloading dependencies or compiling. Edit the originals under [source](source/) for the release-specific files. Other code lives in [shared](../shared/src/), [androidApp](../androidApp/), [platform-sdk](../platform-sdk/) and [miniapps](../miniapps/). The script refuses to replace another build profile or discard local edits. After a first build, `--offline` uses the existing source and dependency caches. For a clean rebuild, use a fresh checkout.

## Credentials and installation

The client includes the Cloud and feedback request code, the public download policy and the update verification key. A local build supplies no publisher credential. Feedback submission and other operations that require that credential are unavailable. The signed distribution requires a matching credential. The publisher's signing keys, passwords and service credentials stay outside this repository. Bytecode, optimization data, native build IDs and signatures may differ from the reference APK.

To install your build, align and sign it with your own key. Set `KEYSTORE` to the path of your keystore. Allow the Android tools to prompt for passwords.

```sh
tools="$ANDROID_HOME/build-tools/36.0.0"
apk="androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk"
"$tools/zipalign" -P 16 -f 4 "$apk" aligned.apk
"$tools/apksigner" sign --ks "$KEYSTORE" --out local.apk aligned.apk
"$tools/apksigner" verify --verbose local.apk
```

Use a test device without another copy of this app. Android requires a compatible signing identity for updates. Uninstalling an existing app can remove its data. See the [trademark policy](../TRADEMARK.md) before distributing a modified build.

## Modification notice

On 2026-12-28 FlashNAS Tech updated backup identity and album recovery, the Android test update location and the embedded mini app selection. This revision includes the Android release client inputs and a build script for unsigned local builds. The six mini apps and shared UI use version 4.6.8. FlashNAS Mobile's own code is available under [AGPL-3.0-only](../LICENSE) unless a file states otherwise. Third-party components retain their own licenses.

<a id="zh-hans"></a>

## 从源码构建 Android 5.0.1

请使用发行说明中链接的移动仓完整提交。版本号为 501，包名为 `tech.flashnas.client`，适用于 Android 8.0 及以上的 ARM64 设备。上方列出了对应官方 APK 的文件名和 SHA-256。

1. 在 Apple 芯片 Mac 上安装 Git、Python 3.12、JDK 21、Node.js 22、Yarn Classic 1.22.22 和支持自动选择工具链的 Go。设置 `JAVA_HOME`，原生构建使用 Go 1.27.4。
2. 设置 `ANDROID_HOME`，在 SDK 管理器中安装平台 35、Build Tools 35.0.0 和 36.0.0、NDK 28.2.13676358、CMake 3.22.1 并接受许可。
3. 在新克隆的移动仓中切换到指定提交，从仓库根目录执行 `python3.12 android-release/build_android.py`。首次构建需联网获取[依赖及其源码](dependencies.md)。生成的未签名 APK 位于 `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk`。

仅查看构建输入可加 `--prepare-only`，已备齐缓存后可加 `--offline`。修改正式版专用文件请编辑 [source](source/) 下的原件。社区版仍使用[原构建方式](../README.md#development)和独立包名，请分开目录构建。

本地构建包含云端与反馈客户端、公开下载配置和更新验签公钥。需要发行方凭据的功能（包括反馈提交）在本地构建中不可用。仓库不含官方签名私钥、口令或服务凭据。字节码、优化信息、原生库构建标识和签名可能与正式包不同。可按上文用自己的密钥签名并校验，建议在未装同包名应用的测试机上安装。不同签名不能直接覆盖原应用，卸载可能清除本地数据。

**修改声明**　FlashNAS Tech 于 2026 年 12 月 28 日更新了备份身份、相册恢复、Android 测试版更新地址和内嵌小程序版本，并提供正式版客户端源码与本地未签名构建脚本。六个小程序及共享界面为 4.6.8。项目自有代码除另有声明外采用 [AGPL-3.0-only](../LICENSE)。请保留[项目声明](../NOTICE)及[第三方许可](../THIRD-PARTY.md#zh-hans)，分发修改版前请阅读[品牌政策](../TRADEMARK.md#zh-hans)。
