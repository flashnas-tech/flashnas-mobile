# FlashNAS Mobile acceptance criteria

[简体中文](#zh-hans) · [Mobile design](design.md)

These are checks to run when validating the standalone mobile repository.

## Standalone builds and bundled resources

1. Check out the mobile repository on its own. Prepare a development build using local development settings, without selecting a brand or supplying feedback credentials. Verify that both platforms display FlashNAS and retain their package identifiers, connection protocol, discovery service, and existing data isolation rules.
2. Inspect Android and iOS resources separately. The delivery manifest, catalog, version manifest, and host support lists must contain only the six default mini apps. Each package also contains one copy of the shared UI. Compare resource manifests, versions, and the digest of every archive.
3. Verify that packaging stops if a page is missing, an ID is duplicated, a version is missing, an extra page appears in the release directory, or the shared package fails verification. Reinstalling resources must not downgrade a newer mini app already installed on Android. iOS retains existing records but runs only the bundled version.
4. Upgrade from an older catalog with extra entries, existing installation records, and a custom order. Search and sorting on both platforms must show only the default entries. Reject direct requests for details, loading, or updates for other IDs. Preserve user data on the device.
5. Verify that Markdown files retain ordinary file operations, audio files can still be previewed, and administrators can still prepare the NAS components for the default features.

## Local builds and Feedback

1. In a clean checkout, run `python3.12 tools/test_client.py` and `python3.12 tools/build_client.py both`. Check the Android APK and iOS app for the name FlashNAS and identifier `tech.flashnas.client`. Confirm that a second preparation leaves matching files untouched. A local edit must stop preparation before any missing file is copied.
2. Connect a local build to the same NAS with the same account. Verify that files, albums and transfers follow the same permissions as in the official app. If Feedback is unavailable, confirm that no report is sent and NAS access still works.
3. On Android, leave the test channel and verify that the app checks the signed stable update manifest.

## Changing the photo backup network setting

1. With Wi-Fi required, queue photos from two tags. On reachable cellular IPv6, turn it off. Verify the original IDs and confirmed offsets continue without a rescan or a second upload. Retry, reopen and restart. Switch tags and accounts, including a fresh account with no saved preference.
2. Turn the restriction back on during upload. Check that cellular sends stop, then reconnect over Wi-Fi, including LAN-only Wi-Fi. Recheck offline recovery, failed saves, charging rules, manual pause, cancellation and independent file transfers.
3. While a scan is registering more photos, compare the notification, backup page and account overview during Wi-Fi wait, disconnection, actual transfer and completion. Switch pages and accounts. Check that a stale scan cannot replace the latest status.
4. Change the Wi-Fi choice in both directions on a tag with no albums. Save sources, automatic backup and charging from an older form. Confirm the latest network choice survives and switching it alone never submits draft sources or a destination.

## Reinstalling and changing phones

- Check the feedback projection under heavy enqueue traffic. Include a pending first request, a slow successful batch, a cache hit, a verified skip, a new upload and a pause. Check the byte budget and the absence of sensitive fields.

- Reinstall and select both sources again. Repeat with a different device ID, phone model, shared directory, custom tag, and a pre-upgrade queued task with no transfer ID. The same directory, filename and byte count must result in zero file bytes sent, including different content of equal length. Preserve the original album ID and a changed NAS display name.
- Rename one photo, change its directory or add a new photo. Upload only confirmed missing targets. For a different size at the same path, verify that the phone file replaces the NAS file in place with no extra copy. Missing or changed revisions must prevent an unchecked overwrite. A missing album membership requires only an association and confirmation. Check separate virtual albums pointing to one file. Never remove existing files or albums.
- Check 4,095 eligible paths in 41 batches of at most 100, with separate batched membership checks, no album member pages, no sibling search and no content fingerprint. Verify cancellation, access denial, malformed results, stale IDs, task retry, root and account switches, and real transfer checkpoints. Check the three status surfaces against actual bytes sent.
- An official test or stable build must include the matching phone feedback configuration. Check the final signed package and distinguish configuration from a successful submission.

## Platform coverage

Run checks 1–7 in the next section on both Android and iOS. For check 8, verify notification handling and separate confirmation of NAS test participation on both platforms.

- On Android, verify that the existing phone test releases, download sources, and mini app updates remain available. Changing the phone’s selection must not automatically change the NAS setting. Handle notification permission according to its state on Android 13 and later. On earlier versions, open system settings.
- Only iOS needs the check that online distribution of mini apps on the phone is disabled.

## Photos, connections, and accounts

Check entry points and outcomes on narrow screens, with large text, with a screen reader, and in all 16 languages. For account-related actions, cover device changes, account switches, signing back in to the same account, cancellation, and late responses.

1. **Media filters and grid levels.** Start in Photos view and select All media, Photos, Videos, Favorites, and motion photos in turn. Alternate between Months, Days, and Photos, then repeat selections. Check that the category, count, first window, and selection agree. Simulate an older device, sparse matches, slow requests, zero results, and failures. Keep loading and retry states visible when applicable. Reselecting a level must not repeat a query. A refresh of the same category must preserve photos and position until it succeeds. Keep retry available after failure. Check **More → Select**.
   - **Menus.** On both platforms, verify that there are always exactly two independent dropdowns on narrow screens, in landscape, on unfolded devices, in split screen, on extended displays, and with large text. The right control shows only the current level when closed. When open, it lists **Jump to year…** without a checkmark, a divider, then Months, Days, and Photos. Check only the current level. Compact uses the Months label. On iOS, date headings align left and omit repeated counts.
   - **Returning to photos.** In Months view, scroll across 192-item boundaries and back over several screens. Compare the first frame at the original position with the settled frame. Exclude date headings and empty cells at the ends of groups. For previously visible photos that are still valid, record missing cells, disk reads, and downloads.
   - **Year picker.** From Months, Compact, Days, and Photos, jump directly to a year in All, in one album, and with different filters. Opening the ordinary menu must make no query. Online, each explicit entry into the year picker fetches one fresh summary. Show only years with content, newest first, without counts. Mark the year of the first visible media item on the original screen. Check long-list scrolling, screen readers, reselecting the current year, first and last years, a year with only one photo, scrolling across years, cancellation, and returning from preview. The heading and first row belong below the fixed controls. Restore a legacy Years view as Months with the same media anchor. Further pinching inward must not open a year grid or the picker.
   - **Timeline changes.** Simulate additions from another device, a new year, offsets shifting within and across pages, unknown dates, and time zones that change the year. Fetch only the destination window and keep the original grid usable while waiting for the summary or destination. On conflict, recalculate once for the same year. A second conflict, missing year, empty year list, or failure must never cause a jump to the wrong place. Interleave year changes, scrolling, level changes, account switches, leaving the page, and slow responses. Offline, check a complete cache hit, a missing summary, and a missing window. None may trigger a network request.
   - **Pinch gestures.** On a standard phone, a wide screen, and in split screen, pinch away from the center. Move the midpoint, pause, reverse, cross a threshold and return, exceed both limits, cancel, add a third finger, and interrupt a pending transition. Check frame by frame that the same photo stays under the fingers. Near a date heading or an empty cell in the last row, use the closest valid cell. The entire grid follows the gesture. Between release and the first frame of the next layout, the grid must neither flash back to its original scale nor jump to the top. Late responses cannot override a later selection.
   - **Fast scrolling.** In Months view, record actual displacement, frame times, cells drawn, and missing photos during fast scrolling and reversals. Distinguish first generation, reopening with existing thumbnails, memory hits, and revisits after exceeding local cache capacity. Do not replace a photo already displayed with a placeholder.
2. **Add computer.** Check icon and title alignment across all four rows. Deny camera access, then choose an image. Cancel image selection, cancel the camera, leave the scanner, deliver stale results after returning, and reopen the scanner before an earlier request finishes. Try pasting a valid link, empty content, an image, multiple items, and invalid text. Read a single text link only on explicit paste. Distinguish the absence of a link from an invalid link.
3. **P2P and addresses.** Verify the single applicable P2P action and its result with nothing saved, a saved value, a cleared value, a busy operation, insufficient permissions, and no network. Cancelling a clear must make no changes. Confirmation affects only the target NAS. Tap LAN and public addresses to open a browser and use Copy to obtain the original full address.
4. **Sign-out.** Check the positions and accessible names of the sign-out controls in the drawer and on **Me**. Cancel, then confirm at each entry point. Switching accounts invalidates an earlier confirmation.
5. **Collections.** On iOS, open **+** and check the order and icons for collection creation, album creation, and upload. Cancelling preserves the original navigation level. Verify that **+ → New collection** and the stack icon to the right of **My albums** on iOS open the same creation form. Check empty collections, multiple albums, management, and editing.
6. **Task history.** Combine type and status filters. Cover an empty list, active tasks only, history only, and mixed selections. Check selection, clearing, confirmation counts, and back navigation. On iOS, empty task and backup lists have no extra dividers. Backup switch labels align. Filters and pagination do not change the total or backup summary on **Me**. Check the alignment of labels and values for display mode and language, and confirm that About includes the app name. List changes must not expand the confirmation scope. Clearing history retains files and other tasks.
7. **About and contact.** Check both entry points and verify that feedback from the phone works without a NAS login whenever the phone supports it.
   - Create submissions as a member and an administrator on the same NAS. Both phone and NAS logs start unchecked. Both roles can explicitly ask the current NAS to send redacted diagnostics. Leaving that option unchecked creates no NAS job. The phone must never display or download raw NAS logs.
   - After switching accounts, verify that the user cannot see, open, retry, or remove another account’s records. Switching back shows only that user’s receipts. Combine cases where the phone lacks support, the phone submission has been accepted, the NAS has accepted its job, a response is lost, or one side fails.
   - On iOS, verify that successful submission removes the body text and removal action. Reopening must not restore the text. A queued NAS submission offers only a status check on reopening. A failed status check is recoverable. Show a distinct notice for a removed attachment.
   - Check transitions between sending stages, navigation away and back, and reduced motion. A queued job must not appear uploaded. Retrying must not resubmit to a side that already accepted the job. Verify export, copying the email address, creating a submission, and removing a record.
8. **Notifications and test releases.** Check permission before any request, on the first request, after denial or approval, after disabling system notifications, and on return from settings. An in-app explanation does not count as a system permission request. Ordinary users cannot change NAS test participation. Administrators must confirm the target when joining or leaving. Cancellation makes no changes.
   - On iOS only, prepopulate a previous test source, a newer version, a version with the same number but different content, old actions, and custom ordering. Verify that the six mini apps and shared UI open only according to the bundled manifest. Do not fetch damaged content over the network. Settings, About, search, details, retry, and direct calls must not distribute mini apps. Preserve old data and allow administrators to prepare NAS components.

## Returning to photos, refreshing, and identifying accounts

1. In Months view, check memory hits, scrolling back after memory eviction, and restarting with data retained. When a batch read finds valid local thumbnails, do not download or decode the regular images again. Make one missing cell slow to load and verify that the rest appear first. Change versions, revoke access, clear a directory, and switch accounts. Never reuse an old image outside its valid scope.
2. Inspect pull-to-refresh and menu refresh in Files and Photos frame by frame. Also inspect year selection in Photos. Record gestures, actual read start and end times, and request counts. Check narrow screens, landscape, unfolded devices, split views, and right-to-left layouts. Show one blue line just below the title, 2 dp or 2 pt high, anchored at the physical left edge of the pane. Leave space between the two menus.
   - Pull halfway, hold at the threshold for one second, pull farther, then reverse below the threshold and release. The line should reach about 12%, hold at 24%, remain at 24%, and then shorten with the gesture. A release below the threshold or a system cancellation must trigger no request, even later. A subsequent valid pull triggers exactly one refresh.
   - Release at the threshold. Start the read immediately in one case and several frames later in another. While waiting and during the first 200 ms of the read, the same 24% line stays visible without a missing frame, retraction, or overlap. End reads at 199, 200, and 201 ms and check the frame in which the decision is made. Never flash the indicator after completion. A short read without a gesture shows nothing.
   - Keep each kind of read running for at least six seconds. If still reading at 200 ms, continue from 24% after a gesture or start at 4% without one. Around 1.3 seconds, the respective lengths should approach 59% and 49%, then tend toward 94% without reversing. Overlapping reads do not restart the line. Fade in place over 120 ms when the last read finishes. Remove the line immediately on page exit or account switch. With reduced motion, hold the read indicator at 24% and remove it immediately on completion. Screen readers must not announce the drawn percentage.
3. On iOS, sign in to accounts with identical names on the same NAS and on different NAS devices. Search by `#` followed by the account number. Check the current-account marker, the information button’s announcement, long names, and empty nicknames. Verify that the marker follows the selected account.

## Syncing one phone folder with multiple NAS devices

1. Use two isolated NAS devices and test directories. Set up the first normally and reuse the same phone folder for the second. Check the two locations and notices about propagation and switching accounts. An unchecked confirmation, cancellation, a changed location, or reuse of a previous choice after reselection must never create a sync. Submit only the current selection and confirmation.
2. Change a test file on each side. Compare content across the phone and both NAS devices. Verify one folder ID and a single index. Pause, resume, disconnect, switch accounts, and remove the original member. Remaining valid members can still sync. An invalidated account cannot rejoin automatically through a matching name or a new login.
3. On iOS, try a single intact legacy marker, a foreign marker, conflicting markers, and a damaged marker. Only a verifiable legacy marker may lead to separate confirmation. Cancelling selection or leaving the page releases temporary access. Returning to details for a folder that has not joined requires confirmation again.

## Deleting synced folders on a NAS from Android

1. With an isolated account and unused directories, prepare a sync root with no participating devices, a parent containing two sync roots, an ordinary sibling directory, and an ordinary item inside a sync root. Try moving to trash and deleting permanently from a menu, by swiping, and through multi-selection. The first two targets each require a single confirmation explaining the impact. Check each root’s path, device count, and deletion method. Going back, using system Back, or switching accounts submits nothing. Deleting an ordinary child leaves its parent syncing.
2. Select ordinary files together with a parent directory. Nothing changes until the entire selection has been checked. Confirmation submits a single background job. No deletion may occur until all affected local syncs have stopped. Acceptance by the server does not imply completion. Disconnection, offline peers, and leaving the page must not cause another deletion attempt. A failed move to trash must never become permanent deletion.
3. Simulate a preflight timeout, insufficient permissions, an unsupported older NAS, a scope change, replacement by another item of the same name, repeated taps, a lost submission response, incomplete sync shutdown, stopped sync without deletion, partial deletion, an interrupted job, and unknown status. Return to the previous safeguards only if the method is explicitly unavailable. The original job must remain queryable. An identity or count mismatch precludes success. Switching devices or signing in again must invalidate the old confirmation and prevent stale results from replacing the new directory.
4. Check ordinary deletion, trash cleanup and restoration, and directory and cache refresh after confirmed success. Cover system and in-app trash, long paths, all 16 languages, narrow screens, large text, and screen readers. Restoring files must not restore syncing.

## Android notifications and accounts

1. Enable sync for account A on the first device. Switch to account B on that device with no sync or uploads, then switch to a user with the same name on another device. While unlocked, verify the device, account, and status of each task. No obsolete notification should remain once its reporting period ends. Public lock-screen content must reveal no identity, path, or progress.
2. Interleave syncs, uploads, downloads, backups, sign-out, signing back in to the same account, and outstanding callbacks. Recovery, teardown of an old service, and delayed publication must not replace a newer notification. Taps must respect ownership without switching accounts. Confirm that background tasks and authorized shared folders remain intact.
3. Use two accounts with identical names on different devices in a shared sync. Give one account multiple directories. Switch to a third account that is not syncing. Verify that notifications group actual participants, counting each device and account pair once. Revoking one participant invalidates its old identity and tap action. Hide the subtitle and verify that the device and account remain identifiable.

## Switching accounts and required password changes on Android

1. As an administrator, add a user on the same NAS and sign out. Choose the original account under **Previously connected computers**. Enter and reveal a password, change the username, then restore the original name. Both changes must clear and hide the password. Sign in with the new account without rediscovering the device. The previous account’s files, albums, tasks, and offline content must remain separate.
2. Trigger a required password change at first sign-in and during use. All three fields start empty and concealed. Each has independent visibility. A blank field or mismatched new passwords blocks submission. Enter a wrong current password and submit. All fields must be concealed. Correct the error and retry. Repeated taps submit only once.
3. Leave via the top-left back button, system Back, and **Sign out**, both while entering text and after failure. On return to the same NAS, keep only the current username. Do not report an expired login. Switching accounts, re-entering the page, or cold-starting the app must not bypass the required change. Return to the device list if the original device cannot be verified.
4. After a password change, check the device and account used for automatic sign-in. Sign out and sign back in with the new password. Simulate a successful change followed by failed automatic sign-in and verify the prompt to sign in manually with the new password. Return to the administrator account and check its original records. Late sign-in responses cannot override the current account. Check fields, accessible names, errors, and buttons in all 16 languages.

## Android task history

1. In all 16 app languages, check the accessible name of × on active and paused tasks, the details action, and the confirmation button. All three must clearly mean **Cancel task**. Going back, tapping outside the dialog, or closing details leaves the task unchanged. After cancellation, the record remains in **All** and **Cancelled**. Removing the record preserves saved files.
2. Mix finished and cancellable tasks. Hide × when none can be cancelled. For one, show a single-task confirmation with the task name. For several, include the cancellable count in the title, use the app language’s plural rules, and label the button for multiple tasks. Cover 2, 5, 11 through 14, 21, and 22 in Russian, Ukrainian, and Polish. Recount if a task finishes during confirmation without expanding the selection.
3. On narrow screens and with large text, long translations must wrap and both confirmation and back actions must remain reachable. **Cancel all** on the backup page keeps its current-account scope. Preserve ordinary **Cancel** labels and the wording of **Remove record** in history.
4. Pause all backups. From task history, resume two files individually from different checkpoints and retry a single failure. Each time, only the chosen item runs. Other paused items, scanning, and registration of new items stay paused. Check the list, details, reopening the queue, and process restart. Verify that other accounts on the same NAS and other NAS devices are unaffected. Separately confirm that resume and retry from the backup summary notification still apply to the batch.
5. Interrupt the process while a batch pause or cancellation is being written. Reopen the app and confirm that it finishes the operation and can pause the batch again. Cancelled records cannot resume directly. Rescanning with a cancellation record present must not create a new task. Remove the individual record and verify that only readable originals still in selected sources with no successful backup mapping can be registered again. Ordinary uploads and saved files remain unaffected.

Verify that leaving testing hides local installation. Check equal and higher versions with matching signatures, a downgrade, a different package, a mismatched signer and a damaged APK. Only the first two may reach Android confirmation. Cancel and deny permission separately. Verify that accounts, album selections and pending backups survive an approved replacement.

## Android update sources

1. Under **Me → Settings**, verify stable shows only the primary site with no picker, including after upgrading from a saved GitHub choice. On test releases, select Automatic, the primary site, and the backup site. Switch between stable and test channels, switch back, and reopen the app. Each channel must retain its choice. In all 16 languages, the read-only download source in About uses the same wording as Settings.
2. Check the selection before and during an update check, when up to date, when an update is available, while downloading, during installation preparation, when requesting installation permission, and after failure. Automatic mode must display **Automatic** whether it reaches the primary site or falls back to the backup site. Manual mode requests only the selected site and retains the choice alongside any error.
3. If the current channel has no enabled sites, the selector cannot expand and About displays **Not available yet** only once. Earlier requests must not override the new choice after a switch.

## Android remote access

1. As an administrator on a home network with no other remote connection enabled, follow the [remote access instructions](design.md#android-remote-access) to configure a dedicated tunnel. Verify that the copied origin matches the address supplied by the current NAS. Show a usable HTTPS address only after the NAS verifies the connection.
2. Use both the app’s Paste action and system paste to enter a full token and each supported one-line installation command (`cloudflared.exe service install`, `cloudflared service install`, `sudo cloudflared service install`). Show only the extracted token in the editor. Never execute the command or include it in the data submitted to the host. Do not send credentials to an older NAS or through a host without the required protection. Also reject invalid origins, commands with asterisks or extra arguments, concatenated input, and API tokens. Clear the token on submission, leaving the editor, or loss of administrator access. Do not reuse results after a device or account switch. Check that requests contain no plaintext token and that logs, saved views, and persistent drafts contain no token.
3. Stop ZeroNews, ngrok, and Cloudflare separately. Leave and reopen the page, then restart the NAS. Verify that only the target connection loses automatic startup. Other connections remain unchanged. Saved authorization must work when re-enabling the connection. Simulate a lost stop response. Report success only after confirming that the target has stopped and its automatic startup is disabled.
4. On the same mobile network, stop Tailcat first, then ZeroNews, leaving only ngrok. Simulate HTTP 404 at an old address. A read-only request may use a newly verified address for the same NAS. Never replay a write. If the original address still identifies the same device, retain the application error. Responses from the wrong device, rate-limited requests, or requests from an earlier network or account must not override the current state.

---

<a id="zh-hans"></a>

# 移动端拆分验收用例

以下是待执行的验收条件。

1. 独立检出手机仓，使用本地开发配置准备开发构建，无需指定品牌或提供反馈材料。两端均显示 FlashNAS，包名、连接协议、发现服务和现有数据隔离规则保持不变。
2. 分别核对 Android 与 iOS 的应用资源。核对清单、目录、版本表和宿主支持列表均仅含六个默认项。包内另有一份共享界面。对比资源清单、版本和每一份归档的摘要。
3. 在发布目录中缺一页、重复 ID、遗漏版本、混入额外页面，或共享包校验失败时应中止。Android 已安装的更高版本不因重装资源而降级。iOS 保留原记录但只运行随包版本。
4. 用包含额外条目的旧目录、已装记录和自定义排序升级。两端搜索和排序只显示默认项，直接请求其他 ID 的详情、加载与更新均被拒绝，不清理设备上的用户数据。
5. Markdown 文件保留普通文件操作，音频文件仍可预览。管理员仍可为默认功能准备 NAS 组件。

## 本地构建与反馈

1. 在干净的仓库依次执行 `python3.12 tools/test_client.py` 和 `python3.12 tools/build_client.py both`。核对 Android APK 和 iOS 应用都叫 FlashNAS，标识均为 `tech.flashnas.client`。重复准备时相同文件保持不变，有本地差异时应在补齐任何缺件前停止。
2. 使用同一账号连接同一台 NAS，核对自编版与官方版访问文件、相册和执行传输时遵循相同的权限规则。反馈不可用时，确认没有发送报告，NAS 访问正常。
3. 在 Android 上退出测试通道，确认应用校验正式版更新清单的签名。

## 切换相册备份网络条件

1. 开启仅 Wi-Fi，保留两个标签的原任务。在蜂窝 IPv6 直连可用时关闭限制。核对原 ID 和已确认断点继续，不重扫或重复上传。覆盖重试、重进、重启、切标签和换账号，新账号默认仅 Wi-Fi。
2. 传输中重新开启限制，确认蜂窝停止发送。恢复 Wi-Fi 后续传，含仅局域网可达的 Wi-Fi。再测断网恢复、保存失败、充电条件、手动暂停、取消和普通传输互不影响。
3. 扫描仍在登记时，在等待 Wi-Fi、断网、真正传输和完成各阶段核对通知、备份页、「我的」。换页、换号和返回时不能出现旧扫描覆盖当前状态。
4. 在没有来源的标签下分别开、关仅 Wi-Fi，再用旧表单保存来源、自动备份或充电条件。核对网络选择保持最新，单独切换网络也不会提交来源草稿或目录。

## 重装与换机备份

- 用大量入队记录干扰反馈导出，覆盖首个请求未返回、慢查成功、缓存命中、跳过已核实原件、新上传和暂停。检查字节预算和敏感字段过滤。

- 重装后重选两本相册，再换设备标识、机型，覆盖共用目录、自定义标签及升级前没有上传会话的旧任务。目标目录、文件名和字节数相同应发送零字节，包括内容不同但大小相同的样本。保留原相册 ID 和用户在 NAS 上改过的显示名。
- 改名、换目录或新增一张照片，只上传确认缺失的目标。同路径大小不同，用手机文件覆盖 NAS 原文件，保持一份。缺少版本或覆盖前版本变化时不得直接覆盖。只缺相册关联时只补关联并复核。不同虚拟相册可共用同一文件，不删除原件和相册。
- 4,095 个符合条件的目标路径分 41 批，每批最多 100 项，另按批核相册关联。整册成员翻页、查找本机其他照片、计算内容指纹均为零。覆盖取消、拒绝访问、异常响应、文件 ID 变化、重试、切换根目录或账号和已有断点，三处状态对照实际发送字节。
- 官方测试包和正式包均须包含匹配的手机反馈配置。核实最终签名包，并分别记录配置和实际提交结果。

## 双端一致性

Android 与 iOS 均核对下文第 1 至 7 项，以及第 8 项中的通知与 NAS 测试独立确认。Android 另核对手机端原有测试、下载来源和小程序更新仍可用，改变手机选择不能默认改变 NAS。Android 13 及以上按通知权限状态处理，早期版本进入系统设置。仅 iOS 核对停用手机端在线分发。

## 相册、连接与账号操作

在窄屏、大字号、读屏和全部 16 种语言下核对入口与结果。涉及账号的操作均覆盖切换设备、切换账号、同账号重登、取消和旧回包。

1. 在照片档依次选全部媒体、照片、视频、收藏和动态照片，交错切换月、日、照片，再重复选择。核对分类、计数、首窗与选中态一致。模拟旧设备、稀疏匹配、慢请求、零项和失败。等待和重试始终可见，重选不重复查询，同类刷新成功前不撤图、不丢位置，失败仍能重试。检查「更多 → 选择」。两端核对窄屏、横屏、折叠展开、分屏、扩展屏和大字下始终只有两组独立下拉。右侧只显示当前档，展开后首项是无勾的「跳转到年份…」，分隔线后依次为月、日、照片，只有当前档带勾。紧凑按月标示。iOS 日期左对齐且不重复显示数量。在月档跨 192 项边界和多屏往返，对比回到原位首帧与稳定帧。剔除日期标题及组尾空位，按已见且仍有效的图片记录缺格、磁盘读取和下载。
   - 在全部、单册和不同筛选下，从月、紧凑、日、照片直接选年。普通菜单不查询，在线每次显式选年只取一次新摘要。只列有内容的年份，倒序、无数量，标记原屏首个可见媒体的年份。核对长列表滚动、读屏、同年重选、首尾年、仅一张的年份、跨年连续滚动、取消和预览返回。标题和首排应在固定栏下。旧年档恢复月，保留媒体锚点，继续缩小不能进入年份墙或选年表。
   - 模拟异机补照、新年份、同页及跨页偏移、未知日期与时区跨年。核对仅取目的窗口，摘要或目标未就绪时原网格可用。目标冲突只按同年重算一次，再冲突、年份消失、无可选年或失败不误跳。交错选年、滑动、切档、切号、退出和慢响应。离线分别验证完整命中、缺摘要和缺窗口，均不发网络请求。
   - 直板、宽屏与分屏分别偏心捏合，移动中点、停顿、反向、越线退回、两端越界、取消、加入第三指和中断等待。逐帧核实手指下的同一张图、日期旁和末行空位的最近有效格。整片网格跟手，松手到新布局首帧之间不闪回原倍率、不跳顶，慢响应不能覆盖后续选择。
   - 记录月档快滑及折返时的有效位移、帧时间、格子绘制和缺图。分开核对初次生成、已生成后的重开、内存命中和超过本机缓存后的回访。不能用占位图代替已显示的照片。
2. 核对添加电脑四行的图标和标题基线。拒绝相机后选图，取消选图、取消相机、退出扫码、返回后送达旧结果以及旧请求结束前再次进入。分别粘贴有效链接、空内容、图片、多项和无效文本。仅主动粘贴时读取单条链接文本，区分没有可粘贴的链接和链接无效。
3. 分别在未保存、已保存、已清除、忙碌、无权限和断网下核对 P2P 唯一可用动作及结果。取消清除不得写入，确认只影响目标 NAS。点局域网或外网地址打开浏览器，点复制取得原完整地址。
4. 核对抽屉与「我的」退出入口的位置和读屏名称。两处先取消再确认，切号后旧确认失效。
5. 在 iOS 展开「＋」，核对集合、相册和上传三项的顺序与图标，取消后原层级不变。检查「＋ → 新建集合」及 iOS「我的相册」标题右侧叠放图标打开相同的创建页，核对空集合、多本相册、管理和编辑。
6. 交叉筛选类型与状态，覆盖空列表、只有在途、只有历史和混合选择。核对选择、清除、确认数量和返回。iOS 检查任务与备份记录空态无多余横线，备份开关文字对齐，筛选和翻页不影响「我的」总数和备份摘要，显示模式和语言两侧对齐，关于行包含应用名。列表变化不得扩大确认范围，清除后保留文件与其他任务。
7. 核对关于与联系入口。未登录 NAS 也能按手机端能力反馈。分别用同一台 NAS 的普通成员和管理员新建反馈，手机和 NAS 日志默认均不选。两种账号均可主动勾选当前 NAS 代传脱敏诊断，未勾选不发起 NAS 任务，手机不显示或下载 NAS 原始日志。切换账号后不得显示、打开、重试或移除对方记录，切回只见本人回执。组合手机不支持、手机已收、NAS 已接手、回包丢失和单端失败。iOS 提交成功后核对正文和移除入口消失，重开不回填。NAS 排队单重开仅可查状态，查单失败仍可恢复，附件已移除单独提示。连续检查发送阶段切换、往返与减少动态效果。排队不报上传完成，重试不重复发送已接手端，导出、复制邮箱、新建和移除可用。
8. 核对通知未申请、首次申请、拒绝、授权、关闭系统通知和设置返回。应用内说明不能算作系统申请。普通用户不能更改 NAS 测试，管理员加入和退出均须确认目标，取消不写。仅 iOS 预置历史测试来源、更高版本、相同版本不同内容、旧操作和旧排序，核对六项与共享界面仅按包内清单打开，损坏时不联网获取。设置、关于、搜索、详情、重试和直接调用均无分发行为。旧数据保留，管理员仍可准备 NAS 组件。

## 相册滚回、刷新与账号识别

1. 分别在内存命中、超出内存后滚回、保留数据重启后观察月档。有效微图在本机批量命中时不再下载或解码普通图。让一格缺失且返回慢，其余格子先显示。再测版本变化、撤权、清理目录和切换账号，旧图不得串用。
2. 在文件和相册分别逐帧核对下拉、菜单刷新和选年读取。记录触摸、实际读取起止时间与请求次数。检查窄屏、横屏、折叠展开、分栏和右到左布局，标题下沿只允许一条高 2 dp 或 2 pt 的蓝线，左端贴内容栏物理左缘，两个菜单之间留空。
   - 下拉到一半、达标后停留一秒、继续下拉、回拉到不足再松手，分别检查约 12%、24%、24% 和随手势缩短。未达标或系统取消时不请求，也不迟发。取消后再次正常下拉只刷新一次。
   - 达标松手后分别立即读取和延迟数帧读取。等待期间和实读未满 200 ms 保持同一条 24% 的线，无断帧、回缩或叠线。分别在 199、200、201 ms 结束，按实际判定帧核对。已结束时不补闪，无手势短读完全不显示。
   - 两种入口各持续读取 6 秒以上。实读满 200 ms 仍在读时，有手势从 24% 续接，无手势从 4% 开始。约 1.3 秒时分别接近 59% 和 49%，之后渐近 94%，不折返。重叠读取不重新起步，最后一项结束时原位淡出 120 ms。离页或切换账号立即撤下。减弱动态时读取提示固定 24%，结束即撤，读屏不播报绘制比例。
3. iOS 在同一台和不同 NAS 登录同名账号，按 #编号 搜索。检查当前标记、信息按钮朗读、长名称及空昵称，切换后标记随之更新。

## 同一个手机文件夹同步到多台 NAS

1. 用隔离的两台 NAS 和测试目录。第一台普通添加，第二台复用手机上的同一个文件夹。核对两处位置、传播提示及切号提示。未勾选、取消、换址、重选后使用上一次选择均不得创建。只提交本次选择和确认。
2. 两端各改一份测试文件，核对手机和两台 NAS 的内容、同一文件夹标识和单份索引。分别暂停、恢复、断网、切换账号和移除原成员，剩余有效成员仍可同步。失效账号不能因同名或重登自动重新加入。
3. iOS 分别检查完整单一旧标记、外来标记、冲突和损坏。只有可复核的旧标记能进入独立确认。取消选择和离开页面后释放临时访问，恢复未加入的详情时重新确认。

## Android 和 iOS 清除有同步关联的本机账号

1. 同一手机目录连接两台 NAS，另一台手机也参与第一台 NAS 的同步。取消清除不变更登记。确认后只撤销第一台 NAS 上目标账号的本机登记，原目录、其他手机和第二台 NAS 的同步继续保留。重启后复核剩余成员的同步和索引。
2. 在断网、登录过期、成员变化和解绑回执丢失后重试。未确认前保留本机账号和文件，重试不误撤新的登记。原账号无同步关联时仍可离线清除。
3. 模拟索引占用和迁移中断，检查可恢复性。保留待保存文件与待处理任务的原有确认。最后一名成员退出后，仅清理应用私有同步资料。

## Android 删除 NAS 上的同步文件夹

1. 用隔离账号和空闲目录分别准备零参与设备的同步根、包含两个同步根的上级、普通兄弟目录和同步根内的普通子项。分别从菜单、侧滑和多选尝试移入回收站、彻底删除。前两种目标只弹一次带影响范围的确认，逐根核对路径、设备数和删除方式。返回、系统返回和切换账号均不提交。普通子项不停止上级同步。
2. 混选普通文件与上级目录。完整检查前无一项修改。确认只交一项后台任务。核实全部本机同步解除前没有删除。服务端接单不报完成，断网、其他设备离线和用户离开页面都不触发补删。回收失败绝不改为彻底删除。
3. 注入预检超时、无权、旧 NAS 不支持、范围变化、同名替换、重复点按、提交丢响应、未全部解除、已解除未删、部分删除、任务中断和未知状态。仅明确方法不存在才回原保护流程。原任务可查，任务身份或计数不符不得报成功。切换设备或重登后不提交旧确认，不覆盖新目录。
4. 核对普通删除、回收站清理与恢复、真实成功后的目录和缓存刷新。分别用系统回收站和应用回收站、长路径和全部 16 种语言检查窄屏、大字号与读屏。恢复文件不恢复同步。

## Android 通知与账号

1. 设备甲账号 A 启用同步，切换到同设备未启用同步和上传的 B，再切到另一设备的同名用户。解锁时核对任务对应的设备名、账号名和状态，无有效窗口时没有旧通知。锁屏公开内容不露身份、路径或进度。
2. 交错同步、上传、下载、备份、退出、同账号重登和未结束的旧回调。恢复、销毁旧服务或延迟发布均不覆盖新卡。点按归属正确，不自动换号。核对后台任务和已授权共享目录未被误取消。
3. 两台设备的同名账号共享同步，其中一个账号有多个目录。切到没有同步的第三个账号，检查实际参与者逐组显示、同一设备和账号只计一次。撤销一方后旧身份和旧点按失效。隐藏通知副标题后仍能辨别设备与账号。

## Android 换账号与强制改密

1. 管理员在同一台 NAS 添加用户并退出。从「连接过的电脑」选原账号，输入并显示密码后修改用户名，再改回原名。每次改动后密码都为空且隐藏。无需重新发现设备即可改用新账号登录。核对原账号的文件、相册、任务和离线内容不会出现在新账号中。
2. 分别从首次登录和使用中要求改密进入。核对三框初始为空且隐藏，各自显隐互不影响。留空或两次新密码不一致时不能提交。故意输错当前密码，提交后各框均隐藏，收到错误后可改正重试。连续点击只提交一次。
3. 分别用左上角返回、系统返回和「退出登录」离开，覆盖输入中和失败后。回到原 NAS 时只保留本次用户名，不提示登录失效。切换账号、重进和冷启动都不能绕过改密。原设备无法确认时回到设备列表。
4. 改密后核对自动重登的设备和账号，再退出并用新密码登录。模拟改密成功后重登失败，按提示用新密码手动登录。切回管理员核对原记录，迟到的登录结果不能覆盖当前账号。用全部 16 种语言核对字段、读屏名称、错误提示和操作按钮。

## Android 任务记录

1. 在全部 16 种应用语言下，核对进行中和暂停任务行的 × 读屏名、详情操作和确认按钮。三处均明确为取消任务。点「返回」、点框外或关闭详情不改变任务。确认取消后，记录仍在「全部」和「已取消」，移除记录后已保存文件仍在。
2. 混选已结束和可取消任务。可取消数为 0 时不显示 ×，为 1 时显示单条确认和任务名。多条时标题含可取消数，按应用语言选用复数形式，按钮表示多条。覆盖 2、5、11 至 14、21、22，核对俄语、乌克兰语和波兰语。确认期间有任务完成时重新核对数量，不扩大选择范围。
3. 在窄屏和大字号下核对长译文能换行，确认与返回均可点击。备份页「全部取消」保留当前账号范围，普通弹窗的「取消」及历史记录的「移除记录」用词保持不变。
4. 整批暂停后从任务记录逐条继续两份带不同断点的文件，再单独重试一条失败备份。每次核对只执行所选项，其他暂停项、扫描与新登记保持暂停。覆盖列表、详情、重新打开队列及进程重启，核对同一台 NAS 的其他账号和其他 NAS 不受影响。另验备份汇总通知的继续和重试仍作用于整批备份。
5. 在整批暂停或取消写入期间中断，重开后补完操作，再次整批暂停仍有效。已取消记录不能直接继续。保留记录再扫描时不重建，单独移除后只重新登记仍可读取、在已选来源中且无成功映射的原件。普通上传和已保存文件不受影响。

退出手机测试后不显示本地覆盖安装。验证同签同版、同签高版、低版、异包、异签和损坏 APK。仅前两项进入系统安装确认。分别取消和拒绝权限，核对原安装未变。确认覆盖后核对账号、相册选择和待备份队列。

## Android 更新来源

1. 在「我的 → 设置」核对正式版只显示主站且不可展开，升级前保存的 GitHub 选择也显示主站。在测试版依次选择自动、主站、备站。切换正式版和测试版，再切回并重开应用，核对两种通道各自记住选择。16 种语言下，「关于」只读的下载来源与设置用词一致。
2. 在检查前、检查中、已是最新、发现更新、下载中、准备安装、申请安装权限和失败时核对选择。自动模式命中主站或因不可用改用备站时均显示「自动」。手动模式只请求所选站点，失败仍显示原选择及错误。
3. 当前通道没有启用站点时，设置不可展开，「关于」只显示一次「暂未开放」。切换后旧请求不得覆盖新选择。

## Android 远程访问

1. 在没有启用其他远程线路的家庭局域网中，以管理员身份按[远程访问步骤](design.md#android-远程访问)配置专用隧道。核对复制的源站与当前 NAS 提供的地址一致。只有在 NAS 核实连接后才展示可用的 HTTPS 地址。
2. 用「粘贴」和系统粘贴分别输入完整令牌及官方单行安装命令（`cloudflared.exe service install`、`cloudflared service install`、`sudo cloudflared service install`）。编辑框只显示提取的令牌，不执行命令，提交给宿主的内容不含命令。旧 NAS、缺少保护能力的宿主、无效源站、带星号或附加参数的命令、拼接内容和 API Token 均不得发送凭据。提交、离开编辑页和失去管理权时清空令牌，切换设备或账号后不沿用旧请求结果。确认请求中无明文令牌，日志、保存后的页面和持久草稿均不含令牌。
3. 分别停用 ZeroNews、ngrok 和 Cloudflare，退出重进并重启 NAS。核对仅目标线路关闭自启，其他线路不变，已保存的授权可直接复开。模拟丢失停用回执，未确认目标线路已停且关闭自启前不得报成功。
4. 在同一移动网络中先停 Tailcat、再停 ZeroNews，只留 ngrok。模拟旧地址返回 404。确认只读请求可转到重新核实的同台地址，写请求不重放。若原地址仍能核实同一设备，保留业务错误。错设备、限流、切网及切账号后，旧请求不得覆盖当前状态。
