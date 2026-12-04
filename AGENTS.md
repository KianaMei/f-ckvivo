# AGENTS.md — 仓库工作规则与总控导航

> 本文件是跨平台唯一指令真源（`CLAUDE.md` 直接 `@AGENTS.md`）。
> **任何 agent / 协作者动手前必须先读完「设备不是草稿纸」与 §1 设备红线。**
> 单战线的构建参数、锚点和排障记录统一维护在主仓路由表指向的本地文档中。

## 设备不是草稿纸（最高优先级，覆盖一切默认行为）

**严禁在手机上留下任何临时文件。** 这是项目级硬约定，不因战线、工具或调试便利而例外。

- **一律落回本机 `cache/`**：抓图、屏幕录制、`uiautomator` dump、反编译产物、日志、探针文件、调试 JSON、临时 APK、中间脚本输出。
- **禁止写入设备路径**：`/data/local/tmp`、`/sdcard`、`/storage/emulated/0`、`/data/user/0/<包名>/files`、`/data/adb` 等。模块运行必需的常驻配置不算临时文件，但须在所属战线 `README.md` 登记。
- **需要设备上的内容时用管道直拉**：`adb exec-out su -c 'cat /path' > cache/...`，不要在设备先落盘再 `adb pull`。截图/录屏同理（`adb exec-out screencap -p > cache/...`）。
- **模块调试不许写设备文件**：优先 `XposedBridge.log` / logcat；确实要看数据时，把观测点做成本机侧可读的日志，不要在目标应用私有目录建探针文件。
- **每次设备操作收尾自查**：确认本轮没有在设备上新增文件；发现历史遗留的临时文件，先汇报清单再清理。

## 0. 仓库布局与主仓路由表

研究对象：**vivo X Fold6（PD2545D / V2545A，MT6993，Android 17 / OriginOS 7，内核 `6.12.58-android16-6-gdd6fd5c98918`）**。
采用「**主仓代码区 + 忽略区（`forks/` + `cache/`）**」一体目录布局——日常在同一工作区浏览编辑，但 `.gitignore` 通过 `/forks/` 与 `/cache/` 彻底隔离：

```text
fuckmyphone/
├── shared/                 # 共享构建库 / ADB只读库 / 统一签名 / 公共桩与库 / PLAYBOOK
├── originos/               # OriginOS 设备侧研究（root / 内存分析 / 侧边栏 / 字体 / 内屏堆叠）
├── original-modules/       # 原创模块：实现代码全部自研，无上游代码基线（明细见下表）
├── upstream-derived/       # 上游二改：薄补丁、双入口合包与整树维护源码（明细见下表）
├── forks/                  # [主仓 .gitignore 屏蔽] 各 Fork 与上游参考（各自独立 .git）
└── cache/                  # [主仓 .gitignore 屏蔽] 唯一 jadx 1.5.6 / 宿主 APK / 镜像 / scratch
```

目录归属只看**是否有作为修改对象的上游代码基线**：

- **`original-modules/` = 原创模块**。实现代码自研（用公开 API、第三方依赖或独立重写仍属原创）。
- **`upstream-derived/` = 上游二改**。基于上游源码/APK/产物修改（含 `.patch`、合包与整树维护）；须记录上游地址、基准版本与本地改动。
- 旧根目录名 `mods/` 与 `patches/` 已废弃，不得复用（模块内部 `patches/` 子目录不受限）。`FORKS_DIR` / `LAB_CACHE` 可覆盖默认忽略区路径。

### 主仓路由表

