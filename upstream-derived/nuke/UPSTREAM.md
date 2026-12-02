# NukeApp 本地维护台账

> 本仓构建范围为 `:apps:module`（LSPosed）。项目介绍见 [README.md](README.md)，仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

## 基准

* 上游：<https://github.com/dartcv/NukeApp-OSS>（MIT）
* 基准提交：`22d272d5a5f25e23b4afa4a6e30832ebbac54ba2`
  （`fix(playback): hook the check that hides the progress bar`，2026-11-16 的 `dev`）
* 起点版本为 `0.1.2 / 6`。最后一次登记的上游合并到 `dev` 的 `c53c444`（2026-11-27）。
* 本地包版本以 [apps/module/build.gradle.kts](apps/module/build.gradle.kts) 和 [module.prop](apps/module/src/main/resources/module.prop) 为准，升版时同时对齐这两个文件。

本目录的源码和本地改动由主仓跟踪。对照上游更新时，使用独立的上游工作副本。

旧官方样本保存在本机 `cache/nuke/apk/nuke-base.apk`。DouAi 迁移与功能对照见 [FORK-NOTES.md](FORK-NOTES.md)，抖音双栏布局的静态证据与真机验证缺口见 [折叠屏聊天取证](artifacts/douyin-41.2-foldable-chat.md)。

## 我们相对基准改了什么

