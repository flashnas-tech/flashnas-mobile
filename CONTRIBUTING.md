# Contributing to FlashNAS Mobile

Version 1.0 · Revised 2026-12-25 · [简体中文](#zh-hans) · [Build](README.md#development) · [Code of conduct](CODE_OF_CONDUCT.md)

For setup questions, start with [support](SUPPORT.md). Send [security reports](SECURITY.md) and [privacy requests](PRIVACY.md) privately. Use the bug report or feature request form for topics that can be discussed openly.

1. For a bug report, include the platform, version, steps, expected behavior and actual result. Use synthetic examples. Report security issues privately.
2. For a code change, read the [design](docs/design.md) and [acceptance criteria](docs/acceptance.md). Keep shared behavior in Kotlin Multiplatform and platform-specific work in native code. For [generated project files](client/paths.json), edit the originals in [client/source](client/source/) and follow the [build instructions](client/README.md).
3. Work on one change per pull request. Use a commit title such as `fix(photos): preserve the selected album`. Explain what changed, how you checked it on each affected platform and what remains untested. Use the [pull request template](.github/pull_request_template.md).
4. Include the origin and license of any third-party material. Exclude personal data, connection links, credentials, signing files, generated applications and private logs.

## Before an external contribution is merged

You retain copyright. The [Contributor License Agreement](CLA.md) lets the recipient distribute the identified contribution under [AGPL-3.0-only](LICENSE) and [separate commercial terms](COMMERCIAL.md). Reading, using or forking the project and reporting issues do not require a CLA.

Opening a pull request does not sign the CLA. The contributor and the project rights holder must identify the covered commits, sign and date the same record privately, and keep a copy. Before merge, a maintainer checks that both signatures cover the final changes. Keep legal identities and signatures out of the pull request.

<a name="zh-hans"></a>

## 参与 FlashNAS Mobile

版本 1.0 · 修订日期 2026-12-25 · [社区行为准则](CODE_OF_CONDUCT.md#zh-hans)

使用或安装问题请先查阅[支持说明](SUPPORT.md#zh-hans)。[安全报告](SECURITY.md#zh-hans)和[隐私请求](PRIVACY.md#zh-hans)请私下提交。可公开讨论的问题和功能建议请使用相应的议题表单。

1. 反馈问题时写明平台、版本、复现步骤、预期和实际结果。使用合成示例。安全问题请[私下报告](SECURITY.md#zh-hans)。
2. 修改前阅读[设计](docs/design.md)、[验收条件](docs/acceptance.md)和[构建说明](README.md#development)。共用逻辑放在 Kotlin Multiplatform，系统相关功能放在原生端。[生成文件](client/paths.json)请改 [client/source](client/source/) 中的原件，按[构建说明](client/README.md#zh-hans)准备工程。
3. 一次拉取请求只解决一个问题。提交标题可用 `fix(photos): preserve the selected album`。按[拉取请求模板](.github/pull_request_template.md)写清改动、各端实际检查结果和未测范围。
4. 标明第三方材料的来源和许可。不要提交个人数据、连接链接、访问凭据、签名文件、生成的应用或私人日志。

### 合入外部贡献前

你保留版权。[贡献者授权协议](CLA.md#zh-hans)允许接受方按 [AGPL-3.0-only](LICENSE) 和[独立商业条款](COMMERCIAL.md#zh-hans)分发明确列出的贡献。阅读、使用、派生项目或报告问题均无需签署 CLA。

发起拉取请求不构成签署。贡献者与项目权利人须私下明确所涉提交，双方在同一份记录上签署并注明日期，各自留存。合入前由维护者确认双方签署的范围涵盖最终改动。请勿将法定身份信息或签名放入拉取请求。
