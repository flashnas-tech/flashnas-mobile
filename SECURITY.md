# Reporting a security issue

Version 1.0 · Revised 2026-12-25 · [简体中文](#zh-hans) · [General support](SUPPORT.md)

**Email the address on the [support page](https://flashnas.tech/en/support/)** with the subject “FlashNAS Mobile security”. Use this channel if you are unsure whether an issue affects security. Keep the report out of public issues, discussions and pull requests.

## Versions to report

| If you use | Include in your report |
| --- | --- |
| Source build | The release tag or full commit ID. The current `main` branch is the reference for review. |
| Official Android or iOS app | The app version, build number and distribution channel. We use the latest available version in that channel for comparison. |
| An older version or a fork | The affected version and any relevant changes. Mention whether the issue also affects the current project, if known. |

You can report an issue even if you cannot check the latest version. There is no fixed support period or guarantee of a backport to an older release or fork.

## What to send

Include the platform and OS version, expected behavior, observed impact and minimal steps using synthetic data. Only use devices and accounts you are authorized to use. If you encounter someone else’s data, stop and describe the impact without copying the data.

Omit names, photos, addresses, QR codes, connection links, credentials, tokens and signing material. Do not attach raw logs. If sensitive evidence is necessary, agree on a suitable private transfer method first.

## Coordinated disclosure

Maintainers review the affected versions and impact privately. They may ask for clarification or a check of a proposed fix. Please coordinate disclosure with them so users can receive guidance or an update before sensitive details become public. Follow up in the same email thread. Response and resolution times depend on the issue.

<a name="zh-hans"></a>

## 报告安全问题

版本 1.0 · 修订日期 2026-12-25 · [一般求助](SUPPORT.md#zh-hans)

**请向[官网支持页](https://flashnas.tech/zh-Hans/support/)列出的邮箱发送邮件**，主题写「FlashNAS Mobile 安全问题」。无法判断是否涉及安全时，也请走此渠道。请勿在公开议题、讨论或拉取请求中披露。

### 版本范围

| 使用的版本 | 请在报告中说明 |
| --- | --- |
| 从源码构建 | 版本标签或完整提交 ID。以当前 `main` 分支为核对基准。 |
| 官方 Android 或 iOS 应用 | 应用版本、构建号和分发渠道。以该渠道最新可用版本为对照。 |
| 旧版或衍生版本 | 受影响的版本及相关改动。如已知，请说明当前项目是否也受影响。 |

即使无法核对最新版也可以报告。没有固定的支持周期，也不保证向旧版或衍生版本移植修复。

### 报告内容

请写明平台和系统版本、预期行为、实际影响及使用虚构数据复现所需的最少步骤。仅使用你有权操作的设备和账号。意外接触到他人数据时请停止操作，只描述影响，不复制数据。

请隐去姓名、照片、地址、二维码、连接链接、访问凭据、令牌和签名材料。不要附原始日志。如确需提供敏感证据，请先约定合适的私密传递方式。

### 协调披露

维护者会私下核对受影响的版本和范围，必要时会请你补充情况或核对修复方案。请与维护者协调披露时间，让用户有机会在敏感细节公开前获得处置建议或更新。后续请在同一邮件会话中跟进。回复和解决时间视具体情况而定。
