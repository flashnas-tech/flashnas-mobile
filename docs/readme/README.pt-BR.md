<p align="center"><a href="https://flashnas.tech/media/product/banner.png"><img src="https://flashnas.tech/media/product/banner.png" alt="FlashNAS — Small on purpose. Fast by design." width="100%"></a></p>

<h1 align="center">FlashNAS Mobile · Android / iOS</h1>

O FlashNAS é um software de NAS doméstico. Instale-o no computador e escolha uma pasta no disco. Assim, toda a família pode fazer backup de fotos e vídeos do iPhone ou Android pelo Wi-Fi de casa. Não é preciso comprar um NAS dedicado nem criar uma conta na nuvem.

<p align="center"><strong><a href="https://github.com/flashnas-tech/flashnas-releases">Downloads</a></strong> &nbsp;·&nbsp; <a href="https://flashnas.tech/pt-BR/#walkthrough">Guias ilustrados</a> &nbsp;·&nbsp; <a href="#development">Compilação rápida</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/pt-BR/">Site</a> &nbsp;·&nbsp; <a href="../../LICENSE">License · AGPLv3</a> &nbsp;·&nbsp; <a href="../../THIRD-PARTY.md">Componentes de terceiros</a></p>

<p align="center"><a href="../../README.md">English</a> · <a href="README.zh-Hans.md">简体中文</a> · <a href="README.zh-Hant.md">繁體中文</a> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a> · <a href="README.de.md">Deutsch</a> · <a href="README.fr.md">Français</a> · <a href="README.es.md">Español</a> · <a href="README.it.md">Italiano</a> · <strong>Português (Brasil)</strong> · <a href="README.nl.md">Nederlands</a> · <a href="README.pl.md">Polski</a> · <a href="README.sv.md">Svenska</a> · <a href="README.ru.md">Русский</a> · <a href="README.tr.md">Türkçe</a> · <a href="README.uk.md">Українська</a></p>

> **Código da versão comunitária**
>
> Este repositório contém apenas o código dos aplicativos comunitários para Android e iOS. Instale o software do servidor NAS separadamente. Para acessar seu NAS, você precisa de uma conta local com as devidas permissões. [AGPL-3.0-only](../../LICENSE) · [Licença comercial](../../COMMERCIAL.md)

<p align="center"><a href="#first-photo">Sua primeira foto no disco</a> · <a href="#features">Recursos</a> · <a href="#install">Instalação e atualizações</a> · <a href="#map">Mapa do repositório</a> · <a href="#community">Comunidade e sugestões</a></p>

<a name="first-photo"></a>

## Onde fica a primeira foto?

1. **Instale no computador** No Windows, escolha x64. No Mac com chip da Apple, abra o DMG e arraste o app para Aplicativos. Para um sistema novo, escolha uma pasta de sistema vazia e aguarde o serviço iniciar. O destino das fotos é escolhido depois no celular.
2. **Escaneie o código certo** Sem o app, escolha “QR de download” no Mac e use a câmera do celular. Após a instalação, conecte os dois à mesma rede. Escolha “Código de conexão” no Mac e leia esse código em “Escanear código QR” no FlashNAS APP. Crie a primeira conta de administrador e a pasta pessoal ou entre com sua conta.
3. **Faça backup de um álbum** Em “Eu → Backup de álbum”, permita o acesso às fotos, escolha álbuns e destino e toque em “Fazer cópia agora”. Depois, abra o original no Finder ou Explorador de Arquivos.

<p align="center"><a href="https://flashnas.tech/media/product/finder.webp"><img src="https://flashnas.tech/media/product/finder.webp" alt="IMG_0428.jpg e detalhes do arquivo no Finder." width="100%"></a></p>

> **E se eu apagar uma foto no iPhone?**
>
> Após o backup, apagar a foto do álbum do iPhone mantém a cópia na pasta de backup do NAS.

