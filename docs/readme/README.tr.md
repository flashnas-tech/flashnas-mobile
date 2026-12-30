<p align="center"><a href="https://flashnas.tech/tr/#overview"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<p align="center"><a href="https://flashnas.tech/tr/#overview">▶ FlashNAS tanıtım videosunu izleyin (1:30)</a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS evde NAS kurmanızı sağlayan bir yazılımdır. Bilgisayarınıza kurup diskinizde bir klasör seçin. Aileniz iPhone veya Android telefonlarındaki fotoğraf ve videoları evdeki Wi-Fi ağı üzerinden doğrudan bu klasöre yedekleyebilir. Ayrı bir NAS cihazı veya bulut hesabı gerekmez.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">İndirmeler</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/tr/#walkthrough">Görselli kılavuzlar</a> &nbsp;·&nbsp; <a href="#development">Hızlı derleme</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/tr/">Web sitesi</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Üçüncü taraf bileşenleri</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <strong>Türkçe</strong> · <a href="README.uk.md">Українська</a></p>

> **[FlashNAS’ı kaynak koddan derleme](../../client/README.md)**
>
> [AGPL-3.0-only](../../LICENSE) · [Ticari lisans](../../COMMERCIAL.md)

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

**Small on purpose. Fast by design.** Dosyalarınızı evdeki bilgisayarınızda saklayın, reklamsız mobil uygulamadan yönetin. Web sürümü geliştiriliyor. Dosyalar kendi diskinizde kalır. FlashNAS bulut depolama veya dosya aktarma sunucusu işletmediği için abonelik ücreti almaz.

