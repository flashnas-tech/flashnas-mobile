# FlashNAS Mobile

FlashNAS превращает домашний компьютер в сетевое хранилище NAS. На iPhone или смартфоне с Android можно управлять файлами, просматривать альбомы, слушать музыку и смотреть видео, создавать резервные копии фото и видео и управлять общими сетевыми ресурсами, синхронизацией и камерами. Файлы сохраняются в выбранной вами папке на компьютере.

<a name="install"></a>

**[Скачать](https://flashnas.tech/ru/download/)** · [Официальный сайт](https://flashnas.tech/ru/) · [▶ Посмотреть обзор FlashNAS](https://flashnas.tech/ru/#overview) · [Видеоуроки](https://flashnas.tech/ru/tutorials/)

<p align="center"><a href="https://flashnas.tech/ru/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <strong>Русский</strong> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Карта репозитория](#map) · [Сборка FlashNAS из исходного кода](#development) · [License · Лицензия](#license)

## Сборка из одного и того же исходного кода

Официальные установочные пакеты мобильных приложений и локальные сборки используют один и тот же полный исходный код клиента. Чтобы собрать определённый выпуск, переключитесь на соответствующий тег и следуйте инструкциям в нём. Программа для компьютера лицензируется отдельно. Её исходного кода нет в этом репозитории.

[Сборка FlashNAS из исходного кода](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Авторизация облачных запросов** В официальные сборки включаются данные авторизации для соответствующего выпуска. Приложение использует их для защищённых облачных запросов, например при отправке отзыва с телефона. Для самостоятельной сборки эти данные не нужны. При подключении к собственному NAS функции клиента и правила доступа для учётных записей такие же, как в официальной версии.

**Подпись приложения** Репозиторий не содержит ключей и сертификатов подписи официальных выпусков. Перед установкой подпишите приложение собственным ключом. Чтобы обновить установленное приложение на Android, нужна совместимая подпись. Для установки приложения на физическое устройство iOS также требуется соответствующий профиль подготовки.

<a name="map"></a>

## Карта репозитория

Приложения для Android и iOS используют нативные интерфейсы. Благодаря Kotlin Multiplatform у них общая логика подключения к устройствам, работы с учётными записями, файлами и медиаданными, управления передачей данных и резервного копирования. Шесть встроенных мини-приложений обращаются к функциям хоста через API клиента.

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
  K -.-> Q["ClientCloud · Авторизация облачных запросов"]
```

### Назначение каталогов

- **Платформенные интерфейсы** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Общая логика** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **API платформ** [`platform-sdk/`](../../platform-sdk/)
- **Встроенные мини-приложения** [`miniapps/README.md`](../../miniapps/README.md) [Подключение и доступ](../../miniapps/src/Access.svelte) · [Загрузки](../../miniapps/src/Downloads.svelte) · [Камеры](../../miniapps/src/Nvr.svelte) · [Сетевой доступ](../../miniapps/src/Network.svelte) · [Управление](../../miniapps/src/Management.svelte) · [Папка синхронизации](../../miniapps/src/Sync.svelte)
- **Сценарии и входные файлы сборки** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Версии зависимостей** [`native/locks/`](../../native/locks/)

### Документация

[Проектирование](../../docs/design.md) · [Приёмочные тесты](../../docs/acceptance.md) · [Участие в проекте](../../CONTRIBUTING.md) · [Соглашение с участниками](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Сборка FlashNAS из исходного кода

Соберите проект на Mac с чипом Apple до открытия в среде разработки. Выберите полную версию Xcode и разрешите Go автоматически подбирать инструменты. При первой сборке загружаются зависимости фиксированных версий.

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

Для одной платформы замените `both` на `android` или `ios`.

### Результаты сборки

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Запуск и тестирование

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Для установки на устройство выберите в Xcode команду и профиль подготовки, поддерживающие этот идентификатор приложения.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Встроенные мини-приложения**

```sh
yarn --cwd miniapps test
```

Измените исходные файлы в `client/source/` и выполните `python3.12 tools/prepare_client.py`, чтобы создать недостающие файлы. При расхождениях с локальными файлами скрипт остановится.

Откройте IDE после первой сборки.

<a name="license"></a>

## License · Лицензия

**Код FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Собственный код FlashNAS Mobile можно использовать, изменять и распространять, в том числе в коммерческих целях. При распространении предоставляйте соответствующий исходный код согласно лицензии. Если изменённая версия допускает взаимодействие по сети, на видном месте предложите всем, кто работает с ней удалённо, бесплатно получить соответствующий исходный код.

**[Коммерческая лицензия](../../COMMERCIAL.md)** AGPL разрешает коммерческое использование. Для иных условий интеграции в закрытые продукты, предустановки или OEM-распространения свяжитесь с нами.

**[Правила использования бренда](../../TRADEMARK.md)** Использование названия и логотипа FlashNAS регулируется правилами бренда. У сторонних компонентов свои лицензии.

[Лицензия на исходный код](../../LICENSE) · [Сторонние компоненты](../../THIRD-PARTY.md) · [Участие в проекте](../../CONTRIBUTING.md) · [Соглашение с участниками](../../CLA.md) · [Сообщить о проблеме безопасности](../../SECURITY.md)