| 文件 | 改动 | 目的 |
|---|---|---|
| `feature/chat/streak/SelfSpeech.kt`（新） | 每账号 `speech.dat`：`本地日 → 会话ID`，留 7 天 | 记住“今天我在这个会话说过话” |
| `feature/chat/streak/StreakEngine.kt` | `tick` / `nextWakeAt` 增加 `skip` | 已发言的好友不写 claim、不发送；不算 pending（否则每秒空转） |
| `feature/chat/streak/AutoStreak.kt` | 观察聊天行、uid↔会话映射、跳过日志 | 用已有 `ChatAdapterEvents` 记录我方发言 |
| `test/.../StreakEngineTest.kt` | 新增 2 条用例 | 跳过后不写 claim；全跳过时 `nextWakeAt` 落次日 |
| `feature/feed/DownloadOriginals.kt` | `DownloadOriginalVideo` 增加 `source` 选项 | auto / play / h264 / h265 / download；只解析所选那一路 |
| `query/DownloadQueries.kt` | 新增 3 个字段查询 | `play_addr` / `play_addr_h264` / `play_addr_265` |
| `ui/hostsettings/HostFeatureLabels.kt` | 选项标签 + 新功能标签 | 设置页显示 |
| `res/values*/host_settings_strings.xml` | 新增文案（中/英） | 同上 |
| `feature/analytics/AnalyticsSink.kt`（新） | 接收端接口与 `AnalyticsVisit` | 与存储解耦，可单测；没有消费方的 `action()` 已删 |
| `feature/analytics/AnalyticsRecorder.kt`（新） | 观看会话的开启/关闭/可见时长/哈希 | 纯逻辑，可单测；暂停时切页不再计时（`playing` 状态） |
| `feature/analytics/SqliteAnalyticsSink.kt`（新） | SQLite 表：visits / daily / hours / ranks / collection | 本地账本，失败静默；未使用的 `actions` 表已删 |
| `feature/analytics/LocalAnalytics.kt`（新） | `@HookEntry` 功能，默认关闭；接 `FeedEvents` 的视频切换与播放/暂停 | 采集入口 |
| `feature/analytics/AnalyticsReport.kt`（新） | 只读查询：日汇总、时段 Top3、作者数 | 供设置页报告使用 |
| `ui/hostsettings/AnalyticsDialog.kt`（新）、`HostSettingsScreen.kt` | 报告对话框 + `DIALOG_FEATURES` 接入 | 点功能行打开统计 |
| `test/.../AnalyticsRecorderTest.kt`（新） | 6 条用例 | 时长、暂停不计、暂停中切页不计、首次播放前按播放中、无 id 不记、哈希稳定 |
| `settings/ModuleConfig.kt` | `preview()` + `ConfigImportMode`（REPLACE/MERGE）；解析与校验抽成 `read()` | 导入前可预览；默认仍是替换，旧调用不变 |
| `ui/hostsettings/HostSettingsViewModel.kt` | `PendingConfig` 状态；`importConfig` 只预览，`applyConfig(mode)` 才写 | 先预览后选择 |
| `ui/hostsettings/HostSettingsScreen.kt`、`HostSettingsActivity.kt`、`ModuleDebug.kt` | `ConfigPreviewDialog`（取消/合并/替换）+ 参数接线 | 同上 |
| `res/values*/home_strings.xml` | 预览文案（中/英） | 同上 |
| `test/.../ModuleConfigTest.kt` | 新增 3 条用例 | 合并保留未涉及的键；预览计数不写入；预览同样拒绝别的宿主 |
| `app/shared/integrity/HostApk.kt`（新） | 流式算宿主 APK 整包 SHA-256 + `HostVerdict`；`KnownHostApks.DIGESTS` 默认空 | 同版本号的改包能被识别（默认不启用、不读文件） |
| `app/tiktok/TikTokHostAdapter.kt` | 主进程启动时在 `diagnosticsWorker` 上校验并把结果写日志 | `host_identity verdict=… digest=… version=…` |
| `test/.../HostApkTest.kt`（新） | 6 条用例 | 摘要值、四种 verdict、大小写不敏感、缺文件、清单为空 |
| `app/shared/media/MediaSaved.kt`（新） | 保存完成广播；监听方要在 `save` 返回前取走字节 | 给上传之类的后续动作一个挂点，宿主的下载器不经过这里 |
| `app/tiktok/injector/AndroidMediaFiles.kt` | 保存成功后 `MediaSaved.publish(output, type)` | 文件在 finally 里删除，所以通知放在删除前 |
| `app/shared/net/WebDavClient.kt`（新） | Basic 认证、MKCOL（裸 socket，`HttpURLConnection` 不许该方法）、PUT、307/308 跟随且跨源不带凭据 | 纯 JDK API，可单测 |
| `feature/general/WebDavUpload.kt`（新） | `@HookEntry` 功能：地址/用户/密码/目录；保存后复制到缓存并单线程上传；32 MiB 上限；日志只写状态 | 把模块保存的文件自动传上 WebDAV |
| `ui/hostsettings/HostFeatureLabels.kt`、`res/values*/host_settings_strings.xml` | 功能与 4 个选项的中英文案 | 设置页可见可配 |
| `app/shared/media/DownloadQueue.kt`（新） | 2 线程 FIFO 队列、进度、取消、`TaskStage` 失败阶段、保留最近 20 条；`DownloadConsoles` 把队列发布给设置页 | D-4 的任务管理核心 |
| `app/tiktok/sdk/media/MediaFiles.kt` | `save(...)` 增加 `progress` 与 `cancelled` 两个默认参数 | 不改变既有调用方，新增的下载器可以上报/取消 |
| `app/tiktok/injector/AndroidMediaFiles.kt` | 下载循环里分块上报进度、按 `cancelled()` 抛 `DownloadCancelled` | 同上 |
| `app/tiktok/feature/feed/DownloadVideoWithName.kt` | 接管后改为入队（`DownloadQueue`），实现 `DownloadConsole` 并注册/注销 | 进度与取消对设置页可见 |
| `ui/hostsettings/DownloadTasksDialog.kt`（新）、`HostSettingsScreen.kt` | 任务列表（排队/进度/失败阶段/取消/清空），500ms 轮询快照 | 设置页点该功能即打开 |
| `res/values*/home_strings.xml` | 下载任务文案（中/英） | 同上 |
| `app/shared/media/Mp3Encoder.kt`（新） | jump3r `LameEncoder` 包装：分块喂 PCM、按需 flush；没有输入时 flush 直接返回 | MP3 编码不需要原生库 |
| `app/shared/media/VideoAudio.kt`（新） | `MediaExtractor` + `MediaCodec` 解码第一条音轨 → MP3 文件，返回时长或失败原因 | 视频原声导出 |
| `feature/general/SaveVideoAudio.kt`（新） | 监听 `MediaSaved` 的 video，复制后转 MP3，再 `saveFile` 到 `Music/douyin/audio` | D-5 |
| `MediaFiles.kt`、`AndroidMediaFiles.kt` | `save` 增加 `tree`（SAF 目录）参数；新增 `saveFile`；图片帖入口用 `ImageFolder.IMAGE` | D-4b |
| `feature/feed/DownloadVideoWithName.kt` | 同一入口接管图片帖（逐张 + 序号）、读 `tree` 选项 | D-4b |
| `ui/hostsettings/DownloadTasksDialog.kt` | 目录选择（`OpenDocumentTree` + 持久授权）、改回相册目录 | D-4b |
| `test/.../Mp3EncoderTest.kt`（新）、`DownloadVideoWithNameTest.kt` | 4 条编码用例；图片帖 2 条 | D-5 / D-4b |
| `feature/analytics/AnalyticsReport.kt` | `AnalyticsSummary.dayRows()`：日期升序 | 导出按日历阅读 |
| `ui/hostsettings/AnalyticsImageExport.kt`（新） | 画布渲染 PNG（标题 + 汇总 + 每日一行）写 `Downloads/Nuke` | S-4 |
| `ui/hostsettings/AnalyticsDialog.kt`、`values*/host_settings_strings.xml` | “导出图片”动作与结果提示 | S-4 |
| `test/.../AnalyticsSummaryTest.kt`（新） | 2 条用例（升序、空摘要） | S-4 |
| `app/shared/media/MotionPhoto.kt`（新） | JPEG + MP4 封装成 Motion Photo（XMP APP1，`MicroVideoOffset`）；`videoOffset()` 回读 | D-6 |
| `MediaFiles.kt`、`AndroidMediaFiles.kt` | `saveMotionPhoto`：下载两个地址、封装、按图片保存（支持 SAF 目录） | D-6 |
| `feature/feed/DownloadVideoWithName.kt` | 图片带 `video` 时走 Motion Photo；`Picture` 载体 | D-6 |
| `test/.../MotionPhotoTest.kt`（新）、`DownloadVideoWithNameTest.kt` | 5 条封装用例；实况照片 1 条 | D-6 |
| `feature/feed/DownloadVideoWithName.kt` | 分享面板加一行“按模板下载”（`SharePanelEntry`）；解析与入队抽成 `enqueue()` | D-4c |
| `values*/host_settings_strings.xml` | 分享面板行文案 | D-4c |
| `test/.../DownloadVideoWithNameTest.kt` | 分享面板入口 1 条 | D-4c |
| `feature/feed/FeedGestureZones.kt`（新） | 双击落在九宫格某个区域时执行动作（下一条/上一条/不做）；只挂 `DOUBLE_TAP` | A10a |
| `sdk/feed/FeedEvents.kt` | `FeedPager.previous()`，`next()` 共用 `move(delta)` | A10a |
| `ui/hostsettings/HostFeatureLabels.kt`、`values*/host_settings_strings.xml` | 分区与动作的中英文案（含九个区域、三个动作） | A10a |
| `test/.../FeedGestureZonesTest.kt`（新） | 3 条分区映射用例 | A10a |
| `feature/feed/FeedGestureZones.kt` | 新增 `menu` 动作：双击区域弹出「下一条/上一条」，文案取模块资源 | A10b |
| `app/shared/media/ChatMedia.kt`（新） | 从聊天 content JSON 提媒体地址（去重/过滤缩略图/扩展名/目录名）+ HTTP 下载器 | D-7 |
| `feature/chat/CacheChatMedia.kt`（新） | 挂 `INCOMING_MESSAGE`，后台把消息媒体存到 `featureFiles/CacheChatMedia/<会话>/` | D-7 |
| `values*/host_settings_strings.xml`、`HostFeatureLabels.kt` | 功能文案（中/英） | D-7 |
| `test/.../ChatMediaUrlsTest.kt`、`CacheChatMediaTest.kt`（新） | 6 + 3 条用例 | D-7 |
| `feature/feed/AutoLike.kt`（新） | 播放到设定秒数后点宿主自己的 like 按钮；已赞/本次赞过/上限都跳过；`Rules` 单独可测 | A16a |
| `ui/hostsettings/HostFeatureLabels.kt`、`values*/host_settings_strings.xml` | 功能与两个选项的中英文案 | A16a |
| `test/.../AutoLikeTest.kt`（新） | 4 条规则用例 | A16a |
| `feature/feed/AutoFollow.kt`（新） | 首次手动关注时记住 receiver，播放到设定秒数后复用 follow 调用；`Rules` 可测 | A16b |
| `ui/hostsettings/HostFeatureLabels.kt`、`values*/host_settings_strings.xml` | 功能与两个选项的中英文案 | A16b |
| `test/.../AutoFollowTest.kt`（新） | 4 条规则用例 | A16b |
| `test/.../DownloadQueueTest.kt`（新） | 8 条用例 | 完成/失败阶段/排队取消/运行取消/顺序/清理/上限 |
| `test/.../WebDavClientTest.kt`（新） | 8 条用例（JDK 自带 HttpServer） | 成功、建目录、401/403、转义、跨源重定向不带凭据、非法地址、文件缺失 |
| `test/.../MediaFeaturesTest.kt` | 适配 `DownloadOriginalVideo` 新构造参数 | 保持既有用例可编译 |
| `app/shared/media/MediaNaming.kt`（新） | 下载命名模板：10 个标记（#author#/#desc#/#aid#/#date#/#time#/#datetime#/#timestamp#/#index#/#type#/#ext#）、按 UTF-8 字节截断、非法字符替换、空结果回退下载时间；`folder()` 只放行纯字母数字 | 命名与目录不再依赖宿主的保存路径 |
| `feature/feed/DownloadVideoWithName.kt`（新） | `@HookEntry` 功能（默认关闭）：接管长按菜单的保存项，读面板持有的 Aweme → 播放地址 → 自有下载，模板与文件夹两个 `TextOption`；没有视频/可播地址时不接管 | 自有下载器与 D-2/D-3 的落地 |
| `query/DownloadQueries.kt` | 新增 `PANEL_DOWNLOAD_CLICK`（`LppDownloadModule` 点击）与 `PANEL_AWEME`（`LongPressPanelAbsModule` 的 Aweme getter） | 长按面板入口 |
| `sdk/media/MediaFiles.kt` | `save(..., name)` 增加可选文件名；`ImageFolder.VIDEO` | 给复用保存路径的功能传名字 |
| `injector/AndroidMediaFiles.kt` | 视频写 `MediaStore.Video` + `Movies/douyin/<folder>`；有名字时用名字（扩展名以实际保存的文件为准），旧版保存重名时递增后缀 | 同上 |
| `ui/hostsettings/HostFeatureLabels.kt`、`res/values*/host_settings_strings.xml` | 新功能与两个选项的中英文案 | 设置页可见可配 |
| `test/.../MediaNamingTest.kt`（新） | 11 条用例 | 展开、清洗、索引、时区、字节截断、回退、文件夹校验 |
| `test/.../DownloadVideoWithNameTest.kt`（新） | 5 条用例 | 接管与命名、文件夹、无视频/无地址回退宿主、base64 地址 |
| `test/.../FakeHostUi.kt` | `RecordingMediaFiles` 记录 `name` | 断言命名 |
| `query/ChatQueries.kt` | `ALBUM_SCAN` 改为单串 `qr_code_scan_rejected`，升 `version = 2` | 41.2 已无 `scan_to_login_block_path_list`；缓存按查询版本失效 |
| `query/FeedQueries.kt` | `DANMAKU_STYLE` 改为单串 `DDanmakuConfig(alpha=`，升 `version = 3` | 41.2 的 `toString()` 不再打印 `textColor`（全 dex 仅 1 处命中） |
| `feature/playback/ColorfulDanmaku.kt` | 打印法找不到颜色字段时，用构造器第二个 int 参数匹配唯一相等的 int 字段 | 41.2 上仍能取到 textColor 字段 |
| `app/shared/diagnostics/FeatureDiagnostics.kt` | `FailureStore.clearAll()`；`FailureRecorder.forgetAll()` 改走它 | 连本版本解不出的旧格式记录一起删 |
| `app/tiktok/TikTokHostAdapter.kt` | `setup.build_version` 变化时清空失败记录并写回新版本；`DiagnosticsStore` 增 `buildVersion/setBuildVersion` | 升级即重试一次被锁的功能（日志 `features_unlocked`） |
| `feature/debug/HostProbe.kt`（新） | 只读探针：候选类签名写 `memory.HostProbe.*`；hook `ProfileSideBarServiceImpl.LJI` 与 `SearchUserProfileFragment.onCreate` | A9/A12 取证；默认关闭 |
| `ui/hostsettings/HostFeatureLabels.kt`、`values*/host_settings_strings.xml` | 探针的中英文案 | 设置页可见 |
| `build.gradle.kts`、`apps/module/build.gradle.kts` | 版本 0.1.9 / versionCode 13 | 与装机包一致 |
| `app/shared/reflect/SerializedField.kt`、`feature/feed/ShowHiddenEmoji.kt` | `SerializedField.of(Class<*>)` + `ShowHiddenEmoji` 改按 `@SerializedName("hide")` 查找 | 修复抖音 41.2.0 `hide` 字段混淆导致显示隐藏表情被锁定 |
| `feature/feed/FilterFeedVideos.kt` | 增补 `gd_ad` / `aweme_raw_ad_str` / `isAd` 广告信号（排除普通视频也会带的 `adAwemeSource`/`asyncAdInfo`/`linkAdData`），标题规则合并 `item_title`/`title` | 吸收抖仙人 v1.7.8 广告/标题识别加固 |
| `sdk/feed/FeedEvents.kt` | `onPlayback` 增补 `MTTVideoEngine`/`TTVideoEngineImpl*`/`SimplifyPlayerImpl`、重入防抖与动态回调注册监听（`onPlaybackStateChanged`/`onRenderStart` 状态校验） | 适配 Android 17 AOT 与抖音 41.3+ 池化引擎播放事件 |
| `sdk/media/MediaSelectors.kt`（新）、`feature/feed/DownloadVideoWithName.kt`、`feature/feed/DownloadOriginals.kt`、`injector/AndroidMediaFiles.kt` | 图文优先判别防误下 BGM、`bit_rate` 排除 DASH 音频并按 H.264/HEVC/ByteVC1 排序、无水印图片全量镜像、双 UA 重试、音画轨与 `MediaCodecList` 校验、Gzip 解压、AVIF/HEIC/WebP 转 JPEG | 吸收抖仙人 v1.7.1–v1.7.8 下载器全套加固 |
| `feature/playback/PlayerQualityPinning.kt`（新）、`feature/playback/SetVideoQuality.kt`、`HostFeatureLabels.kt`、`values*/host_settings_strings.xml` | 扩展精准清晰度挡位（4K/2K/1080p/720p/540p/480p/360p，兼容最高/中/低），三层锁画质（Feed / `SimVideoUrlModel` / `TTVideoEngine`+`VideoModel` 禁 ABR），严格保护 DASH 音频轨与音频查询 | 吸收抖仙人三层画质锁定与 DASH 音频防误伤 |
| `sdk/screen/CleanRules.kt`、`injector/AndroidCleanScreen.kt`、`feature/screen/CleanMode.kt`、`DisableDoubleTapDigg.kt`、`DoubleTapOpenComment.kt`、`FeedGestureZones.kt` | 适配 40.8+ 多层弹幕渲染器、`OnPreDrawListener` 防闪烁、隐藏控件 `dispatchTransformedTouchEvent` 防误触、净屏可选侧边 1/4 长按倍速、横屏 `LandscapeFeedActivity` 双击豁免 | 吸收抖仙人沉浸播放防闪烁/防误触与横屏保护 |
| `build.gradle.kts`、`apps/module/build.gradle.kts`、`module.prop` | 升版至 `0.1.23` / `versionCode 27` | 触发跨版本解锁重试已修复功能 |
| `app/shared/activity/ResumedActivity.kt`、`Foreground.kt` | 新增可选 `Activity.onWindowFocusChanged(Boolean)` 与前后台/焦点变化观察者（`Foreground.hasWindowFocus` / `observe`） | 为净屏防卡死与 `ProgressTime` 离开信息流清理提供实时焦点与页面切换信号 |
| `sdk/feed/FeedPanelTracker.kt`（新）、`sdk/feed/FeedEvents.kt`、`feature/playback/PlayerQualityPinning.kt` | Android 17 `base.dm` AOT 内联 `BaseListFragmentPanel` 构造器兜底（子类构造 + 运行时 `getCurrentAweme` / `onPageScrollStateChanged` 登记）、`VerticalViewPager.addOnPageChangeListener -> onPageSelected(int)` 动态挂钩、零混淆可见 `VerticalViewPager` 直读 `Aweme` 与 `pager#item`、补齐 `player.sdk.impl.MTTVideoEngine` / `MBaseTTVideoEngine` / `SimplifyPlayerImpl` 包名、回调首参引擎归属解析与异引擎过期 pause 过滤、`FeedPager.setCurrentItem` 兜底（确认 `:sandboxed_process*` 已在 `HostScope` + `module.cpp` 双向屏蔽） | 完整吸收抖仙人 v1.7.8（`58b07e2f`）AOT 信息流追踪与池化引擎回调加固 |
| `sdk/screen/CleanRules.kt`、`sdk/screen/CleanScreen.kt`、`injector/AndroidCleanScreen.kt`、`feature/screen/CleanMode.kt` | 新增 `isCenteredVideoBounds` 放宽 16:9 上移与 21:9/2.39:1 宽屏视频渲染层居中判定（同时严守 `ImageView` 横幅与侧栏头像过滤）、失焦/离页取消挂起计时并清空 `userPaused` 防卡非沉浸态、翻页（`pager#item`）重置与异引擎 ≥180ms 时钟推进自愈（静止 0ms 预加载引擎不误清）、评论区打开不锁死 `userPaused` | 完整吸收抖仙人 v1.7.8 沉浸状态防失灵与宽屏兼容 |
| `injector/AndroidCommentOverlayGuard.kt`（新）、`feature/playback/KeepAutoPlayOn.kt`、`feature/TikTokFeatureServices.kt`、`TikTokHostAdapter.kt` | 双层评论区防自动切集守卫：`FeedCommentPresenter.onCommentDialogEvent`（fail-open）+ 可见评论容器视图扫描（`CommentOverlayGuard`），打开评论立即取消挂起连播并拦截 `pager.next()`，关闭后恢复 | 吸收 Doula 2.0–2.1.1 评论打开不连播守卫 |
| `sdk/media/MediaFiles.kt`、`sdk/media/MediaSelectors.kt`、`injector/AndroidMediaFiles.kt` | 原生 GIF 与动态 WebP（`VP8X` 动画位/`ANIM` 块）免转 JPEG 原样保留、`avis` 动图序列独立走动图转 GIF、按真实内容替换错配扩展名杜绝双后缀、`DownloadStoragePolicy` 按可用存储空间前置校验（视频上限放宽至 2 GiB + 64 MiB 预留，替换固定 128 MiB）并在中断/截断时立刻清理临时与目标文件、收紧 `isPhotoPost` 防止带 `image_infos` 的普通视频（`aweme_type` 0/4 等）误判成图文 | 吸收 Doula 2.0–2.1.1 下载器 GIF 保留、可用空间校验、截断清理与普通视频防误判 |
| `feature/playback/ProgressTime.kt`、`injector/AndroidProgressLabel.kt` | 结合 `Foreground` 切页/失焦监听与 `SeekBar` 离屏视口裁剪检测（`isSeekBarVisiblyOnScreen` + `OnPreDrawListener` + `OnAttachStateChangeListener`），从首页视频进博主主页（`UserProfileActivity` 或横滑主页）或切 Tab 时立刻隐藏底部时间、拦截迟到进度回调、回到视频自动恢复 | 吸收 Doula 2.1.1 修复进博主主页后底部残留原视频播放时间 |
| `test/.../FusionHardeningTest.kt`（新）、`test/.../FakeHostUi.kt` | 新增 19 条定向单测覆盖 AOT 面板/Pager 兜底、池化引擎回调归属、宽屏居中判定、失焦/翻页/时钟自愈、评论区连播守卫、GIF/动图 WebP 保留、可用空间校验、普通视频防误判及 `ProgressTime` 离页清理；全量 31 套件 302 条定向单测 0 失败 | 0.1.24 融合加固与既有 20+ 本地功能零回归验收 |
| `build.gradle.kts`、`apps/module/build.gradle.kts`、`module.prop` | 升版至 `0.1.24` / `versionCode 28` | 三处版本号同步对齐，升级自动解锁重试历史失败记录 |
| `query/DownloadQueries.kt` | 新增 7 条经抖音 41.2.0 全量 57 DEX 实测唯一命中的查询：`LPP_CONFIG_MODULE_ID_GET_ID`（`X.0yJA.getId`）、`SHARE_PANEL_FUNC_CONFIG`（`SharePanelFuncConfig.LJ`，排除 `SharePanelFuncConfigDiff`）、`SHARE_PANEL_LINE_FIELD` / `SHARE_PANEL_BTN_KEY_FIELD`（按 `@SerializedName` 适配 R8 混淆字段）及 `STORY25_OTHER_WHITE_LIST` / `STORY25_SELF_WHITE_LIST` / `STORY25_SELF_OUT_OF_TTL_BLACK_LIST`（`X.0xaw.LIZ/LIZIZ/LIZJ`） | 为限时日常原厂保存解限提供稳健 DexKit 锚点 |
| `feature/feed/CommentMediaSave.kt` | 加固 `BypassListenFilter`：增加首参 `Aweme != null` 判空保护，并 fail-open 附加挂钩 `FeedQueries.COPYRIGHT_GATE`（`bg_play_have_copyright`）返回 `false` | 吸收抖柚 DouyinEnhancer `ListenAwemeFilterHooker` 并补齐 41.2.0 听抖音无版权弹窗门禁，独立开启即可免版权限制 |
| `feature/feed/UnfilterStoryDownload.kt`（新）、`feature/feed/DownloadVideoWithName.kt` | 新增 `@HookEntry` 功能 `UnfilterStoryDownload`：不可变列表安全向 `SharePanelFuncConfig` 补入 `"download"` 按钮行、向 Story25 他人/本人白名单补入下载项并从超期黑名单移除；同步补强 `StoryDownloadMenu` 以 `aweme.isStory() == true` 作为 `storyInteractiveLabel == "限时日常"` 兜底 | 吸收抖柚 DouyinEnhancer `InTodayPublishDownloadUnfilterHooker`，解除限时日常原厂保存入口与自有保存兜底限制 |
| `ui/hostsettings/HostFeatureLabels.kt`、`values*/host_settings_strings.xml` | 在 `FeatureCategory.SHARING` 注册 `UnfilterStoryDownload` 中英文案，并更新 `BypassListenFilter` 说明 | 设置页可见可配 |
| `test/.../UnfilterStoryDownloadTest.kt`（新）、`MediaFeaturesTest.kt`、`DownloadVideoWithNameTest.kt` | 新增/扩充 10+ 条单测覆盖不可变列表插入、去重、R8 枚举解析、白/黑名单与降级、`BypassListenFilter` 判空/版权门禁与 `isStory()` 兜底；10 组定向与回归套件 117/117 通过 | 0.1.25 新功能与回归验收 |
| `build.gradle.kts`、`apps/module/build.gradle.kts`、`module.prop` | 升版至 `0.1.25` / `versionCode 29` | 三处版本号同步对齐，触发跨版本解锁重试历史失败记录 |
| `core/runtime`、`core/loader`、`FeatureScope.kt`、`ResumedActivity.kt`、`FeedPanelTracker.kt`、`PlayerQualityPinning.kt`、`SetVideoQuality.kt`、`AndroidProgressLabel.kt`、`Clock.kt`、`ModulePackage.kt`、`DislikeButtonView.kt`、`ShowPreciseCounts.kt`、`OpenExternalLinks.kt`、`Timers.kt`、`OpenRedPackets.kt`、`AutoFollow.kt`、`AutoLike.kt`、`CacheChatMedia.kt`、`DexResolver.kt`、`HostProbe.kt`、`TikTokHostAdapter.kt`、`SettingsEntry.kt` | 2026-12-02 抖音链路 24 文件零退化性能优化：Hook 分发预计算元数据/惰性参数快照/单槽订阅免分配、`ActivityHub`/`FallbackHub` 引用计数合并重复 Hook、`SimVideoUrlModel` 精简挂载与 4 槽弱引用快命中环、修复 `AndroidProgressLabel` `WeakHashMap` 泄漏与按需卸载 `OnPreDrawListener`、缓存 `createPackageContext`、执行器惰性初始化与 `dumpClasses`/`writeMirror` 后台落盘 | 降低抖音滑屏/播放/冷启 CPU 与 GC 抖动；`:core:runtime:test`、`:core:loader:testDebugUnitTest`、Rust 59/59、`:apps:module:testDebugUnitTest` 985/988 通过（余 3 项为基线既有）。2026-12-02 16:46 覆盖装机 `0.1.25 / 29`（`25,884,497 B`，SHA-256 `0cc45e9210d3322162344883cacdd5be4b4d94061316d69a7ffb91bfbebd96a6`）逐位对账通过 |

