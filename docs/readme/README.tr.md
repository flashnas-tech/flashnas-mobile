# FlashNAS Mobile

FlashNAS, evinizdeki bilgisayarı bir NAS cihazına dönüştürür. iPhone veya Android telefonunuzdan dosyaları yönetebilir, albümlere göz atabilir, müzik ve video oynatabilir, fotoğraf ve videoları yedekleyebilirsiniz. Ağ paylaşımlarını, eşitlemeyi ve kameraları da yönetebilirsiniz. Dosyalar bilgisayarınızda seçtiğiniz klasöre kaydedilir.

<a name="install"></a>

**[İndir](https://flashnas.tech/tr/download/)** · [Resmî site](https://flashnas.tech/tr/) · [▶ FlashNAS tanıtım videosunu izleyin](https://flashnas.tech/tr/#overview) · [Eğitim videoları](https://flashnas.tech/tr/tutorials/)

<p align="center"><a href="https://flashnas.tech/tr/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <strong>Türkçe</strong> · <a href="README.uk.md">Українська</a></p>

[Depo rehberi](#map) · [FlashNAS’ı kaynak koddan derleme](#development) · [License · Lisans](#license)

## Aynı kaynak koddan derleme

Resmî mobil kurulum paketleri ve yerel derlemeler, istemcinin aynı eksiksiz kaynak kodunu kullanır. Belirli bir sürümü derlemek için ilgili etikete geçin ve etiketteki yönergeleri izleyin. Ana bilgisayar yazılımı ayrı olarak lisanslanır. Kaynak kodu bu depoda yer almaz.

[FlashNAS’ı kaynak koddan derleme](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Bulut isteklerinin yetkilendirilmesi** Resmî derlemeler, ilgili sürüme özgü yetkilendirme bilgilerini içerir. Uygulama bu bilgileri, telefondan geri bildirim gönderme gibi korumalı bulut istekleri için kullanır. Uygulamayı kendiniz derlerken bu bilgilere ihtiyacınız yoktur. Kendi NAS cihazınıza bağlandığınızda istemci özellikleri ve hesap izin kuralları resmî sürümle aynıdır.

**Uygulama imzalama** Depoda resmî sürümlerin imza anahtarları veya sertifikaları bulunmaz. Uygulamayı yüklemeden önce kendi imzalama bilgilerinizle imzalayın. Android’de yüklü uygulamayı güncellemek için uyumlu bir imza gerekir. Fiziksel bir iOS cihazına yükleme yapmak için ayrıca eşleşen bir provizyon profili gerekir.

<a name="map"></a>

## Depo rehberi

Android ve iOS uygulamaları yerel arayüzler kullanır. Cihaz bağlantıları, hesaplar, dosya ve medya yönetimi, aktarım görevleri ve yedeklemeye ilişkin mantık Kotlin Multiplatform ile paylaşılır. Pakete dahil altı mini uygulama, istemci API’si üzerinden ana bilgisayarın işlevlerine erişir.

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
  K -.-> Q["ClientCloud · Bulut isteklerinin yetkilendirilmesi"]
```

### Dizinlerin işlevleri

- **Yerel arayüzler** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Ortak mantık** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **Platform API’leri** [`platform-sdk/`](../../platform-sdk/)
- **Yerleşik mini uygulamalar** [`miniapps/README.md`](../../miniapps/README.md) [Bağlantı ve erişim](../../miniapps/src/Access.svelte) · [İndirilenler](../../miniapps/src/Downloads.svelte) · [Kameralar](../../miniapps/src/Nvr.svelte) · [Ağ paylaşımı](../../miniapps/src/Network.svelte) · [Yönetim](../../miniapps/src/Management.svelte) · [Eşitleme alanı](../../miniapps/src/Sync.svelte)
- **Derleme betikleri ve girdileri** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Bağımlılık sürümleri** [`native/locks/`](../../native/locks/)

### Belgeler

[Tasarım](../../docs/design.md) · [Kabul testleri](../../docs/acceptance.md) · [Katkıda bulunma](../../CONTRIBUTING.md) · [Katkıda bulunanlar sözleşmesi](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## FlashNAS’ı kaynak koddan derleme

Projeyi açmadan önce Apple çipli bir Mac üzerinde derleyin. Tam Xcode kurulumunu seçin ve Go’nun araç zincirini seçmesine izin verin. İlk derleme sabitlenmiş bağımlılıkları indirir.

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

Tek platform için `both` yerine `android` veya `ios` yazın.

### Derleme çıktıları

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Çalıştırma ve test

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Cihaza yüklemek için Xcode’da bu uygulama kimliğini destekleyen bir ekip ve sağlama profili seçin.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Yerleşik mini uygulamalar**

```sh
yarn --cwd miniapps test
```

`client/source/` içindeki kaynak dosyaları düzenleyip eksik dosyaları oluşturmak için `python3.12 tools/prepare_client.py` komutunu çalıştırın. Yerel dosyalar farklıysa işlem durur.

İlk derlemeden sonra IDE’yi açın.

<a name="license"></a>

## License · Lisans

**FlashNAS kodu** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

FlashNAS Mobile’ın kendi kodunu ticari amaçlar da dahil olmak üzere kullanabilir, değiştirebilir ve dağıtabilirsiniz. Dağıtımda ilgili kaynak kodunu lisansa uygun olarak sağlayın. Değiştirdiğiniz sürüm ağ üzerinden etkileşimi destekliyorsa uzaktan etkileşim kuran tüm kullanıcılara ilgili kaynak kodunu ücretsiz edinme yolunu belirgin biçimde sunun.

**[Ticari lisans](../../COMMERCIAL.md)** AGPL ticari kullanıma izin verir. Kapalı kaynaklı ürünlerle entegrasyon, ön yükleme veya OEM dağıtımı için farklı koşullar gerekiyorsa bize ulaşın.

**[Marka politikası](../../TRADEMARK.md)** FlashNAS adı ve logosu için marka politikası geçerlidir. Üçüncü taraf bileşenler kendi lisanslarını korur.

[Kaynak kodu lisansı](../../LICENSE) · [Üçüncü taraf bileşenleri](../../THIRD-PARTY.md) · [Katkıda bulunma](../../CONTRIBUTING.md) · [Katkıda bulunanlar sözleşmesi](../../CLA.md) · [Güvenlik sorunu bildir](../../SECURITY.md)
