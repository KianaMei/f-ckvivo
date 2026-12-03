# 上游雷达（Upstream Radar）

> 仓库规则与设备红线见 [AGENTS.md](../../../AGENTS.md)。

全仓模块（上游二改、原创参考仓、手机原生安装模块、底层框架）的自动化上游版本/提交巡检与代码融合前置工具。纯 Python 3 标准库实现（零第三方依赖），所有缓存与差异补丁均落在本机 `cache/upstream-radar/`，绝不写设备临时文件。

## 文件说明

- [registry.json](registry.json)：单一真源注册表，覆盖四大类：
  1. `upstream-derived`：主仓上游二改模块（`xhs-quietbox`、`bili-innocent`、`coolapk-purifier`、`ding-vector`、`zhihu-zhiliao`、`liquidtab-mine`、`nuke`、`qqmod` 等）
  2. `original-reference`：为原创/融合模块提供思路与锚点的参考/竞品上游（`xhook` 10 仓、`forks/` 15 个 OriginOS 仓、`Doula` / 抖仙人、`ExteraLess` / `exteraGram` / `NagramX` 等）
  3. `native-installed`：手机原生安装的第三方 LSPosed 模块（已启用 + 待命全部纳入）
  4. `framework-infra`：LSPosed / libxposed API / KernelSU / Zygisk Next 底座动态
- [radar.py](radar.py)：并发巡检 CLI（自动复用 `GH_TOKEN` / `GITHUB_TOKEN` 或 `gh auth token`，支持 GitHub Releases/Commits Compare、Xposed Modules Repo、Codefloe/Forgejo API 与手动渠道提示）。

## 常用命令

```sh
# 1. （可选，有线/无线连机或经 ssh jige 时）只读刷新设备在装模块与版本号（零设备落盘）
python shared/tools/upstream-radar/radar.py snapshot-device
python shared/tools/upstream-radar/radar.py snapshot-device --ssh jige

# 2. 全量并发巡检（生成 cache/upstream-radar/latest-report.md 与 latest-report.json）
python shared/tools/upstream-radar/radar.py scan

# 仅查看有更新/新提交/异常项（快速巡检）
python shared/tools/upstream-radar/radar.py scan --only-changed

# 按分类过滤（upstream-derived / original-reference / native-installed / framework-infra）
python shared/tools/upstream-radar/radar.py scan --category upstream-derived --category native-installed

# 按目标战线或宿主包名联扫整个同生态竞品矩阵（如巡检抖音必须联扫 Nuke + Doula + 抖仙人 + 抖柚 + FreedomPlus 等全部抖音模块）
python shared/tools/upstream-radar/radar.py scan --target nuke
python shared/tools/upstream-radar/radar.py scan --scope com.ss.android.ugc.aweme

# 3. 深度查看某条目或整条战线的 Release Notes / 提交记录 / 变更文件，并拉取完整 diff 供代码级融合分析
python shared/tools/upstream-radar/radar.py inspect liquidtab-mine bili-innocent --fetch-diff
python shared/tools/upstream-radar/radar.py inspect --target nuke --fetch-diff

# 4. 快进同步 forks/ 下干净的只读参考仓（自动跳过脏目录与 local/* 分支）
python shared/tools/upstream-radar/radar.py sync-forks

# 5. 完成升级、代码融合或明确跳过后，回写注册表基线（避免下轮重复报警）
python shared/tools/upstream-radar/radar.py mark-reviewed liquidtab-mine --version v2.2.0 --commit <sha> --note "已合并 v2.2.0"
```

## 最近一次巡检结论（2026-12-03）

- 设备侧只读快照 `45` 个模块，全部已纳入注册表（零未跟踪包）；全量 `79` 项、0 异常、6 条手动渠道。
- 待决策 4 条（保持告警，未回写基线）：
  - `ding-vector` 上游 `19-1.19`：底座已落 `cache/bases/ding/Ding-1.19.apk`（SHA-256 `16afd40f290219fec7f0e828a1b6648fc00f1f08f3b4360a8971214a1410e92e`），闸门 `Lnc0;->A0(Ljava/lang/String;)Z` 四锚点唯一命中、`insns_size=45`，补丁器零改动；升级步骤见 [`upstream-derived/ding-vector/README.md`](../../../upstream-derived/ding-vector/README.md)。
  - `tcqt` main `d63bcf86`：CI 已产出 `TCQT-zygisk-d63bcf865d` 构建（TIM 4.1.0 防撤回 Native 模式 + 后台消息投递保护补装），设备仍在 `4.0.2.r754.4270fc3`；见 [`upstream-derived/qqmod/README.md`](../../../upstream-derived/qqmod/README.md)。
  - `bili-innocent` main 比 `v1.2.3` 多 17 提交（插件管理 UI 重构为主 + 动态页直播过滤收口 + 番剧双列单卡 + Story 画质）：按「等 `v1.2.4` tag 一次性重定基 r12」处理。
  - `tieba-quiet` 告警来自竞品 `TiebaTS v5.3.4`（首页投票帖/抽奖帖过滤），本地 `AD-11` 已更深，暂不移植。
- 融合候选（已回写基线备忘）：抖音不裁剪 `1.3.0`（nuke 尚无原始比例不裁剪能力；五锚点结构探测 + `VideoAspect` 反射缓存范式可借鉴）、FucSuperX `3.9.1`（原子岛「锚定中轴」+ 垂直微调）、x-video-save `4aa7ecd6`（GIF 转换思路；仓库无 LICENSE，只借鉴不复用代码）。
- 回写基线 `20` 条：设备版本本就领先的 `mapadkiller 2.3.8`、standby 系列（`eta` / `index-record` / `qwish` / `tgautosign` / `wxentry` / `fplus` / `panes`）、参考仓与两个框架底座（仅监控）。
- 完整报告与补丁：`$LAB_CACHE/upstream-radar/latest-report.md`、`$LAB_CACHE/upstream-radar/diffs/`。
