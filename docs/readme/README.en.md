<p align="center"><a href="https://flashnas.tech/en/#overview"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<p align="center"><a href="https://flashnas.tech/en/#overview">▶ Watch the FlashNAS overview (1:30)</a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

Back up photos and videos from your phone to a drive at home. Install the FlashNAS host on your computer, then connect an iPhone or Android phone. Each family member can back up their own albums and share selected folders.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Downloads</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/en/#walkthrough">Illustrated guides</a> &nbsp;·&nbsp; <a href="#development">Quick build</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/en/">Website</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Third-party components</a></p>

<p align="center"><strong>English</strong> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **[Build FlashNAS from source](../../client/README.md)**
>
> [AGPL-3.0-only](../../LICENSE) · [Commercial licensing](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Your first photo on disk</a> · <a href="#features">Features</a> · <a href="#install">Installation and updates</a> · <a href="#map">Repository map</a> · <a href="#community">Community and feedback</a></p>

<a name="first-photo"></a>

## Where does your first photo go?

1. **Install on your computer** On Windows, choose the x64 installer. On an Apple silicon Mac, open the DMG and drag the app to Applications. Choose an empty system folder and wait for the service to start. Pick a photo destination later on your phone.
2. **Connect your phone** Connect your phone and computer to the same home network. Use your phone’s camera to scan the app download code. Once installed, open FlashNAS and choose “Scan QR Code” to scan the connection code on the computer. Create the first administrator account and set up a personal folder, or sign in with an existing account.
3. **Back up one album** Go to Me → Album Backup, allow photo access, choose an album and destination, then tap Back up now. When it finishes, open the original in Finder or File Explorer.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="IMG_0428.jpg in Finder, with its file details." width="100%"></a></p>

> **What if I delete a photo from my phone?**
>
> Once a photo has been backed up, deleting it from the iPhone album leaves the copy on your NAS. Open the backup folder to find it again.

[See where photos go](https://flashnas.tech/en/#get-photo) · [Host setup](https://flashnas.tech/help/server-desktop/en/) · [Mobile guide](https://flashnas.tech/help/mobile-client/en/)

<a name="features"></a>

## Features

**Small on purpose. Fast by design.** Store files on your home computer and manage them with the ad-free mobile app. Your own drive holds the files. FlashNAS runs no cloud storage or file relay service, so there’s no subscription. A web app is in development.

✓ Supported · △ Conditions apply · [Features and downloads](https://flashnas.tech/en/download/#features)

| Host features | Windows | macOS | Linux |
| --- | :---: | :---: | :---: |
| NAS host | ✓ | ✓ | ✓ |
| Receive photo and video backups | ✓ | ✓ | ✓ |
| Album and file storage | ✓ | ✓ | ✓ |
| Full-text indexing | ✓ | ✓ | ✓ |
| File sync | ✓ | ✓ | ✓ |
| Multiple users and family sharing | ✓ | ✓ | ✓ |
| SMB / WebDAV | △ | ✓ | ✓ |
| Run remote downloads | ✓ | ✓ | ✓ |
| Live camera feeds and recording | ✓ | ✓ | ✓ |
| Remote access / Direct P2P | △ | △ | △ |

| App features | Android | iOS |
| --- | :---: | :---: |
| Automatic photo and video backup | ✓ | △ |
| Album management | ✓ | ✓ |
| Video speed controls and format compatibility | ✓ | ✓ |
| File management | ✓ | ✓ |
| Full-text search | ✓ | ✓ |
| Offline browsing | ✓ | ✓ |
| File sync | ✓ | △ |
| Multiple users and family sharing | ✓ | ✓ |
| Multiple NAS devices and accounts | ✓ | ✓ |
| Start remote downloads | ✓ | ✓ |
| Live camera view and playback | ✓ | ✓ |
| Remote access / Direct P2P | △ | △ |

**Photos and videos that just play** Play Android Motion Photos on iPhone and iPhone Live Photos on Android. Choose the playback speed. FlashNAS adapts videos to your device for smoother playback. Turn the folder you’re viewing into an album with one tap.

**△ iPhone backup and sync** iOS schedules background backups. File sync pauses in the background and resumes when you reopen the app. On both platforms, allow read and write access to the folders you sync.

**△ Windows file sharing** If Windows file sharing uses port 445, FlashNAS SMB is unavailable. WebDAV still works.

<a name="remote"></a>

### △ Remote access · Official app

The app tries your local network first, then Tailcat if enabled. Tailcat tries direct P2P and may relay encrypted traffic through a public DERP server. If needed, the app automatically switches to other routes you’ve set up. Keep the NAS online. After an admin enables P2P, sign in once on home Wi-Fi or import a complete connection code from a trusted source. Direct IPv6 requires both networks to reach each other.

**Other ways to connect** Choose ZeroNews, ngrok or Cloudflare Tunnel. The free ngrok plan includes 1 GB of outbound data per month. Cloudflare Tunnel requires a domain you manage in Cloudflare. Use your own account or token. The provider’s terms and fees apply.

[Tailcat](https://github.com/tailscale/tailcat) · [ZeroNews](https://docs.zeronews.cc/faq/subscription/plan) · [ngrok](https://ngrok.com/docs/pricing-limits/free-plan-limits/) · [Cloudflare Tunnel](https://developers.cloudflare.com/tunnel/get-started/)

### Multiple devices and offline browsing

Connect to several NAS devices and switch accounts on each. Offline, you can view previews cached on your phone for the current account. Download originals ahead of time.

**Search inside documents** Search DOCX, XLSX, PPTX and TXT files, plus unencrypted PDFs with selectable text.

**Sharing and sync** Give family members access to shared folders through their NAS accounts. FlashNAS doesn’t create public links or keep a history of edits. Sync runs between a phone and a NAS. Direct sync between two NAS devices is currently unavailable.

**Choose a folder on your phone and one on the NAS. Changes and deletions sync both ways.**

<details>
<summary><strong>Where the photos are stored · Backup condition</strong></summary>

- **What about the next photo?** Turn on Automatic backup. New photos transfer when your phone lets the app run and your Wi-Fi or charging preferences are met. Your computer can’t receive files while asleep or turned off.
- View completed and total count on the page, or click "Backup records" in the top right to view specific tasks. To pause, click "Pause", then click "Resume" afterwards.

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Backup destination · English interface" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Albums and Wi-Fi · Chinese interface" width="44%"></a></p>

Backup destination · English interface · Albums and Wi-Fi · Chinese interface

</details>

<details>
<summary><strong>File sharing and transfers</strong></summary>

- In Files, open the destination folder. Choose Add → Upload file and pick your file. Check the transfer record, then open the file in its new location.
- Download to mobile: Long-press a file in the file list to enter selection mode, check the files you need, and click "Download". After the download is complete on Android, you can find it in the "Download" folder of the mobile device's file management software; when prompted to choose a save location, follow the instructions.
- Click the transfer icon at the top of the file page, or open "Me → Task records" to view the progress and results of each file. Paused tasks can be resumed, and failed tasks can be retried.

</details>

<details>
<summary><strong>SMB file sharing · WebDAV</strong></summary>

1. In Network Sharing, check that SMB is enabled. Note the host address and share name shown by your NAS.
2. On a Mac, press ⌘K in Finder and enter the SMB address. On Windows, enter the share path in the File Explorer address bar.
3. Sign in with your NAS account. Family members can open the same share, with access governed by their individual permissions.

Open 'More → Network sharing' in the mobile app, locate WebDAV, and copy the full address. First, ensure the phone, the computer accessing the files, and the NAS are connected to the same home network.

</details>

<details>
<summary><strong>Remote downloads</strong></summary>

- Open Remote Downloads on your phone and add a download link.
- Choose the destination and submit. Once the host accepts the task, you can close the app. Keep the host online.
- Check progress in the task list, pause or resume as needed, then open the completed file in its destination folder.

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Remote downloads" width="60%"></a></p>

</details>

### Cameras

Watch live video and recordings with sound if the camera sends compatible audio. Record continuously or on a weekly schedule to a NAS folder you choose. Set a retention period and storage limit per camera. Bitrate and free space affect how much you can keep. The app doesn’t offer two-way talk, PTZ controls or motion alerts.

[Camera connection guide](https://flashnas.tech/en/camera-compatibility/)

<details>
<summary><strong>Find saved clips</strong></summary>

- Choose a camera, date and time on your phone to review saved footage. Retention depends on free space and bitrate.
- Keep front door recordings out of All Photos. They’re still in their own album when you need them.

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Camera recording" width="60%"></a></p>

</details>

<details>
<summary><strong>Connections and accounts</strong></summary>

- Copy the connection link on the computer or get it from someone you trust. Choose Paste on the phone’s connection screen and check the device shown.
- Sign in with your account for that NAS. If the device identity does not match, stop and check with the owner. Do not enter your password on an unfamiliar device.

</details>

<a name="privacy"></a>

## Security and privacy

Sign in with your NAS account. No FlashNAS cloud account is needed. Support receives diagnostic logs only when you send them.

- After setup, photos travel over your home network straight to your drive. If the internet or the FlashNAS website is down, you can still back up and open files as long as your devices can reach each other at home.
- Before clearing space on your phone, open the original on your computer to check it. Backup leaves photos on your phone. Keep a separate copy of anything irreplaceable.

[Privacy](https://flashnas.tech/en/privacy/) · [License terms](https://flashnas.tech/en/terms/)

<a name="install"></a>

## Installation and updates

The host installer is about 16–32 MB for Windows x64, macOS on Apple silicon or supported Debian 13 ARM64 devices. The app is about 30 MB. Setup downloads required components and adds optional ones on demand. Keep the host on and awake with enough free space for backups and recordings.

**[Official downloads](https://github.com/flashnas-tech/flashnas-releases)** In the latest release notes, choose the installer, store or TestFlight link for your device.

- **Mobile app** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **NAS host** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Checking updates

Android updates require a compatible signing key. Test your own build on a device without FlashNAS to protect existing app data.

- **NAS host** Open 'More → Software updates' on the computer, and wait for the check to complete. The page will list the installed version and the version available for update. If an update is needed, first wait for any upload or backup tasks on the phone to finish, then click 'Update and restart'. The page will display the download and installation progress.
- **Android APK** Open 'Me → Settings → About' on your phone and click 'Check for updates'. After finding a new version, view the version and update notes, then click 'Download update'. Wait for the download to complete.
- Stop the installation if verification fails. For store or TestFlight builds, update through the same channel.

<a name="cost"></a>

### NAS host · 30-day trial · One-time purchase

The trial starts when the administrator finishes setup. No upfront payment or automatic charge. Without a license after the trial, you can still view, download and export files you have access to. Uploads, edits and new backups are restricted.

Each license covers one NAS at a time. Keep using the version you bought for as long as you like. Your NAS verifies the certificate offline, and you can recover it by email if you lose it.

[Pricing and trial](https://flashnas.tech/en/pricing/) · [License terms](https://flashnas.tech/en/terms/)

<a name="why"></a>

## Why we built FlashNAS

We built FlashNAS to solve a storage problem in our own home.

Our drives already had room for the files, the photos, and the camera footage.

Install the app and choose a folder. No need to format your drive, replace your operating system or set up containers. Keep using your computer as usual.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Watch the film" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Watch the film</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/en/#walkthrough">Illustrated guides · 6</a></p>

<a name="compare"></a>

## Where should your household keep its files?

|  | Dedicated NAS | Cloud drive | FlashNAS |
| --- | --- | --- | --- |
| Hardware | A separate enclosure and drives | Storage from the provider | Your existing device and drive |
| Setup | Set up the appliance | Sign in to the service | Install an app and pick a folder |
| File location | Drives in your NAS | Provider’s servers | A folder on your drive |
| Ongoing cost | Power, disks and optional services | Depends on the storage plan | Host power and disks; no FlashNAS subscription |

FlashNAS focuses on everyday storage. Keep using your existing tools for virtual machines, containers and RAID administration.

<a name="community"></a>

## Community and feedback

On your phone, open Me → Contact us. Describe what you did, when it happened and what you saw. For example, tell us which photo the backup stopped at.

Keep connection codes, raw logs and personal photos private. Report security concerns privately through the website.

[Report a security issue](../../SECURITY.md)

<p><a href="https://flashnas.tech/en/support/">Contact us</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Partnerships and third-party software

FlashNAS integrates FFmpeg for media, Syncthing for folder sync, Gopeed for downloads and go2rtc for camera streams. FlashNAS supplies the account and permissions system, file workflows and interface.

[Contact us](https://flashnas.tech/en/support/) · [Open-source notices](https://flashnas.tech/en/licenses/) · [Third-party components](../../THIRD-PARTY.md)

<a name="development"></a>

## Build FlashNAS from source

Android and iOS use the same client source and app identifier, `tech.flashnas.client`. The official CI pipeline selects an authorization already registered with the cloud service and injects the material for the target version. Protected services require the corresponding authorization. Local builds include the full client code.

Build once on an Apple silicon Mac before opening the project. Select the full Xcode installation and allow Go to select its toolchain. The first build downloads pinned dependencies.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

For one platform, replace `both` with `android` or `ios`.

### Build outputs

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Run and test

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

For a device installation, select a team and a provisioning profile in Xcode that support this app identifier.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Bundled mini apps**

```sh
yarn --cwd miniapps test
```

Edit the originals in `client/source/`. Run `python3.12 tools/prepare_client.py` to fill missing files. The script stops if local files differ.

Build once before opening the IDE.

<a name="map"></a>

## Repository map

### Follow a photo through backup

1. **Select albums** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Plan and run a backup** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Access the photo library** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Directory guide

- **Native interfaces** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Shared logic** [`shared/`](../../shared/) · Kotlin Multiplatform
- **Platform APIs** [`platform-sdk/`](../../platform-sdk/)
- **Bundled mini apps** [`miniapps/README.md`](../../miniapps/README.md) Connection & access · Downloads · Cameras · Management · Network sharing · Sync space
- **Build scripts and inputs** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Dependency versions** [`native/locks/`](../../native/locks/)

### Documentation

[Design](../../docs/design.md) · [Acceptance checks](../../docs/acceptance.md) · [Contributing](../../CONTRIBUTING.md) · [Contributor agreement](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<p align="center"><a href="https://flashnas.tech/en/">Website</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/en/">Host setup</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/en/">Mobile guide</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/en/support/">Contact us</a></p>

### Troubleshooting

- **Quick build** Check tool versions and SDK paths first. Save any local changes to generated files before regenerating them.
- **Connections and accounts** Alternatively, enter the full address shown by the NAS, including the protocol and port. The name helps you recognize the device and cannot replace the address.
- **Phone backup** Select "Wi-Fi only" and "Charging only" as needed. When "Wi-Fi only" is enabled, Wi-Fi must be connected to transfer; "Charging only" only restricts automatic backup.
- **Software updates** If no update is available, no action is needed. If the update fails, check Diagnostics and export logs if needed. You do not need to initialize the NAS again.

<a name="license"></a>

## License

**FlashNAS code** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

You may use, modify and distribute FlashNAS Mobile’s own code, including commercially. Provide Corresponding Source as required when distributing the program. If your modified version supports network interaction, prominently offer all users interacting with it remotely free access to its Corresponding Source.

**[Commercial licensing](../../COMMERCIAL.md)** Commercial use is permitted under the AGPL. Contact us if you need other terms for proprietary integration, preinstallation or OEM distribution.

**[Brand policy](../../TRADEMARK.md)** The FlashNAS name and logo are covered by the brand policy. Third-party components retain their own licenses.

[Source license](../../LICENSE) · [Third-party components](../../THIRD-PARTY.md) · [Contributing](../../CONTRIBUTING.md) · [Contributor agreement](../../CLA.md) · [Report a security issue](../../SECURITY.md)