## 约定

功能改动和验证结论记录在本台账与主仓 Git 历史中。Kotlin 编译和定向 JVM 单测可从仓库根目录运行下列命令。完整 APK 构建查下方 WSL 记录。

```sh
cd upstream-derived/nuke
./gradlew -Pandroid.experimental.disableCompileSdkChecks=true :apps:module:compileDebugKotlin
./gradlew -Pandroid.experimental.disableCompileSdkChecks=true :apps:module:testDebugUnitTest -x checkProtocolRust --tests "<要跑的测试类>"
```

  整包单测在本机会卡在 `PacketExecutorTest.cancellationPropagatesAndClosesWaiter`，别直接跑全量。

## 2026-11-27 合并上游 dev（`22d272d` → `c53c444`，20 个提交）

做法：在临时克隆里建 `local/merge` 分支（`22d272d` + 本目录当前状态），`git merge origin/dev`；三处冲突手工解决后回灌本目录。临时克隆在 `cache/lsp-update-check/nuke-merge/`，不入库。

| 冲突文件 | 解决方式 |
|---|---|
| `apps/module/src/main/res/values{,-zh}/host_settings_strings.xml` | 两边都保留（我们的本地分析文案 + 上游的图文复制文案），只是插在同一位置 |
| `gradle/libs.versions.toml` | 上游 `markdownRenderer` 升 0.46.0，保留我们的 `jump3r = 1.0.5` |

