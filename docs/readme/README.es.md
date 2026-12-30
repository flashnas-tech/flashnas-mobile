# FlashNAS Mobile

FlashNAS convierte el ordenador de casa en un NAS. Elige álbumes en tu iPhone o teléfono Android para guardar una copia de sus fotos y vídeos en la carpeta que prefieras de tu ordenador. Puedes abrir los originales directamente desde el gestor de archivos.

<a name="install"></a>

**[Descargar](https://flashnas.tech/es/download/)** · [Sitio web oficial](https://flashnas.tech/es/) · [▶ Ver la presentación de FlashNAS](https://flashnas.tech/es/#overview) · [Videotutoriales](https://flashnas.tech/es/tutorials/)

<p align="center"><a href="https://flashnas.tech/es/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <strong>Español</strong> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Mapa del repositorio](#map) · [Compilar FlashNAS desde el código fuente](#development) · [License · Licencia](#license)

<a name="map"></a>

## Mapa del repositorio

Las aplicaciones móviles comparten la lógica de las copias de seguridad mediante Kotlin Multiplatform. Las aplicaciones para Android e iOS acceden a las fotos con las interfaces nativas y las API del sistema de cada plataforma. El software del equipo anfitrión tiene una licencia independiente. Su código fuente no se incluye en este repositorio.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### El recorrido de una foto en la copia de seguridad

1. **Elegir álbumes** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Acceder a la fototeca** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Planificar y ejecutar la copia** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Directorios

- **Interfaces nativas** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Lógica compartida** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API de plataforma** [`platform-sdk/`](../../platform-sdk/)
- **Miniaplicaciones incluidas** [`miniapps/README.md`](../../miniapps/README.md) Conexión y acceso · Descargas · Cámaras · Administración · Recursos compartidos · Espacio de sincronización
- **Scripts y archivos de compilación** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versiones de dependencias** [`native/locks/`](../../native/locks/)

### Documentación

[Diseño](../../docs/design.md) · [Pruebas de aceptación](../../docs/acceptance.md) · [Cómo contribuir](../../CONTRIBUTING.md) · [Acuerdo de colaboración](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Compilar FlashNAS desde el código fuente

[Compilar FlashNAS desde el código fuente](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android e iOS comparten el código del cliente y el identificador `tech.flashnas.client`. La CI oficial selecciona una autorización ya registrada en la nube e incorpora los datos correspondientes a la versión de destino. Los servicios protegidos requieren la autorización correspondiente. Puedes compilar el cliente completo en tu equipo.

Compila primero en un Mac con chip de Apple antes de abrir el proyecto. Selecciona Xcode completo y permite que Go elija sus herramientas. La primera compilación descarga las versiones fijadas de las dependencias.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

Para una sola plataforma, sustituye `both` por `android` o `ios`.

### Resultados de la compilación

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Ejecución y pruebas

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Para instalar la app en un dispositivo, elige en Xcode un equipo y un perfil de aprovisionamiento compatibles con este identificador.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Miniaplicaciones incluidas**

```sh
yarn --cwd miniapps test
```

Edita los originales en `client/source/` y ejecuta `python3.12 tools/prepare_client.py` para crear los archivos que falten. El proceso se detiene si algún archivo local es distinto.

Abre el IDE tras la primera compilación.

<a name="license"></a>

## License · Licencia

**Código de FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Puedes usar, modificar y distribuir el código propio de FlashNAS Mobile, incluso con fines comerciales. Al distribuirlo, facilita el código fuente correspondiente según la licencia. Si tu versión modificada admite interacción por red, ofrece de forma destacada a todos los usuarios que interactúen con ella a distancia acceso gratuito a su código fuente correspondiente.

**[Licencia comercial](../../COMMERCIAL.md)** La AGPL permite el uso comercial. Contáctanos si necesitas otras condiciones para integraciones de código cerrado, preinstalaciones o distribución OEM.

**[Política de marca](../../TRADEMARK.md)** El nombre y el logotipo de FlashNAS se rigen por la política de marca. Los componentes externos conservan sus licencias.

[Licencia del código fuente](../../LICENSE) · [Componentes de terceros](../../THIRD-PARTY.md) · [Cómo contribuir](../../CONTRIBUTING.md) · [Acuerdo de colaboración](../../CLA.md) · [Informar de un problema de seguridad](../../SECURITY.md)