| 路径（点击进台账） | 定位与当前版本 | 状态 |
|---|---|---|
| [`shared/`](shared/README.md) | 通用构建与签名、Xposed 编译依赖、ADB 只读工具、Hook 排障 | 共享底座 |
| [`originos/root/`](originos/root/README.md) | 临时 root（CVE-2026-64560）、KSU/LSPosed 框架运维与 kiroot 6.12.81 移植 | 维护 |
| [`originos/memory-analysis/`](originos/memory-analysis/README.md) | 15GB 内存预算、zram 公式、single-cleaner 链路与原厂 `mtk_spmi_pmic_adc`/`vivo_rsc` Slab 泄漏 KFENCE 溯源 | 活跃 |
| [`originos/sidebar-media-grabber/`](originos/sidebar-media-grabber/README.md) | 智能侧边栏机制逆向与前台原图/原 GIF 直捞计划 | 规划中 |
| [`originos/vivo-font-swap/`](originos/vivo-font-swap/SKILL.md) | OriginOS 7 零重启换字体/还原与 `minikin` 闪退修复 Skill | 可用 |
| [`originos/inner-recents-stack/`](originos/inner-recents-stack/README.md) | 内屏最近任务零 Hook 堆叠（`layout_mode_inner=128`）与复位台账（配 `VivoWorkbench 0.4.3+` 支持 `堆叠↔宫格` 切换） | 可用 |
| [`original-modules/dm-silencer/`](original-modules/dm-silencer/README.md) | 运营商遥测静音（`0.2.0`）：阻断 `devicereg`/`systemhelper` 采集与出网（`build.sh`，API 102） | 活跃 |
| [`original-modules/drag-all/`](original-modules/drag-all/README.md) | 跨 App 拖拽模块（Gradle，API 102） | 活跃 |
| [`original-modules/fq-fold-pad/`](original-modules/fq-fold-pad/README.md) | 番茄小说折叠屏内屏双列模块（`build.sh`） | 稳定维护 |
| [`original-modules/origin-tweaks/`](original-modules/origin-tweaks/README.md) | OriginOS 7 运行时 tweaks（`build.sh`，API 102） | 稳定维护 |
| [`original-modules/tg-clients/`](original-modules/tg-clients/README.md) | Telegram 第三方客户端研究（ExteraLess 插件矩阵、3.56.2 折叠双栏与原创插件） | 活跃 |
| [`original-modules/vivo-bg-guard/`](original-modules/vivo-bg-guard/README.md) | OriginOS性能救星（`0.4.1`，原 vivo 后台保护计划）：后台保活 + 安装免检 `0.1.1`（4 作用域零 `system_server`）+ 可选 Root 温控/系统配置直改/精确 PID 重启作用域（Gradle + Compose，内外屏自适应导航，API 102） | 活跃 |
| [`original-modules/vivo-freeform-resize/`](original-modules/vivo-freeform-resize/README.md) | 小窗无极自由调比例（**已并入 `vivo-workbench` 单元 5**，设备未装，目录仅作历史台账） | 已并入 |
| [`original-modules/vivo-imaging-unlocker/`](original-modules/vivo-imaging-unlocker/README.md) | OriginOS 影像全解封（`0.1.5`）：PD2545 相机/相册纯用户态解封（`camera`/`gallery`，8 组开关，`0.1.5` 新增动态照片锁定常开 `LivePhotoLock`，`build.sh`，API 102） | 活跃 |
| [`original-modules/vivo-ime/`](original-modules/vivo-ime/README.md) | vivo 输入法 Pro 增强（**已并入 `vivo-workbench` 单元 8**，原 `0.2.3`） | 已并入 |
| [`original-modules/vivo-installer-unlocker/`](original-modules/vivo-installer-unlocker/README.md) | 安装免检自由装（`0.1.1`，已同步合入 OriginOS性能救星 `0.4.0+`）：跳过扫描等待、阻断风控/病毒/密码/隔离箱与 i管家事后弹框（3 作用域零 `system_server`，`build.sh`，API 102） | 稳定维护 |
| [`original-modules/vivo-power-insight/`](original-modules/vivo-power-insight/README.md) | 设备洞察（`2.5.2`）：Root 只读 PIE 功耗/双电芯/双向代理穿透流量与充电三轴录制仪（Gradle + Compose） | 活跃 |
| [`original-modules/vivo-smartshot-clean/`](original-modules/vivo-smartshot-clean/README.md) | 纯净三指截屏（**已并入 `vivo-workbench` 单元 6**，设备未装） | 已并入 |
| [`original-modules/vivo-tws-popup/`](original-modules/vivo-tws-popup/README.md) | 原生蓝牙全系弹窗（`0.2.0`）：纯 `vivotws` 进程内四层分体电量栈与 14 款预览（`build.sh`，API 102） | 活跃 |
| [`original-modules/vivoportal/`](original-modules/vivoportal/README.md) | 文件库动作栏扩展 VPortal Plus（**已并入 `vivo-workbench` 单元 7**，设备未装） | 已并入 |
| [`original-modules/vivo-workbench/`](original-modules/vivo-workbench/README.md) | OriginOS 交互工具箱八合一套件（`0.4.7`）：外屏工作台/四分屏/扇形与内屏堆叠 + 跨页自动回图标/深层文件夹同步展开 + 全应用小窗/分屏解锁（`MultiWindowUnlockHooks`，仍为客户端门禁放行） + 小窗调比例（`0.4.7` 角调大小、底边上滑关闭）/截屏/文件库/输入法 + 精确 PID Root 重启（6 作用域零 `system_server`，`build.sh`，API 102） | 活跃 |
| [`original-modules/xhook/`](original-modules/xhook/README.md) | X/Twitter 增强（`0.5.3`，适配 12.46.1）：去广告、抓视频、大屏/玻璃与永久浏览历史（Gradle，API 102） | 活跃 |
| [`upstream-derived/xhs-quietbox/`](upstream-derived/xhs-quietbox/README.md) | 静盒×小红书源码补丁（`0.9.36`，基于上游 `v0.9.16`/`3a148a44` 适配国服 9.56.0） | 活跃 |
| [`upstream-derived/bili-innocent/`](upstream-derived/bili-innocent/README.md) | Bilibili-Innocent `v1.2.3` (`55a98d2b`) r11 源码底座与双入口合包 | 活跃 |
| [`upstream-derived/coolapk-purifier/`](upstream-derived/coolapk-purifier/README.md) | 酷安 16.7.3/16.7.4 净化双入口合包（上游 `2.10.0`，含 Gson 签名兜底） | 稳定维护 |
| [`upstream-derived/ding-vector/`](upstream-derived/ding-vector/README.md) | 钉钉 Ding 1.18 上游全量保留 + 框架放行补丁合体版 | 活跃 |
| [`upstream-derived/zhihu-zhiliao/`](upstream-derived/zhihu-zhiliao/README.md) | 知了×知乎 11.14.0 源码补丁（`26.02.03-adapt3`，20 项修复：5 路禁全屏 + 分享去追踪 + 全文复制 + 盐选过滤 + 浮窗/弹窗去广） | 活跃 |
| [`upstream-derived/tieba-quiet/`](upstream-derived/tieba-quiet/README.md) | 贴吧静净×贴吧源码补丁（`0.3.12-local1`，基于 `v0.3.12`/`71f30d3a` 新增 `AD-11` 帖子页主贴下方/评论区/竞价 5 层全链路去广） | 活跃 |
| [`upstream-derived/qqmod/`](upstream-derived/qqmod/README.md) | QQ/TIM 增强模块登记（TCQT / FunBox 仓库、指纹与版本门槛） | 参考 |
| [`upstream-derived/liquidtab-mine/`](upstream-derived/liquidtab-mine/README-MINE.md) | LiquidTab 本地整树维护（`2.2.0-mine7` / `300`，基于 `v2.2.0`，含 OriginOS 7 原子岛光学修复、桌面小组件暗底、抖音/小红书零退化性能优化与小红书底栏折叠卡死修复） | 活跃 |
| [`upstream-derived/nuke/`](upstream-derived/nuke/UPSTREAM.md) | NukeApp 本地整树维护（`0.1.25`，构建仅限 `:apps:module`） | 活跃 |

