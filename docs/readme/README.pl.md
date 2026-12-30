# FlashNAS Mobile

FlashNAS zamienia domowy komputer w serwer NAS. Wybierz albumy na iPhonie lub telefonie z Androidem, a kopie zdjęć i filmów trafią do wskazanego folderu na komputerze. Oryginalne pliki możesz otwierać bezpośrednio w menedżerze plików.

<a name="install"></a>

**[Pobierz](https://flashnas.tech/pl/download/)** · [Oficjalna strona](https://flashnas.tech/pl/) · [▶ Obejrzyj film o FlashNAS](https://flashnas.tech/pl/#overview) · [Poradniki wideo](https://flashnas.tech/pl/tutorials/)

<p align="center"><a href="https://flashnas.tech/pl/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <strong>Polski</strong> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Przewodnik po repozytorium](#map) · [Kompilowanie FlashNAS ze źródeł](#development) · [License · Licencja](#license)

<a name="map"></a>

## Przewodnik po repozytorium

Dzięki Kotlin Multiplatform aplikacje mobilne korzystają ze wspólnej logiki tworzenia kopii zapasowych. Aplikacje na Androida i iOS uzyskują dostęp do zdjęć za pomocą natywnych interfejsów i systemowych API danej platformy. Oprogramowanie hosta ma oddzielną licencję. Jego kod źródłowy nie jest zawarty w tym repozytorium.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Jak przebiega tworzenie kopii zdjęcia

1. **Wybór albumów** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Dostęp do biblioteki zdjęć** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Planowanie i wykonanie kopii** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Układ katalogów

- **Interfejsy natywne** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Wspólna logika** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API platformy** [`platform-sdk/`](../../platform-sdk/)
- **Dołączone miniaplikacje** [`miniapps/README.md`](../../miniapps/README.md) Połączenie i dostęp · Pobrane · Kamery · Zarządzanie · Udostępnianie w sieci · Przestrzeń synchronizacji
- **Skrypty i pliki wejściowe kompilacji** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Wersje zależności** [`native/locks/`](../../native/locks/)

### Dokumentacja

[Projekt](../../docs/design.md) · [Testy akceptacyjne](../../docs/acceptance.md) · [Jak współtworzyć](../../CONTRIBUTING.md) · [Umowa dla współtwórców](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Kompilowanie FlashNAS ze źródeł

[Kompilowanie FlashNAS ze źródeł](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android i iOS korzystają z tego samego kodu klienta i identyfikatora `tech.flashnas.client`. Oficjalny system CI wybiera autoryzację wcześniej zarejestrowaną w chmurze i dołącza odpowiednie dane dla wersji docelowej. Chronione usługi wymagają odpowiedniej autoryzacji. Pełny kod klienta można skompilować lokalnie.

Przed otwarciem projektu skompiluj go na Macu z układem Apple. Wybierz pełną instalację Xcode i zezwól Go na dobór narzędzi. Pierwsza kompilacja pobiera zależności w określonych wersjach.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

Dla jednej platformy zastąp `both` przez `android` lub `ios`.

### Wyniki kompilacji

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Uruchamianie i testy

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Aby zainstalować aplikację na urządzeniu, wybierz w Xcode zespół i profil aprowizacji obsługujące ten identyfikator.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Dołączone miniaplikacje**

```sh
yarn --cwd miniapps test
```

Edytuj oryginały w `client/source/` i uruchom `python3.12 tools/prepare_client.py`, aby utworzyć brakujące pliki. Skrypt zatrzyma się, jeśli pliki lokalne różnią się od źródeł.

Otwórz IDE po pierwszej kompilacji.

<a name="license"></a>

## License · Licencja

**Kod FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Możesz używać, modyfikować i rozpowszechniać własny kod FlashNAS Mobile również w celach komercyjnych. Przy rozpowszechnianiu udostępnij odpowiadający mu kod źródłowy zgodnie z licencją. Jeśli zmodyfikowana wersja obsługuje interakcję przez sieć, wyraźnie zaoferuj wszystkim użytkownikom korzystającym z niej zdalnie bezpłatny dostęp do odpowiedniego kodu źródłowego.

**[Licencja komercyjna](../../COMMERCIAL.md)** AGPL pozwala na użytek komercyjny. Skontaktuj się z nami, jeśli potrzebujesz innych warunków dla integracji z zamkniętym oprogramowaniem, preinstalacji lub dystrybucji OEM.

**[Zasady używania marki](../../TRADEMARK.md)** Użycie nazwy i logo FlashNAS podlega zasadom marki. Zewnętrzne komponenty zachowują własne licencje.

[Licencja na kod źródłowy](../../LICENSE) · [Komponenty innych firm](../../THIRD-PARTY.md) · [Jak współtworzyć](../../CONTRIBUTING.md) · [Umowa dla współtwórców](../../CLA.md) · [Zgłoś problem bezpieczeństwa](../../SECURITY.md)
