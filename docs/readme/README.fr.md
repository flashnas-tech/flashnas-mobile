<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS est un logiciel de NAS pour la maison. Installez-le sur votre ordinateur et choisissez un dossier sur votre disque. Chacun peut alors y sauvegarder les photos et vidéos de son iPhone ou téléphone Android via le Wi-Fi de la maison, sans boîtier NAS ni compte cloud.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Téléchargements</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/fr/#walkthrough">Guides illustrés</a> &nbsp;·&nbsp; <a href="#development">Compilation rapide</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/fr/">Site web</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Composants tiers</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <strong>Français</strong> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **Code de l’édition communautaire**
>
> Ce dépôt contient uniquement le code des clients communautaires Android et iOS. Installez l’hôte NAS séparément. Pour accéder à votre NAS, vous devez disposer d’un compte local et des autorisations requises. [AGPL-3.0-only](../../LICENSE) · [Licence commerciale](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Votre première photo sur le disque</a> · <a href="#features">Fonctionnalités</a> · <a href="#install">Installation et mises à jour</a> · <a href="#map">Plan du dépôt</a> · <a href="#community">Communauté et retours</a></p>

<a name="first-photo"></a>

## Où va votre première photo ?

1. **Installer sur l’ordinateur** Sous Windows, choisissez x64. Sur un Mac avec puce Apple, ouvrez le DMG et glissez l’app dans Applications. Pour un nouveau système, choisissez un dossier système vide et attendez le démarrage du service. La destination des photos se choisit ensuite sur le téléphone.
2. **Scanner le bon code** Sans l’app, choisissez « QR de téléchargement » sur le Mac et scannez avec l’appareil photo du téléphone. Après installation, connectez les deux appareils au même réseau. Sur le Mac, affichez « Code de connexion ». Dans FlashNAS APP, choisissez « Scanner le code QR » et scannez ce code. Créez le premier compte administrateur et son dossier personnel ou connectez-vous.
3. **Sauvegarder un album** Dans « Moi → Sauvegarde d'album », autorisez l’accès, choisissez les albums et la destination, puis touchez « Sauvegarder maintenant ». Ouvrez ensuite l’original dans le Finder ou l’Explorateur.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="Le fichier IMG_0428.jpg et ses informations dans le Finder." width="100%"></a></p>

> **Et si je supprime une photo sur mon iPhone ?**
>
> Une fois la sauvegarde terminée, effacer une photo de l’album de l’iPhone laisse sa copie dans le dossier de sauvegarde du NAS.

[Où vont les photos ?](https://flashnas.tech/fr/#get-photo) · [Configurer le NAS](https://flashnas.tech/help/server-desktop/fr/) · [Guide mobile](https://flashnas.tech/help/mobile-client/fr/)

<a name="features"></a>

## Fonctionnalités

### Sauvegarde photo

- **Et les prochaines photos ?** Activez « Sauvegarde automatique ». Le transfert démarre quand le téléphone autorise l’exécution de l’app et que les critères de Wi-Fi ou de charge sont remplis. Un ordinateur éteint ou en veille ne reçoit rien.
- Sur la page, vérifier le nombre terminé et total, ou cliquer sur "Enregistrements de sauvegarde" en haut à droite pour consulter les tâches spécifiques. Pour mettre en pause, cliquer sur "Mettre en pause", puis cliquer sur "Reprendre" après la pause.
- Faites du dossier « Été dernier » un album sans déplacer les originaux. Retrouvez aussi les photos de l’album « Favoris de la famille » après sa sauvegarde.
- **Que deviennent les photos animées ?** FlashNAS reconnaît les Live Photos et certains formats de photos animées Android. Une prise de vue Android compatible peut être enregistrée comme Live Photo sur iPhone. Cela dépend du téléphone et de son application photo. Les photos animées associent une image fixe et une courte vidéo. Le format GIF animé est différent.

<details>
<summary><strong>Emplacement des photos · Condition de sauvegarde</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Destination · Interface en anglais" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Albums et Wi-Fi · Interface en chinois" width="44%"></a></p>

Destination · Interface en anglais · Albums et Wi-Fi · Interface en chinois

</details>

### Partage et transfert de fichiers

- Chaque personne sauvegarde dans son dossier personnel avec son compte NAS. Placez les photos choisies dans un dossier partagé et décidez qui peut l’ouvrir.
- Ouvrez le dossier cible, puis sélectionnez le fichier via « Fichiers → Ajouter → Téléverser un fichier ». Vérifiez l’historique et ouvrez le fichier à destination.
- Télécharger sur le téléphone : maintenez un fichier appuyé dans la liste des fichiers pour entrer en mode sélection, cochez les fichiers nécessaires et cliquez sur "Télécharger". Une fois la téléchargement terminé sur Android, vous pouvez le trouver dans la section "Télécharger" de votre application de gestion de fichiers ; lorsque le système demande de choisir un emplacement de sauvegarde, suivez les instructions.
- Cliquez sur l'icône de transfert en haut de la page des fichiers, ou ouvrez "Moi → Enregistrements de tâche" pour consulter l'avancement et le résultat de chaque fichier. Les tâches en pause peuvent être reprises, les tâches échouées peuvent être réessayées.

<details>
<summary><strong>Partage SMB · WebDAV</strong></summary>

1. Dans le partage réseau, vérifiez que SMB est actif. Notez l’adresse de l’hôte et le nom du partage.
2. Sur Mac, appuyez sur ⌘K dans le Finder et saisissez l’adresse SMB. Sous Windows, entrez le chemin dans la barre d’adresse de l’Explorateur.
3. Connectez-vous avec votre compte NAS. Les droits de chaque personne déterminent les fichiers accessibles.

Ouvrir "Plus → Partage réseau" dans l'application mobile, trouver WebDAV et copier l'adresse complète. Assurez d'abord que le téléphone, l'ordinateur qui accède aux fichiers et le NAS sont connectés au même réseau domestique.

</details>

### Recherche plein texte

FlashNAS indexe localement les documents compatibles. Cherchez « last ferry » dans l’exemple en anglais pour retrouver le passage de l’itinéraire.

La recherche sur les pages Fichiers et Albums sert à trouver le contenu du NAS ; la recherche dans "Plus" sert à trouver des fonctionnalités. Si rien n'est trouvé, essayez d'abord de raccourcir les mots-clés, par exemple en ne recherchant que "Voyage" sans le nom complet du fichier.

### Synchronisation

- Quand FlashNAS le propose, lancez le téléchargement et l’installation du composant de synchronisation. Attendez qu’il soit prêt.
- **Sélectionnez un dossier Android compatible et son dossier sur le NAS. Une fois les deux appareils en ligne, modifications et suppressions se propagent dans les deux sens.**
- Sur iPhone, vous pouvez sauvegarder vos albums. La synchronisation est limitée aux dossiers accessibles au système et autorisés par vos soins. Le système limite l’exécution en arrière-plan.

### Téléchargements à distance

- Dans les téléchargements à distance du téléphone, ajoutez le lien.
- Choisissez la destination et envoyez la tâche. Quand le NAS l’accepte, vous pouvez fermer l’application. Gardez l’hôte en ligne.
- Suivez la progression, suspendez ou reprenez le transfert puis ouvrez le fichier à destination.

<details>
<summary><strong>Téléchargements à distance</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Téléchargements à distance" width="60%"></a></p>

</details>

### Caméras

Du direct à la relecture.

- Ajoutez une caméra compatible accessible depuis l’hôte. Vérifiez le flux, par exemple RTSP.
- Choisissez le dossier et les horaires. Laissez la caméra et l’hôte en ligne.
- Sur le téléphone, sélectionnez la caméra, la date et l’heure. L’espace libre et le débit influent sur la durée de conservation.
- Gardez les vidéos de l’entrée dans un album dédié, à part des autres photos.

<details>
<summary><strong>Caméras</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Caméras" width="60%"></a></p>

</details>

### Connexion et comptes

- Copiez le lien de connexion sur l'ordinateur ou obtenez-le de quelqu'un de confiance. Choisissez Coller sur l'écran de connexion du téléphone et vérifiez l'appareil affiché.
- Connectez-vous avec votre compte pour ce NAS. Si l'identité de l'appareil ne correspond pas, arrêtez-vous et vérifiez auprès du propriétaire. Ne saisissez pas votre mot de passe sur un appareil inconnu.

<a name="remote"></a>

## Comment y accéder en déplacement ?

L’hôte prend en charge les téléchargements. Pour consulter vos fichiers en déplacement, une connexion à votre NAS à domicile est aussi nécessaire.

- **Application officielle** Si vous utilisez déjà Tailscale, vérifiez que le téléphone peut joindre le NAS sur votre réseau Tailscale, puis saisissez son adresse dans l’application. Pour une liaison directe, activez le P2P sur l’ordinateur et connectez-vous une première fois en Wi-Fi chez vous. À distance, les deux réseaux doivent pouvoir communiquer en IPv6. Gardez l’ordinateur connecté et désactivez la mise en veille.
- ngrok est un relais tiers facultatif avec un compte distinct. Consultez ses règles de confidentialité, ses quotas de données et ses tarifs.

<a name="privacy"></a>

## Sécurité et confidentialité

- Après la configuration, même sans Internet ou si le site FlashNAS est indisponible, vous pouvez sauvegarder et ouvrir vos fichiers si les appareils communiquent sur le réseau local.
- Avant de libérer de la place, ouvrez l’original sur l’ordinateur. La sauvegarde laisse les photos sur le téléphone. Gardez aussi une copie indépendante des fichiers précieux.
- Vous pouvez aussi exporter les journaux, les examiner sur place et retirer les données privées avant de choisir de les joindre à un e-mail au support. L’export seul n’envoie rien.

[Confidentialité](https://flashnas.tech/fr/privacy/) · [Conditions](https://flashnas.tech/fr/terms/)

<a name="install"></a>

## Installation et mises à jour

Utilisez Windows x64 ou un Mac avec puce Apple. La configuration initiale demande Internet. Gardez l’ordinateur éveillé, le service actif et le disque branché.

**[Téléchargements officiels](https://github.com/flashnas-tech/flashnas-releases)** Dans les dernières notes de version, choisissez le programme d’installation ou le lien vers la boutique ou TestFlight pour votre appareil.

- **Application mobile** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **Serveur NAS** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Vérification des mises à jour

Recompilez la version communautaire pour la mettre à jour. Contactez-nous sur le site si besoin.

- **Serveur NAS** Ouvrez l'option "Plus → Mises à jour" sur l'ordinateur. Attendez que la vérification soit terminée. La page listera la version installée et les versions mises à jour disponibles. Si une mise à jour est nécessaire, attendez d'abord que les tâches de téléchargement ou de sauvegarde en cours sur le téléphone soient terminées, puis cliquez sur "Mettre à jour et redémarrer". La page affichera les progrès du téléchargement et de l'installation.
- **Application officielle · Android APK** Ouvrir "Moi → Paramètres → À propos" sur le téléphone, puis cliquer sur "Vérifier les mises à jour". Après avoir détecté une nouvelle version, consulter la version et les informations de mise à jour, puis cliquer sur "Télécharger la mise à jour". Attendre la fin du téléchargement.
- Si la vérification échoue, arrêtez l’installation. Pour une version installée depuis une boutique ou TestFlight, utilisez le même canal pour les mises à jour.

<a name="cost"></a>

### Serveur NAS · Essai de 30 jours · Achat unique

- L’essai démarre dès que le dossier personnel du premier administrateur est prêt. Le NAS enregistre les dates localement. La durée actuelle est de 30 jours. Vérifiez l’échéance sur le NAS. Aucun débit automatique.
- Chaque licence perpétuelle couvre la version compatible achetée sur un seul NAS à la fois.
- À la fin de l’essai, sans licence valide, les écritures sont limitées. Vous pouvez toujours lire et exporter les fichiers existants selon vos droits et importer un certificat valide.

[Tarif](https://flashnas.tech/fr/pricing/) · [Conditions](https://flashnas.tech/fr/terms/)

<a name="why"></a>

## Pourquoi avoir créé FlashNAS ?

Nous avons créé FlashNAS pour utiliser l’ordinateur et les disques que nous avions à la maison.

Sur nos disques, il restait de la place pour les documents, les photos et les vidéos.

Installez l’application et choisissez un dossier. Continuez à utiliser votre ordinateur sans formater le disque, changer de système ni configurer de conteneur.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Voir le film" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Voir le film</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/fr/#walkthrough">Guides illustrés · 6</a></p>

<a name="compare"></a>

## Où conserver vos fichiers en famille ?

|  | NAS dédié | Stockage cloud | FlashNAS |
| --- | --- | --- | --- |
| Matériel | Boîtier et disques dédiés | Espace fourni par le prestataire | Votre ordinateur et votre disque |
| Installation | Configurer l’appareil | Se connecter au service | Installer l’application et choisir un dossier |
| Emplacement | Disques du NAS | Serveurs du prestataire | Dossier sur votre disque |
| Frais courants | Électricité, disques et options | Selon la formule | Électricité et disques, sans abonnement FlashNAS |

FlashNAS est conçu pour le stockage au quotidien. Gardez vos outils habituels pour gérer les machines virtuelles, les conteneurs et le RAID.

<a name="community"></a>

## Communauté et retours

**Application officielle** Sur votre téléphone, ouvrez « Moi → Nous contacter ». Précisez quand le problème est survenu, ce que vous avez fait et le message affiché, par exemple à quelle photo la sauvegarde s’est arrêtée.

**Édition communautaire** [Assistance](https://flashnas.tech/fr/support/)

Ne publiez ni codes de connexion, ni journaux bruts, ni photos personnelles. Signalez les problèmes de sécurité en privé sur le site.

[Signaler un problème de sécurité](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/fr/support/">Assistance</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Partenariats et composants tiers

Multimédia (FFmpeg) · Synchronisation (Syncthing) · Téléchargements (Gopeed) · Caméras (go2rtc)

[Assistance](https://flashnas.tech/fr/support/) · [Logiciels libres](https://flashnas.tech/fr/licenses/) · [Composants tiers](../../THIRD-PARTY.md)

<a name="development"></a>

## Compiler le client communautaire

La version communautaire se connecte à votre NAS sur le réseau local. Son identifiant d’application est `tech.flashnas.community`.

Compilez sur un Mac avec puce Apple avant d’ouvrir le projet. Sélectionnez Xcode complet et autorisez Go à choisir sa chaîne d’outils. La première compilation télécharge les dépendances aux versions fixées.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

Pour une seule plateforme, remplacez `both` par `android` ou `ios`.

### Résultats de compilation

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Exécution et tests

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

Dans Xcode, sélectionnez votre équipe, un identifiant de paquet disponible et un appareil. Utilisez votre certificat de développement.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Mini-applications intégrées**

```sh
yarn --cwd miniapps test
```

Pour modifier les fichiers de l’édition communautaire, éditez les originaux `.in` dans `community/source/`, puis lancez `python3.12 community/setup.py`.

Ouvrez l’IDE après la première compilation.

<a name="map"></a>

## Plan du dépôt

### Suivre la sauvegarde d’une photo

1. **Choisir les albums** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Planifier et exécuter la sauvegarde** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Accéder à la photothèque** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Rôle des dossiers

- **Interfaces natives** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Logique partagée** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API de plateforme** [`platform-sdk/`](../../platform-sdk/)
- **Mini-applications intégrées** [`miniapps/README.md`](../../miniapps/README.md) Connexion et accès · Téléchargements · Caméras · Gestion · Partage réseau · Espace de synchronisation
- **Scripts et fichiers de compilation** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Versions des dépendances** [`native/locks/`](../../native/locks/)

### Documentation

[Conception](../../docs/design.md) · [Tests de recette](../../docs/acceptance.md) · [Contribuer](../../CONTRIBUTING.md) · [Accord de contribution](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/fr/">Site web</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/fr/">Configurer le NAS</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/fr/">Guide mobile</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/fr/support/">Assistance</a></p>

### Dépannage

- **Compilation rapide** Vérifiez les versions des outils et les chemins du SDK. Conservez vos modifications locales des fichiers générés.
- **Connexion et comptes** Vous pouvez également saisir l'adresse complète affichée par le NAS, y compris le protocole et le port. Le nom vous aide à reconnaître l'appareil, mais ne peut pas remplacer l'adresse.
- **Sauvegarde photo** Sélectionner selon vos besoins "Uniquement Wi-Fi" et "Uniquement charge". Activer "Uniquement Wi-Fi" nécessite une connexion Wi-Fi pour le transfert ; "Uniquement charge" limite uniquement la sauvegarde automatique.
- **Mises à jour du logiciel** Si aucune mise à jour n'est disponible, aucune action n'est nécessaire. Si la mise à jour échoue, vérifiez Diagnostics et exportez les journaux si nécessaire. Vous n'avez pas besoin de réinitialiser le NAS.

<a name="license"></a>

## License · Licence

**Code FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Vous pouvez utiliser, modifier et distribuer le code propre à FlashNAS Mobile, y compris à des fins commerciales. En cas de distribution, fournissez le code source correspondant selon la licence. Si votre version modifiée permet des interactions par réseau, proposez clairement à tous les utilisateurs qui interagissent avec elle à distance un accès gratuit au code source correspondant.

**[Licence commerciale](../../COMMERCIAL.md)** L’AGPL autorise l’usage commercial. Contactez-nous si votre intégration propriétaire, préinstallation ou distribution OEM nécessite d’autres conditions.

**[Politique de marque](../../TRADEMARK.md)** La politique de marque régit l’utilisation du nom et du logo de FlashNAS. Les composants tiers conservent leur licence.

[Licence du code source](../../LICENSE) · [Composants tiers](../../THIRD-PARTY.md) · [Contribuer](../../CONTRIBUTING.md) · [Accord de contribution](../../CLA.md) · [Signaler un problème de sécurité](../../SECURITY.md)