## 0.1 上游 Fork 与换机找回清单

换机重拉 `forks/`、查询各战线上游仓库/基准 Commit 或核对常驻只读参考仓时，见 [shared/UPSTREAM-REPOS.md](shared/UPSTREAM-REPOS.md)（`liquidtab-mine` 与 `nuke` 整树随主仓跟踪，clone 即得）。

## 1. 设备红线（最高优先级，覆盖一切默认行为）

> **1.0 2026-11-15 事故后追加（最高优先级，覆盖本节其余条款）**
>
> - **禁止任何可能导致重启的操作**：不只是 reboot/断电，还包括任何可能卡死/崩溃
>   `system_server`、`PackageInstaller`、`zygote` 的动作——`adb install/uninstall`、
>   `pm install`、`am broadcast`、`force-stop` 系统应用、kill 系统进程、
>   重启 daemon、`setprop ctl.*`、软重启。
> - **安装 APK 三条件**：屏幕已解锁、用户在场、只用 `adb install`；失败立即停止。
>   **禁止**用 root `pm install` 绕过 PackageInstaller，**禁止**在屏幕 asleep 时安装。
> - **任何 `PACKAGE_*` 广播都按高风险处理**：本机 vivo 备份
>   `TransportManager.onPackageChanged` 有已知 NPE，会崩 system_server
>   （16:33、19:19 两次实测）。
> - **违反一次即停止全部设备操作**，直到用户明确恢复授权；恢复授权只覆盖当次。
> - 事故记录：[INCIDENT-2026-11-15-packageinstaller.md](originos/root/INCIDENT-2026-11-15-packageinstaller.md)。

