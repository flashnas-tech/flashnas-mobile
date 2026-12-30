# FlashNAS Mobile

FlashNAS transforme votre ordinateur en NAS à la maison. Choisissez des albums sur votre iPhone ou votre téléphone Android pour sauvegarder leurs photos et vidéos dans le dossier de votre choix sur votre ordinateur. Vous pouvez ouvrir les originaux directement dans votre gestionnaire de fichiers.

<a name="install"></a>

**[Télécharger](https://flashnas.tech/fr/download/)** · [Site officiel](https://flashnas.tech/fr/) · [▶ Voir la présentation de FlashNAS](https://flashnas.tech/fr/#overview) · [Tutoriels vidéo](https://flashnas.tech/fr/tutorials/)

<p align="center"><a href="https://flashnas.tech/fr/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <strong>Français</strong> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Plan du dépôt](#map) · [Compiler FlashNAS à partir des sources](#development) · [License · Licence](#license)

<a name="map"></a>

## Plan du dépôt

Les applications mobiles partagent leur logique de sauvegarde grâce à Kotlin Multiplatform. Pour accéder aux photos, les applications Android et iOS utilisent les interfaces natives et les API système de leur plateforme respective. Le logiciel hôte est distribué sous une licence distincte. Son code source ne figure pas dans ce dépôt.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### Suivre la sauvegarde d’une photo

1. **Choisir les albums** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Accéder à la photothèque** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Planifier et exécuter la sauvegarde** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Rôle des dossiers

- **Interfaces natives** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Logique partagée** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API de plateforme** [`platform-sdk/`](../../platform-sdk/)
- **Mini-applications intégrées** [`miniapps/README.md`](../../miniapps/README.md) Connexion et accès · Téléchargements · Caméras · Gestion · Partage réseau · Espace de synchronisation
- **Scripts et fichiers de compilation** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versions des dépendances** [`native/locks/`](../../native/locks/)

### Documentation

[Conception](../../docs/design.md) · [Tests de recette](../../docs/acceptance.md) · [Contribuer](../../CONTRIBUTING.md) · [Accord de contribution](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Compiler FlashNAS à partir des sources

[Compiler FlashNAS à partir des sources](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android et iOS partagent le code source du client et l’identifiant `tech.flashnas.client`. La CI officielle sélectionne une autorisation déjà enregistrée dans le cloud et intègre les données correspondant à la version cible. Les services protégés exigent l’autorisation correspondante. Le client complet se compile aussi en local.

Compilez sur un Mac avec puce Apple avant d’ouvrir le projet. Sélectionnez Xcode complet et autorisez Go à choisir sa chaîne d’outils. La première compilation télécharge les dépendances aux versions fixées.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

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
