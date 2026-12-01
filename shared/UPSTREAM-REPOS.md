# 上游 Fork 与参考项目仓库清单（换机找回指南）

> 仓库规则与设备红线见 [AGENTS.md](../AGENTS.md)。
>
> `forks/` 与 `cache/` 不随主仓入库。若换新电脑仅 `git clone` 本仓，可按此表一键拉回所有 Fork 基线与上游参考仓库。
> **例外**：`upstream-derived/liquidtab-mine/` 与 `upstream-derived/nuke/` 是整树入库的本地维护源码，clone 即得；两者原先独立的 `.git` 历史 bundle 已清理，代码本体与补丁台账均以主仓为准。
> **提示**：标记「⚠️ 本地自有魔改」的项目，原作者仓库只有原始基线；若要跨机同步自己的修改，请先为该子目录绑定个人 GitHub 远端 `origin` 并推送，或把 `.patch` 归档回该项目在 `upstream-derived/` 下的目录。

## 直接 Fork 与源码工作副本（`forks/` 内，各自独立 `.git`）

| 本地路径 | 上游 Git 地址 | 基准版本 / Commit | 许可 | 换机还原 / 本地状态说明 |
|---|---|---|---|---|
| `forks/quietbox/` | <https://codefloe.com/quiet-tools/quietbox.git> | `main` `3a148a44dbb8`（含 `v0.9.16`） | MIT | 直接运行 `sh upstream-derived/xhs-quietbox/build-src.sh` 自动克隆并叠加 `upstream-derived/xhs-quietbox/` 中的本地补丁 |
| `forks/xposed-core/` | <https://codefloe.com/quiet-tools/xposed-core.git> | `main` `59ef1865ead2`（含 `v0.8.1`） | MIT | 同上，`build-src.sh` 自动克隆（`quietbox` 复合构建依赖） |
| `forks/innocent/` | <https://github.com/jichuo1/Bilibili_Innocent_Lab.git> | `v1.2.3` `55a98d2b8418` + `local/r11-v1.2.3` (`2e5bbf7c`) | GPL-3.0 | 检出 `55a98d2b8418` 后应用主仓 `upstream-derived/bili-innocent/source-main-55a98d2b-local-r11.patch` 与 `source-main-55a98d2b-r11-new-files/` 即可还原当前 r11 合并源码（9.18/9.20 分享双入口 + 折叠 + 直播间广告图 + 弹幕标记/跳转）；历史 r3/r5/r7/r8/r9 补丁保留作对照 |
| `forks/zhiliao/` | <https://github.com/shatyuka/Zhiliao.git> | `26.02.03` (`988eac3efb5d`) | GPL-3.0 | 直接运行 `sh upstream-derived/zhihu-zhiliao/build-src.sh` 自动套用 `upstream-derived/zhihu-zhiliao/patches/adapt-zhihu-11.14.0.patch` 与自有签名并构建 |
| `forks/tiebaquiet/` | <https://codefloe.com/quiet-tools/tiebaquiet.git> | `v0.3.12` (`71f30d3a32`) | MIT | 直接运行 `sh upstream-derived/tieba-quiet/build-src.sh` 自动套用 `upstream-derived/tieba-quiet/patches/pb-ad-filter.patch` 与自有签名并构建（复合构建依赖 `forks/xposed-core-tieba/` `v0.8.1`/`59ef186`） |
| ~~`forks/DouAi/`~~（已迁移） | <https://github.com/yudigaga/DouAi.git> | 41.2 融合版参考 | — | 适配源码见 [Nuke 本地台账](../upstream-derived/nuke/UPSTREAM.md) 与 `shared/tools/douyin/`。迁移文档可从主仓 Git 历史 `74680d2`、`b91b663` 查阅 |
| `forks/Doula/` | <https://github.com/jhihhe/Doula-Douyin-LSPosed.git> | — | — | 只读参考（抖音模块功能与 UI 参考） |
| `forks/piliplus/` | <https://github.com/bggRGjQaUbCoE/PiliPlus.git> | tag `2.2.1` (`217fb54f51f6`) | GPL-3.0 | 只读参考（`PILIBRO-RESEARCH.md` 记录了对比研究） |
| `forks/freerate/` | <https://github.com/ucxn/Bili.Libre.Speed.git> | `Canary` 分支 / tag `2.8.0` (`df2d061cffd0`) | GPL-3.0 | 只读参考（B 站客户端分支源码参考） |

## 整树入库的本地维护源码（`upstream-derived/` 内，随主仓 Git 跟踪）

| 本地路径 | 上游 Git 地址 | 基准版本 / Commit | 许可 | 说明 |
|---|---|---|---|---|
| `upstream-derived/liquidtab-mine/` | <https://github.com/big-dictator/LiquidTab.git> | v2.2.0（`82982c17`） | GPL-3.0 | 构建版本、合并记录与本地适配见 [README-MINE.md](../upstream-derived/liquidtab-mine/README-MINE.md) |
| `upstream-derived/nuke/` | <https://github.com/dartcv/NukeApp-OSS.git> | 起点 `22d272d5a5f2`，已合入 `dev` 的 `c53c444` | MIT（`apps/patcher/` 为 GPL-3.0） | 合并记录和本地构建见 [UPSTREAM.md](../upstream-derived/nuke/UPSTREAM.md) |

> 这两条原本在 `forks/` 下各自独立成仓、无个人 `origin`，2026-11-23 移入主仓（现位于 `upstream-derived/`）并整树纳入 Git；嵌套 `.git` 未直接入库（否则只会变成子模块指针）。原独立历史 bundle 已清理，代码本体与补丁台账以主仓为准。

