<p align="center"><a href="https://flashnas.tech/de/#overview"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<p align="center"><a href="https://flashnas.tech/de/#overview">▶ FlashNAS im Video kennenlernen (1:30)</a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS ist eine NAS-Software für zu Hause. Installiere sie auf deinem Computer und wähle einen Ordner auf deinem Laufwerk. Dann kann die ganze Familie Fotos und Videos vom iPhone oder Android-Gerät über das heimische WLAN sichern. Ein extra NAS-Gehäuse oder Cloud-Konto brauchst du dafür nicht.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Downloads</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/de/#walkthrough">Bildanleitungen</a> &nbsp;·&nbsp; <a href="#development">Schnellstart für Entwickler</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/de/">Website</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Drittanbieterkomponenten</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <strong>Deutsch</strong> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **[FlashNAS aus dem Quellcode erstellen](../../client/README.md)**
>
> [AGPL-3.0-only](../../LICENSE) · [Kommerzielle Lizenz](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Das erste Foto auf der Festplatte</a> · <a href="#features">Funktionen</a> · <a href="#install">Installation und Updates</a> · <a href="#map">Wegweiser zum Repository</a> · <a href="#community">Austausch und Feedback</a></p>

<a name="first-photo"></a>

## Wo landet dein erstes Foto?

1. **Auf dem Rechner installieren** Unter Windows wählst du x64. Auf einem Mac mit Apple-Chip öffnest du das DMG und ziehst die App in „Programme“. Wähle für ein neues System einen leeren Systemordner und warte auf den Dienst. Das Fotoziel bestimmst du später am Handy.
2. **Den richtigen Code scannen** Noch keine App? Wähle am Mac „App-Downloadcode“ und scanne mit der Handykamera. Verbinde danach beide Geräte mit demselben Netz. Wähle am Mac „Verbindungscode“ und scanne den Code in der FlashNAS APP über „QR-Code scannen“. Erstelle das erste Administratorkonto mit persönlichem Ordner oder melde dich an.
3. **Ein Album sichern** Erlaube unter „Ich → Albensicherung“ den Zugriff, wähle Alben und Ziel und tippe auf „Jetzt sichern“. Öffne danach das Original im Finder oder Explorer.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="IMG_0428.jpg mit Dateidetails im Finder." width="100%"></a></p>

> **Was passiert beim Löschen auf dem iPhone?**
>
> Wenn du ein bereits gesichertes Foto aus dem iPhone-Album löschst, bleibt die Kopie im Sicherungsordner auf dem NAS.

[Wohin gehen die Fotos?](https://flashnas.tech/de/#get-photo) · [NAS einrichten](https://flashnas.tech/help/server-desktop/de/) · [Handbuch für die App](https://flashnas.tech/help/mobile-client/de/)

<a name="features"></a>

## Funktionen

**Small on purpose. Fast by design.** Speichere Dateien auf deinem Computer zu Hause und verwalte sie mit der werbefreien Smartphone-App. Eine Web-App ist in Entwicklung. Da deine Daten auf deiner eigenen Festplatte liegen und FlashNAS weder einen Cloudspeicher noch einen Dienst zur Dateiweiterleitung betreibt, brauchst du kein Abo.

✓ Unterstützt · △ Unter bestimmten Bedingungen · [Funktionen und Downloads](https://flashnas.tech/de/download/#features)

| Funktionen des NAS-Servers | Windows | macOS | Linux |
| --- | :---: | :---: | :---: |
| NAS-Server | ✓ | ✓ | ✓ |
| Foto- und Videosicherungen empfangen | ✓ | ✓ | ✓ |
| Alben und Dateien speichern | ✓ | ✓ | ✓ |
| Volltextindex erstellen | ✓ | ✓ | ✓ |
| Dateien synchronisieren | ✓ | ✓ | ✓ |
| Mehrere Nutzer und Familienfreigaben | ✓ | ✓ | ✓ |
| SMB / WebDAV | △ | ✓ | ✓ |
| Downloads auf dem NAS ausführen | ✓ | ✓ | ✓ |
| Livebild und Kameraaufzeichnung | ✓ | ✓ | ✓ |
| Fernzugriff / direkte P2P-Verbindung | △ | △ | △ |

| Funktionen der App | Android | iOS |
| --- | :---: | :---: |
| Automatische Foto- und Videosicherung | ✓ | △ |
| Alben verwalten | ✓ | ✓ |
| Wiedergabegeschwindigkeit und Videoformatanpassung | ✓ | ✓ |
| Dateien verwalten | ✓ | ✓ |
| Volltextsuche | ✓ | ✓ |
| Offline stöbern | ✓ | ✓ |
| Dateien synchronisieren | ✓ | △ |
| Mehrere Nutzer und Familienfreigaben | ✓ | ✓ |
| Zwischen NAS-Geräten und Konten wechseln | ✓ | ✓ |
| Downloads auf dem NAS starten | ✓ | ✓ |
| Livebild und Aufnahmen ansehen | ✓ | ✓ |
| Fernzugriff / direkte P2P-Verbindung | △ | △ |

**Fotos und Videos direkt abspielen** Spiele Android Motion Photos auf dem iPhone und iPhone Live Photos auf Android ab. Du bestimmst das Tempo. FlashNAS passt die Videowiedergabe an dein Gerät an, damit sie flüssiger läuft. Ein Tipp macht den geöffneten Ordner zum Album.

**△ Sicherung und Synchronisierung auf dem iPhone** iOS legt fest, wann Sicherungen im Hintergrund laufen. Die Dateisynchronisierung pausiert im Hintergrund und läuft weiter, sobald du die App wieder öffnest. Beide Plattformen benötigen Lese- und Schreibzugriff auf die ausgewählten Ordner.

**△ Windows-Dateifreigabe** Belegt die Windows-Dateifreigabe Port 445, ist SMB in FlashNAS nicht verfügbar. WebDAV funktioniert weiterhin.

<a name="remote"></a>

### △ Fernzugriff · Offizielle App

Die App versucht es zuerst im lokalen Netz, dann über Tailcat, sofern aktiviert. Tailcat bevorzugt eine direkte P2P-Verbindung und kann verschlüsselte Daten über einen öffentlichen DERP-Server leiten. Bei Bedarf wechselt die App automatisch zu anderen eingerichteten Verbindungen. Das NAS muss online bleiben. Sobald ein Administrator P2P aktiviert hat, melde dich einmal im heimischen WLAN an oder importiere einen vollständigen Verbindungscode aus vertrauenswürdiger Quelle. Für direktes IPv6 müssen beide Netze einander erreichen.

**Weitere Verbindungen** Zur Wahl stehen ZeroNews, ngrok und Cloudflare Tunnel. Bei ngrok ist 1 GB ausgehender Datenverkehr pro Monat kostenlos. Für Cloudflare Tunnel brauchst du eine bei Cloudflare verwaltete Domain. Nutze dein eigenes Konto oder Token. Es gelten die Preise und Bedingungen des Anbieters.

[Tailcat](https://github.com/tailscale/tailcat) · [ZeroNews](https://docs.zeronews.cc/faq/subscription/plan) · [ngrok](https://ngrok.com/docs/pricing-limits/free-plan-limits/) · [Cloudflare Tunnel](https://developers.cloudflare.com/tunnel/get-started/)

### Mehrere Geräte und Offlinezugriff

Verbinde mehrere NAS-Geräte und wechsle auf jedem das Konto. Offline siehst du die auf dem Smartphone gespeicherten Vorschauen des aktiven Kontos. Lade Originale vorher herunter.

**Dokumente durchsuchen** Die Volltextsuche erfasst DOCX, XLSX, PPTX, TXT und unverschlüsselte PDFs mit auswählbarem Text.

**Freigaben und Synchronisierung** Gib Familienmitgliedern über ihre NAS-Konten Zugriff auf gemeinsame Ordner. FlashNAS erstellt keine öffentlichen Links und führt keinen Versionsverlauf. Dateien lassen sich zwischen Smartphone und NAS synchronisieren, derzeit jedoch nicht direkt zwischen zwei NAS-Geräten.

**Wähle je einen Ordner auf dem Smartphone und dem NAS. Änderungen und Löschungen werden in beide Richtungen synchronisiert.**

<details>
<summary><strong>Speicherort · Voraussetzung</strong></summary>

- **Und das nächste Foto?** Aktiviere „Automatische Sicherung“. Neue Bilder werden übertragen, wenn das Handy die App ausführen lässt und deine WLAN- oder Ladebedingungen erfüllt sind. Im Ruhezustand oder ausgeschaltet empfängt der Rechner nichts.
- Auf der Seite können Sie die abgeschlossenen und die Gesamtzahl der Aufgaben anzeigen. Klicken Sie oben rechts auf „Sicherungsverlauf", um detaillierte Informationen zu einzelnen Aufgaben zu erhalten. Bei Bedarf auf „Pausieren" klicken, danach auf „Fortsetzen".

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Sicherungsziel · Englisch" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Alben und WLAN · Chinesisch" width="44%"></a></p>

Sicherungsziel · Englisch · Alben und WLAN · Chinesisch

</details>

<details>
<summary><strong>Dateifreigabe und Übertragung</strong></summary>

- Wähle den Zielordner und die Datei über „Dateien → Hinzufügen → Datei hochladen“. Prüfe den Verlauf und öffne die Datei am Ziel.
- Zum Herunterladen auf das Handy: Halten Sie in der Dateiliste einen Dateieintrag gedrückt, um den Auswahlmodus zu aktivieren, wählen die gewünschten Dateien aus und klicken Sie auf „Herunterladen". Nach dem erfolgreichen Download auf Android können Sie die Datei im Ordner „Herunterladen" Ihrer mobilen Dateiverwaltung finden; wählen Sie bei der Systemaufforderung zum Speichern den gewünschten Speicherort aus.
- Klicken Sie auf das Übertragungs-Icon in der Datei-Überschrift oder öffnen Sie „Ich → Aufgabenverlauf", um den Fortschritt und das Ergebnis jeder Datei einzusehen. Vorgänge können pausiert werden und später fortgesetzt werden; gescheiterte Vorgänge können erneut gestartet werden.

</details>

<details>
<summary><strong>SMB-Freigaben · WebDAV</strong></summary>

1. Prüfe unter Netzwerkfreigaben, ob SMB aktiv ist. Notiere Rechneradresse und Freigabenamen.
2. Drücke am Mac im Finder ⌘K und gib die SMB-Adresse ein. Gib unter Windows den Freigabepfad in die Adressleiste des Explorers ein.
3. Melde dich mit deinem NAS-Konto an. Jeder sieht die Dateien entsprechend seinen Rechten.

Öffnen Sie die App auf dem Smartphone, gehen Sie zu „Mehr → Netzwerkfreigaben", finden Sie WebDAV und kopieren Sie die vollständige Adresse. Stellen Sie zunächst sicher, dass das Smartphone, der Computer, der die Dateien zugreift, und der NAS im selben Heimnetzwerk verbunden sind.

</details>

<details>
<summary><strong>Remote-Downloads</strong></summary>

- Füge am Handy unter Remote-Downloads einen Link ein.
- Wähle das Ziel und sende den Auftrag. Sobald das NAS ihn annimmt, kannst du die App schließen. Lass den Rechner online.
- Sieh den Fortschritt in der Liste nach, pausiere oder setze fort. Öffne die fertige Datei im Zielordner.

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Remote-Downloads" width="60%"></a></p>

</details>

### Kameras

Sieh dir Livebilder und Aufnahmen mit Ton an, wenn die Kamera eine kompatible Tonspur liefert. Nimm durchgehend oder nach Wochenplan in einen NAS-Ordner deiner Wahl auf. Lege für jede Kamera Aufbewahrungsdauer und Speicherlimit fest. Auch Bitrate und freier Speicherplatz spielen eine Rolle. Die App bietet weder Gegensprechen noch PTZ-Steuerung oder Bewegungsalarme.

[Anleitung zum Verbinden von Kameras](https://flashnas.tech/de/camera-compatibility/)

<details>
<summary><strong>Kameras</strong></summary>

- Wähle am Handy Kamera, Datum und Uhrzeit. Speicherplatz und Bitrate beeinflussen die Aufbewahrungsdauer.
- Lass Aufnahmen der Haustür in ihrem eigenen Album und blende sie in der Gesamtansicht aus.

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Kameras" width="60%"></a></p>

</details>

<details>
<summary><strong>Verbindung und Konten</strong></summary>

- Kopieren Sie den Verbindungslink auf dem Computer oder lassen Sie ihn sich von einer Person geben, der Sie vertrauen. Wählen Sie auf dem Verbindungs-Bildschirm des Telefons „Einfügen“ und überprüfen Sie das angezeigte Gerät.
- Melden Sie sich mit Ihrem Konto für dieses NAS an. Wenn die Geräteidentität nicht übereinstimmt, brechen Sie ab und wenden Sie sich an den Eigentümer. Geben Sie Ihr Passwort nicht auf einem unbekannten Gerät ein.

</details>

<a name="privacy"></a>

## Sicherheit und Datenschutz

Dein NAS-Konto genügt. Du brauchst kein FlashNAS-Cloudkonto. Der Support erhält Diagnoseprotokolle nur, wenn du sie sendest.

- Nach der Einrichtung kannst du Dateien im Heimnetz sichern und öffnen, auch wenn das Internet oder die FlashNAS-Website ausfällt. Die Geräte müssen einander erreichen können.
- Öffne das Original vor dem Aufräumen am Rechner. Die Sicherung löscht keine Fotos vom Handy. Bewahre Wichtiges zusätzlich separat auf.

[Datenschutz](https://flashnas.tech/de/privacy/) · [Nutzungsbedingungen](https://flashnas.tech/de/terms/)

<a name="install"></a>

## Installation und Updates

Das Installationspaket für Windows x64, Macs mit Apple-Chip oder unterstützte Geräte mit Debian 13 ARM64 ist etwa 16–32 MB groß, die App etwa 30 MB. Erforderliche Komponenten werden bei der Einrichtung geladen, optionale bei Bedarf. Lass den Computer eingeschaltet und wach und halte genug Platz für Sicherungen und Aufnahmen frei.

**[Offizielle Downloads](https://github.com/flashnas-tech/flashnas-releases)** Wähle in den aktuellen Versionshinweisen das Installationspaket oder den Link zum Store oder zu TestFlight für dein Gerät.

- **Mobil-App** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS-Server** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Updates prüfen

Android-Updates erfordern eine kompatible Signatur. Teste eigene Builds auf einem Gerät ohne vorhandene FlashNAS-Installation, um deine Daten zu schützen.

- **NAS-Server** Öffnen Sie auf dem Computer „Mehr → Softwareupdates" und warten Sie, bis der Check abgeschlossen ist. Die Seite listet die installierte Version und die verfügbare Update-Version auf. Wenn ein Update verfügbar ist, warten Sie zunächst, bis die auf dem Handy laufenden Upload- oder Backup-Aufgaben abgeschlossen sind, und klicken Sie dann auf „Aktualisieren und neu starten". Die Seite zeigt den Fortschritt von Download und Installation an.
- **Android APK** Öffnen Sie auf dem Handy „Ich → Einstellungen → Über", klicken Sie auf „Nach Updates suchen". Nach der Auffindung der neuen Version die Versions- und Update-Anweisungen anzeigen, auf „Update herunterladen" klicken und warten, bis das Download abgeschlossen ist.
- Brich die Installation ab, wenn die Prüfung fehlschlägt. Nutze für Updates denselben Store oder TestFlight wie bei der Installation.

<a name="cost"></a>

### NAS-Server · 30 Tage kostenlos · Einmal kaufen

Die Testphase beginnt, sobald der Administrator die Einrichtung abschließt. Es gibt keine Vorauszahlung und keine automatische Abbuchung. Danach kannst du ohne Lizenz zugängliche Dateien weiterhin ansehen, herunterladen und exportieren. Uploads, Änderungen und neue Sicherungen sind eingeschränkt.

Eine Lizenz gilt jeweils für ein NAS. Du kannst die gekaufte Version so lange nutzen, wie du möchtest. Dein NAS prüft das Zertifikat offline. Falls du es verlierst, kannst du es dir erneut per E-Mail zusenden lassen.

[Preise und Testzeitraum](https://flashnas.tech/de/pricing/) · [Nutzungsbedingungen](https://flashnas.tech/de/terms/)

<a name="why"></a>

## Wie FlashNAS entstanden ist

Wir haben FlashNAS entwickelt, um den vorhandenen Rechner und die Festplatten zu Hause besser zu nutzen.

Auf unseren Festplatten war noch Platz für Fotos, Dokumente und Aufnahmen.

Installiere die App und wähle einen Ordner. Du kannst den Rechner weiter nutzen, ohne Laufwerke zu formatieren, das System zu wechseln oder Container einzurichten.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Film ansehen" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Film ansehen</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/de/#walkthrough">Bildanleitungen · 6</a></p>

<a name="compare"></a>

## Wohin mit den Dateien der Familie?

|  | Eigenständiges NAS | Cloudspeicher | FlashNAS |
| --- | --- | --- | --- |
| Hardware | Gehäuse und Laufwerke | Speicher des Anbieters | Vorhandener Rechner und Laufwerk |
| Einrichtung | Gerät konfigurieren | Beim Dienst anmelden | App installieren, Ordner wählen |
| Speicherort | Laufwerke im NAS | Server des Anbieters | Ordner auf deinem Laufwerk |
| Laufende Kosten | Strom, Laufwerke und Zusatzdienste | Je nach Tarif | Strom und Laufwerke, kein FlashNAS-Abo |

FlashNAS ist für die tägliche Ablage gedacht. Verwalte virtuelle Maschinen, Container und RAID weiter mit deinen gewohnten Werkzeugen.

<a name="community"></a>

## Austausch und Feedback

Öffnen Sie auf dem Smartphone „Ich → Kontakt“. Beschreiben Sie Zeitpunkt, Schritte und Meldung, etwa bei welchem Foto die Sicherung stehen blieb.

Veröffentliche keine Verbindungscodes, Rohprotokolle oder privaten Fotos. Melde Sicherheitsprobleme vertraulich über die Website.

[Sicherheitsproblem melden](../../SECURITY.md)

<p><a href="https://flashnas.tech/de/support/">Support</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Kooperationen und Drittsoftware

Medien (FFmpeg) · Synchronisierung (Syncthing) · Downloads (Gopeed) · Kameras (go2rtc)

[Support](https://flashnas.tech/de/support/) · [Open Source](https://flashnas.tech/de/licenses/) · [Drittanbieterkomponenten](../../THIRD-PARTY.md)

<a name="development"></a>

## FlashNAS aus dem Quellcode erstellen

Android und iOS verwenden denselben Client-Quellcode und die App-ID `tech.flashnas.client`. Die offizielle CI wählt eine bereits in der Cloud registrierte Autorisierung aus und bindet die zugehörigen Daten für die Zielversion ein. Geschützte Dienste benötigen die zugehörige Autorisierung. Der vollständige Client lässt sich lokal erstellen.

Erstelle den ersten Build auf einem Mac mit Apple-Chip, bevor du das Projekt öffnest. Wähle das vollständige Xcode und erlaube Go die automatische Toolchain-Auswahl. Der Build lädt festgelegte Abhängigkeiten herunter.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

Für nur eine Plattform ersetze `both` durch `android` oder `ios`.

### Build-Ergebnisse

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Starten und testen

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Wähle für die Installation in Xcode ein Team und ein Bereitstellungsprofil für diese App-ID.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Mitgelieferte Mini-Apps**

```sh
yarn --cwd miniapps test
```

Bearbeite die Originale in `client/source/`. Mit `python3.12 tools/prepare_client.py` ergänzt du fehlende Dateien. Bei abweichenden lokalen Dateien hält das Skript an.

Öffne die IDE nach dem ersten Build.

<a name="map"></a>

## Wegweiser zum Repository

### Der Weg eines Fotos zur Sicherung

1. **Alben wählen** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Sicherung planen und ausführen** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Auf die Mediathek zugreifen** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Verzeichnisse

- **Native Oberflächen** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Gemeinsame Logik** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Plattform-APIs** [`platform-sdk/`](../../platform-sdk/)
- **Mitgelieferte Mini-Apps** [`miniapps/README.md`](../../miniapps/README.md) Verbindung und Zugriff · Downloads · Kameras · Verwaltung · Netzwerkfreigaben · Synchronisationsordner
- **Build-Skripte und Eingaben** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Abhängigkeitsversionen** [`native/locks/`](../../native/locks/)

### Dokumentation

[Entwurf](../../docs/design.md) · [Abnahmetests](../../docs/acceptance.md) · [Mitwirken](../../CONTRIBUTING.md) · [Vereinbarung für Mitwirkende](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<p align="center"><a href="https://flashnas.tech/de/">Website</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/de/">NAS einrichten</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/de/">Handbuch für die App</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/de/support/">Support</a></p>

### Fehlerbehebung

- **Schnellstart für Entwickler** Prüfe die Werkzeugversionen und SDK-Pfade. Sichere lokale Änderungen an generierten Dateien.
- **Verbindung und Konten** Alternativ können Sie die vollständige Adresse des NAS eingeben, einschließlich Protokoll und Port. Der Name hilft Ihnen, das Gerät zu erkennen, kann die Adresse jedoch nicht ersetzen.
- **Fotosicherung** Wählen Sie nach Bedarf „Nur WLAN" und „Nur Laden" aus. Bei aktiviertem „Nur WLAN" ist eine WLAN-Verbindung erforderlich, um Daten zu übertragen; „Nur Laden" beschränkt lediglich das automatische Backup.
- **Softwareupdates** Wenn kein Update verfügbar ist, sind keine Maßnahmen erforderlich. Wenn das Update fehlschlägt, prüfen Sie „Diagnose“ und exportieren Sie bei Bedarf Protokolle. Sie müssen das NAS nicht erneut initialisieren.

<a name="license"></a>

## License · Lizenz

**FlashNAS-Code** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Du darfst den eigenen Code von FlashNAS Mobile auch gewerblich nutzen, ändern und weitergeben. Stelle bei der Weitergabe den zugehörigen Quellcode gemäß Lizenz bereit. Unterstützt deine geänderte Version die Interaktion über ein Netzwerk, biete allen, die aus der Ferne mit ihr interagieren, gut sichtbar kostenlosen Zugriff auf den zugehörigen Quellcode an.

**[Kommerzielle Lizenz](../../COMMERCIAL.md)** Die AGPL erlaubt gewerbliche Nutzung. Für andere Bedingungen bei proprietärer Integration, Vorinstallation oder OEM-Vertrieb kontaktiere uns.

**[Markenrichtlinie](../../TRADEMARK.md)** Für den Namen und das Logo von FlashNAS gilt die Markenrichtlinie. Für Drittsoftware gelten eigene Lizenzen.

[Quellcodelizenz](../../LICENSE) · [Drittanbieterkomponenten](../../THIRD-PARTY.md) · [Mitwirken](../../CONTRIBUTING.md) · [Vereinbarung für Mitwirkende](../../CLA.md) · [Sicherheitsproblem melden](../../SECURITY.md)
