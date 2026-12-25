<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

FlashNAS es un programa para montar un NAS en casa. Instálalo en tu ordenador y elige una carpeta del disco. Toda la familia podrá guardar fotos y vídeos desde el iPhone o un móvil Android por la red wifi de casa, sin comprar un NAS ni crear una cuenta en la nube.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Descargas</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/es/#walkthrough">Guías ilustradas</a> &nbsp;·&nbsp; <a href="#development">Compilación rápida</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/es/">Sitio web</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Componentes de terceros</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <strong>Español</strong> · <a href="README.it.md">Italiano</a> · <a href="README.pt-BR.md">Português (Brasil)</a> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **Código de la edición comunitaria**
>
> Este repositorio solo contiene el código de los clientes comunitarios de Android e iOS. El programa anfitrión del NAS se instala aparte. Para conectarte a tu NAS necesitas una cuenta local y los permisos correspondientes. [AGPL-3.0-only](../../LICENSE) · [Licencia comercial](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">La primera foto en el disco</a> · <a href="#features">Funciones</a> · <a href="#install">Instalación y actualizaciones</a> · <a href="#map">Mapa del repositorio</a> · <a href="#community">Comunidad y comentarios</a></p>

<a name="first-photo"></a>

## ¿Dónde se guarda la primera foto?

1. **Instala en el ordenador** En Windows elige x64. En un Mac con chip de Apple abre el DMG y arrastra la aplicación a Aplicaciones. Para empezar de cero elige una carpeta de sistema vacía y espera a que arranque el servicio. El destino de las fotos se elige después en el móvil.
2. **Escanea el código correcto** Si aún no tienes la aplicación, elige «QR de descarga» en el Mac y usa la cámara del móvil. Tras instalarla, conecta ambos equipos a la misma red. Elige «Código de conexión» en el Mac y escanea ese código con «Escanear código QR» en FlashNAS APP. Crea la primera cuenta de administrador y su carpeta personal o inicia sesión.
3. **Copia un álbum** En «Yo → Copia de seguridad de álbumes», permite el acceso, elige los álbumes y el destino y pulsa «Realizar copia de seguridad ahora». Después abre el original en Finder o en el Explorador de archivos.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="IMG_0428.jpg con sus datos en Finder." width="100%"></a></p>

> **¿Qué pasa si borro una foto del iPhone?**
>
> Si ya terminó la copia, borrar la foto del álbum del iPhone no elimina la del NAS. Búscala en la carpeta de destino.

[Ver dónde se guardan](https://flashnas.tech/es/#get-photo) · [Configurar el NAS](https://flashnas.tech/help/server-desktop/es/) · [Guía del móvil](https://flashnas.tech/help/mobile-client/es/)

<a name="features"></a>

## Funciones

### Copia de fotos

- **¿Y la próxima foto?** Activa «Copia de seguridad automática». Las nuevas fotos se transfieren cuando el móvil permite ejecutar la aplicación y se cumplen las condiciones de wifi o carga. El ordenador apagado o en reposo no puede recibirlas.
- En la página ver los completados y el total, o hacer clic en "Registro de copias de seguridad" en la esquina superior derecha para ver las tareas específicas. Para pausar, hacer clic en "Pausar"; después, hacer clic en "Reanudar".
- Convierte la carpeta «Verano pasado» en un álbum sin mover los originales. Al copiar «Favoritos de la familia» del móvil, también verás juntas esas fotos.
- **¿Qué ocurre con las fotos en movimiento?** FlashNAS reconoce Live Photos y fotos en movimiento de Android en formatos compatibles. Puedes guardar una foto Android compatible como Live Photo en el iPhone. Depende del modelo y de la aplicación de cámara. Las fotos en movimiento combinan una foto y un vídeo corto. Los GIF animados tienen otro formato.

<details>
<summary><strong>Ubicación de las fotos · Condición de la copia</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Destino · Interfaz en inglés" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Álbumes y wifi · Interfaz en chino" width="44%"></a></p>

Destino · Interfaz en inglés · Álbumes y wifi · Interfaz en chino

</details>

### Archivos compartidos y transferencias

- Cada persona entra con su cuenta NAS y guarda las copias en su carpeta personal. Pon las fotos que elijas en una carpeta compartida y decide quién puede abrirla.
- Abre la carpeta de destino y elige el archivo mediante «Archivos → Añadir → Subir archivo». Consulta el historial de transferencias y abre el archivo en su destino.
- Descargar al teléfono: mantenga presionado un archivo en la lista de archivos para entrar al estado de selección, marque los archivos necesarios y haga clic en 'Descargar'. Después de completar la descarga en Android, podrá encontrarla en la sección 'Descargar' de la aplicación de gestión de archivos del teléfono; cuando el sistema solicite elegir una ubicación de guardado, siga las instrucciones.
- Haga clic en el icono de transferencia en la parte superior de la página de archivos, o abra 'Yo → Registros de tareas' para ver el progreso y el resultado de cada archivo. Las tareas puestas en pausa pueden continuar, y las tareas fallidas pueden reintentarse.

<details>
<summary><strong>Archivos por SMB · WebDAV</strong></summary>

1. En los ajustes de recursos compartidos, comprueba que SMB esté activo. Anota la dirección del equipo y el nombre del recurso.
2. En Finder pulsa ⌘K y escribe la dirección SMB. En Windows escribe la ruta en la barra de direcciones del Explorador.
3. Entra con tu cuenta del NAS. Cada persona accede según sus permisos.

Abra "Más → Compartir red" en la App móvil, busque WebDAV y copie la dirección completa. Primero, conecte el teléfono, la computadora que accede a los archivos y el NAS a la misma red doméstica.

</details>

### Búsqueda de texto

FlashNAS indexa los documentos compatibles en tu ordenador. Busca «last ferry» en el ejemplo en inglés para encontrar el fragmento del itinerario.

La búsqueda en las páginas de archivos y álbumes se utiliza para encontrar contenido de NAS; la búsqueda en "Más" se utiliza para encontrar funciones. Si no se encuentra nada, acorte primero los términos clave e intente de nuevo, por ejemplo, busque solo "Viaje" sin introducir el nombre completo del archivo.

### Sincronizar carpetas

- Cuando te lo pida FlashNAS, deja que descargue e instale el componente de sincronización. Espera a que esté listo.
- **Elige una carpeta compatible de Android y otra del NAS. Con ambos conectados, los cambios y borrados se aplican en los dos sentidos.**
- En el iPhone puedes hacer copias de tus álbumes. La sincronización se limita a las carpetas que el sistema admita y que hayas autorizado. El sistema controla la actividad en segundo plano.

### Descargas remotas

- Añade un enlace en las descargas remotas del móvil.
- Elige el destino y envía la tarea. Al aceptarla el NAS, puedes cerrar la aplicación. Mantén el ordenador conectado.
- Consulta el progreso, pausa o reanuda la descarga y abre el archivo en su carpeta al terminar.

<details>
<summary><strong>Descargas remotas</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Descargas remotas" width="60%"></a></p>

</details>

### Cámaras

Del directo a la grabación.

- Añade una cámara compatible al alcance del equipo. Comprueba la transmisión, por ejemplo por RTSP.
- Elige la carpeta y el horario. Mantén el equipo y la cámara conectados.
- En el móvil, elige cámara, fecha y hora. El espacio disponible y la tasa de bits influyen en cuánto se conserva.
- Deja las grabaciones de la entrada en su propio álbum, fuera de la vista de todas las fotos.

<details>
<summary><strong>Cámaras</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Cámaras" width="60%"></a></p>

</details>

### Conexión y cuentas

- Copia el enlace de conexión en el ordenador o consíguelo de alguien de confianza. Elige Pegar en la pantalla de conexión del teléfono y verifica el dispositivo mostrado.
- Inicie sesión con su cuenta para ese NAS. Si la identidad del dispositivo no coincide, deténgase y verifíquelo con el propietario. No introduzca su contraseña en un dispositivo desconocido.

<a name="remote"></a>

## ¿Cómo accedo desde fuera de casa?

El equipo anfitrión se encarga de las descargas. Para abrir archivos fuera de casa también necesitas una conexión a tu NAS.

- **Aplicación oficial** Si ya usas Tailscale, comprueba que el móvil llega al NAS a través de tu red Tailscale y conéctate a su dirección desde la aplicación. Para la conexión directa, activa P2P en el ordenador e inicia sesión una vez en la red wifi de casa. Fuera de casa, las dos redes deben poder comunicarse por IPv6. Mantén el ordenador conectado y sin suspender.
- ngrok es un servicio de retransmisión opcional de terceros con cuenta propia. Consulta su política de privacidad, los límites de datos y los precios.

<a name="privacy"></a>

## Seguridad y privacidad

- Una vez configurado, puedes hacer copias y abrir archivos aunque fallen Internet o la web de FlashNAS, siempre que los dispositivos se comuniquen por la red local.
- Antes de liberar espacio abre el original en el ordenador. La copia no elimina fotos del móvil. Guarda otra copia independiente de lo importante.
- También puede exportar los registros, revisarlos en el dispositivo y quitar datos privados antes de decidir si los adjunta a un correo al soporte. La exportación por sí sola no envía nada.

[Privacidad](https://flashnas.tech/es/privacy/) · [Condiciones](https://flashnas.tech/es/terms/)

<a name="install"></a>

## Instalación y actualizaciones

Usa Windows x64 o un Mac con chip de Apple. La configuración inicial requiere Internet. Mantén el ordenador activo, el servicio en marcha y el disco conectado.

**[Descargas oficiales](https://github.com/flashnas-tech/flashnas-releases)** En las notas de la última versión, elige el instalador o el enlace a la tienda o a TestFlight para tu dispositivo.

- **Aplicación móvil** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **Servidor NAS** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Verificar actualizaciones

Para actualizar la edición comunitaria, vuelve a compilarla. Hay ayuda en la web.

- **Servidor NAS** Abra en el ordenador 'Más → Actualizaciones' y espere a que termine la comprobación. La página mostrará la versión instalada y las versiones actualizables. Cuando sea necesario actualizar, espere primero a que se hayan completado las tareas de subida o copia de seguridad en el móvil, y luego pulse 'Actualizar y reiniciar'. La página mostrará el progreso de la descarga e instalación.
- **Aplicación oficial · Android APK** Abra en el teléfono "Yo → Configuración → Sobre" y haga clic en "Buscar actualizaciones". Una vez que se detecte una nueva versión, revise la versión y las notas de actualización, y haga clic en "Descargar actualización". Espera a que la descarga se complete.
- Si falla la verificación, detén la instalación. Si usaste una tienda o TestFlight, actualiza desde el mismo canal.

<a name="cost"></a>

### Servidor NAS · 30 días de prueba · Pago único

- La prueba empieza automáticamente cuando la carpeta personal del primer administrador está lista. El NAS guarda las fechas localmente. Actualmente dura 30 días. Consulta el vencimiento en el NAS. No hay cobro automático.
- Cada licencia perpetua cubre la versión compatible adquirida en un solo NAS a la vez.
- Cuando termine la prueba, sin licencia válida se limitará la escritura. Podrá seguir leyendo y exportando archivos existentes según sus permisos e importar un certificado válido.

[Precio](https://flashnas.tech/es/pricing/) · [Condiciones](https://flashnas.tech/es/terms/)

<a name="why"></a>

## Por qué creamos FlashNAS

Creamos FlashNAS para aprovechar el ordenador y los discos que ya teníamos en casa.

En nuestros discos todavía cabían los documentos, las fotos y las grabaciones.

Instala la aplicación y elige una carpeta. Sigue usando el ordenador sin formatear el disco, cambiar el sistema ni configurar contenedores.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Ver el vídeo" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Ver el vídeo</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/es/#walkthrough">Guías ilustradas · 6</a></p>

<a name="compare"></a>

## ¿Dónde guardar los archivos familiares?

|  | NAS dedicado | Disco en la nube | FlashNAS |
| --- | --- | --- | --- |
| Equipo | Caja y discos aparte | Espacio del proveedor | Tu ordenador y tu disco |
| Configuración | Configurar el equipo | Entrar en el servicio | Instalar la aplicación y elegir una carpeta |
| Ubicación | Discos del NAS | Servidores del proveedor | Carpeta de tu disco |
| Gastos habituales | Electricidad, discos y extras | Según el plan | Electricidad y discos, sin suscripción a FlashNAS |

FlashNAS se centra en el almacenamiento cotidiano. Para administrar máquinas virtuales, contenedores y RAID, sigue usando tus herramientas habituales.

<a name="community"></a>

## Comunidad y comentarios

**Aplicación oficial** En el teléfono, abra «Yo → Contáctanos». Indique cuándo ocurrió, qué hizo y qué mensaje apareció. Por ejemplo, indique en qué foto se detuvo la copia de seguridad.

**Edición comunitaria** [Ayuda](https://flashnas.tech/es/support/)

No publiques códigos de conexión, registros sin filtrar ni fotos personales. Informa en privado de los problemas de seguridad desde la web.

[Informar de un problema de seguridad](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/es/support/">Ayuda</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Colaboraciones y componentes de terceros

Multimedia (FFmpeg) · Sincronización (Syncthing) · Descargas (Gopeed) · Cámaras (go2rtc)

[Ayuda](https://flashnas.tech/es/support/) · [Código abierto](https://flashnas.tech/es/licenses/) · [Componentes de terceros](../../THIRD-PARTY.md)

<a name="development"></a>

## Compilar el cliente comunitario

La versión comunitaria se conecta a tu NAS por la red local. Su identificador de aplicación es `tech.flashnas.community`.

Compila primero en un Mac con chip de Apple antes de abrir el proyecto. Selecciona Xcode completo y permite que Go elija sus herramientas. La primera compilación descarga las versiones fijadas de las dependencias.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

Para una sola plataforma, sustituye `both` por `android` o `ios`.

### Resultados de la compilación

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Ejecución y pruebas

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

En Xcode, elige tu equipo, un identificador de paquete disponible y un dispositivo. Usa tu certificado de desarrollo.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Miniaplicaciones incluidas**

```sh
yarn --cwd miniapps test
```

Para modificar la edición comunitaria, edita los originales `.in` en `community/source/` y ejecuta `python3.12 community/setup.py`.

Abre el IDE tras la primera compilación.

<a name="map"></a>

## Mapa del repositorio

### El recorrido de una foto en la copia de seguridad

1. **Elegir álbumes** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Planificar y ejecutar la copia** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Acceder a la fototeca** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Directorios

- **Interfaces nativas** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Lógica compartida** [`shared/`](../../shared/) · Kotlin Multiplatform
- **API de plataforma** [`platform-sdk/`](../../platform-sdk/)
- **Miniaplicaciones incluidas** [`miniapps/README.md`](../../miniapps/README.md) Conexión y acceso · Descargas · Cámaras · Administración · Recursos compartidos · Espacio de sincronización
- **Scripts y archivos de compilación** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Versiones de dependencias** [`native/locks/`](../../native/locks/)

### Documentación

[Diseño](../../docs/design.md) · [Pruebas de aceptación](../../docs/acceptance.md) · [Cómo contribuir](../../CONTRIBUTING.md) · [Acuerdo de colaboración](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/es/">Sitio web</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/es/">Configurar el NAS</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/es/">Guía del móvil</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/es/support/">Ayuda</a></p>

### Solución de problemas

- **Compilación rápida** Comprueba las versiones de las herramientas y las rutas del SDK. Guarda los cambios locales de los archivos generados.
- **Conexión y cuentas** Alternativamente, introduzca la dirección completa que muestra el NAS, incluido el protocolo y el puerto. El nombre le ayuda a reconocer el dispositivo y no puede sustituir a la dirección.
- **Copia de fotos** Según sea necesario, seleccionar "Solo Wi-Fi" y "Solo carga". Activar "Solo Wi-Fi" requiere estar conectado a Wi-Fi para la transferencia; "Solo carga" solo limita la copia de seguridad automática.
- **Actualizaciones de software** Si no hay ninguna actualización disponible, no es necesaria ninguna acción. Si la actualización falla, compruebe Diagnóstico y exporte los registros si es necesario. No necesita inicializar el NAS de nuevo.

<a name="license"></a>

## License · Licencia

**Código de FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Puedes usar, modificar y distribuir el código propio de FlashNAS Mobile, incluso con fines comerciales. Al distribuirlo, facilita el código fuente correspondiente según la licencia. Si tu versión modificada admite interacción por red, ofrece de forma destacada a todos los usuarios que interactúen con ella a distancia acceso gratuito a su código fuente correspondiente.

**[Licencia comercial](../../COMMERCIAL.md)** La AGPL permite el uso comercial. Contáctanos si necesitas otras condiciones para integraciones de código cerrado, preinstalaciones o distribución OEM.

**[Política de marca](../../TRADEMARK.md)** El nombre y el logotipo de FlashNAS se rigen por la política de marca. Los componentes externos conservan sus licencias.

[Licencia del código fuente](../../LICENSE) · [Componentes de terceros](../../THIRD-PARTY.md) · [Cómo contribuir](../../CONTRIBUTING.md) · [Acuerdo de colaboración](../../CLA.md) · [Informar de un problema de seguridad](../../SECURITY.md)