1. **默认只读**。任何非只读动作（kill / 写设备文件 / 装 APK / 软重启 / `setprop ctl.*` / 提权变更）必须先说明 **"做什么 + 影响 + 风险"** 并等用户明确同意；授权只覆盖当次。
2. **绝不硬重启 / 断电**：临时 root 是 kiroot 注入的 `kernelsu.ko`（LKM），硬重启即丢。
3. **软重启最小化**；动框架前先确认 GKD / Scene 等无障碍服务状态。
4. **kill 只按精确 PID**；禁 `pkill -f`（会自杀）。
5. **禁 OTA / 全量包 / 源码包方向**；设备只读采集物仍可用。
6. **panic 之后**：`/data/local/tmp` 最近写入文件可能静默全零，复跑前须重推并校验 sha256。
7. **数据底线**：不影响用户数据；若触发 recovery 询问清除数据，**绝不确认清除**（见 [事故记录](originos/root/INCIDENT-2026-11-15-packageinstaller.md)）。

## 2. 环境、工具链与 Windows Git Bash 坑

- **SDK / JDK / 签名**：轻量模块统一 `source shared/build-lib.sh` 自动探测（`ANDROID_SDK_ROOT` / `JAVA_HOME` / `SIGNING_DIR` / `LAB_CACHE` / `FORKS_DIR` 均可环境变量覆盖）；签名统一存放在 `shared/signing/`（全部入库以保证跨机同签名 `adb install -r`）。
- **工具与宿主样本**：`jadx 1.5.6`、宿主 APK、底座 APK 与分区镜像均放在 `cache/`，主仓禁止提交任何中间构建产物、APK 或反编译目录。
- **设备序列**：`10AG632QLS002CF`（以 `adb devices` 为准）。
- **多机 Git 与远程调真机/编译（`kaslana` ⇄ 机械革命 `jige`）**：
  - **标准 Git 同步**：`kaslana`（`D:\D-code\ganvivo`）与机械革命 `jige`（`DESKTOP-QJDKLTH`，`C:\mycode\somethingsmall\fuckmyphone`）各自直接通过标准 Git（`git pull` / `git commit` / `git push`）同步。
  - **远程调真机 ADB 与机械革命构建**：本机 `adb devices` 为空且 `jige` 在线时，可走 Tailscale 免密 `ssh jige`（`jaqenze@100.82.129.5`，默认 PowerShell 7，`adb` 已在 PATH；备用只读网关见 [adb-mcp/README.md](shared/tools/adb-mcp/README.md)）：
    - 真机 ADB（**同样受本文顶栏「设备不是草稿纸」与 §1 设备红线约束**）：`ssh jige "adb devices -l"`、`ssh jige "adb logcat -d -t 200"`，抓图/管道输出一律落机械革命 `C:/mycode/somethingsmall/fuckmyphone/cache/...`。
    - 远程原地编译与查 `cache/`/`forks/`：在 `jige` 拉取最新代码后执行 `ssh jige "& 'C:\Program Files\Git\bin\bash.exe' -lc 'cd /c/mycode/somethingsmall/fuckmyphone && bash <模块路径>/build.sh'"`。
- **Git Bash 路径坑**（已封装进 [shared/adb-lib.sh](shared/adb-lib.sh)）：
  - 传 `/data/...` 前先 `export MSYS2_ARG_CONV_EXCL='/data'`；
  - `MSYS_NO_PATHCONV=1` 仅在 `adb exec-out` 拉远程路径时临时加，避免破坏本地路径；
  - 拉二进制/SQLite 必须用 `adb exec-out su -c 'cat ...' > local`（禁 `adb shell cat`）；
  - `su -c` 会重置 PATH，busybox 写 `/data/adb/ksu/bin/busybox`。
