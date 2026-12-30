# FlashNAS Mobile

FlashNAS перетворює домашній комп’ютер на мережеве сховище NAS. З iPhone чи смартфона з Android можна керувати файлами, переглядати альбоми, слухати музику й дивитися відео, створювати резервні копії фото й відео та керувати спільними мережевими ресурсами, синхронізацією й камерами. Файли зберігаються у вибраній вами папці на комп’ютері.

<a name="install"></a>

**[Завантажити](https://flashnas.tech/uk/download/)** · [Офіційний сайт](https://flashnas.tech/uk/) · [▶ Переглянути огляд FlashNAS](https://flashnas.tech/uk/#overview) · [Відеоуроки](https://flashnas.tech/uk/tutorials/)

<p align="center"><a href="https://flashnas.tech/uk/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <strong>Українська</strong></p>

[Карта репозиторію](#map) · [Збірка FlashNAS із вихідного коду](#development) · [License · Ліцензія](#license)

## Збирання з одного вихідного коду

Офіційні інсталяційні пакети мобільних застосунків і локальні збірки використовують той самий повний вихідний код клієнта. Щоб зібрати певний випуск, перейдіть на відповідний тег і дотримуйтеся вказівок у ньому. Програма для комп’ютера має окрему ліцензію. Її вихідного коду немає в цьому репозиторії.

[Збірка FlashNAS із вихідного коду](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Авторизація хмарних запитів** До офіційних збірок додаються дані авторизації для відповідного випуску. Застосунок використовує їх для захищених хмарних запитів, наприклад під час надсилання відгуку з телефона. Для самостійного збирання ці дані не потрібні. Під час підключення до власного NAS функції клієнта й правила доступу для облікових записів такі самі, як в офіційній версії.

**Підписування застосунку** Репозиторій не містить ключів або сертифікатів для підписування офіційних випусків. Перед установленням підпишіть застосунок власним ключем. Для оновлення встановленого застосунку на Android потрібен сумісний підпис. Для встановлення на фізичний пристрій iOS також потрібен відповідний профіль підготовки.

<a name="map"></a>

## Карта репозиторію

Застосунки для Android та iOS використовують нативні інтерфейси. Завдяки Kotlin Multiplatform вони мають спільну логіку підключення до пристроїв, роботи з обліковими записами, файлами й медіаданими, керування завданнями передавання та резервного копіювання. Шість вбудованих мінізастосунків отримують доступ до функцій хоста через API клієнта.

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
  K -.-> Q["ClientCloud · Авторизація хмарних запитів"]
```

### Призначення каталогів

- **Власні інтерфейси платформ** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Спільна логіка** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **API платформ** [`platform-sdk/`](../../platform-sdk/)
- **Вбудовані мінізастосунки** [`miniapps/README.md`](../../miniapps/README.md) [Підключення й доступ](../../miniapps/src/Access.svelte) · [Завантаження](../../miniapps/src/Downloads.svelte) · [Камери](../../miniapps/src/Nvr.svelte) · [Мережевий спільний доступ](../../miniapps/src/Network.svelte) · [Керування](../../miniapps/src/Management.svelte) · [Простір синхронізації](../../miniapps/src/Sync.svelte)
- **Сценарії та вхідні файли збирання** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Версії залежностей** [`native/locks/`](../../native/locks/)

### Документація

[Проєктування](../../docs/design.md) · [Приймальні тести](../../docs/acceptance.md) · [Як долучитися](../../CONTRIBUTING.md) · [Угода з учасниками](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Збірка FlashNAS із вихідного коду

Спершу зберіть проєкт на Mac із чипом Apple, а потім відкривайте його в середовищі розробки. Виберіть повну версію Xcode й дозвольте Go вибирати інструменти автоматично. Під час першої збірки завантажуються залежності фіксованих версій.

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

Для однієї платформи замініть `both` на `android` або `ios`.

### Результати збирання

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Запуск і тестування

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Для встановлення на пристрій виберіть у Xcode команду й профіль підготовки, які підтримують цей ідентифікатор застосунку.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Вбудовані мінізастосунки**

```sh
yarn --cwd miniapps test
```

Змінюйте оригінали в `client/source/` і запускайте `python3.12 tools/prepare_client.py`, щоб створити відсутні файли. Якщо локальні файли відрізняються, скрипт зупиниться.

Відкрийте IDE після першої збірки.

<a name="license"></a>

## License · Ліцензія

**Код FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Власний код FlashNAS Mobile можна використовувати, змінювати й поширювати, зокрема з комерційною метою. Під час поширення надавайте відповідний вихідний код згідно з ліцензією. Якщо змінена версія підтримує взаємодію через мережу, помітно запропонуйте всім, хто взаємодіє з нею віддалено, безоплатно отримати відповідний вихідний код.

**[Комерційна ліцензія](../../COMMERCIAL.md)** AGPL дозволяє комерційне використання. Щодо інших умов інтеграції в закриті продукти, попереднього встановлення або OEM-розповсюдження зверніться до нас.

**[Політика бренду](../../TRADEMARK.md)** Використання назви й логотипа FlashNAS регулюється правилами бренду. Сторонні компоненти зберігають власні ліцензії.

[Ліцензія на вихідний код](../../LICENSE) · [Сторонні компоненти](../../THIRD-PARTY.md) · [Як долучитися](../../CONTRIBUTING.md) · [Угода з учасниками](../../CLA.md) · [Повідомити про проблему безпеки](../../SECURITY.md)