[Ver o destino das fotos](https://flashnas.tech/pt-BR/#get-photo) · [Configurar o NAS](https://flashnas.tech/help/server-desktop/pt-BR/) · [Guia do celular](https://flashnas.tech/help/mobile-client/pt-BR/)

<a name="features"></a>

## Recursos

### Backup de fotos

- **E a próxima foto?** Ative “Cópia automática”. As fotos são enviadas quando o celular permite a execução do app e as condições de Wi-Fi ou carga são atendidas. O computador desligado ou em repouso não recebe arquivos.
- Na página, veja concluído e total, ou clique no canto superior direito em "Registro de cópias" para ver tarefas específicas. Para pausar, clique em "Pausar", depois clique em "Retomar".
- Use a pasta “Último verão” como álbum sem mover os originais. Depois do backup, as fotos de “Favoritas da família” do celular também ficam juntas.
- **E as fotos em movimento?** O FlashNAS reconhece Live Photos e fotos em movimento de formatos Android compatíveis. Uma foto Android compatível pode ser salva como Live Photo no iPhone. O suporte varia conforme o celular e o app de câmera. As fotos em movimento combinam uma imagem estática e um vídeo curto. GIFs animados usam outro formato.

<details>
<summary><strong>Local das fotos · Condição do backup</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/ios-backup.webp"><img src="https://flashnas.tech/media/product/ios-backup.webp" alt="Destino do backup · Em inglês" width="44%"></a> &nbsp; <a href="https://flashnas.tech/media/product/android-backup.webp"><img src="https://flashnas.tech/media/product/android-backup.webp" alt="Álbuns e Wi-Fi · Em chinês" width="44%"></a></p>

Destino do backup · Em inglês · Álbuns e Wi-Fi · Em chinês

</details>

### Compartilhamento e transferência de arquivos

- Cada pessoa usa sua conta do NAS e salva as fotos na pasta pessoal. Coloque as fotos escolhidas em uma pasta compartilhada e defina quem pode abri-la.
- Abra a pasta de destino. Escolha o arquivo em “Arquivos → Adicionar → Enviar arquivo”. Confira o histórico e abra o arquivo no destino.
- Baixar para o celular: pressione e segure um arquivo na lista de arquivos para entrar no modo de seleção, marque os arquivos necessários e clique em "Baixar". Após o download no Android, você pode encontrá-lo na pasta "Baixar" do gerenciador de arquivos do celular; quando o sistema solicitar a escolha do local de salvamento, siga as instruções.
- Clique no ícone de transferência no topo da página de arquivos, ou abra "Eu → Registros de tarefa" para visualizar o progresso e o resultado de cada arquivo. Tarefas pausadas podem ser retomadas e tarefas falhadas podem ser tentadas novamente.

<details>
<summary><strong>Compartilhamento SMB · WebDAV</strong></summary>

1. No compartilhamento de rede, confira se o SMB está ativo. Anote o endereço do computador e o nome do compartilhamento.
2. No Mac, pressione ⌘K no Finder e digite o endereço SMB. No Windows, digite o caminho na barra de endereços do Explorador de Arquivos.
3. Entre com sua conta do NAS. Cada pessoa acessa os arquivos conforme suas permissões.

Abra 'Mais → Compartilhamento de rede' no aplicativo móvel, localize WebDAV e copie o endereço completo. Certifique-se primeiro que o celular, o computador que acessará os arquivos e o NAS estejam conectados à mesma rede doméstica.

</details>

### Busca no conteúdo

O FlashNAS indexa documentos compatíveis no seu computador. Pesquise “last ferry” no exemplo em inglês para ver o trecho do roteiro.

A pesquisa nas páginas de arquivos e álbuns serve para encontrar conteúdo do NAS; a pesquisa em "Mais" serve para encontrar funções. Se nada for encontrado, tente abreviar as palavras-chave primeiro, por exemplo, pesquise apenas "Viagem" em vez do nome completo do arquivo.

### Sincronização

- Quando solicitado, deixe o FlashNAS baixar e instalar o componente de sincronização. Aguarde até ficar pronto.
- **Escolha uma pasta compatível do Android e outra do NAS. Com ambos conectados, alterações e exclusões valem nos dois sentidos.**
- No iPhone, você pode fazer backup dos álbuns. A sincronização se limita às pastas permitidas pelo sistema e autorizadas por você. O sistema controla a execução em segundo plano.

### Downloads remotos

- Adicione o link nos downloads remotos do celular.
- Escolha o destino e envie. Quando o NAS aceitar a tarefa, você pode fechar o app. Mantenha o computador conectado.
- Confira o progresso, pause ou retome a tarefa e abra o arquivo pronto no destino.

<details>
<summary><strong>Downloads remotos</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/download-ui.webp"><img src="https://flashnas.tech/media/product/download-ui.webp" alt="Downloads remotos" width="60%"></a></p>

</details>

### Câmeras

Da imagem ao vivo à gravação.

- Adicione uma câmera compatível acessível ao computador e confira o vídeo, por exemplo via RTSP.
- Escolha a pasta e programe os horários. Mantenha a câmera e o computador conectados.
- No celular, selecione câmera, data e hora. O espaço livre e a taxa de bits influenciam o tempo de retenção.
- Deixe as gravações da entrada em um álbum separado, fora da lista de todas as fotos.

<details>
<summary><strong>Câmeras</strong></summary>

<p align="center"><a href="https://flashnas.tech/media/product/nvr-ui.webp"><img src="https://flashnas.tech/media/product/nvr-ui.webp" alt="Câmeras" width="60%"></a></p>

</details>

### Conexões e contas

- Copie o link de conexão no computador ou obtenha-o de alguém de confiança. Escolha Colar na tela de conexão do telefone e verifique o dispositivo exibido.
- Faça login com sua conta para esse NAS. Se a identidade do dispositivo não corresponder, pare e verifique com o proprietário. Não insira sua senha em um dispositivo desconhecido.

<a name="remote"></a>

## Como acessar fora de casa?

O servidor assume o download. Para abrir os arquivos fora de casa, você também precisa de uma conexão com o seu NAS.

- **Aplicativo oficial** Se já usa o Tailscale, confira se o celular alcança o NAS na sua rede Tailscale e conecte-se ao endereço dele pelo app. Para uma conexão direta, ative o P2P no computador e entre uma vez pelo Wi-Fi de casa. Fora de casa, as duas redes precisam se comunicar por IPv6. Mantenha o computador conectado e sem entrar em suspensão.
- O ngrok é um serviço opcional de retransmissão de terceiros com conta própria. Consulte a política de privacidade, os limites de dados e os preços.

<a name="privacy"></a>

## Segurança e privacidade

- Após a configuração, mesmo sem internet ou se o site do FlashNAS sair do ar, você pode fazer backup e abrir arquivos se os aparelhos conseguirem se comunicar na rede local.
- Antes de liberar espaço, abra o original no computador. O backup mantém as fotos no celular. Guarde outra cópia do que for importante.
- Você também pode exportar os registros, revisá-los no dispositivo e remover dados privados antes de decidir se deseja anexá-los a um e-mail para o suporte. A exportação por si só não envia nada.

[Privacidade](https://flashnas.tech/pt-BR/privacy/) · [Termos](https://flashnas.tech/pt-BR/terms/)

<a name="install"></a>

## Instalação e atualizações

Use Windows x64 ou um Mac com chip da Apple. A configuração inicial exige internet. Mantenha o computador ativo, o serviço em execução e o disco conectado.

**[Downloads oficiais](https://github.com/flashnas-tech/flashnas-releases)** Nas notas da versão mais recente, escolha o instalador ou o link da loja ou do TestFlight para seu dispositivo.

- **Aplicativo móvel** [Android (ARM64 · APK)](https://github.com/flashnas-tech/flashnas-releases) · [iOS (App Store)](https://github.com/flashnas-tech/flashnas-releases) · [TestFlight (iOS)](https://github.com/flashnas-tech/flashnas-releases)
- **Servidor NAS** [Windows (x64 · EXE)](https://github.com/flashnas-tech/flashnas-releases) · [Microsoft Store (Windows x64)](https://github.com/flashnas-tech/flashnas-releases) · [macOS (Apple silicon · DMG)](https://github.com/flashnas-tech/flashnas-releases) · [Linux (ARM64 · RUN)](https://github.com/flashnas-tech/flashnas-releases)

### Verificação de atualizações

Para atualizar a versão da comunidade, compile o código novamente. Para obter ajuda, use o site.

- **Servidor NAS** Abra 'Mais → Atualizações' no computador, aguarde a verificação ser concluída. A página listará a versão instalada e as versões atualizáveis. Quando necessário, aguarde primeiro que as tarefas de envio ou backup no celular estejam concluídas, clique em 'Atualizar e reiniciar'. A página mostrará o progresso de download e instalação.
- **Aplicativo oficial · Android APK** No celular, abra "Eu → Configurações → Sobre" e clique em "Verificar atualizações". Ao encontrar uma nova versão, consulte a versão e as informações de atualização, clique em "Baixar atualização". Aguarde o download ser concluído.
- Se a verificação falhar, interrompa a instalação. Se instalou pela loja ou pelo TestFlight, atualize pelo mesmo canal.

<a name="cost"></a>

### Servidor NAS · 30 dias grátis · Compra única

- A avaliação começa assim que a pasta pessoal do primeiro administrador está pronta. O NAS salva as datas localmente. O prazo atual é de 30 dias. Confira o vencimento no NAS. Não há cobrança automática.
- Cada licença perpétua cobre a versão compatível adquirida em um único NAS por vez.
- Ao fim do teste, sem uma licença válida, a gravação fica limitada. Você ainda pode ler e exportar arquivos existentes de acordo com suas permissões e importar um certificado válido.

[Preço](https://flashnas.tech/pt-BR/pricing/) · [Termos](https://flashnas.tech/pt-BR/terms/)

<a name="why"></a>

## Por que criamos o FlashNAS

Criamos o FlashNAS para aproveitar o computador e os discos que já tínhamos em casa.

Nossos discos ainda tinham espaço para fotos, documentos e gravações.

Instale o aplicativo e escolha uma pasta. Use o computador normalmente, sem formatar o disco, trocar de sistema ou configurar contêineres.

<p align="center"><a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d"><img src="https://flashnas.tech/media/crew/first-light.webp" alt="Ver o vídeo" width="52%"></a><br>
<a href="https://flashnas.tech/media/crew/first-light.mp4?v=502865fbe41d">Ver o vídeo</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/pt-BR/#walkthrough">Guias ilustrados · 6</a></p>

<a name="compare"></a>

## Onde guardar os arquivos da família?

|  | NAS dedicado | Disco na nuvem | FlashNAS |
| --- | --- | --- | --- |
| Equipamento | Gabinete e discos separados | Espaço do provedor | Seu computador e seu disco |
| Configuração | Configurar o aparelho | Entrar no serviço | Instalar o aplicativo e escolher uma pasta |
| Local dos arquivos | Discos do NAS | Servidores do provedor | Pasta no seu disco |
| Custos recorrentes | Energia, discos e opcionais | Conforme o plano | Energia e discos, sem assinatura do FlashNAS |

O FlashNAS cuida do armazenamento diário. Continue usando suas ferramentas para gerenciar máquinas virtuais, contêineres e RAID.

<a name="community"></a>

## Comunidade e sugestões

**Aplicativo oficial** No celular, abra “Eu → Fale conosco”. Informe o horário, o que você fez e a mensagem exibida. Por exemplo, indique em qual foto o backup parou.

**Versão comunitária** [Suporte](https://flashnas.tech/pt-BR/support/)

Não publique códigos de conexão, logs brutos ou fotos pessoais. Informe problemas de segurança em particular pelo site.

[Relatar problema de segurança](../../SECURITY.md)

<p align="center"><a href="https://flashnas.tech/pt-BR/support/">Suporte</a> &nbsp;·&nbsp; <a href="https://www.reddit.com/user/FlashNAS/">Reddit</a> &nbsp;·&nbsp; <a href="https://www.youtube.com/@FlashNAS">YouTube</a> &nbsp;·&nbsp; <a href="https://x.com/FlashNASTech">X</a></p>

<a name="partners"></a>

### Parcerias e componentes de terceiros

Mídia (FFmpeg) · Sincronização (Syncthing) · Downloads (Gopeed) · Câmeras (go2rtc)

[Suporte](https://flashnas.tech/pt-BR/support/) · [Código aberto](https://flashnas.tech/pt-BR/licenses/) · [Componentes de terceiros](../../THIRD-PARTY.md)

<a name="development"></a>

## Compilar o cliente da comunidade

A versão da comunidade se conecta ao seu NAS pela rede local. O ID do aplicativo é `tech.flashnas.community`.

Compile em um Mac com chip da Apple antes de abrir o projeto. Selecione o Xcode completo e permita que o Go escolha as ferramentas. A primeira compilação baixa as dependências nas versões fixadas.

- macOS · Xcode · Python 3.12 · JDK 21 · Go · Node.js 22 · Yarn Classic 1.22
- `ANDROID_HOME` · Android SDK 35 · Build Tools 35 / 36 · NDK 28.2.13676358 · CMake 3.22.1

```sh
git clone https://github.com/flashnas-tech/flashnas-mobile.git
cd flashnas-mobile
python3.12 community/build.py both
```

Para uma plataforma, troque `both` por `android` ou `ios`.

### Arquivos gerados

- Android · `androidApp/build/outputs/apk/debug/androidApp-debug.apk`
- iOS · `build/apple/Build/Products/Debug-iphoneos/*.app`

### Execução e testes

**Android 8.0+ · ARM64**

```sh
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n tech.flashnas.community/com.hea.cli.mobile.ui.MainActivity
```

**iOS 16+ · Xcode · `MobileClientTestHost`**

```sh
open iosApp/MobileClientTestHost.xcodeproj
```

No Xcode, selecione sua equipe, um identificador de pacote disponível e um dispositivo. Use seu certificado de desenvolvimento.

**Kotlin Multiplatform** [`BackupCoordinatorTest`](../../shared/src/commonTest/kotlin/com/hea/cli/BackupCoordinatorTest.kt)

```sh
./gradlew :shared:testAndroidHostTest --tests com.hea.cli.BackupCoordinatorTest
```

**Miniaplicativos incluídos**

```sh
yarn --cwd miniapps test
```

Para alterar arquivos da versão comunitária, edite os originais `.in` em `community/source/` e execute `python3.12 community/setup.py`.

Abra o IDE após a primeira compilação.

<a name="map"></a>

## Mapa do repositório

### O caminho de uma foto no backup

1. **Escolher álbuns** [`Android · BackupPage`](../../androidApp/src/main/kotlin/com/hea/cli/mobile/ui/BackupPage.kt) · [`iOS · ProductBackupPage`](../../community/source/iosApp/MobileClientTestHost/ProductAppView.swift.in#L6835)
2. **Planejar e executar o backup** [`DefaultBackupPlanner`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupPlanner.kt) → [`DefaultBackupCoordinator`](../../shared/src/commonMain/kotlin/com/hea/cli/mobile/backup/DefaultBackupCoordinator.kt)
3. **Acessar a fototeca** [`AndroidPermissions`](../../shared/src/androidMain/kotlin/com/hea/cli/mobile/interaction/AndroidPermissions.kt) · [`AppleBackupPhotos`](../../shared/src/iosMain/kotlin/com/hea/cli/mobile/client/AppleBackupPhotos.kt)

### Organização das pastas

- **Interfaces nativas** [`androidApp/`](../../androidApp/) · [`iosApp/`](../../iosApp/)
- **Lógica compartilhada** [`shared/`](../../shared/) · Kotlin Multiplatform
- **APIs da plataforma** [`platform-sdk/`](../../platform-sdk/)
- **Miniaplicativos incluídos** [`miniapps/README.md`](../../miniapps/README.md) Conexão e acesso · Downloads · Câmeras · Gerenciamento · Compartilhamento de rede · Espaço de sincronização
- **Scripts e arquivos de compilação** [`community/build.py`](../../community/build.py) · [`community/source/`](../../community/source/)
- **Versões das dependências** [`native/locks/`](../../native/locks/)

### Documentação

[Design](../../docs/design.md) · [Testes de aceitação](../../docs/acceptance.md) · [Como contribuir](../../CONTRIBUTING.md) · [Acordo de contribuição](../../CLA.md) · [Pull request](../../.github/pull_request_template.md) · [GitHub Actions](../../.github/workflows/community.yml)

<p align="center"><a href="https://flashnas.tech/pt-BR/">Site</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/server-desktop/pt-BR/">Configurar o NAS</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/help/mobile-client/pt-BR/">Guia do celular</a> &nbsp;·&nbsp; <a href="https://flashnas.tech/pt-BR/support/">Suporte</a></p>

### Solução de problemas

- **Compilação rápida** Confira as versões das ferramentas e os caminhos do SDK. Salve as alterações locais nos arquivos gerados.
- **Conexões e contas** Como alternativa, insira o endereço completo exibido pelo NAS, incluindo o protocolo e a porta. O nome ajuda a reconhecer o dispositivo e não pode substituir o endereço.
- **Backup de fotos** Selecione conforme necessário "Apenas Wi-Fi" e "Apenas carregamento". Ao ativar "Apenas Wi-Fi", é necessário conectar Wi-Fi para transferência; "Apenas carregamento" limita apenas o backup automático.
- **Atualizações de software** Se nenhuma atualização estiver disponível, nenhuma ação é necessária. Se a atualização falhar, verifique o Diagnóstico e exporte os registros, se necessário. Você não precisa inicializar o NAS novamente.

<a name="license"></a>

## License · Licença

**Código do FlashNAS** [GNU Affero General Public License v3.0 (AGPL-3.0-only)](../../LICENSE)

Você pode usar, modificar e distribuir o código próprio do FlashNAS Mobile, inclusive para fins comerciais. Ao distribuir, forneça o código-fonte correspondente conforme a licença. Se a versão modificada permitir interação em rede, ofereça em destaque acesso gratuito ao código-fonte correspondente a todos os usuários que interajam com ela remotamente.

**[Licença comercial](../../COMMERCIAL.md)** A AGPL permite o uso comercial. Fale conosco se precisar de outras condições para integração em produtos de código fechado, pré-instalação ou distribuição OEM.

**[Política da marca](../../TRADEMARK.md)** O uso do nome e do logotipo do FlashNAS segue a política de marca. Componentes de terceiros têm licenças próprias.

[Licença do código-fonte](../../LICENSE) · [Componentes de terceiros](../../THIRD-PARTY.md) · [Como contribuir](../../CONTRIBUTING.md) · [Acordo de contribuição](../../CLA.md) · [Relatar problema de segurança](../../SECURITY.md)
