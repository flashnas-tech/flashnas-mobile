# FlashNAS Mobile

FlashNAS transforme votre ordinateur personnel en NAS. Depuis votre iPhone ou votre téléphone Android, vous pouvez gérer vos fichiers, parcourir vos albums, lire de la musique et des vidéos, sauvegarder vos photos et vidéos et gérer les partages réseau, la synchronisation et les caméras. Vos fichiers sont conservés dans le dossier de votre choix sur votre ordinateur.

<a name="install"></a>

**[Télécharger](https://flashnas.tech/fr/download/)** · [Site officiel](https://flashnas.tech/fr/) · [▶ Voir la présentation de FlashNAS](https://flashnas.tech/fr/#overview) · [Tutoriels vidéo](https://flashnas.tech/fr/tutorials/)

<p align="center"><a href="https://flashnas.tech/fr/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <strong>Français</strong> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Plan du dépôt](#map) · [Compiler FlashNAS à partir des sources](#development) · [License · Licence](#license)

## Compiler à partir du même code source

Les paquets d’installation mobiles officiels et les compilations locales utilisent le même code source complet du client. Pour compiler une version précise, placez-vous sur le tag correspondant et suivez les instructions qui y figurent. Le logiciel hôte est distribué sous une licence distincte. Son code source ne figure pas dans ce dépôt.

[Compiler FlashNAS à partir des sources](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

**Autorisation des requêtes cloud** Les versions officielles intègrent des données d’autorisation propres à chaque version. L’application les utilise pour les requêtes cloud protégées, comme l’envoi de commentaires depuis un téléphone. Vous pouvez compiler l’application sans ces données. Lorsque vous vous connectez à votre propre NAS, les fonctionnalités du client et les règles d’accès des comptes sont les mêmes que dans la version officielle.

**Signature de l’application** Le dépôt ne contient ni les clés ni les certificats de signature des versions officielles. Signez l’application avec vos propres identifiants de signature avant de l’installer. Sur Android, la mise à jour d’une installation existante exige une signature compatible. Sur iOS, l’installation sur un appareil physique nécessite également un profil de provisionnement correspondant.

<a name="map"></a>

## Plan du dépôt

Les applications Android et iOS utilisent des interfaces natives. Grâce à Kotlin Multiplatform, elles partagent la logique de gestion des connexions aux appareils, des comptes, des fichiers et médias, des tâches de transfert et des sauvegardes. Six mini-applications intégrées accèdent aux fonctions de l’hôte via l’API du client.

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
  K -.-> Q["ClientCloud · Autorisation des requêtes cloud"]
```

### Rôle des dossiers

- **Interfaces natives** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Logique partagée** [`shared/`](../../shared/) · Kotlin Multiplatform
  - [`mobile/client/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/) [DeviceConnection](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/DeviceConnection.kt) · [PersistentAccountSessions](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/PersistentAccountSessions.kt) · [ClientSearch](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientSearch.kt) · [AlbumTimeline](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/AlbumTimeline.kt) · [ClientCloud](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/client/ClientCloud.kt)
  - [`fs/`](../../shared/src/commonMain/kotlin/com/hea/cli/fs/) [DirectoryPages](../../shared/src/commonMain/kotlin/com/hea/cli/fs/DirectoryPages.kt) · [PreviewFiles](../../shared/src/commonMain/kotlin/com/hea/cli/fs/PreviewFiles.kt) · [Streaming](../../shared/src/commonMain/kotlin/com/hea/cli/fs/Streaming.kt)
  - [`mobile/media/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/) [Playback](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/Playback.kt) · [MotionPhoto](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/media/MotionPhoto.kt)
  - [`mobile/task/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/) [DefaultTaskCenter](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt) · [TaskQueueRunner](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/TaskQueueRunner.kt)
  - [`mobile/backup/`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/) [DefaultBackupCoordinator](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) · [AppendOnlyBackup](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt)
  - [`protocol/`](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/) [MobileClient](../../shared/src/commonMain/kotlin/com/hea/cli/protocol/MobileClient.kt)
- **API de plateforme** [`platform-sdk/`](../../platform-sdk/)
- **Mini-applications intégrées** [`miniapps/README.md`](../../miniapps/README.md) [Connexion et accès](../../miniapps/src/Access.svelte) · [Téléchargements](../../miniapps/src/Downloads.svelte) · [Caméras](../../miniapps/src/Nvr.svelte) · [Partage réseau](../../miniapps/src/Network.svelte) · [Gestion](../../miniapps/src/Management.svelte) · [Espace de synchronisation](../../miniapps/src/Sync.svelte)
- **Scripts et fichiers de compilation** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versions des dépendances** [`native/locks/`](../../native/locks/)

### Documentation

[Conception](../../docs/design.md) · [Tests de recette](../../docs/acceptance.md) · [Contribuer](../../CONTRIBUTING.md) · [Accord de contribution](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Compiler FlashNAS à partir des sources

Compilez sur un Mac avec puce Apple avant d’ouvrir le projet. Sélectionnez Xcode complet et autorisez Go à choisir sa chaîne d’outils. La première compilation télécharge les dépendances aux versions fixées.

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

Pour une seule plateforme, remplacez `both` par `android` ou `ios`.

### Résultats de compilation

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Exécution et tests

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Pour installer l’app sur un appareil, choisissez dans Xcode une équipe et un profil de provisionnement compatibles avec cet identifiant.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Mini-applications intégrées**

```sh
yarn --cwd miniapps test
```

Modifiez les originaux dans `client/source/`, puis exécutez `python3.12 tools/prepare_client.py` pour créer les fichiers manquants. Le script s’arrête si les fichiers locaux diffèrent.

Ouvrez l’IDE après la première compilation.

<a name="license"></a>

## License · Licence

**Code FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Vous pouvez utiliser, modifier et distribuer le code propre à FlashNAS Mobile, y compris à des fins commerciales. En cas de distribution, fournissez le code source correspondant selon la licence. Si votre version modifiée permet des interactions par réseau, proposez clairement à tous les utilisateurs qui interagissent avec elle à distance un accès gratuit au code source correspondant.

**[Licence commerciale](../../COMMERCIAL.md)** L’AGPL autorise l’usage commercial. Contactez-nous si votre intégration propriétaire, préinstallation ou distribution OEM nécessite d’autres conditions.

**[Politique de marque](../../TRADEMARK.md)** La politique de marque régit l’utilisation du nom et du logo de FlashNAS. Les composants tiers conservent leur licence.

[Licence du code source](../../LICENSE) · [Composants tiers](../../THIRD-PARTY.md) · [Contribuer](../../CONTRIBUTING.md) · [Accord de contribution](../../CLA.md) · [Signaler un problème de sécurité](../../SECURITY.md)
