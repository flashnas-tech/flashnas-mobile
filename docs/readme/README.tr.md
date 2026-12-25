<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS evde NAS kurmanızı sağlayan bir yazılımdır. Bilgisayarınıza kurup diskinizde bir klasör seçin. Aileniz iPhone veya Android telefonlarındaki fotoğraf ve videoları evdeki Wi-Fi ağı üzerinden doğrudan bu klasöre yedekleyebilir. Ayrı bir NAS cihazı veya bulut hesabı gerekmez.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">İndirmeler</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/tr/#walkthrough">Görselli kılavuzlar</a> &nbsp;·&nbsp; <a href="#development">Hızlı derleme</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/tr/">Web sitesi</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Üçüncü taraf bileşenleri</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <strong>Türkçe</strong> · <a href="README.uk.md">Українська</a></p>

> **Topluluk sürümünün kaynak kodu**
>
> Bu depoda yalnızca Android ve iOS istemcilerinin topluluk sürümüne ait kaynak kodu bulunur. NAS sunucusunu ayrıca kurun. Kendi NAS’ınıza bağlanmak için de yerel bir hesap ve gerekli izinler gerekir. [AGPL-3.0-only](../../LICENSE) · [Ticari lisans](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Diskteki ilk fotoğrafınız</a> · <a href="#features">Özellikler</a> · <a href="#install">Kurulum ve güncellemeler</a> · <a href="#map">Depo rehberi</a> · <a href="#community">Topluluk ve geri bildirim</a></p>

<a name="first-photo"></a>

## İlk fotoğrafınız nereye kaydedilir?

1. **Bilgisayara kurun** Windows için x64 kurulum dosyasını seçin. Apple çipli Mac’te DMG’yi açın ve uygulamayı Uygulamalar’a sürükleyin. Yeni bir sistem için boş bir sistem klasörü seçin ve hizmetin başlamasını bekleyin. Fotoğraf hedefini daha sonra telefondan seçersiniz.
2. **Doğru kodu okutun** Uygulama yoksa Mac’te “İndirme kodu” seçeneğini açıp telefon kamerasıyla okutun. İki cihaz aynı ağdayken Mac’te “Bağlantı kodu” seçeneğine geçin. Telefonda FlashNAS APP içinde “QR kodunu tara” ile bağlantı kodunu okutun. İlk yönetici hesabını ve kişisel klasörünü oluşturun veya oturum açın.
3. **Bir albümü yedekleyin** “Ben → Albüm yedekleme” bölümünde erişime izin verin, albümleri ve hedefi seçin. “Şimdi yedekle” düğmesine dokunun. İşlem bitince asıl dosyayı Finder veya Dosya Gezgini’nde açın.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="Finder’da IMG_0428.jpg ve dosya ayrıntıları." width="100%"></a></p>

> **iPhone’dan bir fotoğrafı silersem ne olur?**
>
> Yedekleme bittikten sonra iPhone albümünden sildiğiniz fotoğrafın kopyası NAS’taki yedekleme klasöründe kalır.

[Fotoğrafların nereye gittiğini görün](https://flashnas.tech/tr/#get-photo) · [NAS kurulumu](https://flashnas.tech/help/server-desktop/tr/) · [Mobil kullanım kılavuzu](https://flashnas.tech/help/mobile-client/tr/)

<a name="features"></a>

## Özellikler

### Fotoğraf yedekleme

- **Sonraki fotoğraf ne olacak?** “Otomatik yedekleme” seçeneğini açın. Telefon uygulamanın çalışmasına izin verdiğinde ve seçtiğiniz Wi-Fi veya şarj koşulları sağlandığında yeni fotoğraflar aktarılır. Bilgisayar kapalıyken veya uykudayken dosya alamaz.
- Sayfada tamamlanan ve toplam sayıyı görüntüleyin veya belirli görevleri görmek için sağ üst köşedeki "Yedekleme kayıtları"na dokunun. Duraklatmak için "Duraklat" seçeneğine, ardından devam etmek için "Devam et" seçeneğine dokunun.
- Diskteki “Geçen yaz” klasörünü asılları taşımadan albüm yapın. Telefonunuzdaki “Ailenin favorileri” albümünü yedeklediğinizde fotoğraflar yine bir arada olur.
- **Hareketli fotoğraflara ne olur?** FlashNAS, iPhone Live Photos ve desteklenen Android hareketli fotoğraflarını tanır. Uyumlu bir Android fotoğrafını iPhone’a Live Photo olarak kaydedebilirsiniz. Destek, telefona ve kamera uygulamasına bağlıdır. Hareketli fotoğraflar bir kareyi kısa bir videoyla birleştirir. Animasyonlu GIF farklı bir biçimdir.

<details>
<summary><strong>Fotoğrafların konumu · Yedekleme koşulu</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Yedekleme hedefi · İngilizce arayüz" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Albümler ve Wi-Fi · Çince arayüz" width="44%"></a></p>

Yedekleme hedefi · İngilizce arayüz · Albümler ve Wi-Fi · Çince arayüz

</details>

### Dosya paylaşımı ve aktarımı

- Herkes kendi NAS hesabıyla oturum açar ve kişisel klasörüne yedekleme yapar. Paylaşacağınız fotoğrafları ortak bir klasöre koyun ve kimlerin açabileceğini seçin.
- “Dosyalar → Ekle → Dosya yükle” yolunu izleyin. Hedef klasörü ve dosyayı seçin. Aktarım kaydını kontrol edip dosyayı hedefte açın.
- Mobil cihazlara indirme: Dosya listesinde bir dosyaya uzun basarak seçim moduna geçin, indirmek istediğiniz dosyaları işaretleyin ve "İndir" seçeneğine dokunun. Android cihazda indirme işlemi tamamlandığında, dosyayı mobil cihazın dosya yönetim uygulamasındaki "İndirilenler" klasöründe bulabilirsiniz; kaydetme konumunu seçmeniz istendiğinde, ekrandaki talimatları izleyin.
- Dosya sayfasının üst kısmındaki aktarım simgesine dokunun veya "Ben → Görev geçmişi" bölümünü açarak her dosyanın ilerleme durumunu ve sonuçlarını görüntüleyin. Duraklatılan görevler yeniden başlatılabilir, başarısız olan görevler ise yeniden denenebilir.

<details>
<summary><strong>SMB dosya paylaşımı · WebDAV</strong></summary>

1. Ağ paylaşımında SMB’nin etkin olduğunu doğrulayın. Bilgisayar adresini ve paylaşım adını not edin.
2. Mac’te Finder’da ⌘K tuşlarına basıp SMB adresini girin. Windows’ta Dosya Gezgini’nin adres çubuğuna paylaşım yolunu yazın.
3. NAS hesabınızla oturum açın. Herkes izinlerine göre dosyalara erişir.

Mobil uygulamada 'Diğer → Ağ paylaşımı' seçeneğini açın, WebDAV'ı bulun ve tam adresi kopyalayın. Öncelikle telefonun, dosyalara erişen bilgisayarın ve NAS'ın aynı ev ağına bağlı olduğundan emin olun.

</details>

### Tam metin arama

FlashNAS desteklenen belgeleri bilgisayarınızda dizine ekler. İngilizce örnekte “last ferry” aramasıyla seyahat planındaki ilgili bölümü bulun.

Dosyalar ve Albümler sayfalarındaki arama NAS içeriğini bulmak içindir; Diğer bölümündeki arama ise özellikleri bulmak içindir. Hiçbir şey bulunamazsa, önce anahtar kelimeleri kısaltmayı deneyin, örneğin tam dosya adını girmeden yalnızca 'Trip' için arama yapın.

### Klasör eşitleme

- İstendiğinde FlashNAS’ın eşitleme bileşenini indirip kurmasına izin verin. Hazır olmasını bekleyin.
- **Desteklenen bir Android klasörü ile NAS klasörünü seçin. İkisi de çevrimiçiyken değişiklikler ve silmeler iki yönde uygulanır.**
- iPhone’da albümlerinizi yedekleyebilirsiniz. Yalnızca sistemin desteklediği ve erişim izni verdiğiniz klasörler eşitlenebilir. Arka planda çalışmayı işletim sistemi sınırlar.

### Uzaktan indirmeler

- Telefonda uzaktan indirme bölümüne bir bağlantı ekleyin.
- Hedefi seçip görevi gönderin. NAS kabul edince uygulamayı kapatabilirsiniz. Bilgisayar bağlı kalsın.
- Listeden ilerlemeyi izleyin, duraklatın veya sürdürün. Tamamlanan dosyayı hedef klasörde açın.

<details>
<summary><strong>Uzaktan indirmeler</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Uzaktan indirmeler" width="60%"></a></p>

</details>

### Kameralar

Canlı görüntüden kayda.

- Bilgisayarın erişebildiği uyumlu bir kamera ekleyin. RTSP gibi bir akışı kontrol edin.
- Kayıt klasörü ve zamanlamayı seçin. Kamerayı ve bilgisayarı bağlı tutun.
- Telefonda kamera, tarih ve saat seçin. Boş alan ve bit hızı saklama süresini etkiler.
- Giriş kamerasının kayıtlarını tüm fotoğraflar görünümünden gizleyip ayrı bir albümde saklayın.

<details>
<summary><strong>Kameralar</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Kameralar" width="60%"></a></p>

</details>

### Bağlantı ve hesaplar

- Bilgisayarda bağlantı bağlantısını kopyalayın veya güvendiğiniz birinden alın. Telefonun bağlantı ekranında Yapıştır seçeneğini seçin ve gösterilen cihazı kontrol edin.
- Bu NAS için hesabınızla oturum açın. Cihaz kimliği eşleşmiyorsa durun ve sahibiyle kontrol edin. Tanımadığınız bir cihazda şifrenizi girmeyin.

<a name="remote"></a>

## Ev dışından nasıl bağlanırım?

İndirmeyi sunucu devralır. Dışarıdayken dosyaları açmak için evdeki NAS’a ulaşabilen bir bağlantı da gerekir.

- **Resmî uygulama** Zaten Tailscale kullanıyorsanız telefonunuzun kendi Tailscale ağınızda NAS’a erişebildiğini doğrulayın ve uygulamada NAS adresine bağlanın. Doğrudan bağlantı için bilgisayarda P2P’yi açın ve evinizdeki Wi-Fi üzerinden bir kez oturum açın. Ev dışındayken iki ağın IPv6 üzerinden birbirine erişebilmesi gerekir. Bilgisayarı çevrimiçi ve uyanık tutun.
- ngrok ayrı bir hesap gerektiren isteğe bağlı bir aktarım hizmetidir. Sağlayıcının gizlilik koşullarını, trafik sınırlarını ve ücretlerini inceleyin.

<a name="privacy"></a>

## Güvenlik ve gizlilik

- Kurulumdan sonra internet veya FlashNAS sitesi çalışmasa bile ev ağında birbirine erişebilen cihazlarla yedekleme yapabilir ve dosyaları açabilirsiniz.
- Telefonda yer açmadan önce asıl dosyayı bilgisayarda açın. Yedekleme telefondaki fotoğrafları silmez. Önemli dosyaların bir kopyasını daha ayrı bir yerde tutun.
- Günlükleri dışa aktarıp cihazınızda inceleyebilir, özel bilgileri kaldırdıktan sonra destek ekibine e-postayla gönderip göndermeyeceğinize karar verebilirsiniz. Dışa aktarma işlemi tek başına hiçbir şey göndermez.

[Gizlilik](https://flashnas.tech/tr/privacy/) · [Koşullar](https://flashnas.tech/tr/terms/)

<a name="install"></a>

## Kurulum ve güncellemeler

Windows x64 bir bilgisayar veya Apple çipli bir Mac kullanın. İlk kurulumda internete bağlanın. Yedekleme sırasında bilgisayar uykuya geçmesin, disk bağlı ve hizmet çalışır durumda olsun.

**[Resmî indirmeler](https://github.com/flashnas-tech/flashnas-releases)** En son sürüm notlarından cihazınıza uygun yükleyiciyi, mağaza veya TestFlight bağlantısını seçin.

- **Mobil istemci** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS sunucusu** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Güncellemeleri doğrulama

Topluluk sürümünü güncellemek için kaynaktan yeniden derleyin. Yardım için web sitesini kullanın.

- **NAS sunucusu** Bilgisayarda 'Diğer → Yazılım güncellemeleri' bölümünü açın ve kontrolün tamamlanmasını bekleyin. Sayfa, yüklü sürümü ve güncelleme için kullanılabilir sürümü listeleyecektir. Bir güncelleme gerekiyorsa, önce telefondaki tüm yükleme veya yedekleme görevlerinin bitmesini bekleyin, ardından 'Güncelle ve yeniden başlat' düğmesine tıklayın. Sayfa, indirme ve kurulum ilerlemesini görüntüleyecektir.
- **Resmî uygulama · Android APK** Telefonunuzda "Ben → Ayarlar → Hakkında" bölümünü açın ve "Güncellemeleri kontrol et" seçeneğine dokunun. Yeni bir sürüm bulunduğunda, sürüm bilgilerini ve güncelleme notlarını görüntüleyin, ardından "Güncellemeyi indir" seçeneğine dokunun. İndirme işleminin tamamlanmasını bekleyin.
- Doğrulama başarısız olursa kurulumu durdurun. Mağazadan veya TestFlight üzerinden kurduysanız aynı kanaldan güncelleyin.

<a name="cost"></a>

### NAS sunucusu · 30 gün ücretsiz deneme · Tek seferlik ödeme

- İlk yöneticinin kişisel klasörü hazır olduğunda deneme otomatik başlar. NAS tarihleri yerel olarak kaydeder. Süre şu anda 30 gündür. Bitiş saatini NAS üzerinden kontrol edin. Otomatik ücret alınmaz.
- Her süresiz lisans, satın aldığınız uyumlu sürümü aynı anda yalnızca bir NAS üzerinde kullanmanıza izin verir.
- Deneme sonunda geçerli lisans yoksa yazma kısıtlanır. Yetkileriniz kapsamında mevcut dosyaları okuyup dışa aktarabilir ve geçerli sertifika içe aktarabilirsiniz.

[Fiyat](https://flashnas.tech/tr/pricing/) · [Koşullar](https://flashnas.tech/tr/terms/)

<a name="why"></a>

## FlashNAS’ı neden geliştirdik?

FlashNAS’ı evimizdeki bilgisayar ve diskleri daha iyi kullanmak için geliştirdik.

Evdeki disklerimizde belgeler, fotoğraflar ve kayıtlar için hâlâ yer vardı.

Uygulamayı yükleyip bir klasör seçin. Diski biçimlendirmeden, işletim sistemini değiştirmeden veya kapsayıcı kurmadan bilgisayarınızı kullanmaya devam edin.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Filmi izle" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Filmi izle</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/tr/#walkthrough">Görselli kılavuzlar · 6</a></p>

<a name="compare"></a>

## Ailenizin dosyalarını nerede saklamalı?

|  | Ayrı NAS | Bulut depolama | FlashNAS |
| --- | --- | --- | --- |
| Donanım | Ayrı kasa ve diskler | Sağlayıcının depolama alanı | Mevcut bilgisayarınız ve diskiniz |
| Kurulum | Cihazı yapılandırın | Hizmette oturum açın | Uygulamayı yükleyip klasör seçin |
| Dosya konumu | NAS diskleri | Sağlayıcının sunucuları | Diskinizde bir klasör |
| Düzenli giderler | Elektrik, diskler ve ek hizmetler | Plana göre değişir | Elektrik ve diskler, FlashNAS aboneliği yok |

FlashNAS günlük depolamaya yöneliktir. Sanal makineler, kapsayıcılar ve RAID yönetimi için mevcut araçlarınızı kullanın.

<a name="community"></a>

## Topluluk ve geri bildirim

**Resmî uygulama** Telefonda “Ben → Bize ulaşın” bölümünü açın. Sorunun ne zaman oluştuğunu, ne yaptığınızı ve gördüğünüz mesajı yazın. Örneğin yedeklemenin hangi fotoğrafta durduğunu belirtin.

**Topluluk sürümü** [Destek](https://flashnas.tech/tr/support/)

Bağlantı kodlarını, ham günlükleri veya özel fotoğrafları yayımlamayın. Güvenlik sorunlarını web sitesinden gizli olarak bildirin.

[Güvenlik sorunu bildir](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/tr/support/">Destek</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### İş birlikleri ve üçüncü taraf yazılımları

Medya (FFmpeg) · Eşitleme (Syncthing) · İndirmeler (Gopeed) · Kameralar (go2rtc)

[Destek](https://flashnas.tech/tr/support/) · [Açık kaynak](https://flashnas.tech/tr/licenses/) · [Üçüncü taraf bileşenleri](../../THIRD-PARTY.md)

<a name="development"></a>

## Topluluk istemcisini derleme

Topluluk sürümü yerel ağdaki NAS cihazınıza bağlanır. Uygulama kimliği `tech.flashnas.community` olarak belirlenmiştir.

Projeyi açmadan önce Apple çipli bir Mac üzerinde derleyin. Tam Xcode kurulumunu seçin ve Go’nun araç zincirini seçmesine izin verin. İlk derleme sabitlenmiş bağımlılıkları indirir.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

Tek platform için `both` yerine `android` veya `ios` yazın.

### Derleme çıktıları

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Çalıştırma ve test

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

Xcode’da ekibinizi, uygun bir paket kimliği ve bir cihaz seçin. Kendi geliştirme sertifikanızı kullanın.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Yerleşik mini uygulamalar**

```sh
yarn --cwd miniapps test
```

Topluluk sürümüne özgü dosyalar için `community/source/` altındaki özgün `.in` dosyalarını düzenleyip `python3.12 community/setup.py` komutunu çalıştırın.

İlk derlemeden sonra IDE’yi açın.

<a name="map"></a>

## Depo rehberi

### Bir fotoğrafın yedekleme yolculuğu

1. **Albüm seçimi** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Yedeklemeyi planlama ve çalıştırma** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Fotoğraf arşivine erişim** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Dizinlerin işlevleri

- **Yerel arayüzler** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Ortak mantık** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Platform API’leri** [`platform-sdk/`](../../platform-sdk/)
- **Yerleşik mini uygulamalar** [`miniapps/README.md`](../../miniapps/README.md) Bağlantı ve erişim · İndirilenler · Kameralar · Yönetim · Ağ paylaşımı · Eşitleme alanı
- **Derleme betikleri ve girdileri** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Bağımlılık sürümleri** [`native/locks/`](../../native/locks/)

### Belgeler

[Tasarım](../../docs/design.md) · [Kabul testleri](../../docs/acceptance.md) · [Katkıda bulunma](../../CONTRIBUTING.md) · [Katkıda bulunanlar sözleşmesi](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/tr/">Web sitesi</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/tr/">NAS kurulumu</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/tr/">Mobil kullanım kılavuzu</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/tr/support/">Destek</a></p>

### Sorun giderme

- **Hızlı derleme** Araç sürümlerini ve SDK yollarını kontrol edin. Oluşturulan dosyalardaki yerel değişiklikleri saklayın.
- **Bağlantı ve hesaplar** Alternatif olarak, protokol ve port dahil olmak üzere NAS'ın gösterdiği tam adresi girin. Ad, cihazı tanımanıza yardımcı olur ve adresin yerini alamaz.
- **Fotoğraf yedekleme** Gerekirse "Yalnızca Wi-Fi" ve "Yalnızca şarjdayken" seçeneklerini işaretleyin. "Yalnızca Wi-Fi" etkinleştirildiğinde aktarım için Wi-Fi bağlantısı gereklidir; "Yalnızca şarjdayken" seçeneği yalnızca otomatik yedeklemeyi kısıtlar.
- **Yazılım güncellemeleri** Güncelleme yoksa, hiçbir işlem yapmanıza gerek yoktur. Güncelleme başarısız olursa, Teşhis'i kontrol edin ve gerekirse günlükleri dışa aktarın. NAS'ı yeniden başlatmanıza gerek yoktur.

<a name="license"></a>

## License · Lisans

**FlashNAS kodu** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

FlashNAS Mobile’ın kendi kodunu ticari amaçlar da dahil olmak üzere kullanabilir, değiştirebilir ve dağıtabilirsiniz. Dağıtımda ilgili kaynak kodunu lisansa uygun olarak sağlayın. Değiştirdiğiniz sürüm ağ üzerinden etkileşimi destekliyorsa uzaktan etkileşim kuran tüm kullanıcılara ilgili kaynak kodunu ücretsiz edinme yolunu belirgin biçimde sunun.

**[Ticari lisans](../../COMMERCIAL.md)** AGPL ticari kullanıma izin verir. Kapalı kaynaklı ürünlerle entegrasyon, ön yükleme veya OEM dağıtımı için farklı koşullar gerekiyorsa bize ulaşın.

**[Marka politikası](../../TRADEMARK.md)** FlashNAS adı ve logosu için marka politikası geçerlidir. Üçüncü taraf bileşenler kendi lisanslarını korur.

[Kaynak kodu lisansı](../../LICENSE) · [Üçüncü taraf bileşenleri](../../THIRD-PARTY.md) · [Katkıda bulunma](../../CONTRIBUTING.md) · [Katkıda bulunanlar sözleşmesi](../../CLA.md) · [Güvenlik sorunu bildir](../../SECURITY.md)
