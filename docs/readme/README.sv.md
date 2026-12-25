<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS är ett NAS-program för hemmet. Installera det på datorn och välj en mapp på disken. Hela familjen kan sedan säkerhetskopiera foton och videor från iPhone och Android via hemmets wifi. Du behöver varken köpa en separat NAS eller skapa ett molnkonto.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Nedladdningar</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/sv/#walkthrough">Bildguider</a> &nbsp;·&nbsp; <a href="#development">Snabbbygge</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/sv/">Webbplats</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Tredjepartskomponenter</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <strong>Svenska</strong> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **Källkod för communityversionen**
>
> Här finns endast källkoden till communityversionen av apparna för Android och iOS. Installera NAS-värden separat. Du behöver ett lokalt konto med rätt behörigheter även för din egen NAS. [AGPL-3.0-only](../../LICENSE) · [Kommersiell licens](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Din första bild på disken</a> · <a href="#features">Funktioner</a> · <a href="#install">Installation och uppdateringar</a> · <a href="#map">Hitta i kodarkivet</a> · <a href="#community">Community och återkoppling</a></p>

<a name="first-photo"></a>

## Var hamnar det första fotot?

1. **Installera på datorn** Välj x64 för Windows. På en Mac med Apple-chip öppnar du DMG-filen och drar appen till Program. Välj en tom systemmapp för ett nytt system och vänta tills tjänsten startar. Fotomappen väljer du senare på mobilen.
2. **Skanna rätt kod** Saknar du appen? Välj ”QR för hämtning” på Macen och skanna med mobilkameran. Anslut sedan båda enheterna till samma nätverk. Välj ”Anslutningskod” på Macen och skanna koden med ”Skanna QR-kod” i FlashNAS APP. Skapa det första administratörskontot och en personlig mapp eller logga in.
3. **Säkerhetskopiera ett album** Under ”Jag → Albumbackup” tillåter du åtkomst, väljer album och mål och trycker på ”Säkerhetskopiera nu”. Öppna sedan originalet i Finder eller Utforskaren.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="IMG_0428.jpg med filinformation i Finder." width="100%"></a></p>

> **Vad händer om jag tar bort ett foto från iPhone?**
>
> När säkerhetskopieringen är klar ligger kopian kvar i mappen på din NAS även om du raderar fotot ur albumet på din iPhone.

[Se var bilderna hamnar](https://flashnas.tech/sv/#get-photo) · [Konfigurera NAS](https://flashnas.tech/help/server-desktop/sv/) · [Mobilguide](https://flashnas.tech/help/mobile-client/sv/)

<a name="features"></a>

## Funktioner

### Bildsäkerhetskopiering

- **Och nästa foto?** Aktivera ”Automatisk säkerhetskopiering”. Foton överförs när mobilen låter appen köras och dina villkor för wifi eller laddning uppfylls. En avstängd eller vilande dator tar inte emot filer.
- Visa antal slutförda och totalt antal på sidan, eller tryck på ”Säkerhetskopieringsposter” högst upp till höger för att visa specifika uppgifter. För att pausa, tryck på ”Pausa”, tryck sedan på ”Återuppta” efteråt.
- Använd mappen ”Förra sommaren” som album utan att flytta originalen. Bilderna från mobilalbumet ”Familjens favoriter” hålls också ihop efter säkerhetskopieringen.
- **Vad händer med rörliga bilder?** FlashNAS känner igen Live Photos och Androids rörelsefoton i format som stöds. En kompatibel Android-bild kan sparas som Live Photo på iPhone. Stödet beror på telefon och kameraapp. Rörelsefoton kombinerar en stillbild och ett kort videoklipp. Animerade GIF-bilder har ett annat format.

<details>
<summary><strong>Bildernas plats · Villkor för säkerhetskopiering</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Målmapp · Engelskt gränssnitt" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Album och wifi · Kinesiskt gränssnitt" width="44%"></a></p>

Målmapp · Engelskt gränssnitt · Album och wifi · Kinesiskt gränssnitt

</details>

### Fildelning och överföringar

- Var och en använder sitt eget NAS-konto och säkerhetskopierar till en personlig mapp. Lägg utvalda foton i en delad mapp och välj vilka som får öppna den.
- Öppna målmappen och välj fil via ”Filer → Lägg till → Ladda upp fil”. Kontrollera överföringshistoriken och öppna filen på den nya platsen.
- Ladda ner till mobil: Tryck länge på en fil i fillistan för att aktivera urvalsläget, markera de filer du behöver och tryck på ”Ladda ner”. Efter att nedladdningen är klar på Android kan du hitta den i mappen ”Nedladdningar” i mobila enhetens filhanteringsprogram; följ instruktionerna om du uppmanas att välja en plats att spara på.
- Tryck på överföringsikonen högst upp på filsidan, eller öppna ”Jag → Aktivitetslogg” för att visa förlopp och resultat för varje fil. Pausade uppgifter kan återupptas och misslyckade uppgifter kan försöka igen.

<details>
<summary><strong>Fildelning via SMB · WebDAV</strong></summary>

1. Kontrollera att SMB är aktiverat under nätverksdelning. Anteckna värddatorns adress och resursens namn.
2. Tryck på ⌘K i Finder på Mac och ange SMB-adressen. I Windows anger du sökvägen i Utforskarens adressfält.
3. Logga in med ditt NAS-konto. Var och en ser filer enligt sina behörigheter.

Öppna 'More → Network sharing' i mobilappen, hitta WebDAV och kopiera den fullständiga adressen. Se först till att telefonen, datorn som ska komma åt filerna och NAS-servern är anslutna till samma hemnätverk.

</details>

### Fulltextsökning

FlashNAS indexerar dokument som stöds lokalt. Sök efter ”last ferry” i det engelska exemplet för att hitta raden i resplanen.

Sökningen på sidorna Filer och Album används för att hitta NAS-innehåll; sökningen i 'Mer' används för att hitta funktioner. Om inget hittas kan du först försöka korta ner sökorden, till exempel söka bara på 'Resa' utan att ange hela filnamnet.

### Mappsynk

- Låt FlashNAS hämta och installera synkroniseringskomponenten när du får frågan. Vänta tills den är redo.
- **Välj en Android-mapp som stöds och en mapp på din NAS. När båda är anslutna synkas ändringar och raderingar åt båda håll.**
- På iPhone kan du säkerhetskopiera album. Synkronisering gäller bara mappar som systemet stöder och som du gett åtkomst till. Systemet styr när appen kan köras i bakgrunden.

### Fjärrnedladdningar

- Lägg till en länk i mobilens vy för fjärrhämtning.
- Välj målmapp och skicka uppgiften. När din NAS tagit emot den kan du stänga appen. Låt värddatorn vara ansluten.
- Följ förloppet, pausa eller fortsätt och öppna den färdiga filen i målmappen.

<details>
<summary><strong>Fjärrnedladdningar</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Fjärrnedladdningar" width="60%"></a></p>

</details>

### Kameror

Från direktsändning till inspelning.

- Lägg till en kompatibel kamera som värddatorn når. Kontrollera strömmen, exempelvis RTSP.
- Välj inspelningsmapp och schema. Låt kameran och värddatorn vara anslutna.
- Välj kamera, datum och tid i mobilen. Ledigt utrymme och bithastighet påverkar lagringstiden.
- Låt inspelningar från ytterdörren ligga i ett eget album utan att de visas bland alla bilder.

<details>
<summary><strong>Kameror</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Kameror" width="60%"></a></p>

</details>

### Anslutning och konton

- Kopiera anslutningslänken på datorn eller få den från någon du litar på. Välj Klistra in på telefonens anslutningsskärm och kontrollera den visade enheten.
- Logga in med ditt konto för den NAS-enheten. Om enhetsidentiteten inte stämmer överens, avbryt och kontrollera med ägaren. Ange inte ditt lösenord på en okänd enhet.

<a name="remote"></a>

## Hur ansluter jag utanför hemmet?

Värddatorn tar över nedladdningen. För att öppna filer när du är borta behöver du dessutom en anslutning till din NAS hemma.

- **Officiell app** Om du redan använder Tailscale kontrollerar du att telefonen når din NAS i ditt Tailscale-nätverk och ansluter till adressen i appen. För en direktanslutning aktiverar du P2P på datorn och loggar in en gång via ditt wifi hemma. När du är borta måste nätverken kunna nå varandra via IPv6. Låt datorn vara ansluten och stäng av viloläget.
- ngrok är en valfri extern förmedlingstjänst med eget konto. Kontrollera integritetsvillkor, datagränser och avgifter.

<a name="privacy"></a>

## Säkerhet och integritet

- Efter installationen kan du säkerhetskopiera och öppna filer även om internet eller FlashNAS webbplats ligger nere, så länge enheterna når varandra i hemnätverket.
- Öppna originalet på datorn innan du frigör utrymme. Säkerhetskopieringen behåller fotona på mobilen. Spara även en separat kopia av viktiga filer.
- Du kan även exportera loggar, granska dem på enheten och ta bort privata uppgifter innan du väljer om du vill bifoga dem i ett mejl till supporten. En export skickar ingenting.

[Integritet](https://flashnas.tech/sv/privacy/) · [Villkor](https://flashnas.tech/sv/terms/)

<a name="install"></a>

## Installation och uppdateringar

Använd Windows x64 eller en Mac med Apple-chip. Den första inställningen kräver internet. Håll datorn vaken, tjänsten igång och disken ansluten.

**[Officiella nedladdningar](https://github.com/flashnas-tech/flashnas-releases)** Välj installationsfil eller länk till butiken eller TestFlight för din enhet i den senaste versionsinformationen.

- **Mobilklient** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS-server** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Kontrollera uppdateringar

Bygg om communityversionen för att uppdatera den. Kontakta oss via webbplatsen för hjälp.

- **NAS-server** Öppna ”Mer → Programuppdateringar” på datorn och vänta tills kontrollen är klar. Sidan visar den installerade versionen och den version som finns tillgänglig för uppdatering. Om en uppdatering behövs väntar du först på att eventuella uppladdnings- eller säkerhetskopieringsuppgifter på telefonen ska slutföras, klicka sedan på ”Uppdatera och starta om”. Sidan visar förloppet för nedladdning och installation.
- **Officiell app · Android APK** Öppna "Jag → Inställningar → Om" på din telefon och klicka på "Sök efter uppdateringar". När en ny version har hittats, visa versionsinformation och uppdateringsanteckningar, klicka sedan på "Ladda ner uppdatering". Vänta tills nedladdningen är klar.
- Avbryt installationen om verifieringen misslyckas. Uppdatera via samma butik eller TestFlight som du installerade från.

<a name="cost"></a>

### NAS-server · Prova gratis i 30 dagar · Engångsköp

- Provtiden börjar automatiskt när den första administratörens personliga mapp är klar. NAS-enheten sparar datumen lokalt. Tiden är för närvarande 30 dagar. Kontrollera sluttiden på NAS-enheten. Ingen automatisk debitering.
- Varje permanent licens gäller den kompatibla version du köpt på en NAS i taget.
- När provperioden löper ut utan giltig licens begränsas skrivning. Du kan fortfarande läsa och exportera befintliga filer enligt dina behörigheter och importera ett giltigt certifikat.

[Pris](https://flashnas.tech/sv/pricing/) · [Villkor](https://flashnas.tech/sv/terms/)

<a name="why"></a>

## Varför vi byggde FlashNAS

Vi skapade FlashNAS för att använda datorn och diskarna vi redan hade hemma.

Vi hade plats kvar på diskarna för dokument, bilder och inspelningar.

Installera appen och välj en mapp. Använd datorn som vanligt utan att formatera om disken, byta operativsystem eller konfigurera containrar.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Visa filmen" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Visa filmen</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/sv/#walkthrough">Bildguider · 6</a></p>

<a name="compare"></a>

## Var ska familjens filer ligga?

|  | Separat NAS | Molnlagring | FlashNAS |
| --- | --- | --- | --- |
| Utrustning | Separat chassi och diskar | Utrymme hos leverantören | Din dator och disk |
| Installation | Ställa in enheten | Logga in i tjänsten | Installera appen och välja mapp |
| Filernas plats | Diskar i din NAS | Leverantörens servrar | En mapp på din disk |
| Löpande kostnad | El, diskar och tillval | Beror på abonnemanget | El och diskar, inget FlashNAS-abonnemang |

FlashNAS är till för vardagens lagring. Fortsätt använda dina vanliga verktyg för virtuella maskiner, containrar och RAID.

<a name="community"></a>

## Community och återkoppling

**Officiell app** Öppna ”Jag → Kontakta oss” på telefonen. Beskriv när problemet uppstod, vad du gjorde och vilket meddelande du såg. Ange till exempel vid vilket foto säkerhetskopieringen stannade.

**Communityversion** [Support](https://flashnas.tech/sv/support/)

Publicera inte anslutningskoder, råloggar eller privata bilder. Rapportera säkerhetsproblem privat via webbplatsen.

[Rapportera ett säkerhetsproblem](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/sv/support/">Support</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Samarbeten och tredjepartsprogram

Media (FFmpeg) · Synkronisering (Syncthing) · Nedladdningar (Gopeed) · Kameror (go2rtc)

[Support](https://flashnas.tech/sv/support/) · [Öppen källkod](https://flashnas.tech/sv/licenses/) · [Tredjepartskomponenter](../../THIRD-PARTY.md)

<a name="development"></a>

## Bygg klienten för communityn

Communityversionen ansluter till din NAS via det lokala nätverket och har app-ID `tech.flashnas.community`.

Bygg först på en Mac med Apple-chip innan du öppnar projektet. Välj hela Xcode och låt Go välja verktygskedja. Första bygget hämtar låsta beroenden.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

För en enda plattform ersätter du `both` med `android` eller `ios`.

### Byggresultat

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Kör och testa

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

Välj team, ett ledigt paket-ID och en enhet i Xcode. Använd ditt eget utvecklarcertifikat.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Medföljande miniappar**

```sh
yarn --cwd miniapps test
```

För communityspecifika ändringar redigerar du originalfilerna med ändelsen `.in` i `community/source/` och kör `python3.12 community/setup.py`.

Öppna utvecklingsmiljön efter första bygget.

<a name="map"></a>

## Hitta i kodarkivet

### Följ ett foto genom säkerhetskopieringen

1. **Välj album** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Planera och kör säkerhetskopieringen** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Öppna bildbiblioteket** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Katalogernas innehåll

- **Plattformsspecifika gränssnitt** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Delad logik** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Plattforms-API:er** [`platform-sdk/`](../../platform-sdk/)
- **Medföljande miniappar** [`miniapps/README.md`](../../miniapps/README.md) Anslutning & åtkomst · Hämtningar · Kameror · Hantering · Nätdelning · Synkroniseringsutrymme
- **Byggskript och indata** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Beroendeversioner** [`native/locks/`](../../native/locks/)

### Dokumentation

[Design](../../docs/design.md) · [Acceptanstester](../../docs/acceptance.md) · [Bidra](../../CONTRIBUTING.md) · [Avtal för bidragsgivare](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/sv/">Webbplats</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/sv/">Konfigurera NAS</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/sv/">Mobilguide</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/sv/support/">Support</a></p>

### Felsökning

- **Snabbbygge** Kontrollera verktygens versioner och SDK-sökvägarna. Spara lokala ändringar i genererade filer.
- **Anslutning och konton** Alternativt kan du ange den fullständiga adressen som visas av NAS-enheten, inklusive protokoll och port. Namnet hjälper dig att identifiera enheten och kan inte ersätta adressen.
- **Bildsäkerhetskopiering** Välj ”Endast Wi-Fi” och ”Endast vid laddning” efter behov. När ”Endast Wi-Fi” är aktiverat måste Wi-Fi vara anslutet för överföring; ”Endast vid laddning” begränsar endast automatisk säkerhetskopiering.
- **Programuppdateringar** Om ingen uppdatering finns tillgänglig krävs ingen åtgärd. Om uppdateringen misslyckas, kontrollera Diagnostik och exportera loggar om det behövs. Du behöver inte initiera NAS-enheten igen.

<a name="license"></a>

## License · Licens

**FlashNAS-kod** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Du får använda, ändra och distribuera FlashNAS Mobiles egen kod även kommersiellt. Tillhandahåll motsvarande källkod enligt licensen vid distribution. Om din ändrade version stöder interaktion via nätverk ska du tydligt erbjuda alla som interagerar med den på distans kostnadsfri tillgång till motsvarande källkod.

**[Kommersiell licens](../../COMMERCIAL.md)** AGPL tillåter kommersiell användning. Kontakta oss om du behöver andra villkor för integration i sluten programvara, förinstallation eller OEM-distribution.

**[Varumärkespolicy](../../TRADEMARK.md)** Varumärkespolicyn gäller för namnet och logotypen för FlashNAS. Tredjepartskomponenter har egna licenser.

[Licens för källkoden](../../LICENSE) · [Tredjepartskomponenter](../../THIRD-PARTY.md) · [Bidra](../../CONTRIBUTING.md) · [Avtal för bidragsgivare](../../CLA.md) · [Rapportera ett säkerhetsproblem](../../SECURITY.md)