上游这 20 个提交里 16 个是依赖升级（markdownRenderer 0.46.0、KSP 2.3.14、Kotlin 2.4.21、Rust crate 若干、upload-artifact v7），实质改动 4 个：

| 提交 | 内容 | 对我们的影响 |
|---|---|---|
| `3baa01692` + `69cf07905` | 新功能 `AllowCaptionCopy`「解除图文复制限制」：作者关掉复制的图文，长按选中正文仍可复制，复制按钮不再变灰 | 已合并，设置页在「分享与转发」分类 |
| `401b66b37` | patcher 模式伪造原签名，让修补版抖音能登录 | 只影响无 root 的 patcher 通道，我们用 LSPosed/Zygisk 不走它 |
| `e08310dbf` | 破坏性：hook 作用域去掉 `io.github.nuke.oss.fixture` 测试宿主，`fixtures/host` 整目录删除 | 已合并，本目录删除 `fixtures/host/`、`FixtureHostAdapter.kt`、`FixturePatchIntegrationTest.kt`，新增 `PatchRoundTripTest.kt` |

版本：`0.1.22` / `versionCode 26`（原 0.1.21 / 25）。升码是为了让 `TikTokHostAdapter` 的「跨版本清空失败记录」逻辑跑一次，之前被 hold 的功能会重试一次。

