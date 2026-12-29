# Android 5.0.1 dependency sources

[Build the client](README.md) · [Third-party notices](../THIRD-PARTY.md) · [第三方声明与许可](../THIRD-PARTY.md#zh-hans)

## Native libraries and mini apps

- [Tailcat 0.8.0](https://github.com/tailscale/tailcat/tree/b9491c13c63925af4119aca70bd21b1691ff3d5b) is built from commit `b9491c13c63925af4119aca70bd21b1691ff3d5b`. The [lock](../native/locks/tailcat-lock.json) pins the library and header. The [build script](../tools/native/prepare_tailcat.py) collects the notices for Go and the modules selected from [go.mod](https://github.com/tailscale/tailcat/tree/b9491c13c63925af4119aca70bd21b1691ff3d5b/go.mod) and [go.sum](https://github.com/tailscale/tailcat/tree/b9491c13c63925af4119aca70bd21b1691ff3d5b/go.sum). The [JNI bridge](../platform-sdk/android-tailcat/src/main/cpp/) links the library.
- [Syncthing 2.1.7 source with vendored modules](https://github.com/syncthing/syncthing/releases/download/v2.1.7/syncthing-source-v2.1.7.tar.gz) is used without source changes. The [source lock](../native/locks/syncthing-lock.json) supplies the size and SHA-256. The [Android build](../tools/native/build_syncthing_android.py) uses [fixed build settings](go_syncthing.sh). The APK includes the license and source location in `assets/third-party/syncthing/`.
- AndroidX native code is in [CameraX 1.4.2](https://android.googlesource.com/platform/frameworks/support/+/3e0a72e3dcd61a1dee78ce48b9092c6b3267b331/camera/camera-core/src/main/cpp/), [DataStore 1.1.7](https://android.googlesource.com/platform/frameworks/support/+/420da5f291449f11801e378c6789a328a06ec6cb/datastore/datastore-core/src/androidMain/cpp/) and [Graphics Path 1.0.1](https://android.googlesource.com/platform/frameworks/support/+/8a05a22af450d589ef911d772a001a49dcb05b71/graphics/graphics-path/src/main/cpp/). CameraX links [libyuv](https://android.googlesource.com/platform/frameworks/support/+/3e0a72e3dcd61a1dee78ce48b9092c6b3267b331/external/libyuv/) under its [BSD license](../third-party/libyuv/LICENSE).
- AndroidX DataStore [relocates Protobuf Java Lite](https://android.googlesource.com/platform/frameworks/support/+/420da5f291449f11801e378c6789a328a06ec6cb/datastore/datastore-preferences-external-protobuf/build.gradle) from `com.google.protobuf` to `androidx.datastore.preferences.protobuf`. The [version catalog](https://android.googlesource.com/platform/frameworks/support/+/420da5f291449f11801e378c6789a328a06ec6cb/gradle/libs.versions.toml) pins [4.28.2](https://repo.maven.apache.org/maven2/com/google/protobuf/protobuf-javalite/4.28.2/protobuf-javalite-4.28.2-sources.jar). Keep its [BSD notice](../third-party/Protobuf/LICENSE).
- The [embedded apps and shared UI](../miniapps/src/) are built with the [Yarn lock](../miniapps/yarn.lock). See the notices for [Svelte](../third-party/svelte/LICENSE.md), [clsx](../third-party/clsx/license) and [esm-env](../third-party/esm-env/LICENSE).

## Android runtime dependencies

The links below point to source files for the resolved Maven versions. The Android build uses the original published artifacts. Code shrinking may remove unused classes. Empty compatibility modules are listed separately. See [Apache License 2.0](../resources/icons/Material-LICENSE.txt), [Bouncy Castle](../third-party/BouncyCastle/LICENSE) and [SLF4J](../third-party/SLF4J/LICENSE.txt).

下表列出 Android 构建实际解析到的 Maven 依赖版本。点击名称即可下载对应源码。构建使用上游发布件，代码压缩可能移除未使用的类。无实现代码的兼容模块列于表后。原生组件、小程序和第三方声明见上方链接。

| Source | Version | License |
| --- | --- | --- |
| [`androidx.activity:activity-compose`](https://dl.google.com/dl/android/maven2/androidx/activity/activity-compose/1.10.1/activity-compose-1.10.1-sources.jar) | 1.10.1 | Apache-2.0 |
| [`androidx.activity:activity`](https://dl.google.com/dl/android/maven2/androidx/activity/activity/1.10.1/activity-1.10.1-sources.jar) | 1.10.1 | Apache-2.0 |
| [`androidx.annotation:annotation-experimental`](https://dl.google.com/dl/android/maven2/androidx/annotation/annotation-experimental/1.4.1/annotation-experimental-1.4.1-sources.jar) | 1.4.1 | Apache-2.0 |
| [`androidx.annotation:annotation-jvm`](https://dl.google.com/dl/android/maven2/androidx/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1-sources.jar) | 1.9.1 | Apache-2.0 |
| [`androidx.appcompat:appcompat-resources`](https://dl.google.com/dl/android/maven2/androidx/appcompat/appcompat-resources/1.1.0/appcompat-resources-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.appcompat:appcompat`](https://dl.google.com/dl/android/maven2/androidx/appcompat/appcompat/1.1.0/appcompat-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.arch.core:core-common`](https://dl.google.com/dl/android/maven2/androidx/arch/core/core-common/2.2.0/core-common-2.2.0-sources.jar) | 2.2.0 | Apache-2.0 |
| [`androidx.arch.core:core-runtime`](https://dl.google.com/dl/android/maven2/androidx/arch/core/core-runtime/2.2.0/core-runtime-2.2.0-sources.jar) | 2.2.0 | Apache-2.0 |
| [`androidx.autofill:autofill`](https://dl.google.com/dl/android/maven2/androidx/autofill/autofill/1.0.0/autofill-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.camera:camera-camera2`](https://dl.google.com/dl/android/maven2/androidx/camera/camera-camera2/1.4.2/camera-camera2-1.4.2-sources.jar) | 1.4.2 | Apache-2.0 |
| [`androidx.camera:camera-core`](https://dl.google.com/dl/android/maven2/androidx/camera/camera-core/1.4.2/camera-core-1.4.2-sources.jar) | 1.4.2 | Apache-2.0, [BSD](../third-party/libyuv/LICENSE) |
| [`androidx.camera:camera-lifecycle`](https://dl.google.com/dl/android/maven2/androidx/camera/camera-lifecycle/1.4.2/camera-lifecycle-1.4.2-sources.jar) | 1.4.2 | Apache-2.0 |
| [`androidx.camera:camera-video`](https://dl.google.com/dl/android/maven2/androidx/camera/camera-video/1.4.2/camera-video-1.4.2-sources.jar) | 1.4.2 | Apache-2.0 |
| [`androidx.camera:camera-view`](https://dl.google.com/dl/android/maven2/androidx/camera/camera-view/1.4.2/camera-view-1.4.2-sources.jar) | 1.4.2 | Apache-2.0 |
| [`androidx.collection:collection-jvm`](https://dl.google.com/dl/android/maven2/androidx/collection/collection-jvm/1.5.0/collection-jvm-1.5.0-sources.jar) | 1.5.0 | Apache-2.0 |
| [`androidx.compose.animation:animation-android`](https://dl.google.com/dl/android/maven2/androidx/compose/animation/animation-android/1.8.0/animation-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.animation:animation-core-android`](https://dl.google.com/dl/android/maven2/androidx/compose/animation/animation-core-android/1.8.0/animation-core-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.foundation:foundation-android`](https://dl.google.com/dl/android/maven2/androidx/compose/foundation/foundation-android/1.8.0/foundation-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.foundation:foundation-layout-android`](https://dl.google.com/dl/android/maven2/androidx/compose/foundation/foundation-layout-android/1.8.0/foundation-layout-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.material3:material3-android`](https://dl.google.com/dl/android/maven2/androidx/compose/material3/material3-android/1.3.2/material3-android-1.3.2-sources.jar) | 1.3.2 | Apache-2.0 |
| [`androidx.compose.material:material-icons-core-android`](https://dl.google.com/dl/android/maven2/androidx/compose/material/material-icons-core-android/1.7.8/material-icons-core-android-1.7.8-sources.jar) | 1.7.8 | Apache-2.0 |
| [`androidx.compose.material:material-icons-extended-android`](https://dl.google.com/dl/android/maven2/androidx/compose/material/material-icons-extended-android/1.7.8/material-icons-extended-android-1.7.8-sources.jar) | 1.7.8 | Apache-2.0 |
| [`androidx.compose.material:material-ripple-android`](https://dl.google.com/dl/android/maven2/androidx/compose/material/material-ripple-android/1.8.0/material-ripple-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.runtime:runtime-android`](https://dl.google.com/dl/android/maven2/androidx/compose/runtime/runtime-android/1.8.0/runtime-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.runtime:runtime-saveable-android`](https://dl.google.com/dl/android/maven2/androidx/compose/runtime/runtime-saveable-android/1.8.0/runtime-saveable-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-android/1.8.0/ui-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-geometry-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-geometry-android/1.8.0/ui-geometry-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-graphics-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-graphics-android/1.8.0/ui-graphics-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-text-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-text-android/1.8.0/ui-text-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-tooling-preview-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-tooling-preview-android/1.8.0/ui-tooling-preview-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-unit-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-unit-android/1.8.0/ui-unit-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.compose.ui:ui-util-android`](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-util-android/1.8.0/ui-util-android-1.8.0-sources.jar) | 1.8.0 | Apache-2.0 |
| [`androidx.concurrent:concurrent-futures-ktx`](https://dl.google.com/dl/android/maven2/androidx/concurrent/concurrent-futures-ktx/1.1.0/concurrent-futures-ktx-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.concurrent:concurrent-futures`](https://dl.google.com/dl/android/maven2/androidx/concurrent/concurrent-futures/1.1.0/concurrent-futures-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.core:core-ktx`](https://dl.google.com/dl/android/maven2/androidx/core/core-ktx/1.16.0/core-ktx-1.16.0-sources.jar) | 1.16.0 | Apache-2.0 |
| [`androidx.core:core-viewtree`](https://dl.google.com/dl/android/maven2/androidx/core/core-viewtree/1.0.0/core-viewtree-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.core:core`](https://dl.google.com/dl/android/maven2/androidx/core/core/1.16.0/core-1.16.0-sources.jar) | 1.16.0 | Apache-2.0 |
| [`androidx.cursoradapter:cursoradapter`](https://dl.google.com/dl/android/maven2/androidx/cursoradapter/cursoradapter/1.0.0/cursoradapter-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.customview:customview-poolingcontainer`](https://dl.google.com/dl/android/maven2/androidx/customview/customview-poolingcontainer/1.0.0/customview-poolingcontainer-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.customview:customview`](https://dl.google.com/dl/android/maven2/androidx/customview/customview/1.0.0/customview-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.datastore:datastore-android`](https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-android/1.1.7/datastore-android-1.1.7-sources.jar) | 1.1.7 | Apache-2.0 |
| [`androidx.datastore:datastore-core-android`](https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-core-android/1.1.7/datastore-core-android-1.1.7-sources.jar) | 1.1.7 | Apache-2.0 |
| [`androidx.datastore:datastore-core-okio-jvm`](https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-core-okio-jvm/1.1.7/datastore-core-okio-jvm-1.1.7-sources.jar) | 1.1.7 | Apache-2.0 |
| [`androidx.datastore:datastore-preferences-android`](https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-android/1.1.7/datastore-preferences-android-1.1.7-sources.jar) | 1.1.7 | Apache-2.0 |
| [`androidx.datastore:datastore-preferences-core-android`](https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-core-android/1.1.7/datastore-preferences-core-android-1.1.7-sources.jar) | 1.1.7 | Apache-2.0 |
| [`androidx.datastore:datastore-preferences-external-protobuf`](https://repo.maven.apache.org/maven2/com/google/protobuf/protobuf-javalite/4.28.2/protobuf-javalite-4.28.2-sources.jar) | 1.1.7 | [BSD-3-Clause](../third-party/Protobuf/LICENSE) |
| [`androidx.datastore:datastore-preferences-proto`](https://dl.google.com/dl/android/maven2/androidx/datastore/datastore-preferences-proto/1.1.7/datastore-preferences-proto-1.1.7-sources.jar) | 1.1.7 | Apache-2.0 |
| [`androidx.documentfile:documentfile`](https://dl.google.com/dl/android/maven2/androidx/documentfile/documentfile/1.0.1/documentfile-1.0.1-sources.jar) | 1.0.1 | Apache-2.0 |
| [`androidx.drawerlayout:drawerlayout`](https://dl.google.com/dl/android/maven2/androidx/drawerlayout/drawerlayout/1.0.0/drawerlayout-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.emoji2:emoji2`](https://dl.google.com/dl/android/maven2/androidx/emoji2/emoji2/1.4.0/emoji2-1.4.0-sources.jar) | 1.4.0 | Apache-2.0 |
| [`androidx.exifinterface:exifinterface`](https://dl.google.com/dl/android/maven2/androidx/exifinterface/exifinterface/1.3.6/exifinterface-1.3.6-sources.jar) | 1.3.6 | Apache-2.0 |
| [`androidx.fragment:fragment`](https://dl.google.com/dl/android/maven2/androidx/fragment/fragment/1.1.0/fragment-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.graphics:graphics-path`](https://dl.google.com/dl/android/maven2/androidx/graphics/graphics-path/1.0.1/graphics-path-1.0.1-sources.jar) | 1.0.1 | Apache-2.0 |
| [`androidx.interpolator:interpolator`](https://dl.google.com/dl/android/maven2/androidx/interpolator/interpolator/1.0.0/interpolator-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-common-jvm`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-common-jvm/2.9.0/lifecycle-common-jvm-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-livedata-core`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-livedata-core/2.9.0/lifecycle-livedata-core-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-livedata`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-livedata/2.9.0/lifecycle-livedata-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-process`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-process/2.9.0/lifecycle-process-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-runtime-android`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-runtime-android/2.9.0/lifecycle-runtime-android-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-runtime-compose-android`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-runtime-compose-android/2.9.0/lifecycle-runtime-compose-android-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-service`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-service/2.9.0/lifecycle-service-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-viewmodel-android`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel-android/2.9.0/lifecycle-viewmodel-android-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-viewmodel-compose-android`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel-compose-android/2.9.0/lifecycle-viewmodel-compose-android-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-viewmodel-savedstate-android`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel-savedstate-android/2.9.0/lifecycle-viewmodel-savedstate-android-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.lifecycle:lifecycle-viewmodel`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel/2.9.0/lifecycle-viewmodel-2.9.0-sources.jar) | 2.9.0 | Apache-2.0 |
| [`androidx.loader:loader`](https://dl.google.com/dl/android/maven2/androidx/loader/loader/1.0.0/loader-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.media3:media3-common`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-common/1.7.1/media3-common-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-container`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-container/1.7.1/media3-container-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-database`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-database/1.7.1/media3-database-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-datasource-okhttp`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-datasource-okhttp/1.7.1/media3-datasource-okhttp-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-datasource`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-datasource/1.7.1/media3-datasource-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-decoder`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-decoder/1.7.1/media3-decoder-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-exoplayer-dash`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer-dash/1.7.1/media3-exoplayer-dash-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-exoplayer-hls`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer-hls/1.7.1/media3-exoplayer-hls-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-exoplayer`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer/1.7.1/media3-exoplayer-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-extractor`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-extractor/1.7.1/media3-extractor-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-session`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-session/1.7.1/media3-session-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media3:media3-ui`](https://dl.google.com/dl/android/maven2/androidx/media3/media3-ui/1.7.1/media3-ui-1.7.1-sources.jar) | 1.7.1 | Apache-2.0 |
| [`androidx.media:media`](https://dl.google.com/dl/android/maven2/androidx/media/media/1.7.0/media-1.7.0-sources.jar) | 1.7.0 | Apache-2.0 |
| [`androidx.profileinstaller:profileinstaller`](https://dl.google.com/dl/android/maven2/androidx/profileinstaller/profileinstaller/1.4.0/profileinstaller-1.4.0-sources.jar) | 1.4.0 | Apache-2.0 |
| [`androidx.recyclerview:recyclerview`](https://dl.google.com/dl/android/maven2/androidx/recyclerview/recyclerview/1.3.0/recyclerview-1.3.0-sources.jar) | 1.3.0 | Apache-2.0 |
| [`androidx.room:room-common-jvm`](https://dl.google.com/dl/android/maven2/androidx/room/room-common-jvm/2.7.2/room-common-jvm-2.7.2-sources.jar) | 2.7.2 | Apache-2.0 |
| [`androidx.room:room-runtime-android`](https://dl.google.com/dl/android/maven2/androidx/room/room-runtime-android/2.7.2/room-runtime-android-2.7.2-sources.jar) | 2.7.2 | Apache-2.0 |
| [`androidx.savedstate:savedstate-android`](https://dl.google.com/dl/android/maven2/androidx/savedstate/savedstate-android/1.3.0/savedstate-android-1.3.0-sources.jar) | 1.3.0 | Apache-2.0 |
| [`androidx.sqlite:sqlite-android`](https://dl.google.com/dl/android/maven2/androidx/sqlite/sqlite-android/2.5.1/sqlite-android-2.5.1-sources.jar) | 2.5.1 | Apache-2.0 |
| [`androidx.sqlite:sqlite-framework-android`](https://dl.google.com/dl/android/maven2/androidx/sqlite/sqlite-framework-android/2.5.1/sqlite-framework-android-2.5.1-sources.jar) | 2.5.1 | Apache-2.0 |
| [`androidx.startup:startup-runtime`](https://dl.google.com/dl/android/maven2/androidx/startup/startup-runtime/1.2.0/startup-runtime-1.2.0-sources.jar) | 1.2.0 | Apache-2.0 |
| [`androidx.tracing:tracing-ktx`](https://dl.google.com/dl/android/maven2/androidx/tracing/tracing-ktx/1.2.0/tracing-ktx-1.2.0-sources.jar) | 1.2.0 | Apache-2.0 |
| [`androidx.tracing:tracing`](https://dl.google.com/dl/android/maven2/androidx/tracing/tracing/1.2.0/tracing-1.2.0-sources.jar) | 1.2.0 | Apache-2.0 |
| [`androidx.vectordrawable:vectordrawable-animated`](https://dl.google.com/dl/android/maven2/androidx/vectordrawable/vectordrawable-animated/1.1.0/vectordrawable-animated-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.vectordrawable:vectordrawable`](https://dl.google.com/dl/android/maven2/androidx/vectordrawable/vectordrawable/1.1.0/vectordrawable-1.1.0-sources.jar) | 1.1.0 | Apache-2.0 |
| [`androidx.versionedparcelable:versionedparcelable`](https://dl.google.com/dl/android/maven2/androidx/versionedparcelable/versionedparcelable/1.1.1/versionedparcelable-1.1.1-sources.jar) | 1.1.1 | Apache-2.0 |
| [`androidx.viewpager:viewpager`](https://dl.google.com/dl/android/maven2/androidx/viewpager/viewpager/1.0.0/viewpager-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.webkit:webkit`](https://dl.google.com/dl/android/maven2/androidx/webkit/webkit/1.12.1/webkit-1.12.1-sources.jar) | 1.12.1 | Apache-2.0 |
| [`androidx.window.extensions.core:core`](https://dl.google.com/dl/android/maven2/androidx/window/extensions/core/core/1.0.0/core-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`androidx.window:window`](https://dl.google.com/dl/android/maven2/androidx/window/window/1.3.0/window-1.3.0-sources.jar) | 1.3.0 | Apache-2.0 |
| [`androidx.work:work-runtime`](https://dl.google.com/dl/android/maven2/androidx/work/work-runtime/2.10.5/work-runtime-2.10.5-sources.jar) | 2.10.5 | Apache-2.0 |
| [`com.google.auto.value:auto-value-annotations`](https://repo.maven.apache.org/maven2/com/google/auto/value/auto-value-annotations/1.6.3/auto-value-annotations-1.6.3-sources.jar) | 1.6.3 | Apache-2.0 |
| [`com.google.guava:failureaccess`](https://repo.maven.apache.org/maven2/com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2-sources.jar) | 1.0.2 | Apache-2.0 |
| [`com.google.guava:guava`](https://repo.maven.apache.org/maven2/com/google/guava/guava/33.3.1-android/guava-33.3.1-android-sources.jar) | 33.3.1-android | Apache-2.0 |
| [`com.google.zxing:core`](https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3-sources.jar) | 3.5.3 | Apache-2.0 |
| [`com.squareup.okhttp3:okhttp-android`](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-android/5.1.0/okhttp-android-5.1.0-sources.jar) | 5.1.0 | Apache-2.0 |
| [`com.squareup.okio:okio-jvm`](https://repo.maven.apache.org/maven2/com/squareup/okio/okio-jvm/3.16.0/okio-jvm-3.16.0-sources.jar) | 3.16.0 | Apache-2.0 |
| [`io.ktor:ktor-client-core-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-client-core-jvm/3.3.0/ktor-client-core-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-client-okhttp-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-client-okhttp-jvm/3.3.0/ktor-client-okhttp-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-events-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-events-jvm/3.3.0/ktor-events-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-http-cio-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-http-cio-jvm/3.3.0/ktor-http-cio-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-http-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-http-jvm/3.3.0/ktor-http-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-io-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-io-jvm/3.3.0/ktor-io-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-network-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-network-jvm/3.3.0/ktor-network-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-serialization-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-serialization-jvm/3.3.0/ktor-serialization-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-sse-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-sse-jvm/3.3.0/ktor-sse-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-utils-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-utils-jvm/3.3.0/ktor-utils-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-websocket-serialization-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-websocket-serialization-jvm/3.3.0/ktor-websocket-serialization-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`io.ktor:ktor-websockets-jvm`](https://repo.maven.apache.org/maven2/io/ktor/ktor-websockets-jvm/3.3.0/ktor-websockets-jvm-3.3.0-sources.jar) | 3.3.0 | Apache-2.0 |
| [`org.bouncycastle:bcprov-jdk18on`](https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk18on/1.79/bcprov-jdk18on-1.79-sources.jar) | 1.79 | [Bouncy Castle](../third-party/BouncyCastle/LICENSE) |
| [`org.jetbrains.kotlin:kotlin-android-extensions-runtime`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-android-extensions-runtime/1.9.22/kotlin-android-extensions-runtime-1.9.22-sources.jar) | 1.9.22 | Apache-2.0 |
| [`org.jetbrains.kotlin:kotlin-parcelize-runtime`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-parcelize-runtime/1.9.22/kotlin-parcelize-runtime-1.9.22-sources.jar) | 1.9.22 | Apache-2.0 |
| [`org.jetbrains.kotlin:kotlin-stdlib`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.4.20/kotlin-stdlib-2.4.20-sources.jar) | 2.4.20 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-android`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-android/1.10.2/kotlinx-coroutines-android-1.10.2-sources.jar) | 1.10.2 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.2/kotlinx-coroutines-core-jvm-1.10.2-sources.jar) | 1.10.2 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-coroutines-slf4j`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-slf4j/1.10.2/kotlinx-coroutines-slf4j-1.10.2-sources.jar) | 1.10.2 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-io-bytestring-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-io-bytestring-jvm/0.8.0/kotlinx-io-bytestring-jvm-0.8.0-sources.jar) | 0.8.0 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-io-core-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-io-core-jvm/0.8.0/kotlinx-io-core-jvm-0.8.0-sources.jar) | 0.8.0 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-serialization-core-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.9.0/kotlinx-serialization-core-jvm-1.9.0-sources.jar) | 1.9.0 | Apache-2.0 |
| [`org.jetbrains.kotlinx:kotlinx-serialization-json-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.9.0/kotlinx-serialization-json-jvm-1.9.0-sources.jar) | 1.9.0 | Apache-2.0 |
| [`org.jetbrains:annotations`](https://repo.maven.apache.org/maven2/org/jetbrains/annotations/23.0.0/annotations-23.0.0-sources.jar) | 23.0.0 | Apache-2.0 |
| [`org.jetbrains:markdown-jvm`](https://repo.maven.apache.org/maven2/org/jetbrains/markdown-jvm/0.7.3/markdown-jvm-0.7.3-sources.jar) | 0.7.3 | Apache-2.0 |
| [`org.jspecify:jspecify`](https://repo.maven.apache.org/maven2/org/jspecify/jspecify/1.0.0/jspecify-1.0.0-sources.jar) | 1.0.0 | Apache-2.0 |
| [`org.slf4j:slf4j-api`](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17-sources.jar) | 2.0.17 | [MIT](../third-party/SLF4J/LICENSE.txt) |

## Compatibility modules without implementation classes

- [`androidx.activity:activity-ktx:1.10.1`](https://dl.google.com/dl/android/maven2/androidx/activity/activity-ktx/1.10.1/activity-ktx-1.10.1.pom)
- [`androidx.collection:collection-ktx:1.5.0`](https://dl.google.com/dl/android/maven2/androidx/collection/collection-ktx/1.5.0/collection-ktx-1.5.0.pom)
- [`androidx.lifecycle:lifecycle-common-java8:2.9.0`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-common-java8/2.9.0/lifecycle-common-java8-2.9.0.pom)
- [`androidx.lifecycle:lifecycle-livedata-core-ktx:2.9.0`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-livedata-core-ktx/2.9.0/lifecycle-livedata-core-ktx-2.9.0.pom)
- [`androidx.lifecycle:lifecycle-runtime-ktx-android:2.9.0`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-runtime-ktx-android/2.9.0/lifecycle-runtime-ktx-android-2.9.0.pom)
- [`androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel-ktx/2.9.0/lifecycle-viewmodel-ktx-2.9.0.pom)
- [`androidx.room:room-ktx:2.7.2`](https://dl.google.com/dl/android/maven2/androidx/room/room-ktx/2.7.2/room-ktx-2.7.2.pom)
- [`androidx.savedstate:savedstate-ktx:1.3.0`](https://dl.google.com/dl/android/maven2/androidx/savedstate/savedstate-ktx/1.3.0/savedstate-ktx-1.3.0.pom)
- [`androidx.work:work-runtime-ktx:2.10.5`](https://dl.google.com/dl/android/maven2/androidx/work/work-runtime-ktx/2.10.5/work-runtime-ktx-2.10.5.pom)
- [`com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava`](https://repo.maven.apache.org/maven2/com/google/guava/listenablefuture/9999.0-empty-to-avoid-conflict-with-guava/listenablefuture-9999.0-empty-to-avoid-conflict-with-guava.pom)