- **构建环境铁律（2026-11-30 鸡哥构建事故后立）**：
  - **Windows 原生 Gradle 项目必须原地原生构建并开启 Daemon**：`upstream-derived/liquidtab-mine/`、`original-modules/xhook/`、`upstream-derived/xhs-quietbox/` 等 Windows 原生 Gradle 项目，**必须在仓库目录内直接使用 Windows 原生工具链构建，并开启 Gradle Daemon（`--daemon`、JDK 21、Windows Android SDK）**。**严禁**冷拷贝源码到 WSL `/tmp`，也**严禁**默认传 `--no-daemon`（冷拷贝 + `--no-daemon` 会丢失增量构建与 NDK 缓存、破坏 `mi_home/native/inprocess/build.py` 中的 Windows NDK 路径探测、丢失签名环境变量，且存在 WSL 自动关闭清空 `/tmp` 的风险）。
  - **仅真正依赖 Linux/WSL 的构建才使用 WSL**（当前仅 `upstream-derived/nuke/`，因其 `tools/*.py` 使用 `import fcntl` 且依赖 `linux-x86_64` NDK）：必须在 WSL 原生 ext4 目录内构建并开启 Gradle Daemon（`--daemon`），**严禁**跨 `/mnt/c` 9P 文件系统并叠加 `--no-daemon`。
  - **WSL 工具链参考**：WSL Ubuntu 24.04 已备 `/opt/android-sdk`（NDK `29.0.13113456`、cmake `4.1.2`）、JDK 21、Rust `1.90.0`（`aarch64-linux-android`）；跑法：`export ANDROID_HOME=/opt/android-sdk` → `./gradlew <tasks> --daemon`（或 `java -Dorg.gradle.appname=gradlew -jar gradle/wrapper/gradle-wrapper.jar <tasks> --daemon`）。新机器先跑一遍 `shared/PLAYBOOK.md` §8.1 的环境探测，再开始任何编译。

### 2.1 作业纪律（墙钟优先，2026-11-27 复盘后立）

> 一轮 2 小时 44 分的任务是这么被浪费的：编译等待 38 分（必要）、jadx 卡死近 50 分（全废）、
> 等一个根本未启动的后台构建 6 分、等设备重连 7 分+。**token 快 ≠ 任务快**，堵点在等待和调度。

- **开工先探环境**：`command -v cargo python3 cmake`、`python -c "import fcntl"`、NDK 的 `prebuilt/` 目录是
  `windows-x86_64` 还是 `linux-x86_64`。10 秒能查完的东西，不要等“合并完整棵树”之后才撞出来。
- **长任务后台化、判活用 pid**：`setsid bash -c '<cmd>' > "$HOME/build.log" 2>&1 & echo $! > pid`，
  `kill -0 $(cat pid)` 判活。**禁用 `nohup ... &` 套在 `wsl.exe -lc` 里**（会被回收），
  **禁用 `pgrep -f <关键字>`**（会匹配到自己那条命令行而误报 RUNNING）。
- **反编译工具按问题选**：“某方法现在被改成什么”用 `dexdump -d` / baksmali（秒级、看字节码）；
  只有需要读大段控制流时才上 jadx，**且必须 `timeout 120`**。详见 [PLAYBOOK §8.3](shared/PLAYBOOK.md)。
- **互不依赖的战线并行起跑**：下载上游包 / 装工具链 / 编模块 A / 分析模块 B 之间没有依赖，
  串行做会把 40 分钟拖成 2 小时 40 分。
- **装机对账批量做**：版本 + 设备侧 SHA-256 + `system_server`/`lspd`/`zygote64` 的 PID 不变，
  这三项写进一个循环脚本（范例 `cache/scratch/install_batch.sh`），不要逐个手打。
- **汇报先说“接下来是纯等待 N 分钟”**，再报结果，别让人误以为一直在干活。

## 3. 框架 / KernelSU 运维铁律

当前现场（2026-12-03 实测）：**KernelSU `me.weishu.kernelsu` v3.3.1 + kernelsu.ko(LKM) + Zygisk Next 1.5.3 + LSPosed v2.2.2 (7954)**。

