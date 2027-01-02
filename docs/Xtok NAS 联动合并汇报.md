# Xtok NAS 联动合并汇报

> 这是第一期合并时的历史记录。现在支持的来源、批量、进度、取消与同步等，见 [我的 NAS：使用说明与验收](Xtok%20NAS%20下载验收.md)。

## 1. 合并结果

两个仓库分别维护 Android 客户端和 NAS 服务端，通过 `/api/xtok` 联动；本次核对的是各自仓库内的功能分支，不是把两个仓库的源码合成一套。

| 仓库 | 合并方向 | 核对结果 |
| --- | --- | --- |
| Android：`fhyxz001/twAndroid` | `feat/xtok-nas-download-v1` → `main` | 本地 `main`、`origin/main` 和 `origin/feat/xtok-nas-download-v1` 均指向 `cb9b722`，功能已进入主分支。该提交相对其父提交涉及 17 个文件。 |
| NAS：`fhyxz001/twitter-ero-video-ranking-downloader` | `feat/xtok-nas-download-v1` → `master` | 本地 `master` 和 `origin/master` 均指向合并提交 `0f87af3`；功能提交 `1bfbc04` 是其第二个父提交。该合并相对原 `master` 涉及 6 个文件。 |

两个仓库的 `origin/*` 跟踪分支均有本地 reflog 的 `update by push` 记录。本次无法连接 GitHub 重新读取远端引用，因此以上结论来自本地 Git 历史和既有推送记录，不代表实时远端状态。没有重复提交、推送，也没有改写分支历史。

## 2. 已合入：NAS 代下载、查任务、直接播放

**Android 客户端**

- 「下载 → NAS」新增远程任务页和连接设置，可测试地址及密钥、查看任务状态，任务完成后直接播放 NAS 文件。
- 符合条件的 Pektino 视频可在菜单中选择「下载到 NAS」；可设为这类单条视频的默认下载方式，也仍可手动下载到手机。NAS 连接失败时会报错，不会悄悄改为手机下载。
- 此流程由 NAS 自己下载，手机只提交任务、查状态和播放，不需要另外配置 SMB 或 WebDAV。关闭 App 后，NAS 任务仍继续运行。

**NAS 服务端**

- 新增带令牌鉴权的 `/api/xtok` 接口：能力探测、提交单条下载、查询任务列表、提供已下载文件给客户端播放。
- 使用 SQLite 持久化任务；同一视频重复提交会复用已有任务或文件，不覆盖已有文件；进程重启后恢复未完成任务。第一期只接受受支持的 Pektino HTTPS MP4，不支持 HLS、远程批量、远程取消或分片续传。
- Compose 新增 `XTOK_API_TOKEN` 和挂载到 `/data/xtok-state` 的持久卷。部署时需要更新到包含新接口的容器镜像并配置令牌；单纯合并源码不会更新已经运行的容器。

## 3. 工作区另有改动：批量下载与批量上传，尚未提交

| 场景 | 当前本地改动 |
| --- | --- |
| 批量下载「喜欢」 | 新增批量确认入口，复用手机下载队列。跳过重复、已下载、已排队、无有效链接及本地/NAS 条目；暂停或失败的任务可重新排队，按实际提交数反馈。 |
| 批量将手机文件推到 NAS | 从「下载中心 → 已完成」进入「本地 → 已下载」，可多选视频、选择 WebDAV/SMB 目标目录后上传。OpenList 不直接上传；显示进度及成功/失败结果，可停止剩余操作，保留手机原文件和已完成上传，不覆盖 NAS 上的同名文件。 |

这批改动没有计入上面的已合并提交。「NAS 代下载」是 NAS 拉取在线视频；「推送到 NAS」是手机上传已有文件，两者走不同链路。

## 4. 验证与发布前检查

- **NAS 服务端：** `python -B -m unittest discover -s tests -v`，11 项通过，覆盖 Xtok 队列重启恢复、判重、失败重试和同名文件保护等。
- **Android 当前工作区：** `gradlew.bat --offline testDebugUnitTest`，109 项中 108 项通过。远程下载、批量下载候选、下载队列、NAS 库相关的 22 项全部通过。
- **Android 现有失败：** `DiscoverySessionTest.noBackgroundRequestsBeforeConfirmationOrAfterClosing` 在当前工作区失败；从 `cb9b722` 干净源码副本单独运行也在同一断言失败（预期 0 次、实际 1 次）。发现页回归应单独排查，不应把此失败归因于未提交的批量下载改动。
- **尚未验收：** 未部署容器，也未做真机联调。发布前按 [Xtok NAS 下载验收](Xtok%20NAS%20下载验收.md) 检查 App 关闭后任务继续、容器重启恢复及播放拖动；批量改动另按 [批量下载与 NAS 推送验收](批量下载与%20NAS%20推送验收.md) 验证 WebDAV/SMB、重名及中断场景。