构建（WSL，本机 Windows 编不了：`tools/*.py` 用 `fcntl`，NDK 预编译目录是 `linux-x86_64`）：

```sh
cd /mnt/c/mycode/somethingsmall/fuckmyphone/upstream-derived/nuke
. ~/.cargo/env
export ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk
java -Dorg.gradle.appname=gradlew -jar gradle/wrapper/gradle-wrapper.jar \
  -Pandroid.experimental.disableCompileSdkChecks=true :apps:module:assembleDebug --no-daemon
```

- 环境：WSL Ubuntu 24.04 + `/opt/android-sdk`（NDK `29.0.13113456`、cmake `4.1.2`）+ Rust `1.90.0`（`aarch64-linux-android`）+ JDK 21。Rust 这次是新装的（`~/.cargo`、`~/.rustup`）。
- `local.properties` 需要四个 `signing.*` 键指向 `../../shared/signing/debug.keystore`（debug A），否则会退回 Android 默认 debug key，装机就得先卸载。
- `:apps:module:compileDebugKotlin` 16 分钟（冷）、`assembleDebug` 13 分钟（含 Rust + NDK CMake）、改版本号后增量 4 分钟。
- 产物 `apps/module/build/outputs/apk/debug/module-debug.apk`，25,764,353 B，SHA-256 `b9cdf246dd6f1504cc8b9e24c3850f131bef314b3b49f49a72a97af5bea57936`（含 `module.prop` 升版后重打），签名 `1990df77…7212fb`（与在装 0.1.21 同证书，可 `adb install -r`）。
- 定向单测通过：`ModuleConfigTest` 11、`FeatureDiagnosticsTest` 10、`TikTokHostAdapterTest` 20，共 41 条 0 失败。
- 差异提醒：新构建的 `libnuke_zygisk.so` 是 582,480 B，在装的 0.1.21 里是 12,962,496 B（strip 与否的差别），`libnuke_protocol_core.so` 1,178,736 vs 1,177,440。功能面一致，体积差异来自上次构建没跑 strip 断言。