## 本机常驻参考仓（2026-11-23 forks 换血后）

上表中的 quietbox / xposed-core / Doula / piliplus / freerate 可按需用对应构建脚本或重克隆恢复；我们的修改全部在主仓 `upstream-derived/` 对应目录留有台账与补丁（`xhs-quietbox/patches`、`bili-innocent/source-main-3418e18-local-r9.patch` 等）。`forks/` 现常驻一批 OriginOS 系统 tweak 只读参考仓（均干净、有上游 origin、无未推送改动）：

| 本地路径 | 上游 Git 地址 |
|---|---|
| `forks/AnyBuds-OriginOS/` | <https://github.com/Mitchelded/AnyBuds-OriginOS.git> |
| `forks/Background-Customize-vivo/` | <https://github.com/chanjic/Background-Customize-vivo.git> |
| `forks/BetterOriginOS/` | <https://github.com/MengWanYu/BetterOriginOS.git> |
| `forks/DragDropPlus/` | <https://github.com/QIANMIANMIANMIAN/DragDropPlus.git> |
| `forks/FuckOrigin/` | <https://github.com/hmascs/FuckOrigin.git> |
| `forks/OriGoogle/` | <https://github.com/kailashrs/OriGoogle.git> |
| `forks/OriTweaks/` | <https://github.com/kailashrs/OriTweaks.git> |
| `forks/OriginCeiler/` | <https://github.com/unvoiddd/OriginCeiler.git> |
| `forks/OriginDuo/` | <https://github.com/Gengo0202/OriginDuo.git> |
| `forks/VivoDaemonNotifyMute/` | <https://github.com/GT001well/VivoDaemonNotifyMute.git> |
| `forks/VivoHfrAlwaysOn/` | <https://github.com/Sillybomo/VivoHfrAlwaysOn.git> |
| `forks/VivoMultiWindowUnlocker/` | <https://github.com/ReverieBizarre/VivoMultiWindowUnlocker.git> |
| `forks/ime-land-fix/` | <https://github.com/MikasaAckerrman/ime-land-fix.git> |
| `forks/regblock/` | <https://github.com/Greatday2233/regblock.git> |
| `forks/vivo-islandfix/` | <https://github.com/000896979/vivo-islandfix.git> |

另有 `forks/device-apks/`（1.4G 宿主 APK 样本，无 .git，cache 性质无需版本管理）。

## 按战线按需参考的外部上游仓库（主仓与 `forks/` 不常驻克隆）

| 所属战线 | 仓库地址 | 基准 / 用途 |
|---|---|---|
| **框架与 API 底座** | <https://github.com/JingMatrix/Vector><br><https://github.com/libxposed/api><br><https://github.com/libxposed/service> | Vector 2.2 源码（`88f8e1faa8b4`）与 libxposed API 102 / Service 接口契约参考 |
| **OriginOS / 拖拽**<br>(`original-modules/origin-tweaks`, `original-modules/drag-all`) | <https://github.com/QIANMIANMIANMIAN/DragDropPlus> | `3f63251ce8fe`（`1.0.3`）：vivo 拖放直达白名单定位思路参考 |
| **LiquidTab 渲染依赖** | <https://github.com/Kyant0/AndroidLiquidGlass> | Apache-2.0：LiquidTab 液态玻璃折射方案上游 |
| **X / Twitter 模块**<br>(`original-modules/xhook`) | `python -I original-modules/xhook/tools/fetch_upstream.py` 自动按 [fetch-manifest.json](../original-modules/xhook/tools/fetch-manifest.json) 拉取：<ul><li><https://github.com/Xposed-Modules-Repo/one.dot.rex> (`1.8.2`, 闭源 APK)</li><li><https://github.com/MrxSiN/TwitterHideAds> (`v3.1.0`)</li><li><https://github.com/qifangcat/x-video-save> (`v0.4`)</li><li><https://github.com/Jieoz/x-video-catcher> (`v1.58.0`)</li><li><https://github.com/JinShichang/X-ADBlockModule> (`v0.1.5`)</li><li><https://github.com/Mangi-11/TwiFucker> (`v0.1.2`)</li><li><https://github.com/BeepSleepySheep/X-region> (`v0.1`)</li><li><https://github.com/Karuizawakeii/XShortLinkCleaner> (`v1.0.0`)</li><li><https://github.com/lewisdoesstuff/birdify> (`v1.3.0`)</li><li><https://github.com/crimera/piko> (`v3.11.1`)</li></ul> | 已验样本的版本与 SHA-256 见 `fetch-manifest.json`，抓取工具把新清单写入本机缓存 |
| **底层 Root / 内核**<br>(`originos/root`) | 完整 9 个上游仓见 [originos/root/README.md](../originos/root/README.md#上游致谢与链接)：<br>核心包含 <https://github.com/alfzki/ghostlock-app>、<https://github.com/YuKongA/ghostlock-app>、<https://github.com/feiguang-ai/plz110-6.12.69-cve-2026-64560-ksu>、<https://github.com/NebuSec/CyberMeowfia>、<https://github.com/hmascs/KSuRoot>、<https://github.com/XingChenRS/CyberMeowfiaNS>、<https://github.com/zenyxx-xd/RootMyVivo>、<https://github.com/diabl0w/DFRoot> / <https://github.com/mitschud/DirtyFrag>、<https://github.com/JerryTse-OSS/VIVO-OTA-Tracker> | MT6993 / 6.12 GKI / CVE-2026-64560 / fd_graph / vr.ko 绕过与 OTA 协议参考 |
