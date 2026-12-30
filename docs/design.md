# FlashNAS Mobile design

[简体中文](#zh-hans) · [Acceptance criteria](acceptance.md) · [Build instructions](../README.md)

## Product scope

FlashNAS uses one [client source tree](../client/source/) for local and CI builds. Android and iOS both use `tech.flashnas.client`, discover devices with `_flashnas._tcp` and accept `flashnas://` links. The [build script](../tools/build_client.py) prepares the same files for both platforms.

Local builds include the full client. The NAS enforces the permissions of the signed-in account. Feedback availability does not affect access to the NAS.

## Shared interactions

Android and iOS use the same interactions for media filters and refresh, scanning and pasting links, connection details, help and sign-out at the bottom of the drawer, creating collections, filtering tasks and removing records, contact and feedback, notifications, and separate confirmation of NAS test releases.

Sign-out applies only to the account active at confirmation. If the phone and NAS report different outcomes, retry only the side that can recover and keep the other side’s receipt. Only iOS disables online distribution of mini apps on the phone. Android retains its existing options for test releases, download sources, installation, and updates.

## Photos, connections, and accounts

### Photo backup network and status

**Back up only on Wi-Fi** defaults to on. Each NAS account on this phone has one saved setting for all albums and tags, including manual backups. On upgrade, use the selected profile’s saved choice. If no valid choice exists, require Wi-Fi. Changing the setting leaves album selections, destinations, scans, manual pauses and other transfers alone. A failed save leaves the prior choice in effect.

Recheck the saved setting and the actual route on a network or setting change, on restart and before sending more data. Resume eligible work from the server-confirmed offset. If Wi-Fi becomes required, stop sending over cellular at a safe boundary. The original task’s network field is historical. A network wait never consumes a retry.

Use the same account-wide status in the notification, backup screen and account overview. Actual transfer takes precedence. When the entire pending queue is blocked, show the reason (Wi-Fi required, offline or NAS unavailable) even during scanning. Distinguish reading the source, checking destination files, writing file bytes and waiting in the queue. Never report completion during a scan. Keep tag-specific counts separate.

### Recovering a photo backup

Android can include a short summary of photo backup in user-requested feedback. Link the effective network decision, preparation, first gallery request, page counts, cache hits and elapsed time to the random task reference. Count only file bytes written to the request body. Report verified reuse separately and aggregate scan results by page. Exclude names, paths, account and device identifiers, content and credentials.

For each pending photo without an upload session, check the final directory, exact filename and byte count inside the signed-in NAS account and authorized storage space. This also applies to old queued tasks after an upgrade. A match counts as backed up even after reinstalling, switching phones or sharing a folder across devices. No content fingerprint or previous upload receipt is required. Two different files with the same path and byte count count as a match. A different directory or name is a different target. For the same path and name with a different size, replace the NAS file with the phone file. Recheck the destination revision and require that revision at commit. If it changes, check again. Never pre-delete or auto-rename.

The phone identifier identifies a backup source, the model suggests a default root and the tag selects a configuration. None restricts reuse of a file at the confirmed destination. Keep the original album and its NAS display name where the source and directory still match. Separate virtual albums can reference the same file. Do not merge or remove existing albums.

Within one account and queue run, check up to 100 destination paths at a time with gallery.verifyBackup. First send the expected paths alone, then check the returned file IDs against the intended album. Repair and confirm a missing membership only for a matching active task. Save the local mapping without sending file bytes or inventing a receipt. List album definitions as needed, never the entire album membership or other local photos. Reject incomplete, unauthorized or changed responses. Create a new file only after confirming absence. Preserve established upload sessions, resume integrity checks and completed receipts.

### Thumbnails and refresh

The phone generates small thumbnails for the Months view. Bound the cache and key entries by device, account, media item, version, and thumbnail specification. When a region comes back into view, check memory first, then read local thumbnails in batches by row or window. Fill only missing or stale cells. When clearing a directory, distinguish it from sibling directories with the same name prefix. Discard outstanding results from an earlier account after a switch.

Files and Photos show a single blue line along the bottom of the title area in the current content pane. The line is 2 dp high on Android and 2 pt on iOS. Its origin stays at the physical left edge of the pane, including in right-to-left layouts. Leave space between the two photo menus.

- **Pull to refresh.** The line follows the gesture up to 24% of the pane width at the threshold. Retract it without requesting data if the user pulls back below the threshold, releases too early, or the system cancels the gesture.
- **After release.** Once the threshold is met, keep the same line at 24% until the actual read has run for 200 ms. Exclude time spent holding the gesture or waiting for the read to start. If the read is still in progress, extend the right end from its current position.
- **Reads without a gesture.** Show the line starting at 4% only if the read is still in progress after 200 ms.
- **Completion.** Both paths approach 94% without reversing. Overlapping reads in one pane share a single line. Never play the animation after a read has finished. Fade a visible line in place over 120 ms. Remove it immediately when the user leaves, changes accounts, or the scope becomes invalid.
- **Reduced motion.** The pull still follows the finger. Hold any visible read indicator at 24% and remove it immediately when the read finishes.

### Zoom and navigation

Scale the entire visible grid continuously around the midpoint of the two fingers. Anchor the gesture to the photo under the midpoint, or the nearest photo if it falls on a date heading or empty cell. On release, divide the final distance between the fingers by the initial distance. A ratio of 0.8 or less makes the grid denser. A ratio of 1.25 or more makes it less dense. Move one step at a time through Months, Compact, Photos, and Days, with Months the densest. Restore the former Years view as Months using the media item as the anchor, never the old row number.

Keep the same photo in view through a transition and leave the current grid visible until the target layout is ready. Stay at the current level if the gesture is cancelled, a third finger touches the screen, the requested level falls outside the range, or the final ratio returns inside the thresholds.

The left menu filters media types. The right menu starts with **Jump to year…**, followed by a divider, then **Months**, **Days**, and **Photos**. Only the current level has a checkmark. Compact uses the Months label. On both platforms, the collapsed control shows only the current level and a down arrow. Keep the two menus separate at every width, including landscape, unfolded devices, split screen, and extended displays. On iOS in English, the bottom tab reads **Photos**, the page offers **All** and **Albums**, and date headings omit counts.

Reselecting a display level makes no query. Changing a filter fetches only the target timeline and its first window. Fall back to ordinary pagination only when an older device lacks timeline support. Distinguish loading, empty results, and retryable failure. When refreshing the same device, user, album, and filter, keep the photos, position, and counts until the replacement window is ready. An older response must never override a newer selection. Use **More → Select** to select photos.

### Jumping to a year

1. While online, fetch a fresh, complete timeline for the current account, album, filter, and time zone once each time the user explicitly selects **Jump to year…**. Opening the menu alone makes no request. List only years with content, newest first. Omit unknown dates and counts. Mark the year of the first visible group on the original screen.
2. Keep the display level, filter, and album. Place the latest group heading and first row of the chosen year just below the fixed controls. Reselecting the current year also jumps to its start. Allow enough trailing space even if the earliest year contains just one item. The user can scroll in either direction and return from preview to the same position.
3. Use a separate timeline summary to read the target window directly from the start of the selected year. Check counts, cursor boundaries, and media dates. If the data changed, refresh the summary and locate the same year once more. If it disappears, the data conflicts again, or a read fails, keep the original position and show a message.
4. Ignore late results after cancellation, scrolling away, another selection, a level change, or a scope change. Offline, use only a still-valid summary and target window from the same session. If either is missing, prompt the user to connect to the NAS. Keep ordinary pagination on older NAS devices known to lack the API.

### Connecting and signing out

- **Add computer** lists **Scan QR code**, **Paste connection link**, **Find nearby computers**, and **Enter an address**, in that order. The scanner also accepts an image or a pasted link. Cancelling image selection returns to the scanner. Leaving the scanner returns to the previous page and invalidates late results. Read link text from the clipboard only when the user explicitly pastes.
- **Connection details** offers the applicable P2P action to fetch, clear, or restore automatic retrieval. Show progress and the result. Clearing requires confirmation and affects every account for that NAS in this app. Keep the accounts, addresses, and files. Tapping an address opens it in a browser. The copy button on the right copies the full address.
- The iOS drawer marks the current account. The information button also announces whether the account is current. Search by `#` followed by the account number to distinguish identical names. Give Add computer, the user guide, and sign-out separate rows. Show sign-out when signed in. **Me** also has a sign-out row below help and settings. Both entry points ask for confirmation of the current account.

### Collections and tasks

The **+** menu in Albums retains **New collection** and **New album**. On iOS, list New collection, New album, and Upload photos or videos in that order, omitting unavailable actions. Use a stack with a plus sign for the first and a single plus sign for the second. The stacked-albums icon to the right of **My albums** also creates a collection. A collection card shows its type and album count. Keep the text action for managing a collection in its details.

On iOS, **Me** calculates the active task count and photo backup status across all tasks for the current account, regardless of list filters. Read only local configuration and show “—” when no data is available. Filter task history by current account, type, and status. Enable selection for a nonempty list and allow clearing only when completed, failed, or cancelled records exist. At confirmation, count only records that still qualify. Remove just the selected records and keep saved files, active tasks, and unselected records.

### Feedback, updates, and notifications

**Me → Contact us** includes a problem description, optional logs, export, an email address, pending submissions, and a primary action fixed at the bottom. Feedback from the phone works without signing in to a NAS.

- A signed-in member or administrator with a valid account on the current NAS can opt in to having the NAS send redacted diagnostics. Both phone and NAS logs are unchecked by default. Each user can manage only their own submissions on that device. The phone never reads raw NAS logs.
- Show progress and results for the phone and NAS separately. A NAS accepting a job does not mean the upload has finished. On iOS, clear the input and show a brief receipt after acceptance. Remove completed submissions from the pending list. For a queued NAS job, offer only a status check. On failure, keep a way to resume the original submission.
- Use the same progress track throughout sending. Retry only recoverable failures. If online feedback is unavailable on the phone, offer export or a way to contact support.

**Settings → About** retains app information and terms. On iOS, show **Updates** when the current account can manage the NAS. Changes to NAS test participation need separate confirmation. Hide the entire group if it has no available actions.

**Notifications** shows the system permission state. Request permission if the user has not decided. Otherwise open system settings and read the state again on return. Only an administrator of the current NAS can opt that NAS into or out of test releases. The confirmation identifies the target device and action.

## Syncing one phone folder with multiple NAS devices

For a new sync, choose the NAS location first, then select the phone folder from the details page. To reuse a phone folder already in sync, confirm the original directory in the system picker. Show the phone folder name and target NAS location. Ask for separate confirmation that changes propagate to other participating devices and that syncing can continue after an account switch. Require fresh confirmation after cancellation or a change of location.

Use one Syncthing folder and index for the same phone directory. Register each NAS independently and verify its account, original directory, and membership. Pausing or removing one member must preserve the index and other valid members. A folder marker cannot authorize membership.

## Deleting synced folders on a NAS from Android

When a user chooses **Move to trash** or **Delete permanently** in Files and the selection includes a directory, ask the current NAS to check the selected directories and all their descendants. Use ordinary deletion if no sync root is affected. Files and ordinary subdirectories inside a synced folder follow normal sync rules and do not stop their parent’s sync. Cleanup inside the trash is unchanged.

If the check finds sync roots, show the selected names or item count, the affected sync folders, and the number of participating devices for each. Explain that deletion covers the selected directories and everything in them. Let the user go back or confirm the original action with **Stop syncing and move to trash** or **Stop syncing and delete permanently**. Explain that permanent deletion cannot be undone.

Going back makes no changes. Check a multi-selection as a whole before changing any item. Confirmation applies only to the original NAS, account, sign-in session, selection, and deletion method.

- The shared layer handles the check results, confirmation scope, and job submission. Android displays the confirmation and outcome.
- After confirmation, a background job on the NAS first stops syncing the affected local Syncthing folders. It must verify that all of them have stopped before deleting anything. The job need not wait for peers to come online. It leaves device pairings and files on peers alone.
- Block deletion if any sync remains active, the target changes, or permissions change. Never switch to permanent deletion if moving to trash fails.
- Report submission when the NAS accepts the job. Report deletion only after confirmed completion. If the job is running or its outcome is uncertain, the user can dismiss the dialog and find the job again above the original directory in the same session. Refresh checks the original job without resubmitting it. Keep actual counts for confirmed partial results.
- On older NAS devices without this workflow, keep the existing deletion safeguards. A generic conflict is insufficient evidence of a sync relationship.

## Android sync and transfer notifications

Identify the device and account actually running the task and show its status. On account switch or sign-out, withdraw stale sync indicators. If the new account has no syncs or transfers, clear the previous account’s progress. Valid background work remains with its owner. Clearing a notification does not cancel a task. Callbacks from an old session must never repost or dismiss newer notifications.

Hide identity and progress in the public lock-screen version. A tap may open only the corresponding page for the owning account. Never switch accounts or start work automatically.

Group syncs by device and account using valid data from the current sample. Prioritize the current account only if it is participating. Show the first group and the number of other groups when collapsed, and the full names of all groups when expanded. Disable navigation when only other accounts participate. If ownership is uncertain, keep only the category placeholder required by the system. Transfer notifications show the device and account in the title, progress in the body, and full identity when expanded.

## Switching accounts and required password changes on Android

After signing out, select the previous NAS and account under **Previously connected computers**. The username is editable on the sign-in page. Any change immediately clears and hides the password, even if the user restores the old username. Reuse only the verified device connection and sign in with the new account’s password. Keep the prior account’s records, files, and tasks separate.

A required password change at first sign-in or during use asks for the current password, new password, and confirmation. Each field has an independent visibility control that reveals only the current input. Allow submission only when the new passwords match. Hide all three on submission. If the current password is wrong, allow correction and retry. After a successful change, sign in again with the new password. If automatic sign-in fails, prompt for manual sign-in with that password.

While no submission is in progress, the top-left back button, system Back, and **Sign out** all end the restricted session. On return to the same NAS sign-in page, retain only the username and leave the password empty and hidden. If the app cannot identify the original device, return to **Previously connected computers**. An unfinished password change remains mandatory at the next sign-in.

## Android task history

The × on a task row and **Cancel task** in its details both open a confirmation dialog. **Back** leaves the task unchanged. After cancellation, the record remains in **All** and **Cancelled**. A cancelled task cannot resume directly. Removing its history keeps any saved files.

For a multi-selection, count only tasks that can still be cancelled. If one remains, show its name. For several, show the count in the title. Close the dialog if all have finished. **Cancel all** on the backup page applies to every unfinished backup in the current account. Keep the explanation of that scope visible.

After pausing all photo backups, the user can resume individual paused files or retry individual failures from task history. Preserve existing checkpoints. Leave other paused items and automatic scanning paused. A subsequent batch pause or cancellation still covers all unfinished backups for the current account. After process interruption, finish persisting any incomplete batch operation before scheduling work according to each task’s status.

As long as a cancellation record exists, scanning must not create another task for the same source, account, and backup destination. To back up the file again, first check whether the NAS already has a complete copy. Then choose **Task history → Cancelled**, select the record, and choose **Remove record**. The next permitted scan can register the original again only if it is readable, still in a selected source, and has no successful backup mapping.

**Resume** and **Back up now** on the photo backup page, **Resume all** and **Retry failed** in the backup task menu, and the resume and retry actions in the backup summary notification may also restart other paused backups. To save just one file, open the destination folder in Files and choose **+ → Upload photos or videos** to create an ordinary upload.

## Android update sources

Only phones enrolled in testing show **Install local APK**. The system picker supplies one APK. Check its package name, signing certificates and version code against the installed app before asking Android to confirm. Allow the same version or a higher one. Online updates still require a newer version.

**Me → Settings** remembers separate download sources for stable and test releases. **About** shows a read-only copy of the current channel’s selection. If the user selects **Automatic**, keep that label whether a check or download uses the primary or backup site. A manual choice uses only the chosen site. Stable updates use only the primary site (R2). GitHub hosts a separate mirror for manual installer downloads. Test updates use R2 and the VPS backup. With only one enabled site, both pages show that site and Settings has no picker. If none are enabled, show **Not available yet** on both pages. Keep the selection and report the error if the site is temporarily unreachable.

## Android remote access

1. On the home network, connect to the NAS as an administrator. Open **Connection & access → Manage remote access**, select Cloudflare Tunnel, and install the component if needed.
2. Tap ⓘ beside the connection method and copy the origin address for this NAS. In the Cloudflare dashboard, create a dedicated tunnel for it. Under a domain you own, add just one **Published application**. Select HTTP as the service type, leave the path blank, and use no wildcards.
3. Return to the app. Paste the Tunnel Token or Cloudflare’s one-line installation command into the multiline authorization field. The editor retains only the complete token for review. It neither runs the command nor passes it to the host. Never redisplay a saved token. Dashboard sign-in and tunnel creation require internet access. Initial setup does not require an additional remote connection.

The host encrypts the token for the current device, account, and sign-in session before sending it. If the origin, host protection capability, or a valid one-time key is missing, do not send the token or request a temporary tunnel. Keep tokens out of logs, URLs, and persistent drafts. Re-enabling a saved configuration does not require re-entry. Manually stopping a connection disables that connection and its automatic startup, preserving the configuration and other connections.

If a public RPC request returns HTTP 404 without a retry delay, first recheck the device identity anonymously at the original address. If that address still identifies the original device, preserve the application error. If the address is no longer valid, read-only requests may use another address freshly verified for the same NAS. For writes, check the outcome without replaying the request.

## Bundled mini apps and extensions

This release includes only Connection & access, Downloads, Cameras, Network sharing, Management, and Sync space. All six ship with the client and use one copy of `shared-ui`. Only these six are in scope for source, search, details, loading, and updates. Ignore other entries in older catalogs and local installation records without displaying or loading them. Retain the data on the device. Ordinary file previews and NAS component installation are unchanged.

iOS runs only the six mini apps and shared UI bundled with the current app. Verify the bundled manifest and content before opening. Restore missing or damaged content only from this version’s resources. If restoration fails, report that the mini app cannot open. Search filters the local catalog only.

Keep older installation records, cache, test choices, sources, and custom ordering. Do not use the old records, cache, test settings, or sources to decide what to load. iOS offers no controls for mobile test releases, download sources, online installation, updates, redownloads, or remote recovery. Version changes ship with the app. NAS service access and component setup remain separate.

### Adding a mini app

1. Add the page, preview data, and translations under [miniapps/src](../miniapps/src/). Register a stable ID and page name in the [build script](../miniapps/scripts/build.mjs).
2. Update the [localized catalog](../miniapps/catalog.json) and [version manifest](../miniapps/embedded-version.json). Define native bridge capabilities, permissions, compatible versions, and the message shown when the server lacks a required feature.
3. Once development is complete and bundling is confirmed, add the ID to `ids` in the [delivery manifest](../miniapps/delivery.json), the KMP default list, and both native hosts. Keep unfinished pages, their dedicated dependencies, and their assets out of the release repository.
4. Update the entry points on both platforms and the [acceptance criteria](acceptance.md). Check offline launch, version updates, permissions, and server capabilities. The phone includes the feature pages. Administrators still decide whether to install optional services on the NAS.

### Branding and protocols

The app name is FlashNAS. Users do not choose the name, app identifier, discovery service, or connection protocol. The resource directory contains only data used by this product. The update metadata and device protocol retain `brandId` for compatibility.

---

<a id="zh-hans"></a>

# FlashNAS 移动端设计

## 产品边界

FlashNAS 本地构建和 CI 构建使用同一份[客户端源码](../client/source/)。Android 和 iOS 均使用 `tech.flashnas.client`，通过 `_flashnas._tcp` 发现设备，接受 `flashnas://` 连接。[构建脚本](../tools/build_client.py)为两端准备相同的工程输入。

本地构建包含完整客户端。NAS 按当前登录账号的权限控制访问。反馈功能是否可用不影响 NAS 访问。

## 双端操作约定

两端相册分类与刷新、扫码和粘贴、连接详情、抽屉底部的帮助与退出、集合创建、任务筛选与记录移除、联系与反馈、通知和独立的 NAS 测试确认遵循同一交互。退出仅作用于确认时的当前账号。两端均只重试可以恢复的一端，保留另一端的回执。只有 iOS 停用手机端小程序在线分发。Android 原有手机测试、来源和安装更新能力保留。

## 相册、连接与账号操作

### 相册备份网络与状态

「仅在 Wi-Fi 下备份」默认开启。本机每个 NAS 账号只保存一份设置，所有相册、标签、自动备份和立即备份共用。升级时沿用已选配置中明确保存的选择，缺失或无效时仅允许 Wi-Fi。切换开关不提交相册草稿，不改变目的地，不重扫、不解除手动暂停，不影响其他传输。保存失败保留原值。

网络或开关变化、重启、继续发送前均按最新设置和实际链路判断。放行后从服务器确认的断点继续，收紧时在安全边界停止蜂窝传输。任务创建时的网络值仅供追溯，条件等待不消耗重试次数。

通知、备份页和「我的」共用账号级主状态。实际传输优先。全部待传项因网络受阻时，即使正在扫描也显示等待原因，区分等待 Wi-Fi、无网和 NAS 不可达。区分读取照片、核对目标文件、实际写入和排队。扫描未结束不能报完成。标签明细单列。

### 恢复相册备份

用户主动提交含日志的反馈时，Android 可用随机任务编号关联实际网络判断、准备、首次相册请求、分页次数、缓存命中和耗时。仅统计写入请求体的文件字节，单独记录已核实的旧文件复用，按页汇总扫描结果。不记录名称、路径、账号和设备标识、内容或凭据。

在当前 NAS、登录账号和已授权存储空间内，按最终目标目录、完整文件名和字节数判断是否已备份。三项相同就复用，重装、换手机、多台手机共用目录、升级前已排队但尚未开始上传的任务也一样。无需旧上传回执，不读取文件内容计算指纹。即使内容不同，只要三项相同也按已备份处理。改名或换目录按新目标检查，同目录同名但字节数不同时，用手机文件覆盖 NAS 原文件。覆盖前重查目标，提交时要求 NAS 版本仍一致，发生变化则重新核对。不先删文件，不自动改名。

设备标识用于识别备份来源，机型用于建议默认根目录，标签用于选择配置。它们不限制已确认目标目录中的文件复用。来源与目标目录仍对应时沿用原相册和用户改过的相册名。不同虚拟相册可引用同一文件，不自动合并或删除已有相册。

同一账号的一次队列运行内，每批最多 100 个目标路径。先通过 gallery.verifyBackup 只查完整路径，再用返回的文件 ID 核对目标相册。当前任务文件匹配而相册缺关联时，只补关联并确认，保存本机映射，文件发送量为零，不伪造上传回执。按需查询相册列表，不遍历整册成员，不查找手机上的其他照片。权限不足、查询中断、回复不完整或文件已变化时不当作缺失。只有确认缺失才新建文件。已开始的上传沿用原会话、断点校验和成功回执。

- 月档的微图由手机生成。按设备、账号、媒体、版本和规格限额保存，回到可见区域先用内存，再按行或窗口批读本机微图。仅为缺失或失效的格子补图。清理目录要区分同名前缀的兄弟目录，账号变更后丢弃旧请求结果。
- 文件和相册只在当前内容栏标题下沿显示一条高 2 dp（iOS 为 2 pt）的蓝线。起点固定在内容栏物理左缘，右到左布局也一样。相册两个菜单之间留空。下拉时蓝线跟手伸缩，达标最长占栏宽 24%。回拉至不足、未达标松手或系统取消时收起，不请求。
- 达标松手后，原线保持 24% 直到实际读取满 200 ms。停留和等待读取开始的时间不计入。此时仍在读，右端才从原位继续延伸。无手势读取满 200 ms 仍在读才从 4% 起步。两种入口都逐渐接近 94%，不折返。同栏重叠读取共用一条线。读取已结束时不补播，已显示的线在原位淡出 120 ms。离页、换账号或范围失效时立即撤下。减弱动态时下拉仍跟手，读取期间显示的线固定为 24%，结束即撤。
- 双指移动时按指间中心连续缩放整片可见网格。取中心下的真实照片，日期和空位取最近一张。松手以最终距离比决定档位，≤ 0.8 变密，≥ 1.25 变疏，月、紧凑、照片、日一次只换相邻一档，最密到月。旧年档按月恢复，以媒体为锚点，不沿用旧的行号。切换时保留同一张照片，等待目标布局时保留当前画面。取消、第三指、越界或回到阈值内均留在当前档。
- 相册左侧筛选媒体类型，右侧首项为「跳转到年份…」，分隔线下依次为月、日、照片。仅当前显示档带勾，紧凑档沿用月名。两端在所有宽度均只显示当前档名和下拉箭头，横屏、折叠展开、分屏及扩展屏也保持两个独立菜单。iOS 英文底栏为 Photos，页内为 All 和 Albums，日期标题不加数量。重选显示档不发起查询。换类只取目标分类的时间轴和首窗，旧设备缺少能力才退回普通分页。明确区分加载、空结果与可重试的失败。同一设备、用户、相册和分类刷新时保留原图、位置和计数，待新窗口就绪再替换。旧请求不能覆盖新条件。用「更多 → 选择」选择照片。
- 仅在显式点「跳转到年份…」时在线重取一次当前账号、相册、筛选和时区的完整时间轴。选择表按从新到旧列出有内容的年份，不列未知日期和数量，标记原首个可见组所属年份。点同年也回该年开头。选择后保持档位、筛选和相册，将该年最新一组标题和首排定位到固定栏下。最早一年只有一项时保留足够的末尾空间。上下可连续浏览，预览返回保持原位。
- 在独立的摘要上按年份起点直读目标窗口，核对数量、游标边界和成员日期。遇到变动按同年重新取摘要定位一次。目标消失、再次冲突或读取失败时保留原位并提示。取消、移动、改选、换档或切换范围后不接纳迟到的结果。离线仅复用同一会话下仍有效的摘要和目标窗口，缺失时提示连接 NAS。旧 NAS 明确缺少接口时保留原分页。
- 添加电脑的四行依次为扫描二维码、粘贴连接链接、发现附近电脑和直接输入地址。扫码内可选图或粘贴链接。取消选图留在扫码页，退出扫码回原页，迟到的结果作废。粘贴只在主动操作时读取本机链接文本。
- 连接详情按 P2P 状态提供获取、清除或恢复自动获取，显示进度与结果。清除须确认，影响本 App 对该 NAS 的所有账号，保留账号、地址和文件。点地址在浏览器中打开，右侧复制完整地址。
- iOS 抽屉标明当前账号，信息按钮也读出当前状态。同名账号可按 #编号 查找。添加电脑、使用说明与登录后的退出当前账号分行显示。「我的」在帮助和设置下方另列退出。两处均确认当前账号。
- 相册的「＋」菜单保留「新建集合」与「新建相册」。iOS 按新建集合、新建相册、上传照片或视频的顺序展示可用项，前两项分别使用叠放加号和单加号。「我的相册」右侧的叠放相册图标可直接新建集合。集合卡片标注类型和相册数，详情保留文字管理入口。
- iOS「我的」按当前账号全量任务显示在途数和相册备份状态，不受列表筛选影响。只读本地配置，无数据时显示「—」。任务记录按当前账号、类型和状态筛选。非空时可选择，有已完成、失败或取消的历史时才能清除。确认时按仍符合条件的记录计数，只移除记录，保留文件、在途任务和未选中的记录。
- 「我的 → 联系我们」展示问题描述、可选日志、导出、邮箱、待提交记录和固定底部主操作。手机反馈无需登录 NAS。已登录当前 NAS 的有效账号均可主动勾选由 NAS 代传脱敏诊断，普通成员和管理员相同。手机和 NAS 日志默认都不勾选。每人只能管理自己在该设备上的反馈，手机不读取 NAS 原始日志。手机与 NAS 分别报告进度和结果，设备接手不代表已上传。iOS 已受理后清空输入并留简短回执，已完成的单据退出待提交列表。NAS 排队中只显示状态查询，失败保留原单恢复入口。发送各阶段共用同一条飞行轨道。仅重试可恢复的失败，手机不支持在线反馈时可导出或联系支持。「设置 → 关于」保留应用信息和条款。iOS 在当前账号可管理 NAS 时显示「更新」组与独立的 NAS 测试确认，组内没有可用操作时隐藏整组。
- 「通知」显示系统授权状态，未决定时申请，已有决定则打开系统设置，返回后重新读取。仅当前 NAS 管理员可独立加入或退出 NAS 测试，确认中显示目标设备和动作。

## 同一个手机文件夹同步到多台 NAS

普通添加先确定 NAS 位置，再从详情选择手机文件夹。复用已同步的手机文件夹时，通过系统选择器确认原目录，展示手机文件夹名称和目标 NAS 位置。用户须单独确认文件变更会传播到其他参与设备、切换账号后同步可继续。取消或换位置后重新确认。

同一个手机目录沿用一份 Syncthing 文件夹和索引。每台 NAS 独立登记并验证账号、原目录和成员状态。暂停或移除一个成员时保留其他有效成员和索引。目录标记不能替代成员授权。

Android 和 iOS 清除本机账号或忘记设备时，确认前只读本机登记。确认后停止相关写入，依次核对目标账号在 NAS 上的目录、当前会话和手机登记，只解除本次确认的关联。保留 NAS 目录、其他参与者及外部原件。若原账号承载其他账号仍在使用的共享目录，将必要的同步身份、目录凭据和唯一索引留在独立的应用私有目录，后续按剩余成员各自的授权恢复。不保留原账号的登录信息和对端配置。无法确认解绑时保留账号和文件，可重新连接或登录后重试。

## Android 删除 NAS 上的同步文件夹

在「文件」中选择移至回收站或永久删除时，只要选择里含有目录，先请当前 NAS 检查所选目录本身和全部下级。没有同步文件夹时沿用普通删除。同步文件夹内的普通文件和子目录沿用正常同步语义，不停止上级同步。回收站内的清理操作不变。

如果发现同步文件夹，在原操作里列出所选名称或数量、受影响的同步文件夹和各自的参与设备数，说明删除范围包括所选目录及全部内容。用户可返回，或按原选择点「停止同步并移入回收站」「停止同步并彻底删除」。彻底删除明确不可恢复。返回不提交任何修改。多选先检查整批，确认前不处理其中任何一项。确认只对发起时的 NAS、账号、登录会话、选择和删除方式有效。

共享层负责检查结果、确认范围和任务提交。Android 展示确认与结果。确认后由 NAS 后台先解除本机相关 Syncthing 文件夹的同步，确认全部生效后才执行原删除。无需等其他设备上线，不解除设备配对，不操作对端文件。解除未完成、目标或权限改变时禁止继续删除。回收失败不能改为永久删除。

NAS 接单后提示已提交后台任务。只有确认完成才能显示已删除。运行中或结果待确认时，关闭弹窗后可在同一登录会话的原目录上方再次查看任务。刷新只查原任务，不自动重发。已确认的部分结果保留实际数量。旧版 NAS 不支持此流程时保留其原有删除保护，不根据普通冲突猜测同步关系。

## Android 同步和传输通知

通知显示实际执行任务的设备名、账号名和状态。切换账号及退出时撤回失效的同步窗口。新账号没有同步或传输任务时，不保留旧账号的进度。仍有效的后台执行按自身归属处理，清理通知不取消任务。旧会话回调不能重新发布或清掉新通知。锁屏公开版本隐藏身份和进度。点按只进入所属账号的对应页面，不自动切换账号或开始任务。

同步按本次有效采样的设备和账号分组，当前账号确实参与时优先展示。折叠显示首组和其他组数，展开逐组显示全名。仅其他账号参与时不提供跳转。无法确认归属时只保留系统要求的类别占位。传输标题含设备和账号，正文保留进度，展开显示完整身份。

## Android 换账号与强制改密

退出后，从「连接过的电脑」选择原来的 NAS 和账号，在登录页直接改用户名。改动即清空并隐藏密码，改回原名也不回填。换号只复用已核实的设备连接，用新账号的密码登录。原账号的记录、文件和任务保持独立。

首次登录和使用中收到改密要求时，都要输入当前密码、新密码和确认密码。三个输入框各自控制显隐，只能查看本次输入。两次新密码一致才能提交，提交时全部隐藏。输错当前密码可以更正后重试。修改成功后用新密码重新登录，自动登录失败时提示用新密码手动登录。

未在提交时，左上角返回、系统返回和「退出登录」都结束本次受限登录。回到同一台 NAS 的登录页时只保留用户名，密码为空且隐藏。若无法确定原设备，回到「连接过的电脑」。未完成改密的账号再次登录仍须改密。

## Android 任务记录

任务行的 × 和详情里的「取消任务」先打开确认框。点「返回」保留原任务，点「取消任务」后，记录仍可在「全部」和「已取消」中查看。已取消的任务不能直接继续。移除历史记录时保留已保存的文件。

多选确认只统计仍可取消的任务。剩一条时显示任务名，多条时在标题中显示数量，全部结束时关闭确认框。备份页的「全部取消」作用于当前账号的全部未完成备份，保留账号范围说明。

相册备份整批暂停后，可以在任务记录里单独继续已暂停的文件，或重试失败的文件。保留原有断点，其他暂停项和自动扫描保持暂停。再次整批暂停或取消仍作用于当前账号的未完成备份。进程中断后先补完未落库的整批操作，随后的调度按各条任务状态执行。

同一账号和备份目标下，取消记录仍在时，扫描不会为同一来源另建任务。如需重新备份，先检查 NAS 是否已有成品，在「任务记录 → 已取消」中选择对应记录并点「移除记录」。原件仍在已选来源、可读取且没有成功备份映射时，下次允许的扫描才可重新登记。

相册备份的「继续」「立即备份」、备份任务菜单中的「全部继续」「重试失败项」及备份汇总通知里的继续和重试，都可能恢复其他暂停备份。只想单独存一份文件时，可在「文件」的目标目录用「＋ → 上传照片或视频」新建普通上传。

## Android 更新来源

只有本手机加入测试才显示「本地覆盖安装」。选取一个 APK，包名和签名证书必须一致，版本码不得降低，由 Android 系统确认安装。在线更新仍要求更高版本。

「我的 → 设置」按正式版和测试版分别记住下载来源。「关于」的下载来源只读，始终显示当前通道的选择。选「自动」时，检查或下载实际使用主站还是备站，页面都显示「自动」。手动选择时只用所选站点。正式版只从主站 R2 更新，GitHub 单独提供安装包供手动下载。测试版使用 R2 主站及 VPS 备站。仅启用一个站点时，两页都显示该站点，设置不可展开。没有启用站点时两页均显示「暂未开放」。暂时无法连接时保留选择并提示错误。

## Android 远程访问

管理员可在家庭局域网连接 NAS，从「连接与访问」进入「管理远程访问」，选择 Cloudflare Tunnel 并按需安装组件。点方式名称旁的 ⓘ，复制这台 NAS 的源站地址，在 Cloudflare 官方控制台为它创建专用隧道。自有域名下只添加一条 Published application，服务类型选 HTTP，留空路径，不用通配符。回到 App，在多行授权码框粘贴 Tunnel Token 或官方的一行安装命令。页面只留下完整令牌供编辑时核对，不执行命令，也不把命令交给宿主。已保存的令牌不回显。登录控制台和建立隧道需要互联网，首次设置无需另开一条远程线路。

宿主按当前设备、账号和登录会话密封令牌后再发送。缺少源站、宿主保护能力或有效的一次性密钥时不发送令牌，不申请临时隧道。令牌不写入日志、网址或持久草稿。直接重新启用已保存的配置无需再填。手动停止只关闭该线路和它的自启，保留配置和其他线路。

公网 RPC 遇到没有重试等待期的 HTTP 404 时，先匿名复核原地址的设备身份。原设备仍可核实时保留业务错误。原地址失效后，只读请求可改用已重新核实的同一台 NAS 的其他地址。写入只回查结果，不自动重发。

## 默认 Mini App 与扩展

本版仅提供连接与访问、远程下载、摄像头、网络共享、管理和同步空间。六项随客户端安装，共用一份 `shared-ui`。源码、搜索、详情、打开和更新都只允许这六项。即使旧目录或本地安装记录含其他条目，也不展示、不加载，保留设备上的原数据。普通文件预览与 NAS 组件的安装方式不变。

iOS 仅使用本版 App 内的六项及配套共享界面，核对随包清单和内容后打开。缺损时仅能从本版资源恢复，无法恢复就提示无法打开。搜索只筛选本地目录。旧安装记录、缓存、测试选择和来源不作为加载依据，也不清除这些数据或用户排序。没有手机测试、下载来源、在线安装、更新、重下或远程恢复入口。版本变更随 App 交付，NAS 服务访问与组件准备保持独立。

### 后续增加小程序

1. 在 [miniapps/src](../miniapps/src/) 增加页面、预览数据和翻译。在[构建入口](../miniapps/scripts/build.mjs)登记稳定的 ID 与页面名称。
2. 同步[多语言目录](../miniapps/catalog.json)和[版本表](../miniapps/embedded-version.json)。确定原生桥接能力、权限、兼容版本以及缺少服务端能力时的提示。
3. 完成开发并确认随包交付后，再把 ID 加入[交付清单](../miniapps/delivery.json)的 `ids`、KMP 默认列表和两端宿主。未完成的页面、专用依赖及资源留在发布仓之外。
4. 同步两端入口和[验收用例](acceptance.md)，核对离线打开、版本更新、权限和服务端能力。手机自带功能页，仍由管理员决定是否安装 NAS 端的可选服务。

### 品牌与协议

应用名称统一为 FlashNAS。名称、安装标识、发现服务和连接协议都无需用户选择。资源目录只提供本产品使用的数据。更新描述及设备协议中保留的 `brandId` 是兼容字段。
