---
name: repo-tidy-push
description: >-
  Audit, clean up, verify, sync ledgers, split into atomic conventional commits,
  and push changes in the ganvivo (fuckmyphone) repository. Use whenever the user
  asks to tidy up the repo and git push ("整理全部", "git push", "提交推送",
  "收口归档") across one or more modules.
---

# ganvivo 全仓整理、台账同步与推送 SOP

> 全程遵守根 [AGENTS.md](../../../AGENTS.md) 顶栏「设备不是草稿纸」与 §1 设备红线（本流程默认**纯本机只读与 Git 操作，不触碰手机**）。

## 执行步骤

### 1. 双机与远端探查
1. 核对当前主机名（`$env:COMPUTERNAME`）、工作区状态（`git status -uall --short`）、分支与远端对照（`git branch -vv`、`git fetch origin main`、`git rev-list --left-right --count HEAD...origin/main`）。
2. 全仓扫描 Syncthing 冲突副本（排除 `cache/`、`forks/`、`.git/`、`.stversions/` 外的 `*sync-conflict*`）以及误暴露的构建产物（`*.apk`/`*.dex`/`build/`/`dist/`）。
3. 若当前位于 `kaslana`：
   - 探测机械革命 `jige` 是否在线（`ssh -o ConnectTimeout=5 jige ...` 或 `jige-remote`）；
   - 若 `jige` 在线，确认 Syncthing 同步完成并优先在 `jige` 提交；
   - 若 `jige` 离线，确认 `HEAD...origin/main` 为 `0 0`（零分歧）后，允许直接在 `kaslana` 提交并推送，并在收尾汇报附上 `jige` 上线后的 `.git` 对齐命令。

### 2. 未提交代码、产物与单测核验
对每个含改动的模块逐一核查：
1. **代码卫生**：通读 `git diff` 与未跟踪源码，清理未使用的 import、临时调试探针或硬编码本机路径。
2. **源码与已编产物一致性**：比对改动文件与本地产物（`dist/*.apk`、`app/build/outputs/apk/release/`、`cache/scratch/`）的修改时间、SHA-256 及 DEX 关键符号：
   - 若已有配套已编 APK（例如 `versionCode` 未递增但新代码已编入最新 `app-release.apk`），**不擅自递增 `versionCode`** 以免源码与现存产物失配，在模块台账中如实记录增补内容与产物 SHA-256。
3. **运行受影响模块的本地快速单测**：
   - `upstream-derived/liquidtab-mine`：编译并运行 `tools/*Test.java`、`tools/verify_originos_glass_math.java` 与 `tools/test_douyin_first_feed.py`（临时 `.class` 放 `cache/scratch/` 并在跑完后清理）；
   - 其他模块按对应 README 运行本地 JVM / Python 校验。
   - 除非改动影响编译配置且用户要求，不默认触发数分钟的全量 Gradle Release 重编。

### 3. 四层台账一致性同步
逐层检查并补齐漂移（避免只更新顶部变更日志却遗漏下文与总表）：
1. **模块自身台账**（`README.md` / `README-MINE.md` / `UPSTREAM.md`）：同步顶部摘要、变更正文，以及**构建命令、产物文件名、logcat 校验片段**中残留的旧版本号。
2. **跨模块联动文档**：若改动影响关联战线（如 `vivo-workbench` 内屏堆叠改动 ↔ `originos/inner-recents-stack/README.md`），同步修订对应条目。
3. **根 `AGENTS.md` 主仓路由表**：确保改动模块的版本号与一句话定位为最新，且改完后 `AGENTS.md` 总字节数始终 **`< 24,000 B`**（避免触发单文件截断）。
4. **上游雷达注册表**（`shared/tools/upstream-radar/registry.json`）：同步 `local_version`、`reviewed_at`、`notes`，并用 `python -c "import json; json.load(open('shared/tools/upstream-radar/registry.json', encoding='utf-8'))"` 校验 JSON 合法。

### 4. 按模块拆分原子提交并推送
1. 按模块 / 关注点分批 `git add` 并创建 Conventional Commits（`feat(<mod>): ...`、`fix(<mod>): ...`、`docs(repo): ...`），避免多个无关战线混入同一提交。
2. 推送前确认 `git status --short` 仅包含预期变更，执行 `git push origin main`。
3. 推送后逐项核验完成条件：
   - `git status --short` 为空；
   - `git rev-list --left-right --count HEAD...origin/main` 为 `0 0`；
   - `git ls-remote origin refs/heads/main` 与本地 `HEAD` 一致。

### 5. 收尾汇报
简明列出每个 commit hash、改动范围与单测结果；若本次在 `jige` 离线时由 `kaslana` 推送，附上 `jige` 上线且 Syncthing 同步完成后的对齐命令：
`git fetch origin && git reset --mixed origin/main`