## 构建范围：只走 root（LSPosed），不构建也不安装 patcher

本仓库**只构建 `:apps:module`**。上游的免 root 路线（`apps/patcher`，独立 App `io.github.nuke.oss.patcher`）我们不用，验证依据：

- 我们的 APK（`apps/module/build/outputs/apk/debug/module-debug.apk`，170 个条目）里**没有任何 patcher/lspatch 内容**：
  文件名无 `lspatch`/`patcher` 命中，`classes*.dex` 与 xml/json/sh 里搜 `lspatch` / `LSPatch` / `NPatch` / `io.github.nuke.oss.patcher` 全部为 false。
- `apps/patcher/build/` 不存在 → 这个模块从未被构建过。
- APK 里与 root 路线有关的是三样：`assets/xposed_init`（libxposed 102 入口）、`module.prop` + `customize.sh`（刷进 KernelSU/Magisk 的 Zygisk 形态）、`lib/arm64-v8a/libnuke_zygisk.so`。这三样都是 root 用的，**保留**。
- 官方包 `io.github.nuke.oss`（签名 `72b63d…`）与我们 `io.github.nuke.oss.fork` 并存；LSPosed 里只启用我们这一个，作用域 `com.ss.android.ugc.aweme`。

两处副作用要知道：

1. `apps/module/src/main/resources/module.prop` 是**静态文件**，上游写死 `0.1.2 / 6`，不随 `build.gradle.kts` 变。本轮已手工改成 `0.1.22 / 26` —— **以后每次改版本号必须同步这个文件**，否则刷成 Zygisk 模块时模块管理器显示的版本会是旧值。
2. `tools/check_apks.py` 把 `versionCode` 钉死成 `6`（第 415、428 行），而且它需要 patcher APK 一起校验。所以我们这棵树**跑不了上游的 `verify` / `checkDebugApk`**；验收改用「`compileDebugKotlin` + 定向单测 + 装机后对账（版本 / 设备侧 SHA-256 / 三个 PID 不变）」，见 AGENTS.md §2.1。
