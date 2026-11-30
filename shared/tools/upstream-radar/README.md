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
