# Third-party components and corresponding source

[简体中文](#zh-hans) · [Component versions and licenses](#components) · [Obtaining source](#source)

The [project notice](NOTICE) and [AGPL-3.0-only license](LICENSE) cover FlashNAS Mobile’s own code unless a file states otherwise. Third-party code, data and artwork retain their own terms. See the [trademark policy](TRADEMARK.md) for the FlashNAS name and logo.

This guide identifies the main source inputs for Android and iOS. The tables give declared versions and point to the original notices. A dependency in a build file or lockfile may be used only by a tool, test or particular target. Check the resolved dependencies and contents of each package you distribute.

<a id="components"></a>

## Native components

| Component and source | License | Mobile use and changes |
| --- | --- | --- |
| [KSCrash 2.6.1](third-party/KSCrash/UPSTREAM.json) · `c3882b4` | [MIT](third-party/KSCrash/LICENSE) and the file notices below | iOS uses a [recording subset](third-party/KSCrash/README.md) with a reduced [Swift package](third-party/KSCrash/Package.swift). The [local patch](third-party/KSCrash/minimal-capture.patch) to [KSCrashC.c](third-party/KSCrash/Sources/KSCrashRecording/KSCrashC.c) limits crash detection to the selected monitors and skips inference about the previous run. |
| [ZIPFoundation 0.9.20](iosApp/MobileClientTestHost.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved) · `22787ffb` | [MIT](third-party/ZIPFoundation/LICENSE) | SwiftPM resolves the same upstream revision for the iOS app, [SDK](platform-sdk/ios-sdk/MobileClientSDK.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved) and [archive module](platform-sdk/ios-sdk/MiniArchive/Package.resolved). |
| [Tailcat 0.8.0](native/locks/tailcat-lock.json) · `b9491c13` | [BSD-3-Clause](third-party/Tailcat/LICENSE) | [Android](tools/native/prepare_tailcat.py) builds the pinned source as a shared library. The [iOS build](native/locks/ios-mobile-native-lock.json) adds the [sync adapter and its Go module files](platform-sdk/ios-sync/) to the Tailcat build tree and links Syncthing into the same static archive. |
| [Syncthing 2.1.7](native/locks/syncthing-lock.json) | [MPL-2.0](third-party/Syncthing/LICENSE) | Android builds the executable from the pinned source archive. iOS uses that archive with a [patch to `lib/relay/client/dynamic.go`](platform-sdk/ios-sync/syncthing-relay-url.patch) that handles a missing relay URL when formatting a diagnostic string. |

**File-specific notices in KSCrash.** The retained upstream [KSMach-O.c](third-party/KSCrash/Sources/KSCrashRecordingCore/KSMach-O.c) and [KSObjCApple.h](third-party/KSCrash/Sources/KSCrashRecordingCore/KSObjCApple.h) contain Apple code under the [Apple Public Source License 2.0](third-party/Apple/APSL-2.0.txt). [KSCxaThrowSwapper.c](third-party/KSCrash/Sources/KSCrashRecordingCore/KSCxaThrowSwapper.c) includes the fishhook BSD three-clause notice. Preserve these notices and check the terms for the code you combine and distribute. Listing these licenses does not establish compatibility.

## Application libraries and assets

The [version catalog](gradle/libs.versions.toml), [shared module](community/source/shared/build.gradle.kts.in), [Android app](community/source/androidApp/build.gradle.kts.in) and [Android SDK](platform-sdk/android-sdk/build.gradle.kts) give the dependency coordinates. Use the group, artifact and resolved version to find the matching source archive in [Google Maven or Maven Central](settings.gradle.kts). The Compose BOM sets versions across several modules.

| Scope | Components and declared versions | License or notice |
| --- | --- | --- |
| Kotlin Multiplatform | Kotlin 2.4.20, kotlinx.coroutines 1.10.2, kotlinx.serialization JSON 1.9.0, JetBrains Markdown 0.7.3, Ktor 3.3.0 (OkHttp on Android, Darwin and HTTP CIO on iOS) | Apache-2.0 |
| Database | AndroidX Room 2.7.2 on both platforms, AndroidX SQLite 2.5.1 on iOS | Apache-2.0 |
| Android UI | Compose BOM 2025.04.01 (Material 3, extended icons, Foundation, tooling preview), Activity 1.10.1, Core 1.16.0, Lifecycle 2.9.0, Window 1.3.0, WebKit 1.12.1 | Apache-2.0 |
| Android storage and background work | DocumentFile 1.0.1, WorkManager 2.10.5, DataStore Preferences 1.1.7 | Apache-2.0 |
| Android camera and playback | CameraX 1.4.2, ZXing Core 3.5.3, Media3 1.7.1 (ExoPlayer, HLS, DASH, session, OkHttp data source and UI) | Apache-2.0 |
| Android security | Bouncy Castle `bcprov-jdk18on` 1.79 | [Bouncy Castle license](third-party/BouncyCastle/LICENSE) |
| Android networking and logging | The Ktor 3.3.0 OkHttp client requests OkHttp 5.1.0, Okio 3.16.0 and SLF4J API 2.0.17 as transitive dependencies. | OkHttp and Okio Apache-2.0 · [SLF4J MIT](third-party/SLF4J/LICENSE.txt) |
| [Embedded mini apps](miniapps/delivery.json) | [Svelte 5.43.8](miniapps/package.json) includes runtime code in compiled pages. The [Yarn lock](miniapps/yarn.lock) also pins clsx 2.1.1 and esm-env 1.2.2. | MIT · [Svelte](third-party/svelte/LICENSE.md) · [clsx](third-party/clsx/license) · [esm-env](third-party/esm-env/LICENSE) |

- **Icons and fonts.** See the [icon mapping](resources/icons/mapping.json), [Apache-2.0 text for Material icons](resources/icons/Material-LICENSE.txt) and [Android notice](androidApp/src/main/res/raw/material_symbols_license.txt). Media3 UI 1.7.1 supplies the Roboto Medium digit subset `res/font/roboto_medium_numbers.ttf` (version 2.137). The font identifies its owner as “Copyright 2011 Google Inc. All Rights Reserved.” Preserve the font notice and verify the applicable redistribution terms for the font file. Apple’s terms govern its system symbols.
- **Host software.** Gopeed, FFmpeg and go2rtc run on the NAS. The mobile camera interface uses a [compatibility catalog](miniapps/src/go2rtc-camera-compatibility.json) derived from go2rtc 1.9.14 documentation and camera reports. The catalog lists its sources. See the [go2rtc MIT notice](third-party/go2rtc/LICENSE). The mobile app does not bundle those three engines.

## Build and test tools

- [Gradle 9.3.1](gradle/wrapper/gradle-wrapper.properties), the [Android Gradle plugin 9.1.1 and Kotlin plugins 2.4.20](build.gradle.kts), KSP 2.3.2 and the Room compiler 2.7.2 are build and code generation tools (Apache-2.0). Tests use JUnit 4.13.2 (EPL-1.0), AndroidX Test and Kotlin test libraries (Apache-2.0).
- SwiftPM resolves Swift packages. [SKIE 0.10.15](community/source/shared/build.gradle.kts.in) supports Kotlin and Swift interoperability. The [Tailcat lock](native/locks/tailcat-lock.json) and [iOS native lock](native/locks/ios-mobile-native-lock.json) specify Go 1.27.4. Check the runtime code and Go modules linked for your target separately from the compilers and plugins.
- The [mini app project](miniapps/package.json) lists the Svelte compiler (MIT), esbuild 0.25.11 (MIT) and TypeScript 5.9.3 (Apache-2.0) as development dependencies. The compiled UI can still contain library code covered by the notices above.

<a id="source"></a>

## Obtaining and distributing source

For the Android ARM64 release client, see the [build instructions and modification notice](android-release/README.md) and [resolved dependency sources](android-release/dependencies.md). The Android build uses unmodified Syncthing source. AndroidX DataStore repackages [Protobuf Java Lite](third-party/Protobuf/LICENSE), and CameraX includes [libyuv](third-party/libyuv/LICENSE).

The community build places [Tailcat notices](platform-sdk/android-tailcat/build.gradle.kts) in the Android asset directory `third-party/tailcat/` and [Syncthing notices](community/build.py), including `SOURCE.txt`, in `third-party/syncthing/`. The [iOS resource step](community/source/tools/native/ios_mobile_native.py.in) places `SOURCE.json` and `THIRD_PARTY/` in `NativeNotices/`. These locations cover the native dependencies prepared by those steps.

1. Start with the source revision for your app version and its [build instructions](README.md#development). The KSCrash sources and patch are in [this repository](third-party/KSCrash/). Use the ZIPFoundation SwiftPM revision and the Tailcat repository and commit in the table above. For the mini apps, use the archive URLs and integrity values in the Yarn lock.
2. For Syncthing, download the archive at `assets.source.url` in the [source lock](native/locks/syncthing-lock.json) and compare its SHA-256 digest with `assets.source.sha256`. Use the [Android build script](tools/native/build_syncthing_android.py) for Android. For iOS, apply the relay patch at the root of the extracted Syncthing source tree as in the [iOS preparation script](tools/native/prepare_ios_mobile_native.py). It retains the changed file alongside the native notices. MPL-2.0 continues to cover the affected files and their modifications.
3. When distributing binaries, provide recipients with the applicable licenses, copyright and modification notices, and a way to obtain the corresponding source for that exact version under the applicable terms. Include the modified MPL-covered source and tell recipients how to obtain it. Keep the relevant build scripts, patches and dependency notices with the matching sources. A lockfile, digest or local build directory alone does not provide that access.

---

<a id="zh-hans"></a>

# 第三方组件与对应源码

[组件版本与许可原文](#components) · [对应源码获取方式](#source-zh) · [English](#third-party-components-and-corresponding-source)

Android ARM64 正式版客户端见[构建说明与修改声明](android-release/README.md#zh-hans)和[依赖源码表](android-release/dependencies.md)。Android 端使用未修改的 Syncthing 源码。AndroidX DataStore 重新打包了 [Protobuf Java Lite](third-party/Protobuf/LICENSE)，CameraX 包含 [libyuv](third-party/libyuv/LICENSE)。

除文件另有声明外，FlashNAS Mobile 自有代码适用[项目声明](NOTICE)和 [AGPL-3.0-only](LICENSE)。第三方代码、数据和素材各自保留原许可。FlashNAS 名称和标志见[商标政策](TRADEMARK.md)。

上表列出 Android 和 iOS 的主要源码输入、声明版本和许可原文。构建或锁文件也可能包含仅供工具、测试或特定平台使用的依赖。分发时请按目标平台核对实际解析的版本和安装包内容。

## 原生组件与主要改动

- **KSCrash 2.6.1** 采用 MIT 许可。iOS 仅保留[崩溃记录模块](third-party/KSCrash/README.md)，精简了 Swift 包配置，并[修改 KSCrashC.c](third-party/KSCrash/minimal-capture.patch)，只启用选定的检测器，跳过对上次运行情况的推断。保留的上游文件 [KSMach-O.c](third-party/KSCrash/Sources/KSCrashRecordingCore/KSMach-O.c) 和 [KSObjCApple.h](third-party/KSCrash/Sources/KSCrashRecordingCore/KSObjCApple.h) 中的 Apple 代码另受 [APSL 2.0](third-party/Apple/APSL-2.0.txt) 约束。[KSCxaThrowSwapper.c](third-party/KSCrash/Sources/KSCrashRecordingCore/KSCxaThrowSwapper.c) 还含 fishhook 的 BSD 三条款声明。请保留相应声明，按实际组合和分发方式核对许可兼容性。
- **ZIPFoundation 0.9.20** 采用 MIT 许可。iOS 应用、SDK 和归档模块通过 SwiftPM 锁定同一上游修订。
- **Tailcat 0.8.0** 采用 BSD-3-Clause。Android 从[固定提交](native/locks/tailcat-lock.json)构建动态库，iOS 构建时把[同步适配层及其 Go 模块文件](platform-sdk/ios-sync/)加入 Tailcat 构建目录，将 Tailcat 和 Syncthing 编入[同一静态库](native/locks/ios-mobile-native-lock.json)。
- **Syncthing 2.1.7** 两端均采用 MPL-2.0。Android 使用上游源包构建可执行文件。iOS [修改了中继客户端生成诊断文本的方式](platform-sdk/ios-sync/syncthing-relay-url.patch)，以处理缺少中继地址的情况。受 MPL 保护的文件及其修改继续适用 MPL-2.0。

## 应用依赖、素材与构建工具

- [应用依赖表](#application-libraries-and-assets)列出 Kotlin 共享层、AndroidX、Ktor、ZXing、Media3、Bouncy Castle 和 SLF4J 等组件。通过[版本目录](gradle/libs.versions.toml)和各模块声明确定依赖坐标，按实际版本从 [Google Maven 或 Maven Central](settings.gradle.kts) 获取源码。Compose BOM 统一管理一组库的版本。
- [随包小程序](miniapps/delivery.json)的编译结果含 Svelte 运行时代码。Svelte 5.43.8、clsx 2.1.1 和 esm-env 1.2.2 的 MIT 许可见上表，源包信息见 [Yarn 锁文件](miniapps/yarn.lock)。相机界面使用的[兼容数据](miniapps/src/go2rtc-camera-compatibility.json)整理自 go2rtc 1.9.14 文档和相机反馈，保留[上游 MIT 声明](third-party/go2rtc/LICENSE)。Gopeed、FFmpeg 和 go2rtc 引擎在 NAS 上运行，移动端不随包分发这三个引擎。
- [图标映射](resources/icons/mapping.json)对应各平台资源。Android 使用 [Material Symbols](androidApp/src/main/res/raw/material_symbols_license.txt)，许可见 [Apache-2.0 原文](resources/icons/Material-LICENSE.txt)。Media3 UI 1.7.1 提供 Roboto Medium 数字子集 `res/font/roboto_medium_numbers.ttf`（版本 2.137，版权归 Google Inc. 所有）。请保留字体声明，并核对该字体文件的再分发条款。Apple 系统符号依 Apple 条款使用。
- [构建与测试工具](#build-and-test-tools)包括 Gradle、Kotlin 插件、KSP、Room 编译器、Svelte 编译器、esbuild、TypeScript、SwiftPM、SKIE 0.10.15、Go 编译器和测试框架。请另行保留随包运行时代码、生成代码、Go 模块及素材适用的声明。

<a id="source-zh"></a>

## 获取和提供对应源码

社区版 Android 的资源目录中，[Tailcat 声明](platform-sdk/android-tailcat/build.gradle.kts)位于 `third-party/tailcat/`，[Syncthing 声明](community/build.py)及 `SOURCE.txt` 位于 `third-party/syncthing/`。[iOS 打包步骤](community/source/tools/native/ios_mobile_native.py.in)将 `SOURCE.json` 和 `THIRD_PARTY/` 放入 `NativeNotices/`。这些路径仅涵盖相应步骤处理的原生依赖。

1. 选取与应用版本匹配的源码修订和[构建说明](docs/readme/README.zh-Hans.md#development)。[KSCrash 目录](third-party/KSCrash/)包含保留的源码和补丁。ZIPFoundation 和 Tailcat 按上表所列仓库及修订获取。小程序依赖按锁文件中的地址和完整性信息获取。
2. 按 [Syncthing 锁文件](native/locks/syncthing-lock.json)中的 `assets.source.url` 下载源包，将其 SHA-256 摘要与 `assets.source.sha256` 比对。Android 见[构建脚本](tools/native/build_syncthing_android.py)。iOS 按[准备脚本](tools/native/prepare_ios_mobile_native.py)在解压后的 Syncthing 源码根目录应用补丁。脚本将修改后的 `lib/relay/client/dynamic.go` 与原生依赖声明一同保留。
3. 分发二进制时，按适用许可向接收方提供版权、许可及修改声明，并说明如何取得与该版本对应的源码，包括修改后的 MPL 覆盖文件。保留匹配的构建脚本、补丁和依赖声明。仅列出锁文件、摘要或本机构建目录，无法让接收方取得所需源码。
