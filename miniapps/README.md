# FlashNAS mini apps

[简体中文](#zh-hans)

The [delivery manifest](delivery.json) determines which mini apps ship with the mobile client. The [catalog](catalog.json) contains their localized names. The [version manifest](embedded-version.json) tracks versions of the mini apps and their shared UI.

| Delivery | Mini apps and source files |
| --- | --- |
| Included by default | [Connection & access](src/Access.svelte), [Downloads](src/Downloads.svelte), [Cameras](src/Nvr.svelte), [Network sharing](src/Network.svelte), [Management](src/Management.svelte), [Sync space](src/Sync.svelte) |

The client includes only these six mini apps. They share the resources in `shared-ui`. See the [design guide](../docs/design.md#adding-a-mini-app) for how to add a mini app or change the default set.

---

<a id="zh-hans"></a>

# FlashNAS Mini App

[交付清单](delivery.json) 决定移动客户端默认带哪些功能。[目录信息](catalog.json) 保存各语言名称，[版本表](embedded-version.json) 记录应用和共享界面版本。

| 交付方式 | 功能与源码 |
| --- | --- |
| 默认 | [连接与访问](src/Access.svelte)、[远程下载](src/Downloads.svelte)、[摄像头](src/Nvr.svelte)、[网络共享](src/Network.svelte)、[管理](src/Management.svelte)、[同步空间](src/Sync.svelte) |

仅提供表内六项，`shared-ui` 是它们共用的资源。新增小程序及改变默认项的约定见[设计说明](../docs/design.md)。
