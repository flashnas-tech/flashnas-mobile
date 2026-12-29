# Working on FlashNAS Mobile

[简体中文](#zh-hans) · [Contributing](CONTRIBUTING.md) · [Build instructions](README.md#development)

## Before editing

- Read the [design](docs/design.md), [acceptance criteria](docs/acceptance.md) and affected modules. Check the repository root, branch and existing changes. Preserve other contributors’ work and device data.
- Keep discussions and reviews read-only. Review your diff first. Run builds or device tests, commit, push or publish only when the task authorizes each action.
- For files listed in [the input manifest](client/paths.json), edit the originals in [client/source](client/source/). Follow the [build instructions](client/README.md) to prepare a clean project. Keep generated files out of commits.

## Android and iOS

- Keep business logic, protocols and state machines in the Kotlin Multiplatform [common source set](shared/src/commonMain/). Use native code for platform services and UI. If the platforms disagree, check the design and both call sites before changing behavior.
- Scope data, requests and asynchronous callbacks to the device and user. Keep credentials in platform-protected storage.
- The app ships with the six mini apps and shared UI in the [delivery manifest](miniapps/delivery.json). Update the design, scope and acceptance cases before adding an entry. Check entry points, recovery from failures, upgrades and data retention on both platforms. Report what you verified and what remains untested for each.

## Preparing a contribution

- Include only relevant files suitable for publication. Exclude personal data, real user samples, credentials, signing material, private logs, local configuration and links to files outside the checkout. Check the author identity that will appear publicly and the [licenses and attribution](THIRD-PARTY.md) for third-party material.
- Give each commit one purpose. Follow [Conventional Commits 1.0.0](https://www.conventionalcommits.org/en/v1.0.0/) with a `type(scope): summary` title. Describe compatibility, checks and remaining gaps in the body. For a release commit, use `chore(release): <component> <version>` and list the source commits in this repository and the build results.
- Use the [pull request template](.github/pull_request_template.md) to describe the impact and verification. Follow the [contribution guide](CONTRIBUTING.md) for external contributions.

<a id="zh-hans"></a>

## 参与 FlashNAS 移动端开发

### 修改前

- 阅读[设计](docs/design.md)、[验收条件](docs/acceptance.md)和受影响模块。核对仓库根目录、分支和已有改动，保护他人工作和设备数据。
- 讨论和评审时只读。改动后先静态复核差异。构建、设备测试、提交、推送和发布均按本次任务对相应操作的授权执行。
- [输入清单](client/paths.json)列出的文件只修改 [client/source](client/source/) 下的原件。按[构建说明](client/README.md#zh-hans)准备干净的本机工程，勿将生成文件纳入提交。

### Android 与 iOS

- 业务、协议和状态机放在 Kotlin Multiplatform [共享源集](shared/src/commonMain/)，平台代码负责系统能力和原生界面。两端行为不一致时，先核对设计和双方调用方。
- 按设备和用户隔离数据、请求和异步回调。使用平台保护的存储保存凭据。
- FlashNAS 仅随附[交付清单](miniapps/delivery.json)中的六个默认小程序与共享界面。新增条目前先更新设计、范围和验收用例。核对两端入口、失败恢复、升级和数据保留，分平台说明实际验证结果和未测项。

### 提交和合并请求

- 仅纳入与任务相关且可公开的文件。排除个人信息、真实用户样本、凭据、签名材料、私有日志、本地配置及指向仓外文件的链接。核对公开的作者身份和[第三方许可及归属](THIRD-PARTY.md#zh-hans)。
- 每次提交聚焦一个目的。遵循 [Conventional Commits 1.0.0](https://www.conventionalcommits.org/zh-hans/v1.0.0/)，标题使用 `type(scope): summary`，正文记录兼容性、实际验证和未验范围。版本提交使用 `chore(release): <component> <version>`，列出本仓源码提交和构建结果。
- 按 [PR 模板](.github/pull_request_template.md)说明影响与验证。外部贡献请遵循[贡献指南](CONTRIBUTING.md#zh-hans)。
