<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS is NAS-software voor thuis. Installeer het op je computer en kies een map op je schijf. Iedereen in huis kan via wifi foto’s en video’s van een iPhone of Android-telefoon opslaan. Je hebt geen aparte NAS of cloudaccount nodig.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Downloads</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/nl/#walkthrough">Handleidingen met afbeeldingen</a> &nbsp;·&nbsp; <a href="#development">Snel bouwen</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/nl/">Website</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Onderdelen van derden</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <strong>Nederlands</strong> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **Broncode van de communityversie**
>
> Deze repository bevat alleen de broncode van de community-apps voor Android en iOS. Installeer de NAS-host apart. Ook op je eigen NAS heb je een lokaal account met de juiste rechten nodig. [AGPL-3.0-only](../../LICENSE) · [Commerciële licentie](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Je eerste foto op schijf</a> · <a href="#features">Functies</a> · <a href="#install">Installatie en updates</a> · <a href="#map">Wegwijs in de repository</a> · <a href="#community">Community en feedback</a></p>

<a name="first-photo"></a>

## Waar komt je eerste foto terecht?

1. **Op je computer installeren** Kies x64 voor Windows. Open op een Mac met Apple silicon het DMG-bestand en sleep de app naar Apps. Kies bij een nieuw systeem een lege systeemmap en wacht tot de dienst start. De fotomap kies je later op je telefoon.
2. **De juiste code scannen** Heb je de app nog niet? Kies ‘Downloadcode’ op de Mac en scan met de telefooncamera. Verbind beide apparaten daarna met hetzelfde netwerk. Kies ‘Verbindingscode’ op de Mac en scan die code via ‘QR-code scannen’ in de FlashNAS APP. Maak het eerste beheerdersaccount en de persoonlijke map aan of meld je aan.
3. **Een album opslaan** Geef bij ‘Ik → Albumback-up’ toegang, kies albums en bestemming en tik op ‘Nu back-uppen’. Open daarna het origineel in Finder of Verkenner.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="IMG_0428.jpg met bestandsgegevens in Finder." width="100%"></a></p>

> **Wat als ik een foto van mijn iPhone verwijder?**
>
> Als de back-up klaar is, blijft de kopie in de back-upmap op de NAS staan wanneer je de foto uit je iPhone-album verwijdert.

[Waar komen de foto’s terecht?](https://flashnas.tech/nl/#get-photo) · [NAS instellen](https://flashnas.tech/help/server-desktop/nl/) · [Mobiele handleiding](https://flashnas.tech/help/mobile-client/nl/)

<a name="features"></a>

## Functies

### Fotoback-up

- **En de volgende foto?** Zet ‘Automatische back-up’ aan. Nieuwe foto’s worden verzonden als je telefoon de app laat werken en aan je wifi- of oplaadvoorwaarden is voldaan. Een computer die uitstaat of slaapt, ontvangt niets.
- Bekijk het aantal voltooide en totale taken op de pagina, of klik rechtsboven op "Back-upgeschiedenis" om specifieke taken te bekijken. Om te pauzeren, klik op "Pauzeren", klik daarna op "Hervatten".
- Maak van de map ‘Vorige zomer’ een album zonder de originelen te verplaatsen. Ook na een back-up van ‘Familiefavorieten’ op je telefoon staan die foto’s bij elkaar.
- **Wat gebeurt er met bewegende foto's?** FlashNAS herkent Live Photos en ondersteunde bewegende Android-foto's. Een geschikte Android-foto kun je als Live Photo op een iPhone opslaan. Dit hangt af van het toestel en de camera-app. Bewegingsfoto’s bevatten een foto en een korte video. Geanimeerde GIF’s hebben een andere indeling.

<details>
<summary><strong>Opslaglocatie · Voorwaarde voor back-up</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Doelmap · Engelse interface" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Albums en wifi · Chinese interface" width="44%"></a></p>

Doelmap · Engelse interface · Albums en wifi · Chinese interface

</details>

### Bestanden delen en overzetten

- Iedereen maakt met een eigen NAS-account een back-up in een persoonlijke map. Zet de foto’s die je wilt delen in een gedeelde map en bepaal wie die mag openen.
- Open de doelmap, selecteer het bestand via ‘Bestanden → Toevoegen → Bestand uploaden’, controleer het overdrachtsoverzicht en open het bestand op de nieuwe plek.
- Downloaden naar mobiel: Houd een bestand in de bestandslijst ingedrukt om de selectiemodus te activeren, vink de gewenste bestanden aan en klik op "Downloaden". Na voltooiing van de download op Android vind je deze in de map "Downloads" van de bestandsbeheer-app van het mobiele apparaat; als je wordt gevraagd een opslaglocatie te kiezen, volg dan de instructies.
- Klik op het overdrachtsicoon bovenaan de bestandspagina, of open "Ik → Taakgeschiedenis" om de voortgang en resultaten van elk bestand te bekijken. Gepauzeerde taken kunnen worden hervat en mislukte taken kunnen opnieuw worden geprobeerd.

<details>
<summary><strong>Bestanden delen via SMB · WebDAV</strong></summary>

1. Controleer bij netwerkdeling of SMB actief is. Noteer het adres van de host en de naam van de gedeelde map.
2. Druk op de Mac in Finder op ⌘K en vul het SMB-adres in. Typ in Windows het pad in de adresbalk van Verkenner.
3. Meld je aan met je eigen NAS-account. Iedereen krijgt toegang volgens de eigen rechten.

Open 'Meer → Netwerkdeling' in de mobiele app, zoek WebDAV en kopieer het volledige adres. Zorg er eerst voor dat de telefoon, de computer die toegang heeft tot de bestanden en de NAS zijn aangesloten op hetzelfde thuisnetwerk.

</details>

### Doorzoek documenten

FlashNAS indexeert ondersteunde documenten lokaal. Zoek in het Engelse voorbeeld naar ‘last ferry’ om de passage in het reisplan te vinden.

Het zoeken op de pagina's 'Bestanden' en 'Albums' is bedoeld om NAS-inhoud te vinden; het zoeken in 'Meer' is bedoeld om functies te vinden. Als er niets wordt gevonden, probeer dan eerst de zoekwoorden te verkorten, bijvoorbeeld alleen zoeken op 'Trip' zonder de volledige bestandsnaam in te voeren.

### Mappen synchroniseren

- Laat FlashNAS op verzoek het synchronisatieonderdeel downloaden en installeren. Wacht tot het klaar is.
- **Kies een ondersteunde Android-map en een map op de NAS. Als beide apparaten online zijn, werken wijzigingen en verwijderingen in beide richtingen door.**
- Op een iPhone kun je albums back-uppen. Alleen mappen die het systeem beschikbaar stelt en waarvoor je toegang geeft, kunnen worden gesynchroniseerd. Het systeem bepaalt wanneer de app op de achtergrond draait.

### Downloads op afstand

- Voeg op je telefoon een link toe bij downloads op afstand.
- Kies de doelmap en verstuur de opdracht. Zodra de NAS die accepteert, kun je de app sluiten. Laat de host online.
- Volg de voortgang, pauzeer of hervat het downloaden en open het bestand na afloop in de doelmap.

<details>
<summary><strong>Downloads op afstand</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Downloads op afstand" width="60%"></a></p>

</details>

### Camera’s

Van livebeeld naar opname.

- Voeg een geschikte camera toe die de host kan bereiken. Controleer de stream, bijvoorbeeld via RTSP.
- Kies de opnamemap en stel een schema in. Laat camera en host online.
- Kies camera, datum en tijd op je telefoon. Vrije ruimte en bitsnelheid bepalen mede de bewaartijd.
- Bewaar opnamen van de voordeur in een apart album en verberg ze in het overzicht van alle foto’s.

<details>
<summary><strong>Camera’s</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Camera’s" width="60%"></a></p>

</details>

### Verbinding en accounts

- Kopieer de verbindingskoppeling op de computer of vraag deze aan iemand die u vertrouwt. Kies 'Plakken' op het verbindingscherm van de telefoon en controleer het getoonde apparaat.
- Meld u aan met uw account voor die NAS. Als de apparaatidentiteit niet overeenkomt, stop dan en controleer dit bij de eigenaar. Voer uw wachtwoord niet in op een onbekend apparaat.

<a name="remote"></a>

## Hoe krijg ik buitenshuis toegang?

De host neemt de download over. Om buitenshuis bestanden te openen, heb je ook een verbinding met je NAS thuis nodig.

- **Officiële app** Gebruik je al Tailscale? Controleer of je telefoon het NAS via je eigen Tailscale-netwerk kan bereiken en maak in de app verbinding met het adres van het NAS. Voor een directe verbinding schakel je P2P op de computer in en meld je je één keer via je wifi thuis aan. Onderweg moeten beide netwerken elkaar via IPv6 kunnen bereiken. Houd de computer online en schakel de slaapstand uit.
- ngrok is een optionele externe doorstuurdienst met een eigen account. Bekijk het privacybeleid, de datalimieten en de tarieven.

<a name="privacy"></a>

## Beveiliging en privacy

- Na het instellen kun je ook zonder internet of bij een storing van de FlashNAS-site bestanden openen en back-ups maken. Je apparaten moeten elkaar op het thuisnetwerk kunnen bereiken.
- Open het origineel op de computer voordat je opruimt. De back-up laat je foto’s op de telefoon staan. Bewaar belangrijke bestanden ook apart.
- U kunt de logboeken ook exporteren, op uw apparaat controleren en privégegevens verwijderen. Bepaal daarna of u ze per e-mail naar de klantenservice stuurt. Bij exporteren wordt niets verzonden.

[Privacy](https://flashnas.tech/nl/privacy/) · [Voorwaarden](https://flashnas.tech/nl/terms/)

<a name="install"></a>

## Installatie en updates

Gebruik Windows x64 of een Mac met Apple silicon. De eerste installatie vereist internet. Houd de computer wakker, de dienst actief en de schijf aangesloten.

**[Officiële downloads](https://github.com/flashnas-tech/flashnas-releases)** Kies in de nieuwste releaseopmerkingen het installatiebestand of de link naar de winkel of TestFlight voor je apparaat.

- **Mobiele client** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS-server** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Updates controleren

Bouw de communityversie opnieuw om deze bij te werken. Hulp vind je op de website.

- **NAS-server** Open "Meer → Software-updates" op de computer en wacht tot de controle is voltooid. De pagina toont de geïnstalleerde versie en de beschikbare updateversie. Als er een update nodig is, wacht dan eerst tot alle upload- of back-uptaken op de telefoon zijn voltooid, klik vervolgens op "Bijwerken en opnieuw starten". De pagina toont de voortgang van het downloaden en installeren.
- **Officiële app · Android APK** Open op uw telefoon 'Ik → Instellingen → Over' en klik op 'Controleren op updates'. Na het vinden van een nieuwe versie bekijkt u de versie en de update-opmerkingen, en klikt u op 'Update downloaden'. Wacht tot de download is voltooid.
- Stop de installatie als de controle mislukt. Werk een versie uit de store of TestFlight bij via hetzelfde kanaal.

<a name="cost"></a>

### NAS-server · 30 dagen gratis proberen · Eenmalige aankoop

- De proefperiode begint automatisch zodra de persoonlijke map van de eerste beheerder klaar is. De NAS bewaart de datums lokaal. De duur is nu 30 dagen. Controleer de eindtijd op de NAS. Geen automatische afschrijving.
- Elke permanente licentie geldt voor de aangeschafte compatibele versie op één NAS tegelijk.
- Na de proefperiode is schrijven zonder geldige licentie beperkt. Binnen uw rechten kunt u bestaande bestanden blijven lezen en exporteren en een geldig certificaat importeren.

[Prijs](https://flashnas.tech/nl/pricing/) · [Voorwaarden](https://flashnas.tech/nl/terms/)

<a name="why"></a>

## Waarom we FlashNAS maakten

We maakten FlashNAS om de computer en schijven die we thuis al hadden te benutten.

Op onze schijven was nog ruimte voor documenten, foto’s en opnamen.

Installeer de app en kies een map. Blijf je computer gebruiken zonder de schijf te formatteren, van besturingssysteem te wisselen of containers in te stellen.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Film bekijken" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Film bekijken</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/nl/#walkthrough">Handleidingen met afbeeldingen · 6</a></p>

<a name="compare"></a>

## Waar bewaar je de bestanden van je gezin?

|  | Aparte NAS | Cloudopslag | FlashNAS |
| --- | --- | --- | --- |
| Hardware | Aparte behuizing en schijven | Opslag van de aanbieder | Je eigen computer en schijf |
| Installatie | Apparaat instellen | Aanmelden bij de dienst | App installeren en map kiezen |
| Bestandslocatie | Schijven in de NAS | Servers van de aanbieder | Map op je schijf |
| Terugkerende kosten | Stroom, schijven en extra diensten | Afhankelijk van het abonnement | Stroom en schijven, geen FlashNAS-abonnement |

FlashNAS is bedoeld voor dagelijkse opslag. Gebruik voor het beheer van virtuele machines, containers en RAID je vertrouwde hulpmiddelen.

<a name="community"></a>

## Community en feedback

**Officiële app** Open op uw telefoon ‘Ik → Contact opnemen’. Beschrijf wanneer het probleem optrad, wat u deed en welke melding u zag. Vermeld bijvoorbeeld bij welke foto de back-up stopte.

**Communityversie** [Ondersteuning](https://flashnas.tech/nl/support/)

Publiceer geen verbindingscodes, onbewerkte logboeken of privéfoto’s. Meld beveiligingsproblemen vertrouwelijk via de website.

[Beveiligingsprobleem melden](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/nl/support/">Ondersteuning</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Samenwerking en software van derden

Media (FFmpeg) · Synchronisatie (Syncthing) · Downloads (Gopeed) · Camera’s (go2rtc)

[Ondersteuning](https://flashnas.tech/nl/support/) · [Open source](https://flashnas.tech/nl/licenses/) · [Onderdelen van derden](../../THIRD-PARTY.md)

<a name="development"></a>

## De communityclient bouwen

De communityversie maakt via het lokale netwerk verbinding met je NAS. De app-ID is `tech.flashnas.community`.

Bouw eerst op een Mac met Apple silicon voordat je het project opent. Selecteer de volledige Xcode-installatie en laat Go de toolchain kiezen. De eerste build downloadt vastgelegde afhankelijkheden.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

Vervang `both` door `android` of `ios` voor één platform.

### Buildresultaten

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Starten en testen

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

Kies in Xcode je team, een beschikbare bundel-ID en een apparaat. Gebruik je eigen ontwikkelcertificaat.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Meegeleverde mini-apps**

```sh
yarn --cwd miniapps test
```

Bewerk voor de communityversie de oorspronkelijke `.in`-bestanden in `community/source/` en voer `python3.12 community/setup.py` uit.

Open de IDE na de eerste build.

<a name="map"></a>

## Wegwijs in de repository

### Volg een foto tijdens de back-up

1. **Albums kiezen** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Back-up plannen en uitvoeren** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Fotobibliotheek openen** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Mappenstructuur

- **Native schermen** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Gedeelde logica** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Platform-API’s** [`platform-sdk/`](../../platform-sdk/)
- **Meegeleverde mini-apps** [`miniapps/README.md`](../../miniapps/README.md) Verbinding & toegang · Downloads · Camera's · Beheer · Netwerk delen · Synchronisatieruimte
- **Buildscripts en invoer** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Versies van afhankelijkheden** [`native/locks/`](../../native/locks/)

### Documentatie

[Ontwerp](../../docs/design.md) · [Acceptatietests](../../docs/acceptance.md) · [Bijdragen](../../CONTRIBUTING.md) · [Bijdragersovereenkomst](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/nl/">Website</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/nl/">NAS instellen</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/nl/">Mobiele handleiding</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/nl/support/">Ondersteuning</a></p>

### Problemen oplossen

- **Snel bouwen** Controleer de versies van de tools en de SDK-paden. Bewaar lokale wijzigingen in gegenereerde bestanden.
- **Verbinding en accounts** Voer eventueel het volledige adres in zoals weergegeven door de NAS, inclusief protocol en poort. De naam helpt u het apparaat te herkennen, maar kan het adres niet vervangen.
- **Fotoback-up** Selecteer "Alleen Wi-Fi" en "Alleen tijdens opladen" indien nodig. Wanneer "Alleen Wi-Fi" is ingeschakeld, moet Wi-Fi verbonden zijn voor overdracht; "Alleen tijdens opladen" beperkt alleen de automatische back-up.
- **Software-updates** Als er geen update beschikbaar is, is geen actie vereist. Als de update mislukt, controleer dan Diagnostiek en exporteer logbestanden indien nodig. U hoeft de NAS niet opnieuw te initialiseren.

<a name="license"></a>

## License · Licentie

**FlashNAS-code** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Je mag de eigen code van FlashNAS Mobile gebruiken, aanpassen en verspreiden, ook voor commerciële doeleinden. Lever de bijbehorende broncode bij verspreiding volgens de licentie. Ondersteunt je gewijzigde versie interactie via een netwerk, bied dan iedereen die er op afstand mee werkt duidelijk zichtbaar gratis toegang tot de bijbehorende broncode.

**[Commerciële licentie](../../COMMERCIAL.md)** De AGPL staat commercieel gebruik toe. Neem contact op als je andere voorwaarden nodig hebt voor integratie in gesloten software, voorinstallatie of OEM-distributie.

**[Merkbeleid](../../TRADEMARK.md)** Voor de naam en het logo van FlashNAS geldt het merkbeleid. Voor onderdelen van derden gelden eigen licenties.

[Broncodelicentie](../../LICENSE) · [Onderdelen van derden](../../THIRD-PARTY.md) · [Bijdragen](../../CONTRIBUTING.md) · [Bijdragersovereenkomst](../../CLA.md) · [Beveiligingsprobleem melden](../../SECURITY.md)
