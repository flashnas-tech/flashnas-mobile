# FlashNAS Mobile

O FlashNAS transforma o computador da sua casa em um NAS. Escolha os álbuns no iPhone ou no celular Android para fazer backup das fotos e dos vídeos em uma pasta de sua escolha no computador. Você pode abrir os arquivos originais diretamente no gerenciador de arquivos.

<a name="install"></a>

**[Baixar](https://flashnas.tech/pt-BR/download/)** · [Site oficial](https://flashnas.tech/pt-BR/) · [▶ Assista à apresentação do FlashNAS](https://flashnas.tech/pt-BR/#overview) · [Tutoriais em vídeo](https://flashnas.tech/pt-BR/tutorials/)

<p align="center"><a href="https://flashnas.tech/pt-BR/#overview"><img src="https://flashnas.tech/media/overview-brand.webp" width="400" alt="FlashNAS — Small on purpose. Fast by design."></a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <strong>Português (Brasil)</strong> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

[Mapa do repositório](#map) · [Compilar o FlashNAS a partir do código-fonte](#development) · [License · Licença](#license)

<a name="map"></a>

## Mapa do repositório

Os aplicativos móveis compartilham a lógica de backup por meio do Kotlin Multiplatform. Os aplicativos para Android e iOS usam as interfaces nativas e as APIs de sistema de cada plataforma para acessar as fotos. O software do computador anfitrião tem uma licença separada. Seu código-fonte não está incluído neste repositório.

```mermaid
flowchart LR
  A[Android] --> C[DefaultBackupCoordinator]
  B[iOS] --> C
  C --> D[AppendOnlyBackup]
  D --> E[DefaultTaskCenter]
```

### O caminho de uma foto no backup

1. **Escolher álbuns** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../client/source/iosApp/MobileClientTestHost/ProductAppView.swift#L6836)
2. **Acessar a fototeca** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)
3. **Planejar e executar o backup** [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt) → [`AppendOnlyBackup`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/AppendOnlyBackup.kt) → [`DefaultTaskCenter`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/task/DefaultTaskCenter.kt)

### Organização das pastas

- **Interfaces nativas** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Lógica compartilhada** [`shared/`](../../shared/) · Kotlin Multiplatform
- **APIs da plataforma** [`platform-sdk/`](../../platform-sdk/)
- **Miniaplicativos incluídos** [`miniapps/README.md`](../../miniapps/README.md) Conexão e acesso · Downloads · Câmeras · Gerenciamento · Compartilhamento de rede · Espaço de sincronização
- **Scripts e arquivos de compilação** [`tools/build_client.py`](../../tools/build_client.py) · [`client/source/`](../../client/source/)
- **Versões das dependências** [`native/locks/`](../../native/locks/)

### Documentação

[Design](../../docs/design.md) · [Testes de aceitação](../../docs/acceptance.md) · [Como contribuir](../../CONTRIBUTING.md) · [Acordo de contribuição](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/client.yml)

<a name="development"></a>

## Compilar o FlashNAS a partir do código-fonte

[Compilar o FlashNAS a partir do código-fonte](../../client/README.md) · [Android 5.0.4](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.4/client/README.md) · [Android 5.0.1](https://github.com/flashnas-tech/flashnas-mobile/blob/android-v5.0.1/android-release/README.md)

Android e iOS compartilham o código do cliente e o identificador `tech.flashnas.client`. A CI oficial seleciona uma autorização já registrada na nuvem e inclui os dados correspondentes à versão de destino. Os serviços protegidos exigem a autorização correspondente. É possível compilar o cliente completo localmente.

Compile em um Mac com chip da Apple antes de abrir o projeto. Selecione o Xcode completo e permita que o Go escolha as ferramentas. A primeira compilação baixa as dependências nas versões fixadas.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 tools/build_client.py both
```

Para uma plataforma, troque `both` por `android` ou `ios`.

### Arquivos gerados

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Execução e testes

**Android 8.0+ · ARM64**

```sh
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.client/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open -n -a Xcode --env FLASH_IOS_LOCAL_NATIVE_LOCK=1 iosApp/MobileClientTestHost.xcodeproj
```

Para instalar o app em um dispositivo, selecione no Xcode uma equipe e um perfil de provisionamento compatíveis com esse identificador.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Miniaplicativos incluídos**

```sh
yarn --cwd miniapps test
```

Edite os originais em `client/source/` e execute `python3.12 tools/prepare_client.py` para criar os arquivos ausentes. O script para se algum arquivo local for diferente.

Abra o IDE após a primeira compilação.

<a name="license"></a>

## License · Licença

**Código do FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Você pode usar, modificar e distribuir o código próprio do FlashNAS Mobile, inclusive para fins comerciais. Ao distribuir, forneça o código-fonte correspondente conforme a licença. Se a versão modificada permitir interação em rede, ofereça em destaque acesso gratuito ao código-fonte correspondente a todos os usuários que interajam com ela remotamente.

**[Licença comercial](../../COMMERCIAL.md)** A AGPL permite o uso comercial. Fale conosco se precisar de outras condições para integração em produtos de código fechado, pré-instalação ou distribuição OEM.

**[Política da marca](../../TRADEMARK.md)** O uso do nome e do logotipo do FlashNAS segue a política de marca. Componentes de terceiros têm licenças próprias.

[Licença do código-fonte](../../LICENSE) · [Componentes de terceiros](../../THIRD-PARTY.md) · [Como contribuir](../../CONTRIBUTING.md) · [Acordo de contribuição](../../CLA.md) · [Relatar problema de segurança](../../SECURITY.md)