✓ Desteklenir · △ Koşullar geçerlidir · [Özellikler ve indirmeler](https://flashnas.tech/tr/download/#features)

| NAS sunucusu özellikleri | Windows | macOS | Linux |
| --- | :---: | :---: | :---: |
| NAS sunucusu | ✓ | ✓ | ✓ |
| Fotoğraf ve video yedeklerini alma | ✓ | ✓ | ✓ |
| Albüm ve dosya depolama | ✓ | ✓ | ✓ |
| Tam metin dizini oluşturma | ✓ | ✓ | ✓ |
| Dosya eşitleme | ✓ | ✓ | ✓ |
| Birden fazla kullanıcı ve aile paylaşımı | ✓ | ✓ | ✓ |
| SMB / WebDAV | △ | ✓ | ✓ |
| Uzaktan indirme işlemlerini yürütme | ✓ | ✓ | ✓ |
| Canlı kamera görüntüsü ve kayıt | ✓ | ✓ | ✓ |
| Uzaktan erişim / doğrudan P2P | △ | △ | △ |

| Uygulama özellikleri | Android | iOS |
| --- | :---: | :---: |
| Otomatik fotoğraf ve video yedekleme | ✓ | △ |
| Albüm yönetimi | ✓ | ✓ |
| Oynatma hızı ve video uyumluluğu | ✓ | ✓ |
| Dosya yönetimi | ✓ | ✓ |
| Tam metin arama | ✓ | ✓ |
| Çevrimdışı görüntüleme | ✓ | ✓ |
| Dosya eşitleme | ✓ | △ |
| Birden fazla kullanıcı ve aile paylaşımı | ✓ | ✓ |
| NAS cihazları ve hesaplar arasında geçiş | ✓ | ✓ |
| NAS üzerinde indirme başlatma | ✓ | ✓ |
| Canlı kamera görüntüsü ve kayıt oynatma | ✓ | ✓ |
| Uzaktan erişim / doğrudan P2P | △ | △ |

**Fotoğraflarınızı ve videolarınızı hemen açın** Android Motion Photos çekimlerini iPhone’da, iPhone Live Photos çekimlerini Android’de oynatın. Oynatma hızını siz belirleyin. FlashNAS daha akıcı oynatma için videoyu cihazınıza uyarlar. Açık klasörü tek dokunuşla albüme dönüştürün.

**△ iPhone’da yedekleme ve eşitleme** Arka planda ne zaman yedekleme yapılacağını iOS belirler. Dosya eşitleme arka planda duraklar ve uygulamayı yeniden açtığınızda devam eder. Her iki platformda da eşitlenecek klasörlere okuma ve yazma izni verin.

**△ Windows dosya paylaşımı** Windows dosya paylaşımı 445 numaralı bağlantı noktasını kullanıyorsa FlashNAS SMB hizmeti kullanılamaz. WebDAV çalışmaya devam eder.

<a name="remote"></a>

### △ Uzaktan erişim · Resmî uygulama

Uygulama önce yerel ağı, sonra etkinse Tailcat’i dener. Tailcat doğrudan P2P bağlantısına öncelik verir ve şifreli trafiği herkese açık bir DERP sunucusu üzerinden iletebilir. Gerekirse uygulama ayarladığınız diğer bağlantılara otomatik olarak geçer. NAS çevrimiçi kalmalıdır. Yönetici P2P’yi etkinleştirdikten sonra evdeki Wi-Fi ağından bir kez oturum açın veya güvenilir bir kaynaktan tam bağlantı kodunu içe aktarın. Doğrudan IPv6 için iki ağın birbirine erişebilmesi gerekir.

**Diğer bağlantılar** ZeroNews, ngrok veya Cloudflare Tunnel seçeneklerinden birini kullanabilirsiniz. Ücretsiz ngrok planı ayda 1 GB giden trafik içerir. Cloudflare Tunnel için Cloudflare üzerinden yönettiğiniz bir alan adı gerekir. Kendi hesabınızı veya erişim belirtecinizi kullanın. Sağlayıcının koşulları ve ücretleri geçerlidir.

[Tailcat](https://github.com/tailscale/tailcat) · [ZeroNews](https://docs.zeronews.cc/faq/subscription/plan) · [ngrok](https://ngrok.com/docs/pricing-limits/free-plan-limits/) · [Cloudflare Tunnel](https://developers.cloudflare.com/tunnel/get-started/)

### Birden fazla cihaz ve çevrimdışı görüntüleme

Birden fazla NAS’a bağlanın ve her birinde hesap değiştirin. Çevrimdışıyken telefonunuzda geçerli hesap için önbelleğe alınan önizlemeleri görebilirsiniz. Orijinalleri önceden indirin.

**Belge içinde arama** DOCX, XLSX, PPTX, TXT dosyalarında ve metni seçilebilen şifresiz PDF’lerde arama yapın.

**Paylaşım ve eşitleme** Ailenize kendi NAS hesaplarıyla paylaşılan klasörlere erişim verin. FlashNAS herkese açık bağlantı oluşturmaz ve sürüm geçmişi tutmaz. Telefon ile NAS arasında eşitleme yapabilirsiniz. Şu anda iki NAS arasında doğrudan eşitleme yoktur.

**Telefonda ve NAS’ta birer klasör seçin. Değişiklikler ve silme işlemleri iki yönde de eşitlenir.**

<details>
<summary><strong>Fotoğrafların konumu · Yedekleme koşulu</strong></summary>

- **Sonraki fotoğraf ne olacak?** “Otomatik yedekleme” seçeneğini açın. Telefon uygulamanın çalışmasına izin verdiğinde ve seçtiğiniz Wi-Fi veya şarj koşulları sağlandığında yeni fotoğraflar aktarılır. Bilgisayar kapalıyken veya uykudayken dosya alamaz.
- Sayfada tamamlanan ve toplam sayıyı görüntüleyin veya belirli görevleri görmek için sağ üst köşedeki "Yedekleme kayıtları"na dokunun. Duraklatmak için "Duraklat" seçeneğine, ardından devam etmek için "Devam et" seçeneğine dokunun.

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Yedekleme hedefi · İngilizce arayüz" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Albümler ve Wi-Fi · Çince arayüz" width="44%"></a></p>

Yedekleme hedefi · İngilizce arayüz · Albümler ve Wi-Fi · Çince arayüz

</details>

<details>
<summary><strong>Dosya paylaşımı ve aktarımı</strong></summary>

- “Dosyalar → Ekle → Dosya yükle” yolunu izleyin. Hedef klasörü ve dosyayı seçin. Aktarım kaydını kontrol edip dosyayı hedefte açın.
- Mobil cihazlara indirme: Dosya listesinde bir dosyaya uzun basarak seçim moduna geçin, indirmek istediğiniz dosyaları işaretleyin ve "İndir" seçeneğine dokunun. Android cihazda indirme işlemi tamamlandığında, dosyayı mobil cihazın dosya yönetim uygulamasındaki "İndirilenler" klasöründe bulabilirsiniz; kaydetme konumunu seçmeniz istendiğinde, ekrandaki talimatları izleyin.
- Dosya sayfasının üst kısmındaki aktarım simgesine dokunun veya "Ben → Görev geçmişi" bölümünü açarak her dosyanın ilerleme durumunu ve sonuçlarını görüntüleyin. Duraklatılan görevler yeniden başlatılabilir, başarısız olan görevler ise yeniden denenebilir.

</details>

<details>
<summary><strong>SMB dosya paylaşımı · WebDAV</strong></summary>

1. Ağ paylaşımında SMB’nin etkin olduğunu doğrulayın. Bilgisayar adresini ve paylaşım adını not edin.
2. Mac’te Finder’da ⌘K tuşlarına basıp SMB adresini girin. Windows’ta Dosya Gezgini’nin adres çubuğuna paylaşım yolunu yazın.
3. NAS hesabınızla oturum açın. Herkes izinlerine göre dosyalara erişir.

Mobil uygulamada 'Diğer → Ağ paylaşımı' seçeneğini açın, WebDAV'ı bulun ve tam adresi kopyalayın. Öncelikle telefonun, dosyalara erişen bilgisayarın ve NAS'ın aynı ev ağına bağlı olduğundan emin olun.

</details>

<details>
<summary><strong>Uzaktan indirmeler</strong></summary>

- Telefonda uzaktan indirme bölümüne bir bağlantı ekleyin.
- Hedefi seçip görevi gönderin. NAS kabul edince uygulamayı kapatabilirsiniz. Bilgisayar bağlı kalsın.
- Listeden ilerlemeyi izleyin, duraklatın veya sürdürün. Tamamlanan dosyayı hedef klasörde açın.

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Uzaktan indirmeler" width="60%"></a></p>

</details>

### Kameralar

Kamera uyumlu bir ses akışı gönderiyorsa canlı görüntüleri ve kayıtları sesli izleyin. Seçtiğiniz NAS klasörüne sürekli veya haftalık bir plana göre kayıt yapın. Her kamera için saklama süresi ve alan sınırı belirleyin. Bit hızı ve boş alan da süreyi etkiler. Uygulamada çift yönlü konuşma, PTZ kontrolü ve hareket uyarıları yoktur.

[Kamera bağlantı rehberi](https://flashnas.tech/tr/camera-compatibility/)

<details>
<summary><strong>Kameralar</strong></summary>

- Telefonda kamera, tarih ve saat seçin. Boş alan ve bit hızı saklama süresini etkiler.
- Giriş kamerasının kayıtlarını tüm fotoğraflar görünümünden gizleyip ayrı bir albümde saklayın.

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Kameralar" width="60%"></a></p>

</details>

<details>
<summary><strong>Bağlantı ve hesaplar</strong></summary>

- Bilgisayarda bağlantı bağlantısını kopyalayın veya güvendiğiniz birinden alın. Telefonun bağlantı ekranında Yapıştır seçeneğini seçin ve gösterilen cihazı kontrol edin.
- Bu NAS için hesabınızla oturum açın. Cihaz kimliği eşleşmiyorsa durun ve sahibiyle kontrol edin. Tanımadığınız bir cihazda şifrenizi girmeyin.

</details>

<a name="privacy"></a>

## Güvenlik ve gizlilik

NAS hesabınız yeterlidir. FlashNAS bulut hesabına gerek yoktur. Destek ekibi tanılama günlüklerini yalnızca siz gönderirseniz alır.

- Kurulumdan sonra internet veya FlashNAS sitesi çalışmasa bile ev ağında birbirine erişebilen cihazlarla yedekleme yapabilir ve dosyaları açabilirsiniz.
- Telefonda yer açmadan önce asıl dosyayı bilgisayarda açın. Yedekleme telefondaki fotoğrafları silmez. Önemli dosyaların bir kopyasını daha ayrı bir yerde tutun.

[Gizlilik](https://flashnas.tech/tr/privacy/) · [Koşullar](https://flashnas.tech/tr/terms/)

<a name="install"></a>

## Kurulum ve güncellemeler

Windows x64, Apple çipli Mac ve desteklenen Debian 13 ARM64 cihazları için sunucu kurulum paketi yaklaşık 16–32 MB, mobil uygulama yaklaşık 30 MB’tır. Gerekli bileşenler kurulum sırasında, isteğe bağlı olanlar ihtiyaç duyulduğunda indirilir. Bilgisayarı açık tutun, uyku moduna geçmesini önleyin ve yedekler ile kayıtlar için yeterli yer bırakın.

**[Resmî indirmeler](https://github.com/flashnas-tech/flashnas-releases)** En son sürüm notlarından cihazınıza uygun yükleyiciyi, mağaza veya TestFlight bağlantısını seçin.

- **Mobil istemci** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS sunucusu** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Güncellemeleri doğrulama

Android güncellemeleri uyumlu bir imza gerektirir. Mevcut verilerinizi korumak için kendi derlemenizi FlashNAS yüklü olmayan bir cihazda deneyin.

- **NAS sunucusu** Bilgisayarda 'Diğer → Yazılım güncellemeleri' bölümünü açın ve kontrolün tamamlanmasını bekleyin. Sayfa, yüklü sürümü ve güncelleme için kullanılabilir sürümü listeleyecektir. Bir güncelleme gerekiyorsa, önce telefondaki tüm yükleme veya yedekleme görevlerinin bitmesini bekleyin, ardından 'Güncelle ve yeniden başlat' düğmesine tıklayın. Sayfa, indirme ve kurulum ilerlemesini görüntüleyecektir.
- **Android APK** Telefonunuzda "Ben → Ayarlar → Hakkında" bölümünü açın ve "Güncellemeleri kontrol et" seçeneğine dokunun. Yeni bir sürüm bulunduğunda, sürüm bilgilerini ve güncelleme notlarını görüntüleyin, ardından "Güncellemeyi indir" seçeneğine dokunun. İndirme işleminin tamamlanmasını bekleyin.
- Doğrulama başarısız olursa kurulumu durdurun. Mağazadan veya TestFlight üzerinden kurduysanız aynı kanaldan güncelleyin.

<a name="cost"></a>

### NAS sunucusu · 30 gün ücretsiz deneme · Tek seferlik ödeme

Deneme süresi yönetici ilk kurulumu bitirdiğinde başlar. Ön ödeme veya otomatik tahsilat yoktur. Süre sonunda lisansınız olmasa bile erişim izniniz olan dosyaları görüntüleyebilir, indirebilir ve dışa aktarabilirsiniz. Yüklemeler, düzenlemeler ve yeni yedekler kısıtlanır.

Her lisans aynı anda tek bir NAS için geçerlidir. Satın aldığınız sürümü dilediğiniz kadar kullanabilirsiniz. NAS cihazınız sertifikayı çevrimdışı doğrular. Sertifikayı kaybederseniz e-posta yoluyla geri alabilirsiniz.

[Fiyatlar ve deneme](https://flashnas.tech/tr/pricing/) · [Koşullar](https://flashnas.tech/tr/terms/)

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

Telefonda “Ben → Bize ulaşın” bölümünü açın. Sorunun ne zaman oluştuğunu, ne yaptığınızı ve gördüğünüz mesajı yazın. Örneğin yedeklemenin hangi fotoğrafta durduğunu belirtin.

Bağlantı kodlarını, ham günlükleri veya özel fotoğrafları yayımlamayın. Güvenlik sorunlarını web sitesinden gizli olarak bildirin.

[Güvenlik sorunu bildir](../../SECURITY.md)

<p><a href="https://flashnas.tech/tr/support/">Destek</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### İş birlikleri ve üçüncü taraf yazılımları

Medya (FFmpeg) · Eşitleme (Syncthing) · İndirmeler (Gopeed) · Kameralar (go2rtc)

[Destek](https://flashnas.tech/tr/support/) · [Açık kaynak](https://flashnas.tech/tr/licenses/) · [Üçüncü taraf bileşenleri](../../THIRD-PARTY.md)

<a name="development"></a>

## FlashNAS’ı kaynak koddan derleme

Android ve iOS aynı istemci kaynak kodunu ve `tech.flashnas.client` uygulama kimliğini kullanır. Resmî CI sistemi bulutta önceden kayıtlı bir yetkilendirmeyi seçer ve hedef sürüme ait bilgileri derlemeye ekler. Korunan hizmetler ilgili yetkilendirmeyi gerektirir. İstemcinin tamamını yerel olarak derleyebilirsiniz.

Projeyi açmadan önce Apple çipli bir Mac üzerinde derleyin. Tam Xcode kurulumunu seçin ve Go’nun araç zincirini seçmesine izin verin. İlk derleme sabitlenmiş bağımlılıkları indirir.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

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

<a name="map"></a>

## Depo rehberi

### Bir fotoğrafın yedekleme yolculuğu

1. **Albüm seçimi** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Yedeklemeyi planlama ve çalıştırma** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Fotoğraf arşivine erişim** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Dizinlerin işlevleri

- **Yerel arayüzler** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Ortak mantık** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Platform API’leri** [`platform-sdk/`](../../platform-sdk/)
- **Yerleşik mini uygulamalar** [`miniapps/README.md`](../../miniapps/README.md) Bağlantı ve erişim · İndirilenler · Kameralar · Yönetim · Ağ paylaşımı · Eşitleme alanı
- **Derleme betikleri ve girdileri** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Bağımlılık sürümleri** [`native/locks/`](../../native/locks/)

### Belgeler

[Tasarım](../../docs/design.md) · [Kabul testleri](../../docs/acceptance.md) · [Katkıda bulunma](../../CONTRIBUTING.md) · [Katkıda bulunanlar sözleşmesi](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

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
