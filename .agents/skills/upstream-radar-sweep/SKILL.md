---
name: upstream-radar-sweep
description: >-
  Run the ganvivo four-stage upstream radar inspection and code-fusion workflow
  across upstream-derived modules, reference repos, installed third-party LSPosed
  modules, and framework infra. Use whenever the user asks to inspect upstream
  updates ("巡检上游", "看看模块更新", "融合上游代码"), sweep a target/scope
  (including the mandatory 10-source Douyin matrix for nuke), or update
  shared/tools/upstream-radar/registry.json baselines.
---

# 上游雷达与融合更新工作流（模块全线巡检 SOP）

> 当用户要求「巡检上游 / 看看模块更新 / 融合上游代码」或准备集中维护多条战线时，**直接按本标准流程执行，无需用户重复说明范围或步骤**。

- **唯一工具与注册表**：[`shared/tools/upstream-radar/radar.py`](../../../shared/tools/upstream-radar/radar.py) + [`shared/tools/upstream-radar/registry.json`](../../../shared/tools/upstream-radar/registry.json)（详细用法见 [`shared/tools/upstream-radar/README.md`](../../../shared/tools/upstream-radar/README.md)）。注册表统一覆盖四类对象：① `upstream-derived`（本仓上游二改模块）、② `original-reference`（原创/融合模块的参考与竞品上游，含 `forks/` 与 `xhook`/抖音/TG 参考）、③ `native-installed`（手机原生安装的第三方 LSPosed 模块，含已启用与待命）、④ `framework-infra`（LSPosed / libxposed / KernelSU / Zygisk Next 底座）。
- **红线约束**：报告与 diff 补丁一律写入 `cache/upstream-radar/`；设备快照严格只读管道直拉，**绝不在手机上落任何临时文件**；底层框架仅监控不就地升级；任何装机必须满足根 [AGENTS.md](../../../AGENTS.md#1-设备红线最高优先级覆盖一切默认行为) §1 屏幕解锁、用户在场、单独授权与 `adb install` 铁律。

## 四阶段标准作业流程

1. **刷新设备现网（连机可选，严格只读）**：设备在线（或经 `ssh jige`）时先跑 `python shared/tools/upstream-radar/radar.py snapshot-device [--ssh jige]`，自动拉取 `modules_config.db` 与各包安装版本号到 `cache/upstream-radar/device_state.json`。若扫描报出「设备侧未纳入雷达的新模块」，先将其上游源补录到 `registry.json`（纯原创自有包记入 `owned_packages`）。
2. **全量并发巡检**：执行 `python shared/tools/upstream-radar/radar.py scan --only-changed`（并发查询 GitHub Releases/Commits、Xposed Modules Repo、Codefloe，约 10 秒扫完 70+ 项并生成 `cache/upstream-radar/latest-report.md`）。针对单条多源融合战线可用 `--target <战线>` / `--scope <宿主包名>` 联扫全生态（**硬约定：巡检 `nuke` 抖音战线绝不只看 `NukeApp-OSS` 单仓，必须用 `radar.py scan --target nuke` / `radar.py inspect --target nuke --fetch-diff` 同步联扫全网抖音模块矩阵：`Nuke OSS`、`Nuke 闭源`、`Doula`、`抖仙人 (1zzzzzlll/douyim)`、`抖柚 (DouyinEnhancer)`、`FreedomPlus`、`抖音不裁剪`、`抖音续火花cc`、`星火燎原`、`熊` 等**）。如需更新 `forks/` 中干净的只读参考仓，可执行 `radar.py sync-forks`。
3. **代码级读 diff 与四级分流研判**：对有新发行版或新提交的重点条目执行 `radar.py inspect <id...> --fetch-diff`（或 `radar.py inspect --target <战线> --fetch-diff`），把上游 Release Notes 与完整 unified diff 拉到 `cache/upstream-radar/diffs/`，**必须读到具体变更代码/说明后再给出分流结论**：
   - **A. 上游二改升级**：合入上游新版本/补丁，严格保留全部本地特性与折叠屏/国服适配，完整跑单测、静态门禁、v1+v2/v3 验签；
   - **B. 跨源优势融合**：从竞品/参考仓提取高价值修复或新特性融入对应自研/二改模块（如 `piko`/`Re:X` → `xhook`、全网抖音生态 `Doula`/`抖仙人`/`抖柚`/`FreedomPlus`/`抖音不裁剪`/`续火花` → `nuke`、`AnyBuds` → `vivo-tws-popup`、`Panes`/`FucSuperX`/OriginOS 仓 → `vivo-workbench`/`origin-tweaks`、`ExteraLess` → `tg-clients` 插件兼容性核验）；
   - **C. 原生直装升级**：手机已启用的原生模块（如 `TiebaQuiet`、`TCQT`、`MapAdKiller`、`FanqHook` 等）确认无破坏性变动及插件/作用域冲突后，汇总升级清单待用户授权装机；
   - **D. 观察 / 跳过 / 禁动**：未发版高频变动、已由自研模块替代的待命包、或底层框架，明确记录暂缓理由。
4. **回写基线闭环**：每完成一项升级、代码融合或明确跳过，立即运行 `python shared/tools/upstream-radar/radar.py mark-reviewed <id> --version ... --commit ... --note ...` 回写 `registry.json`，并同步更新对应战线台账与主仓路由表；新建仓库模块或手机新装第三方模块时同步补录 `registry.json`。
