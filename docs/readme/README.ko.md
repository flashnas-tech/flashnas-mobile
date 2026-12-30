# FlashNAS Mobile

FlashNAS로 집에 있는 컴퓨터를 NAS로 사용할 수 있습니다. iPhone이나 Android 휴대폰에서 파일 관리, 앨범 탐색, 음악 및 동영상 재생, 사진과 동영상 백업을 할 수 있으며 네트워크 공유, 동기화, 카메라도 관리할 수 있습니다. 파일은 컴퓨터에서 지정한 폴더에 저장됩니다.

<a name="install"></a>

**[다운로드](https://flashnas.tech/ko/download/)** · [공식 웹사이트](https://flashnas.tech/ko/) · [▶ FlashNAS 소개 영상 보기](https://flashnas.tech/ko/#overview) · [동영상 튜토리얼](https://flashnas.tech/ko/tutorials/)

<p align="center"><a href="https://flashnas.tech/ko/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <strong>한국어</strong> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[저장소 안내](#map) · [소스에서 FlashNAS 빌드하기](#development) · [License · 라이선스](#license)

## 동일한 소스 코드로 빌드

공식 모바일 설치 패키지와 로컬 빌드는 동일한 클라이언트 소스 코드 전체를 사용합니다. 특정 릴리스를 빌드하려면 해당 태그를 체크아웃한 뒤 태그에 포함된 안내를 따르세요. 호스트 소프트웨어에는 별도 라이선스가 적용되며 소스 코드는 이 저장소에 포함되어 있지 않습니다.

[소스에서 FlashNAS 빌드하기](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**클라우드 요청 권한** 공식 빌드에는 해당 버전에 맞는 권한 부여 자료가 포함됩니다. 앱은 휴대폰에서 피드백을 제출하는 등 보호된 클라우드 요청을 보낼 때 이 자료를 사용합니다. 직접 빌드할 때는 이 자료가 필요하지 않습니다. 자신의 NAS에 연결하면 공식 버전과 동일한 클라이언트 기능과 계정 권한 규칙이 적용됩니다.

**앱 서명** 저장소에는 공식 릴리스의 서명 키나 인증서가 포함되어 있지 않습니다. 본인의 서명 자격 증명으로 앱에 서명한 후 설치하세요. Android에서 기존 앱을 업데이트하려면 호환되는 서명이 필요합니다. iOS 실기기에 설치하려면 일치하는 프로비저닝 프로파일도 필요합니다.

<a name="map"></a>

## 저장소 안내

Android와 iOS 앱은 네이티브 인터페이스를 사용합니다. 기기 연결, 계정, 파일 및 미디어, 전송 작업, 백업 로직은 Kotlin Multiplatform으로 공유합니다. 앱에 포함된 미니 앱 6개는 클라이언트 API를 통해 호스트 기능에 접근합니다.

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
  K -.-> Q["ClientCloud · 클라우드 요청 권한"]
```

### 디렉터리별 역할

- **네이티브 화면** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **공유 로직** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **플랫폼 API** [`platform-sdk/`](../../platform-sdk/)
- **기본 미니 앱** [`miniapps/README.md`](../../miniapps/README.md) [연결 및 접근](../../miniapps/src/Access.svelte) · [다운로드](../../miniapps/src/Downloads.svelte) · [카메라](../../miniapps/src/Nvr.svelte) · [네트워크 공유](../../miniapps/src/Network.svelte) · [관리](../../miniapps/src/Management.svelte) · [동기화 공간](../../miniapps/src/Sync.svelte)
- **빌드 스크립트와 입력 파일** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **의존성 버전** [`native/locks/`](../../native/locks/)

### 문서

[설계](../../docs/design.md) · [인수 테스트](../../docs/acceptance.md) · [기여 가이드](../../CONTRIBUTING.md) · [기여자 라이선스 계약](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## 소스에서 FlashNAS 빌드하기

Apple Silicon Mac에서 먼저 빌드한 다음 프로젝트를 여세요. 정식 Xcode를 선택하고 Go의 자동 도구 체인 선택을 허용하세요. 첫 빌드에서는 고정된 버전의 의존성을 다운로드합니다.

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

한 플랫폼만 빌드하려면 `both`를 `android` 또는 `ios`로 바꾸세요.

### 빌드 결과물

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### 실행 및 테스트

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

기기에 설치하려면 Xcode에서 이 앱 ID에 맞는 개발 팀과 프로비저닝 프로파일을 선택하세요.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**기본 미니 앱**

```sh
yarn --cwd miniapps test
```

`client/source/`의 원본을 편집한 뒤 `python3.12 tools/prepare_client.py`를 실행해 누락된 파일을 생성하세요. 기존 파일 내용이 다르면 작업이 중단됩니다.

처음 빌드한 후 IDE를 여세요.

<a name="license"></a>

## License · 라이선스

**FlashNAS 코드** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

FlashNAS Mobile 자체 코드는 상업적 목적을 포함해 사용, 수정 및 배포할 수 있습니다. 배포 시 라이선스에 따라 해당 소스 코드를 제공하세요. 수정한 버전이 네트워크 상호작용을 지원하면 원격으로 상호작용하는 모든 사용자에게 해당 소스 코드를 무료로 받을 방법을 눈에 잘 띄게 표시하세요.

**[상업용 라이선스](../../COMMERCIAL.md)** AGPL을 준수하면 상업적으로 이용할 수 있습니다. 비공개 제품 통합, 기기 사전 설치 또는 OEM 배포에 다른 조건이 필요하면 문의하세요.

**[브랜드 정책](../../TRADEMARK.md)** FlashNAS 이름과 로고에는 브랜드 정책이 적용됩니다. 타사 구성 요소에는 각 라이선스가 적용됩니다.

[소스 코드 라이선스](../../LICENSE) · [타사 구성 요소](../../THIRD-PARTY.md) · [기여 가이드](../../CONTRIBUTING.md) · [기여자 라이선스 계약](../../CLA.md) · [보안 문제 신고](../../SECURITY.md)