- **守护进程叫 `lspd`，不叫 `vectord`**。`/data/adb/modules/` 下只有 `zygisk_lsposed` 与 `zygisksu`；之前的 Vector（2.2 / 3080-88f8e1fa）已不在机，2026-11-26 20:31 起换回官方 LSPosed。查框架在不在用 `pidof lspd`；只有旧日志/旧 runbook 里还会出现 `vectord`。
- **只读自检**：`source shared/adb-lib.sh && framework_health_check`（旧名 `vector_health_check` 仍可用）。它会先试 `lspd` 再回退 `vectord`，打印实际命中的进程名与 PID；两者都空才是真没起来。
- **落盘日志 `/data/adb/lspd/log/verbose_*.log` 只在守护进程重启时写**，不是实时判据；`logcat -d` 的 main 环形缓冲只有 4 MiB（约 5–8 分钟），贴吧这类刷屏宿主会把模块日志挤掉，**不能以“没有日志”判定未注入**。某进程是否生效，用宿主状态文件、模块自带诊断落盘或 UI 行为确认。
- **“更新模块 APK 后必须打开一次模块 App”是过度概括**：配置镜像跨更新保留，只有三种情况需要打开——
  ① 首次安装、模块从未运行过（镜像不存在）；② 改过设置，需要它把新 revision 发布出去；
  ③ 宿主状态文件的 `keys` 明显偏少（镜像不完整）。判定：
  `adb shell cat /sdcard/Android/data/<宿主包名>/files/modern_framework_status.txt` 与
  `startup_preferences_status.txt`，`accepted=true revision=… keys=310` 即完整，此时 `detached=true` 属正常。
- **绝不运行中就地升级/回滚框架类模块**；恢复优先 `setprop ctl.restart zygote` 而非 `ksud soft-reboot`（Vector 时期那次就地升级事故见 [事故记录与时间线](originos/root/INCIDENT-2026-11-15-packageinstaller.md)，框架选型见 [临时root下的LSP软件调研.md](originos/root/临时root下的LSP软件调研.md)）。

## 4. 仓库约定

- **单文档制**：每个战线维护一份本地台账，由主仓路由表登记。上游 README 可作为项目介绍或入口。跨战线方法论见 [shared/PLAYBOOK.md](shared/PLAYBOOK.md)。
- **中间产物绝不入库**：`build/`、`dist/`、`.gradle/`、`*.apk`、`*.dex`、`*.img`、抓图与临时 XML 全部放 `cache/` 或直接清理。
- **Fork 默认不入主仓**：上游源码与只读 Fork 统一放 `forks/`（各自独立 `.git`，主仓 `.gitignore` 屏蔽）；主仓代码区按 `original-modules/`（原创）与 `upstream-derived/`（上游二改）分类。
  唯一例外是两条**本地维护源码**：`upstream-derived/liquidtab-mine/` 与 `upstream-derived/nuke/` 整树入库（上游历史已压缩，原独立历史 bundle 已清理），因为它们没有个人远端、放在 `forks/` 等于无备份。新增此类例外必须同时满足：无个人 `origin`、有本地台账、且整树入库后主仓仍可控。
- **签名材料与网关凭据入库**：`shared/signing/*.keystore` 与 `shared/tools/adb-mcp/secrets/token.txt` 随私有主仓入库以保证跨机同步；仓库转公开前须另行换签并轮换 token。
- **全仓整理与推送**：收到「整理全部 / 清理归档 / git push」指令时，按 [`.agents/skills/repo-tidy-push/SKILL.md`](.agents/skills/repo-tidy-push/SKILL.md) 执行代码/单测核验、四层台账同步与按模块拆分提交；本文件（`AGENTS.md`）总体积须始终保持 **`< 24,000 B`**（避免触发 Antigravity 单文件规则截断），长查表或独立多步 SOP 外移至 `shared/` 或 `.agents/skills/`。

## 5. 上游雷达与融合更新工作流

收到「巡检上游 / 看看模块更新 / 融合上游代码」或批量维护多条战线时，立即读取并执行 [`.agents/skills/upstream-radar-sweep/SKILL.md`](.agents/skills/upstream-radar-sweep/SKILL.md)（唯一工具 [`shared/tools/upstream-radar/radar.py`](shared/tools/upstream-radar/radar.py) + [`registry.json`](shared/tools/upstream-radar/registry.json)，严禁漏扫抖音 10 源矩阵、严禁设备落盘或就地升级框架）。
