# FlashNAS Mobile

FlashNAS로 집에 있는 컴퓨터를 NAS로 사용할 수 있습니다. iPhone이나 Android 휴대폰에서 앨범을 선택하면 사진과 동영상이 컴퓨터에서 지정한 폴더에 백업됩니다. 원본 파일은 파일 관리자에서 바로 열 수 있습니다.

<a name="install"></a>

**[다운로드](https://flashnas.tech/ko/download/)** · [공식 웹사이트](https://flashnas.tech/ko/) · [▶ FlashNAS 소개 영상 보기](https://flashnas.tech/ko/#overview) · [동영상 튜토리얼](https://flashnas.tech/ko/tutorials/)

<p align="center"><a href="https://flashnas.tech/ko/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <strong>한국어</strong> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[저장소 안내](#map) · [소스에서 FlashNAS 빌드하기](#development) · [License · 라이선스](#license)

<a name="map"></a>

## 저장소 안내

모바일 앱은 Kotlin Multiplatform으로 백업 로직을 공유합니다. Android와 iOS 앱은 각 플랫폼의 네이티브 인터페이스와 시스템 API를 사용해 사진에 접근합니다. 호스트 소프트웨어에는 별도 라이선스가 적용되며 소스 코드는 이 저장소에 포함되어 있지 않습니다.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### 사진 한 장의 백업 과정 따라가기

1. **앨범 선택** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **사진 보관함 접근** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **백업 계획 및 실행** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### 디렉터리별 역할

- **네이티브 화면** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **공유 로직** [`shared/`](../../shared/) · Kotlin Multiplatform
- **플랫폼 API** [`platform-sdk/`](../../platform-sdk/)
- **기본 미니 앱** [`miniapps/README.md`](../../miniapps/README.md) 연결 및 접근 · 다운로드 · 카메라 · 관리 · 네트워크 공유 · 동기화 공간
- **빌드 스크립트와 입력 파일** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **의존성 버전** [`native/locks/`](../../native/locks/)

### 문서

[설계](../../docs/design.md) · [인수 테스트](../../docs/acceptance.md) · [기여 가이드](../../CONTRIBUTING.md) · [기여자 라이선스 계약](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## 소스에서 FlashNAS 빌드하기

[소스에서 FlashNAS 빌드하기](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android와 iOS는 같은 클라이언트 소스와 앱 ID `tech.flashnas.client`를 사용합니다. 공식 CI는 클라우드에 이미 등록된 권한을 선택하고 대상 버전에 맞는 인증 정보를 빌드에 포함합니다. 보호된 서비스에는 해당 빌드의 인증 정보가 필요합니다. 로컬에서도 전체 클라이언트를 빌드할 수 있습니다.

Apple Silicon Mac에서 먼저 빌드한 다음 프로젝트를 여세요. 정식 Xcode를 선택하고 Go의 자동 도구 체인 선택을 허용하세요. 첫 빌드에서는 고정된 버전의 의존성을 다운로드합니다.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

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
