# f-ckvivo

vivo X Fold6（PD2545D / V2545A，MediaTek MT6993）的设备侧研究、只读采集与框架运维记录。

> 设备操作以仓库规则与设备红线为准。[AGENTS.md](../../AGENTS.md)

## 文档入口

| 要查的内容 | 入口 |
|---|---|
| 路线的最后核验日期、结论和适用范围 | [ROUTES.md](ROUTES.md#路线状态) |
| 设备事实与既往观测 | [FINDINGS.md](FINDINGS.md) |
| KernelSU、LSPosed 与历史 Vector 运维记录 | [LSP 框架调研：Vector 与官方 LSPosed 的优劣](临时root下的LSP软件调研.md) |
| 2026-11-15 PackageInstaller 事故与设备红线 | [事故记录](INCIDENT-2026-11-15-packageinstaller.md) |
| PD2545D `17.1.13.20` 快照的采集范围、文件清单和校验值 | [快照清单](device-dump/pd2545-B-17.1.13.20/MANIFEST.md) · [SHA-256](device-dump/pd2545-B-17.1.13.20/SHA256SUMS) |
| X Fold3 Pro 留存文件的来源、用途与当次记录 | [Fold3 资料入口](<x fold3 pro root文件/README.md>) · [2026-11-21 记录](<x fold3 pro root文件/RUN_20261121_1310.md>) |

## 本机上游缓存

上游参考资料与分析缓存归入仓库内的 `cache/originos/root/upstream/`。迁移后的 Windows 工作区通过 `originos/root/.upstream/` 的目录联接访问同一份资料。两个路径均由 Git 忽略，各机器独立维护本机缓存。

## 目录职责（为什么这里目录这么多）

本目录按「设备 × 机制 × 时间段」各自成文件夹，是 2026-10 至今四次换线（OTA 全量包 → `fd_graph` → 临时 root → 框架运维）留下的产物，一直没有归并层。五类东西混在一起：

| 类 | 目录 | 文件数 / 体积 | 入库 | 定位 |
|---|---|---|---|---|
| 上游/样本缓存 | `.upstream/`（junction → `cache/originos/root/upstream`） | 8156 / 576 MB | 否 | 上游仓库、APK、镜像，机器本地维护 |
| 设备现场 | `device-dump/` | 59 / 79.7 MB | 部分 | PD2545D `17.1.13.20` 只读快照（MANIFEST + SHA256SUMS + 运行时采集） |
| 设备现场 | `logs/` | 24 / 45 MB | 部分 | bugreport、dumpsys、probe 日志；大件靠 `.gitignore` 挡在库外 |
| 机制战线 | `pd2545-64560/` | 15 / 1.1 MB | 是 | PD2545 的 CVE-2026-64560 exploit 源码与变体 |
| 机制战线 | `xf6-exploit/` | 17 / 0.5 MB | 是 | XF6 早期 exploit 源码（同 CVE，另一条实现） |
| 机制战线 | `upstream-analysis/` | 11 / 0.2 MB | 是 | 上游资料存档：64560 PoC、KSuRoot baseline、iQOO 15 profile、vr tag 表，以及 `ghostlock-fdgraph/`（见下） |
| 机制战线 | `kiroot-61281/` | 12 / 0.1 MB | 是 | kiroot 6.12.81 移植工具与台账（含 `PORT-61281.md`） |
| 设备套件 | `x fold3 pro root文件/` | 41 / 32 MB | 是 | XF3 Pro `6.1.172` 可用 root 套件与当次记录；`legacy-6.1.145/` 是旧内核战役存档 |
| 设备套件 | `xf3p-6.1.172-tools/` | 11 / 0 | 是 | XF3 Pro `6.1.172` 自写替代工具链（linkmap、KO 重打） |
| 本机工具 | `tools/` | 47 / 0.9 MB | 是 | 本机脚本与设备侧导出（`tools/race-logs/` 是 race 扫频日志，别与上面的 `device-dump/` 混） |

根目录 7 个文件是台账本体：`README.md`（本页）· `ROUTES.md`（路线状态）· `FINDINGS.md`（设备事实）· `临时root下的LSP软件调研.md`（框架选型）· `INCIDENT-2026-11-15-packageinstaller.md`（事故）· `kiroot-apk-analysis.md`（kiroot 工具的离线分析）· `requirements.txt`。

**2026-11-28 归并结果**（原先的三处冗余已处理完）：

1. `tools/device-dump/` → **`tools/race-logs/`**，不再与 `device-dump/` 重名；
2. `xf3p-6.1.145/` → **`x fold3 pro root文件/legacy-6.1.145/`**，XF3 Pro 的两代材料收在一处；
3. `vector-softreboot/` → **整目录删除**（Vector 线退役）：结论并入
   [LSP 框架调研 §4](临时root下的LSP软件调研.md)，651 个反编译中间物（14.3 MB）同时清掉，
   完整取证留在 git 历史里；
4. `fdgraph/` → **并入 `upstream-analysis/ghostlock-fdgraph/`**：那条路线没跑通（上游 23 条闸门
   1 PASS 且 `chain_hits=0`），但 `fd_graph` 的结构尺寸是 build 无关的，留着当素材；
5. `VECTOR-KSU.md` → 改名为 [临时root下的LSP软件调研.md](临时root下的LSP软件调研.md)，只留 Vector 与官方 LSPosed 的优劣对比。

6. `probes/` → **删除**（4 个一次性 Java 探针：`DfpProbe*` 走 vivo 私有服务查设备指纹、`UfsId` 反射 `FtDeviceInfo` 取 UFS CID；结论已进 `FINDINGS.md`，源码在 git 历史里）。

目录数从 14 降到 10。

<details>
<summary>2026-10-17 立项与路线重判（历史记录）</summary>

以下为当日的原始记录。

## 目标

1. 拿到 `PD2545D_A_17.1.12.x.W10.V000L1` 的官方全量包（全量 ROM zip）
2. 在不依赖 boot.img / 全量包的前提下取得临时 root（**仅 CVE-2026-64560 存活**；43074/43499 已修，见下）

## 当前状态（2026-10-17，路线重判）

| 战线 | 状态 |
|---|---|
| OTA API 直查全量包 | ❌ 尝鲜图未开放（正式推送 10/23-29 放量），anon 重放全 210 |
| VDFP 指纹复刻 | ❌ sectee TEE 服务对 shell 域完全不可达（AIDL 惰性/ HIDL 不可见 / ctl.start 被拒） |
| 抓包（代理/TLS/logcat） | ❌ 全被系统级封死（详见 FINDINGS.md §3） |
| DFRoot (CVE-2026-43284) | ❌ 本机实测 `DEVICE NOT VULNERABLE`（9 月补丁已修） |
| **CVE-2026-43074（eventpoll/page-cache）** | ❌ **根因已修**（6.12.83；ACK `2025-12_r59` 已含 “defer struct eventpoll free to RCU grace period” 的 `rcu_head`）→ carrier/fd_graph 的 page-cache 原语在本构建不可用 |
| **CVE-2026-43499（multicast / futex PI）** | ❌ **根因已修**（6.12.86；ACK `2025-12_r59` 的 `remove_waiter()` 已用 `waiter->task`）→ 此前 race 256 轮 0 命中是**根因不存在**，不是几何/RUNTIME_BLOCKED |
| **fd_graph 路线（vivo 验证线）** | 📦 **存档**：上游 23 次闸门该写入原语从未命中（含唯一 PASS），批次 D 后 -18…-24 全 FAIL、末次闸门"未执行"；其 43074 根因也已在本构建修复 → 双重不可用。详见 `ROUTES.md` §1/§10 |
| **CVE-2026-64560（POSIX timer UAF）** | ✅ **唯一存活路线**：修复在 6.12.100（7-30）/ 十月公告；ACK `2025-12_r59`（7-28）**没有** `timer_lock_sighand`，且 r59 的独立 `vuln-check` 判 **VULNERABLE**；8-05 构建设备大概率仍在漏洞区间。r59 公开 GKI 符号/BTF 已提取；**PD2545D 端口已构建**（`pd2545-64560/`，518712 B，sha256 `aa13e1ea…`，含 `--dump-kallsyms` 只读桥）；vr.ko 两层已内置。2026-10-17 22:25 用 `timer_goal=55962` 跑到 attempt 1 喷洒后设备掉线（FINDINGS §11），尚未进入 stage8；设备恢复后先读 `posix_timers` slab 几何，再决定受控重跑 |
| 全量包获取（物理渠道） | ⏳ 公开推送（10/23-29）/ 社区 dump / 售后 ROM。**升级会换内核，先不要更新设备**。当前没有 boot.img/源码包可用；精确化只能靠设备自身只读几何（`/proc/slabinfo`、`/sys/kernel/slab/posix_timers/*`）与受控探测 |

### 10-17 重判：为什么放弃 43074/43499，只打 64560

| 项 | 证据 |
|---|---|
| 设备构建 | `6.12.58-...-gdd6fd5c98918-abogki543627742-4k`，`uname -v` **2026-08-05**，SPL 2026-09-01 |
| 43074 修复 | `eventpoll: defer struct eventpoll free to RCU grace period`，stable **6.12.83**；ACK `android16-6.12-2025-12_r59`（2026-07-28）的 `fs/eventpoll.c` 已含 `struct rcu_head rcu` 与 “defer freeing past ep_get_upwards_depth_proc() RCU walk” |
| 43499 修复 | `rtmutex: Use waiter::task instead of current in remove_waiter()`，stable **6.12.86**；ACK r59 的 `remove_waiter()` 已用 `waiter_task = waiter->task` |
| 64560 修复 | `posix-cpu-timers: Prevent UAF caused by non-leader exec() race`，stable **6.12.100**（7-30）/ Android 十月公告；ACK r59 的 `posix-cpu-timers.c` **没有** `timer_lock_sighand` |
| 结论 | 43074/43499 的 0/256 是**根因不存在**（不是 RUNTIME_BLOCKED）；**64560 是唯一存活线**。r59 是公开 GKI 2025-12 的最后一轮；设备的 `dd6fd5c98918` 是 8-05 私有 respin，符号/BTF 以 r59 为基线 |

完整的 r59 符号/BTF 与 PD2545D 端口的构建、`--preflight` 用法见
[`pd2545-64560/README.md`](pd2545-64560/README.md) 与 `FINDINGS.md` §9–§10。

拿到临时 root 之后的用户态栈（KernelSU LKM、`ksud`、Zygisk Next、LSPosed `lspd`、模块打包与 scope 规则），
以及 Vector 与官方 LSPosed 的选型对比，见
[`临时root下的LSP软件调研.md`](临时root下的LSP软件调研.md)。

</details>

## 目录

> 本文件所在目录（`root/`）就是这条战线的根；`tools/`、`logs/` 等路径都相对 `root/`。
> 仓库其它部分见根 `README.md`：`original-modules/`（原创模块）、`upstream-derived/`（上游二改）、
> `shared/`（构建库 / 只读 ADB / 统一签名 / PLAYBOOK）、`originos/` 其余两块（内存预算、侧边栏直捞）。

```
README.md / FINDINGS.md / ROUTES.md / 临时root下的LSP软件调研.md / INCIDENT-2026-11-15-packageinstaller.md
                        本战线入口文档：路线判决、设备事实、框架选型、事故记录
kiroot-61281/           6.12.81 移植：225 条符号表 + kallsyms/BTF/反汇编/重打包工具 + PORT 文档
pd2545-64560/           CVE-2026-64560 PD2545D 端口：一加 15T 6.12 的 uhid+configfs 桥
                        + r59 公开 GKI 符号/BTF；build/ 产物；只读 preflight
xf3p-6.1.172-tools/     XF3P 6.1.172 的 ko 链接图 patch 链（run_once / rk / verify_patched_ko）
xf6-exploit/            CyberMeowfia 6.12.58 参考源码的本机适配版（carrier 偏移 0x9220）
device-dump/            设备只读采集快照（B 版 17.1.13.20：iomem/slabinfo/modules + 现场脚本）
x fold3 pro root文件/   XF3P 6.1.172 root 材料与自编译探针；legacy-6.1.145/ 是旧内核战役存档
upstream-analysis/      上游资料存档（64560 PoC、KSuRoot baseline、iQOO 15 profile、vr tag 表）
                        ghostlock-fdgraph/ = fd_graph 路线的几何参数与台账（已降级为素材）
logs/                   实机探测与崩溃日志（preflight / perf-kprobe / ramoops / bugreport）
tools/                  OTA API 查询、preflight、kallsyms dump、perf/kprobe、vr.ko 解析
                        （tools/race-logs/ = race 扫频日志，与 device-dump/ 无关）
```

## 关键事实速览

> 此节沿用 2026-10-17 复核时的资料与判断。

- 内核：`6.12.58-android16-6-gdd6fd5c98918-abogki543627742-4k`（2026-08-05 构建，SPL 2026-09-01）
- 本机与已公开案例（PD2502/PD2545 @ 6 月内核 `g0a092cc0037a`）**不是同一构建**
- `libdumpstateaidl.so` 补丁偏移已自研推导：**0x9220**（ELF `.init_array[0]`，带 BTI），
  size `0x10c00`，preimage `5f 24 03 d5 fd 7b bf a9 fd 03 00 91 20 00 00 90`
- kernelsnitch（futex 时序 KASLR 破解）在本机 **实测工作**
- KSuRoot 4.1.2 全部 129 载荷中 vivo 仅覆盖 6.6.x 族，**6.12 vivo 无公开载荷**
- 2026-10-17 重判：43074（6.12.83）与 43499（6.12.86）的修复都已进 ACK `2025-12_r59`（7-28），8-05 设备在其后 → 两条路线根因已修
- 64560 修复在 6.12.100（7-30）/十月公告；r59 **无** `timer_lock_sighand`，r59 独立 `vuln-check` 判 **VULNERABLE** → 8-05 设备是唯一存活线
- r59 **certified 量产 Image**（`0x2820000`，128,886 符号；sha256 `fe3ef364…`）与 BTF（`0x19ea3e4`）已提取；debug all-syms 镜像（`0x36a0000`）是不同布局，151,293 个地址已弃用；`task_struct`/`file_operations` 的 6.12 偏移与一加 15T 端口逐项一致
- PD2545D 64560 载荷：518,712 B 静态 aarch64，sha256 `aa13e1eae51b194185feafde156621bef226cfe9150b9655f22052bda8eeb972`；vr.ko 两层中和已内置（sys_exit funcs 置 0 + task flags/tag B 清理），`tools/pd2545_run.sh` 直接 preflight→`--run`。`--dump-kallsyms` 只读桥与 `tools/pd2545_watch_dump.sh`（USB/logcat 监视）用于先取设备符号；2026-10-17 22:25 的 55962 运行在 attempt 1 喷洒后掉线，详见 FINDINGS §11

## Vector / KSU 隐藏与美团检测面（2026-11-23）

> 本节合并公开一手资料、当日只读设备证据和本机美团 APK 的静态反编译。没有改 KSU/ZN/Vector 配置、
> 启停进程、安装隐藏模块或重启。**存在检测面 ≠ 美团实际命中该项；当前触发项仍未知。**

### 结论与隐藏边界

- **Vector scope 只控制业务框架注入。** Vector v2.2 固定源码显示，普通 App specialization 时先发 `_VEC`
  Binder 请求询问 daemon；无 scope 时才不加载 framework DEX/ART hooks，并请求 Zygisk
  `DLCLOSE_MODULE_LIBRARY`。所以“不勾 scope”不等于从未发生 ZN/Vector native 回调，也不清理全局
  `system_server`、`vectord`、`/data/adb`。[Vector module.cpp](https://github.com/JingMatrix/Vector/blob/88f8e1faa8b4e7ce20aefabe9c295cd746ea038e/zygisk/src/main/cpp/module.cpp#L223-L377) · [ipc_bridge.cpp](https://github.com/JingMatrix/Vector/blob/88f8e1faa8b4e7ce20aefabe9c295cd746ea038e/zygisk/src/main/cpp/ipc_bridge.cpp#L232-L297)
- **KSU「卸载模块」只还原指定 App mount namespace 中登记的模块挂载。** 它不删除 `/data/adb`、不卸载
  `kernelsu.ko`、不停 daemon、不清内存注入、不隐藏管理器包名、不改 Verified Boot/Play Integrity。
  v3.3.1 源码的非 Root 默认 `umount_modules=true`，但本机目标 App 的实际视图仍须按 PID 验证，不能用
  shell namespace 替代。[App Profile](https://github.com/tiann/KernelSU/blob/0c0fdb960178fa12d80d6cbcfdcb6ad8be6a865d/website/docs/zh_CN/guide/app-profile.md#L108-L121) · [allowlist.c](https://github.com/tiann/KernelSU/blob/0c0fdb960178fa12d80d6cbcfdcb6ad8be6a865d/kernel/policy/allowlist.c#L41-L58)
- **ZN 1.5.3 已整合大部分 Shamiko 功能。** `enabled/enforced` 的官方语义是“禁止代码注入并还原挂载”；
  `just_umount` 仍允许代码注入。内置 linker 与匿名内存只降低部分 linker/maps 痕迹，且可能有模块兼容
  问题；都不是不可检测承诺。外部 Shamiko 核心为预编译 `.so`，ZN 1.3+ 不再加载它。HMA 主要过滤
  PackageManager 包可见性，不能隐藏 su、mount、maps、LKM、内存或完整性信号。[ZN 1.3.0 release](https://github.com/Dr-TSNG/ZygiskNext/releases/tag/v1.3.0) · [ZN 1.5.3 release](https://github.com/Dr-TSNG/ZygiskNext/releases/tag/v1.5.3)
- **不要重复 umount。** ZN 官方 WebUI 明确警告 KSU kernel umount 与 ZN 重复卸载的配置风险。先确认由哪层
  负责，再决定是否单变量调整；不要同时打开所有“隐藏”开关。
- **临时 late-loaded LKM 保留的是厂商启动链，不是运行态清白。** 活跃时仍有 KSU/ZN/Vector 进程、文件、
  挂载与内存面；本机 exploit 还额外中和了 vivo `vr.ko` 防护。完整重启会丢这些运行态修改但保留
  `/data/adb`，且在本机属于禁止操作，不作为实验方案。

### 本机当日只读事实

| 项 | 当前证据 | 能推出什么 |
|---|---|---|
| 美团 | `com.sankuai.meituan` **12.69.402 (1200690402)**；APK SHA-256 `153cca6aecc462af09b54e7738ba3d4e044e9b4a1a549e21f46f3c22e93ca251` | 后续静态结论只对这一版本负责 |
| Vector scope | `io.github.offlineglass` enabled，scope 明确含 `com.sankuai.meituan/0` | 美团不是“无业务模块注入”对照；LiquidTab 源码即使单 App 功能关闭，仍先加载模块并安装 Activity/Application 生命周期 Hook |
| Shamiko | 磁盘有 `zygisk_shamiko v1.2.5 (414)`；ZN 持久日志 11-15 21:40:57 对 32/64 位均写 `skip shamiko`，`modules_info` 只登记 `zygisk_vector` | 外部 Shamiko 核心未加载；这是 ZN 内置实现的替代关系，**不等于完全没有内置隐藏** |
| ZN 运行参数 | `denylist_policy=0`、`enforce_denylist=0 (disabled)`、`memory_type=0 (default)`、`linker=1 (builtin)`；32/64 位均只加载 Vector | 内置 linker 已开；匿名内存未开；不要把“再开 linker/重装 Shamiko”当新优化。KSU 默认 umount 与 ZN 策略要分开核对 |
| su / LKM | 非 Root shell 可看到 `/system/bin/su` 与 `/proc/modules` 中 `kernelsu` | 是明确候选信号；普通 App/美团 namespace 是否相同尚未验证 |
| ADB / 开发者状态 | global `adb_enabled=1`、`development_settings_enabled=1`、`adb_wifi_enabled=1` | 是独立于 Root 的环境风险候选；关闭 ADB 会断开当前研究通道，不在取证前擅自修改 |
| 启动属性 | `user/release-keys`、`ro.debuggable=0`、bootloader locked、verified boot green/enforcing | 没有先加 PlayIntegrityFix/TrickyStore 的证据；本地属性也不代替硬件证明或美团 verdict |

### 美团 12.69.402 精确静态证据

对本机 APK 做 DEX 字符串引用反查，再以 JADX 单类反编译复核：

1. `com.meituan.android.common.fingerprint.FingerprintManager.root()` 循环检查 8 个目录下的 `su`，任一
   `File.exists()` 为真就返回 Root；`com.meituan.metrics.util.g.u()` 也独立检查 11 个 su 路径。两者都包含
   **`/system/bin/su`**。这证明存在真实 Root 检查逻辑，但尚不证明本次提示一定由它触发。
2. `com.meituan.android.hades.impl.widget.RiskUtils` 读取 `adb_enabled`、
   `development_settings_enabled`、`adb_wifi_enabled`；ADB 分支会记录 `local_debug`。其中 ADB 使用旧
   `Settings.Secure` API，而本机命令行 secure/global 视图不同，故“实际返回及是否参与当前封控”仍需运行证据。
3. `FingerprintManager.detection()` 查询 `de.robv.android.xposed.installer` 等包并形成指纹位；这不能扩张为
   “它只查这些包”，也不证明当前 KSU/Vector 管理器包名已被命中。
4. `com.meituan.android.yoda.util.j` 采集 `TracerPid`、native bridge、`magisk.version`、`magisk_hide`、
   `ro.debuggable`、`ro.secure`、ADB/开发者状态等环境字段。
5. APK 还含 `libmtguard.so`、Defender 和 `/proc/self/maps` 等字符串，但部分 maps 引用属于动态库加载器，
   **不能把所有字符串都当成 Root 检测证据**。美团当前完整 native/服务端算法仍未知。

美团官方旧文章只作背景：2018 年《[Android Hook技术防范漫谈](https://tech.meituan.com/2018/02/02/android-anti-hooking.html)》讨论包列表、maps 与 Java/native 反 Hook；它不是当前客户端检测清单。未找到美团使用 Play Integrity 的一手证据。

### 后续最小区分顺序（均需保持只读或另行当次授权）

1. **保存症状原文/截图与复现路径**，区分 Root 提示、环境风险、功能限制、账号/交易风控；不再同时改多个变量。
2. **用户手动打开美团后，按 PID 只读核对** `/proc/<pid>/root/system/bin/su`、`mountinfo`、`maps`、进程启动时间，
   与 shell 视图分开记录；访问被拒要记为未知，不写成“无痕迹”。
3. **LiquidTab 对照**：若用户愿意暂时失去美团玻璃底栏，可单独移除 LiquidTab 的美团 Vector scope，再由用户
   正常关闭/重开并确认是新建 PID。仅在 LiquidTab UI 关功能不等于模块未注入。此变更需另行授权，不重启系统。
4. **ADB 对照**：研究通道可中断时，由用户单独关闭 USB/无线调试及开发者选项再复测；不要为保留 ADB 再往美团
   注入一个伪造设置的模块，那会增加 Hook 面。
5. **严格隐藏与保留 LiquidTab存在取舍**：严格路线是不 scope 美团并按已核实的 KSU/ZN 单一责任链阻止注入、
   还原挂载；`just_umount` 可保留注入但不是完全隐藏。anonymous/builtin linker 只在有内存层证据时单变量评估。
6. **不把外部 Shamiko、HMA、PlayIntegrityFix 当第一轮答案**，不保证任何组合能绕过；单变量无差异就停止叠加。

## 临时 Root 工具生态逆向与内核内存泄漏分析（2026-11-27）

> **与原厂驱动慢性泄漏区分（2026-12-01 补记）**：本机连跑 16 天观测到的 `SUnreclaim` / `kmalloc-192` + `kmalloc-64` 每日 `~80 MiB` 不可回收 Slab 线性增长（16 天累计 `1.29 GiB`），已通过 KFENCE 活体调用栈**实锤与 `kiroot` / `KernelSU` 无关**，根因系联发科/vivo 原厂驱动 `mtk_spmi_pmic_adc.ko`（`pmic_adc_read_raw` 误用 `devm_regulator_get_optional`）与 `vivo_rsc.ko` 的内核 Bug；**软重启对此 0 回收、严禁热解绑 `mtk-spmi-pmic-adc`**。完整溯源见 [`originos/memory-analysis/README.md` §11](../memory-analysis/README.md#11-16-天长续航卡顿与内核-slab-持续泄漏完整溯源2026-12-01)。

> 基于本地静态逆向（JADX / DEX 提取 / ELF SHA-256 跨包对账）对比分析 vivo 生态常见提权工具：
> `Shark 原版 (c6603cd)`、`kiroot.apk`、`x300s.apk (com.x300pro.auto)`、`shark vivo.apk (XF3 Pro 改版)`、`Rift_1.1.apk`、`白鹿提权助手 1.2.0.apk`。
> 全程离线分析，不触发实际漏洞利用，旨在记录底层资源管理机理与自研工具设计准则。

### 1. 载荷指纹与衍生关系

| 工具 | 核心载荷指纹 (SHA-256) | 架构与适配目标 | 工程包装特征 |
|---|---|---|---|
| **kiroot.apk** | `poc_tmp_root`: `02ae7e78...`<br>`kernelsu.ko`: `b98df71a...`<br>`ksu_patch.txt`: `468e27c1...` | 天玑 9300+ / 6.12.58<br>(`gdd6fd5c98918`) | 极简 Java + Shizuku，仅内嵌单目标载荷，单发执行，用完即退。 |
| **x300s.apk**<br>(`com.x300pro.auto`) | APK: `1de99ba6...`<br>3 份 ELF PIE (`95,416 B`, Clang 19.0.1): `auto_x300p` / `auto_x300p_old` / `auto_x300p_c3e244f`<br>2 份 LKM: `kernelsu_61258.ko` / `sukisunova_android16-6.12.ko` | 6.12.58 (`tag 3127 / 7742`)<br>6.12.81-android16-6-gc3e244f20fca (`tag 5657`, 首测 `verified=false`) | 零网络权限、零遥测，仅申请 Shizuku `API_V23`；通过 `AutoFlow.java` 7 步状态机驱动 `/data/local/tmp/x300p_auto`。3 份二进制同源 `plant_core.inc` 架构，仅内嵌不同内核偏移常量。 |
| **Rift 1.1** | 与 kiroot **逐字节完全相同** (100% 相同 SHA-256) | 天玑 9300+ / 6.12.58 等多目标 | Compose 壳，引入复杂的常驻脚本通道（`worker.sh`、`dispatch.sh`、`t28k`），外置动态提取支持。 |
| **Shark 原版** | 包含完整 C 源码基线 (`c6603cd`)，符号一致 | 覆盖 v2505a 等多端口 | 内置看门狗（Watchdog）、`RunLock` 互斥、退出闭环清理与内存还原逻辑。 |
| **shark vivo** | 本地清空 so，改由云端动态拉取并阅后即焚 | X Fold3 Pro (6.1.172) | 二次打包壳，增加卡密鉴权与脱敏日志，防止载荷被静态直接提取。 |
| **白鹿提权助手 1.2.0** | 包含自身专用 native so | 仅适配 6.6.127 (iQOO Neo10 Pro+) | 前端毛玻璃 UI 与只读探测 (`KernelProbe.java`) 设计出色，但无 OS7 门禁绕过，不适用当前环境。 |

### 2. 为什么 Rift 会造成数 GB 内存丢失，而 kiroot / Shark 不会

实机与逆向比对证实，即便底层二进制载荷相同，包装层工程设计的优劣对内核健康度有决定性影响：

1. **内核 ftrace 环形缓冲区膨胀未还原（GB 级内存蒸发主因）**：
   - **机制**：物理页分配探测阶段必须临时调大 `/sys/kernel/tracing/buffer_size_kb`。在 Linux 内核中，该缓冲区是**按每一个 CPU 核心独立分配物理页**的。在 8 核天玑 9300+ 上，256MB 的设置会直接霸占 `256MB × 8 = 2GB` 的物理不可换出内存（`SUnreclaim`）。
   - **Shark**：在退出/异常钩子中强制重置 `echo 0 > tracing_on; echo 1 > buffer_size_kb` 并调用 `echo 3 > /proc/sys/vm/drop_caches` 释放借用页。
   - **kiroot**：单次运行并施加压力上限（`POC_PRESSURE_MB=700`），进程退出由内核统一收回。
   - **Rift**：封装脚本（`x300root.sh` / `run98260.sh`）在异常或多轮重试时**彻底遗漏复位命令**，导致数 GB 物理内存被永久锁定在内核区，直至整机重启。
2. **Rift 脚本死循环与常驻进程泄漏（Fork 枯竭）**：
   - Rift 在 `assets/pyb110/worker.sh` 注释中明确记录了此缺陷：plant 每次触发都会 fork 脚本，若后台常驻通信脚本 `dispatch.sh` 未受控退出，将导致孤儿 root 进程堆积。
   - 当系统 PID/Fork 耗尽后，脚本的 `sleep` 随之失败，退化为死循环空转忙等，造成 100% CPU 满载、发热严重并拖垮内存。
3. **Pipe Array 与 SLAB 占位无序堆积**：
   - 堆喷占位需要申请海量管道与 SLAB 块。
   - **Shark** 具有超时看门狗与互斥锁，上一轮失败必先释放旧 holder；**kiroot** 保持单发；
   - **Rift** 粗暴并发/连发重试（甚至混跑 `t28k` 与 `poc_tmp_root`），旧句柄未释放即开新喷洒，导致内核 SLAB 内存长期驻留无法回收。

### 3. `x300s.apk`（跨缓存 `skbuff` 堆喷系）vs `kiroot.apk`（原位修补系）内存代价与原料对比

除包装脚本层面的泄漏外，`x300s.apk` 这类基于 `plant` / `shark` 演进的工具在底层机制上同样会产生固定的物理内存驻留损耗，而 `kiroot.apk` 则完全不会。两者的本质差异源于**内存利用架构**与**前置原料维度**的不同：

| 对比维度 | `kiroot.apk`（定制手术刀 / 原位数据修补） | `x300s.apk`（通用堆喷 / 跨缓存页替换） |
|---|---|---|
| **核心内存机制** | 用户态内存施压（`POC_PRESSURE_MB=700`）促进回收后，直接定位子进程自身的合法 `struct cred` 做原位偏移修补（`STEP1 cred+0x40` → `STEP3 cred+0x42`）。 | 使用 Socket Buffer（`skbuff`）跨缓存区喷射（单轮最高 1 GB，最多 3 轮；部分衍生版在 6.12.58 下调至 ~256 MB），将伪造的 `cred`/`task` 结构布置在 Socket 缓冲区物理页中。 |
| **为何 `x300s` 必然丢内存** | **无常驻损耗（0 MB 残留）**：不依赖寄生于 Socket 的伪造对象。挂载 `kernelsu.ko` 后子进程正常退出，用户态 VMA 与管道 FD 由内核按标准生命周期 100% 自动回收。 | **不可释放的生命周期绑定（丢失 1~2 GB）**：内核活跃指针已指向寄生在 `skbuff` 中的伪造结构。一旦关闭对应 Socket FD，引用计数归零并释放变形 Slab 时会**立即触发 Kernel Panic**。工具只能派生常驻进程 `t61269-hold`（`PARKED=1`，`cred pool frozen`）永久冻结该内存池直至重启。 |
| **所需前置“原料”** | **重度原料（225 个精确内核符号）**：依赖 `ksu_patch.txt` 提供特定编译版号（`6.12.58-gdd6fd5c98918`）的 225 个链接期符号地址（如 `commit_creds`、`init_cred`、`find_task_by_vpid`、`sys_init_module` 等）。 | **极简原料（约 15 个通用偏移）**：仅需从公开 `boot.img` 通过 `recover.py` 解析 BTF 与头部，提取约 15 个结构体几何参数（`k_itimer` 大小、`task_struct` 大小、`cred` 偏移、`timer_site_low21`、`copy_process_low21` 等）。 |
| **工程优劣与泛化性** | 体验极致干净、零内存残留；但死绑单一内核编译哈希，OTA 升级任意小版本均需重新逆向全量符号。 | 适配门槛极低（拿到新 `boot.img` 跑脚本即可生成配置），靠大体量堆喷抹平符号未知的缺陷；代价是牺牲物理内存与后台驻留。 |

### 4. 针对新内核（如 `6.12.81`）制作 `kiroot` 式“零内存损耗”方案的可行性评估

针对能否在新内核（如 `6.12.81-android16-6-gc3e244f20fca`）上实现 `kiroot` 式不丢内存的效果，从系统架构与内核逆向角度的定性结论为：**理论上完全可行，但无法仅凭 `x300s` 现有原料实现，且单版本逆向与维护成本极高。**

1. **现有原料的局限性**：
   - `x300s` 当前仅具备从 `boot.img` BTF 提取的十几个结构体大小与低位偏移，缺乏内核关键函数符号表，在架构上无法直接改为原位修补，必须补齐原料并重构底层引擎。
2. **理论实现路径（三大核心条件）**：
   - **全量符号表重构**：从新固件 `boot.img` 解包未压缩的 ARM64 内核 `Image`，利用 IDA Pro / Ghidra 配合 Linux 6.12 符号控制流特征比对（BinDiff），重新定位 `6.12.81` 中对应的 200+ 个核心函数静态地址，生成新内核专用的符号映射表。
   - **纯数据流篡改（Data-Only Patch）规避硬件防线**：现代 ARMv9（天玑 9300/9400 Cortex-X4）与 Android 16 GKI 强制启用 kCFI（控制流完整性）与 PAC/BTI（指针认证），篡改代码段或函数指针会直接触发 Panic。必须沿用 `kiroot` 的纯数据流路径——在受控写原语仍存活的前提下，仅原位修改进程自身的凭证数据字段（`uid` / `gid` / `cap_effective` 等不受 PAC/CFI 保护的数据域）。
   - **模块签名校验临时放行与干净退出**：定位新内核的模块签名检查点（`CONFIG_MODULE_SIG_FORCE` / `module_sig_ok` 流程），原位临时放行以加载针对 `6.12.81` 编译的 `kernelsu.ko`，随后恢复校验位并退出全部辅助进程，即可实现零内存锁定的闭环回收。
3. **现实工程瓶颈**：
   - 阻碍该方案普及的并非技术不可行，而是**极高的单版本维护成本（版本脆弱性）**。`kiroot` 模式每次面对厂商月度 OTA 小版本更新，200+ 符号地址均会重排失效，需要耗费大量人工逆向时间；而 `x300s` 模式仅需几秒脚本即可从 `boot.img` 提取十几个通用偏移，因此社区工具普遍在“开发维护成本”与“用户运行时 1GB 内存代价”之间选择了后者。

### 4.1 实测修正：6.12.81 的符号表可脚本重建，但移植**没做完**（2026-11-27 复核）

上一条把成本估重了，但 17:37 那版又估轻了。两次都对过 6.12.81（`gc3e244f20fca-abogki576505657`）：

- **符号地址确实可脚本化**：225 条表是外部数据（`/data/local/tmp/ksu_patch.txt`），内容就是 `kernelsu.ko` 的 225 个未定义符号，
  从内核 Image 的 `kallsyms` 直接重建即可。6.12.58 用旧表做锚点反解后 **225/225 精确命中**；6.12.81 上 `offsets` 与
  `relative_base` gap=0、133,660 条符号单调，225 条全部命中，且与 6.12.58 表逐行比对 **0 条地址相同**。
- **4 个探针站点只是一部分**：`load_module+0x28dc/0x2924/0x2948/0x2964` 落在 `bl` 的下一条指令
  （`blocking_notifier_call_chain_robust` / `parse_args` / `mod_sysfs_setup` / `codetag_load_module` 的返回点），
  6.12.81 对应 `+0x2db0/0x2df8/0x2e1c/0x2e38`（间隔 `0x48/0x24/0x1c/0xc` 逐条一致）。
- **同一份 payload 里还有 8 个内联内核链接期地址**（`movz/movn/movk` 立即数，`strings` 搜不到）：
  `load_module`、`aggr_pre_handler`、一个 `slide_anchor`（`leak_slide` 用 `-anchor` 的形态存，**KASLR slide 就是从它算出来的**）
  以及 5 个 `.data` 目标地址。当日脚本只改了 4 个字符串，这 8 个一个没改——所以成品 APK 在 6.12.81 上会把
  slide 算偏、把函数指针写到错误位置。
- **`struct cred` 布局两版完全相同**（size `0xb8`，`cap_effective` 在 `+0x40`），`cred+0x40` / `cred+0x42` 不用动；
  `kernelsu.ko` 的 vermagic 已归一化为 `6.12.76-4k`，与 build 无关。
- **`complete_formation`（m7）无独立符号**（6.12.58 的近 55 万条符号快照里查无此名），该挂点本来就失效且非致命。

产物与复现步骤见 [kiroot-61281/PORT-61281.md](kiroot-61281/PORT-61281.md)。当前状态：**不能装机**——8 个内联地址里还有 7 个
需要 6.12.81 的 Image 才能解（本机没有），`build_61281.py --audit` 会直接拦住不全的包。

### 5. 自研调试工具与 IDE 底层设计准则

面向后续自研 IDE / 手机端调试集成工具的架构经验：

1. **Clean-on-exit 退出闭环**：凡是修改过内核参数、启用 tracing、挂载管道或拉大系统水位的逻辑，必须在信号处理器（Signal Handler）与 `atexit` 中注册严格的对偶复原逻辑。
2. **拒绝多层常驻脚本桥接**：避免在设备侧使用粗暴的 Shell `while true` 轮询脚本做 IPC，优先使用标准 I/O 管道（stdio）或抽象 Unix LocalSocket，杜绝孤儿进程和 Fork 枯竭风险。
3. **坚持单发与幂等性**：失败时切忌无脑并发重试，必须执行“探测 -> 验证 -> 失败清理 -> 退出”的清晰状态机，保持设备纯净（设备不是草稿纸）。
4. **AI 辅助分析的上下文安全隔离（防网关误拦截）**：归档文档若包含高危历史命令序列或原始利用细节，被整篇拉入会话上下文时易触发上游云端网关（`daily-cloudcode-pa.googleapis.com`）的内容安全拦截；文档记录与工具分析应坚持纯架构、内存生命周期与防御排障视角，按需分段读取。

## LSPosed (`0 system`) + HMA + Geto 银行环境检测实战与认知修正（2026-12-03）

> 现场：vivo X Fold6（PD2545 / Android 17 SDK 37），KernelSU `v3.3.1`（`32681`）+ Zygisk Next `1.5.3` + **官方 LSPosed `2.2.2 (7954)`** + Hide My Applist `v3.8.3.r520`（`com.tsng.hidemyapplist`，服务版本 `104`）+ Geto；目标：ZA Bank `com.zhongan.ibank`（`v3.9.31`，`targetSdk=36`）。用户反馈按以下方案配置并完成同步后已成功进入（期间未影响机内原有 ~50 个已 Hook 应用）。

### 1. 「这次 Hook `system_server` 居然没事」的原因与边界

此前仓库模块普遍刻意保持「零 `system_server` 作用域」，一度容易误以为在临时 root 下 Hook `system_server` 必定崩溃或丢 root；本次实测给出更准确的边界：

| 维度 | 为什么以前出事 / 避讳（高危） | 为什么这次 HMA 挂 `0 system` 稳如磐石 |
|---|---|---|
| **框架底座** | 早期（2026-11-15）使用 Vector `vectord`，遇到软重启重放/双 daemon 抢 binder 及就地热升级风暴 | 已切回**官方 LSPosed（`lspd` v2.2.2 / API 102）**，单次干净软重启注入，`system_server`（PID `11380`）、`lspd`（`11250`）、`zygote64`（`11235`）全程稳定 |
| **触发路径** | 2026-11-15 实测崩溃根因是 `pm install` 绕过与 `PACKAGE_*` 广播踩中 vivo 备份 `TransportManager.onPackageChanged` NPE | HMA（`libhmahook.so` + `AppsFilterHookForTPlus` / `ComputerEngineHook` / `ActivityStarterHook` / `PlatformCompatHook` / `GetChangedPackagesHook`）仅在系统服务端做包查询/可见性过滤；启动期 `updateEntireShouldFilterCacheInner` 耗时约 `25.15s`（`dur=25145.781376ms`）后即稳定常驻，不发高危 `PACKAGE_*` 广播 |
| **策略边界** | 并不代表从此随意往 `system_server` 塞自研补丁 | 结论应修正为：**官方 LSPosed 下挂 `0 system` 本身不会必崩**；自研 vivo 微调仍优先放 `systemui`/`launcher` 等外围进程（免软重启可热更新、最小影响面），只有像 HMA 这类必须做跨应用 `PackageManager` 全局隔离的场景才给 `0 system`，并通过白名单精确收敛作用对象 |

### 2. ZA Bank（`com.zhongan.ibank`）绕过与「零连带影响」方案

单一手段在本机均失效，必须把检测面拆开、逐层隔离：

1. **为什么单靠 KSU 卸载模块 / Zygisk Next / Geto 仍闪退或弹窗**：
   - 仅开 KernelSU 对 ZA Bank 的自定义「卸载模块」，App 仍持续提示关闭 USB 调试；
   - 关闭全局默认卸载改走黑名单思路（配合 Geto 关闭开发者选项 / USB 调试、调整 Zygisk Next），ZA Bank 依然直接闪退——说明它同时在检查**已安装敏感应用包名列表**（Geto、KSU/LSPosed 管理器、Xposed 模块及 Root/代理工具等）。
2. **最小影响面的 HMA 白名单配置（仅影响 ZA Bank，不影响其余 ~50 个已 Hook 应用）**：
   - LSPosed 中仅对 User 0 启用 HMA，作用域严格只勾 **`0 system`**；
   - 不开全局开关（全局 `forceMountData: false`、`aggressiveFilter: false`）；
   - 新建白名单模板 **`ZABankWhitelist`**（`isWhitelist: true`，仅放行 `194` 个常规日常用户应用及 `com.zhongan.ibank` 自身，隐藏 `91` 个 Root/Xposed/调试/Geto/代理/模块包）；
   - `scope` 字典**只放 `com.zhongan.ibank` 一项**（`useWhitelist: true`、`aggressiveFilter: true`、`excludeSystemApps: true`），这样系统应用和白名单之外的所有三方检测包对 ZA Bank 不可见，而机内其它 ~50 个常规 App 完全不进 HMA 过滤路径。

### 3. OriginOS 7 踩坑：HMA 刚开提示「系统服务未运行」的根因与 10 秒解法

- **目录变化（v3.8.3）**：HMA 系统端目录已不在 `/data/system/`，而在 `/data/misc/systemkeys/hide_my_applist_<16位随机串>/`（本机为 `hide_my_applist_qwktiqvurtjiszdo`，属主 `system:system`，SELinux `u:object_r:systemkeys_data_file:s0`），权威排障日志为 `<目录>/log/runtime.log`。
- **与 `preStart_down` 的冷启动竞态（实机日志锤实）**：
  1. 从 vivo 桌面冷启动 HMA 时，桌面会先以 `preStart_down` 预拉进程并立刻触发 `am_uid_active`（`15:52:07.838`），比进程完成 `attachApplication` 与发布 `com.tsng.hidemyapplist.ServiceProvider`（`15:52:07.961` `preStart app not async finishAttachApplication`）早了百余毫秒；
  2. `HMAService` 的 `IUidObserver.onUidActive`（`Lb61.onUidActive`）此时去调 `getContentProviderExternal("com.tsng.hidemyapplist.ServiceProvider", 0, null, null)` 会扑空（`runtime.log` 记 `[ERROR] Failed to get provider`），客户端回退旧版 `package` binder 码 `0x484d4144`（`"HMAD"`）又因已废弃返回 `-74`，导致首页误报「系统服务未运行」，`MyApp.onCreate()` 的配置同步也没送出去；
  3. **千万不要上滑强杀重试**（再次从桌面冷启仍会撞 `preStart_down`）。正确做法是**保持原进程存活**，切后台/息屏待系统发 `am_uid_idle` 冻结后再回到前台（`16:03:01` 实测再次触发 `onUidActive`，`runtime.log` 立刻记下 `Send binder to app`）；
  4. **补齐 UI 刷新与配置落盘（无需重启）**：HMA 收到 Binder 后不会自动刷新首页或补发配置（`ServiceClient.syncConfig` 仅在 `MyApp.onCreate()` 与修改保存 `Lmj.d`/`Lmj.h` 时触发）。先点底部「设置」再切回「首页」即可看到状态变为「系统服务运行中，版本 104」；随后在「设置」里拨动一次「详细日志」开关（开再关），即可通过界面把 `/data/user/0/com.tsng.hidemyapplist/files/config.json` 正式同步写入 `/data/misc/systemkeys/hide_my_applist_<随机串>/config.json` 并实时生效。

## 上游致谢与链接

- [CyberMeowfiaNS](https://github.com/XingChenRS/CyberMeowfiaNS) —— 6.12.58 参考源码与案例矩阵
- [RootMyVivo](https://github.com/zenyxx-xd/RootMyVivo) / [RootMyVivo-Payloads](https://github.com/zenyxx-xd/RootMyVivo-Payloads)
- [GhostLock-App](https://github.com/YuKongA/ghostlock-app) —— 提取器 / CLI / 内核 profile 框架
- [KSuRoot (hmascs)](https://github.com/hmascs/KSuRoot) —— 122 条厂商载荷 / 载荷构建 / vr.ko 绕过
- [NebuSec/CyberMeowfia](https://github.com/NebuSec/CyberMeowfia) —— CVE-2026-64560 PoC
- [feiguang-ai/plz110-6.12.69-cve-2026-64560-ksu](https://github.com/feiguang-ai/plz110-6.12.69-cve-2026-64560-ksu) —— 一加 15T 6.12.69 设备验证移植；本仓库 PD2545D 端口的 `bridge-6.12`（uhid+configfs）与 profile 流水线来源（Apache-2.0）
- [DFRoot](https://github.com/diabl0w/DFRoot) / [DirtyFrag](https://github.com/mitschud/DirtyFrag) —— CVE-2026-43284
- [JerryTse-OSS/VIVO-OTA-Tracker](https://github.com/JerryTse-OSS/VIVO-OTA-Tracker) —— OTA 协议参考

## 安全声明

仅用于自有设备的研究记录。内核漏洞利用工具存在导致内核 panic / 重启的风险（本仓库的
所有实机探测均选择了受控/可回退模式，且无持久化写入）。请勿在非自有设备上使用。

**PD2545D 64560 端口的执行顺序**：`tools/pd2545_run.sh` 先跑只读
`--preflight` 闸门，再直接 `--run`，并用 `FG_ROOT_EXEC` 执行 root proof
脚本；vr.ko 的 sys_exit 探针拆除与 tag 清理已内置，**不要求 boot.img**。
风险仍是 r59 与设备私有 respin 的符号/PHYS_DELTA 差：失败可能 panic/重启，
但不写分区、可恢复。2026-10-17 22:25 的 55962 运行已在 attempt 1 喷洒后掉线，
当前设备未回到 USB；恢复后先跑只读 `tools/pd2545_preflight.sh`，确认
`posix_timers` slab 几何和是否重启，再用 `tools/pd2545_watch_dump.sh`
做受控重跑。没有 boot.img/源码包也可以继续，精确化靠设备自身的只读几何。
