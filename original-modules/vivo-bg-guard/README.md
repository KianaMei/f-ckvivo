# OriginOS性能救星（原 vivo后台保护计划 / VivoBgGuard）

> 原创 OriginOS 7 综合性能与控制套件（后台保活 + 安装免检自由装 + 可选 Root 温控/配置/精确重启作用域），使用 libxposed API 102 与 Jetpack Compose，当前版本 `0.4.1`。
> LSPosed 4 作用域：`com.vivo.sps`、`com.android.packageinstaller`、`com.iqoo.secure`、`com.vivo.safecenter`（**绝不勾选 `system_server`**）。核心保活与安装免检无需 Root 即可运行；「温控」与「免检」页提供**默认关闭的可选 Root 通道**，支持零重启热覆写 MTK `thermal_core`、免 ADB 直改系统配置与精确 PID 重启作用域。

## 1. 基本信息

| 项目 | 值 |
|---|---|
| 应用名称 | OriginOS性能救星（原名：vivo后台保护计划） |
| 包名 | `dev.ganvivo.bgguard`（保留不变，同签名覆盖安装无缝继承原有名单与设置） |
| 作用域 | **4 个（零 `system_server`）**：`com.vivo.sps`、`com.android.packageinstaller`、`com.iqoo.secure`、`com.vivo.safecenter` |
| 框架与界面 | libxposed API 102（`minApiVersion=102`，`staticScope=true`，无 `assets/xposed_init`）+ Gradle / Jetpack Compose Material 3 Dynamic Color（三大主域：`后台`〔内含 `保护 / 动态 / 策略` 二级分段〕· `温控` · `免检`；折叠屏自适应：内屏 `≥600dp` 左侧竖向 `NavigationRail`，外屏底部 `NavigationBar`） |
| 签名 Keystore | `shared/signing/vivobgguard.keystore`（alias `vivobgguard`，SHA-256 `F6:77:D6:…:A3:5F:3`） |
| 权限需求 | `QUERY_ALL_PACKAGES` 用于列出应用与检测作用域版本，签名权限 `dev.ganvivo.bgguard.permission.CONTROL` 用于配置通信；Root 仅在用户主动开启可选通道时调用 `su` |

## 2. 功能与用户体验设计

### 首页清爽聚焦 + 独立管理抽屉（`v0.2.0` 重构）
- **保护（首页）**：顶部 Material You 主控卡（实时可用内存进度条、保护总开关、一键释放常规护航、铁桶/常规/拦下三项核心指标）+ **仅展示已受保护应用**（分为「铁桶保活」与「常规护航」两组，超过 6 项自动折叠），绝不在首页平铺全部上百个未选应用；点击任意应用弹出底部操作抽屉即刻调整级别。
- **管理保护应用（独立选择器）**：通过首页右下角悬浮按钮进入，支持搜索与「全部 / 已保护 / 运行中 / 系统高耗电 / 最近任务已锁 / 系统特权」六维筛选，分段按钮一键切换三档并实时下发。
- **配置回执**。App 先保存选择，再通过带签名权限的有序广播下发。Android 14 及以上显式共享发送者身份，接收端校验包名。只有同版本 `:rms` 回报已写入当前自选名单、且两个强停入口都已挂接，首页才确认这份名单。SPS 主进程从 `Settings.Global` 读取变更。

### 三档分级保护
- **🟢 常规护航（自动继承 + 可手动调整）**：自动同步系统电池设置里的「允许后台高耗电」名单（`content://com.vivo.abe.highpower.provider/malicelist` where `userKill=0`）与「最近任务加锁」名单（`LockedAppManager` / `speedupwhitelist`），也可在 App 内手动加减或排除；在系统内存充裕时稳保不被 `single-cleaner` / `pruner` / `lmkd` 误杀，内存紧张或玩大型游戏时优先让路。
- **🔴 铁桶保活（核心主力，建议 5–8 个）**：在 App 内一键将最怕掉后台的应用（如微信、代理、下载器、主力浏览器/社交）设为铁桶；享有更高底层存活优先级（`adj=445`，高于系统自带 `AppPinner` 第一顺位 `465`），并默认开启**禁止后台冻结**防止切后台断网。
- **⚪ 不干预**：完全交还系统默认管理；若该应用原本在系统高耗电或锁卡名单中，会自动记录覆盖排除。

### 三重防卡死安全阀
1. **手动划卡必杀**：Hook `w.i.o` / `w.i.D`（`Cleaner` 单卡移除入口），识别桌面/多任务手动上划卡片时立刻发放 4.5 秒放行票据并即时撤销其 OOM 护航，确保手动清理干净利落。
2. **低内存自动泄压 + 大型游戏自动让路**：实时读取 `/proc/meminfo` `MemAvailable`（1.5s 缓存）与系统 `perf_game_list` 前台状态；可用内存低于用户设定的警戒线（默认 `1.5 GB`，可选 `1.0–3.0 GB`）或大型游戏在前台运行时，自动临时释放「常规护航」的清理拦截与 OOM 优先级，继续守住「铁桶」；若跌破 `650 MB` 极限线则全面放行保整机不卡死。
3. **一键释放常规护航 & 总开关**：主界面顶部支持 30 秒一键释放常规护航与总开关即时暂停/恢复。

### 「谁想杀我」实时拦截看板
- `com.vivo.sps` 内部使用纯内存 220 条环形缓冲区（`EventRingBuffer`，650ms 去重，**零目标进程落盘**）；
- 仅在打开本 App 或点击「立即刷新」时，通过 `FLAG_RECEIVER_REGISTERED_ONLY` 有序广播按需拉取快照与当前运行中应用的内存占用（Android 14+ 在接收端强制校验 `getSentFromPackage() == "dev.ganvivo.bgguard"`）；
- 每条记录用直白中文呈现原因与裁决结果，并自带「升为铁桶 / 降为常规 / 不再保护」快捷操作按钮。

## 3. 底层机制总览（零 `system_server` Hook）

| 通道 | 作用点（全部位于 `com.vivo.sps` 内） | 效果 |
|---|---|---|
| **RMS 强停** | PD2545 SPS 2.5.39.0 的 `g0.b.c0(SpCallerRecord, String, String, int, boolean, boolean, boolean, boolean)` 与 `z2.a.l(String)` | 前者取得调用方、目标包与原因，后者覆盖 `z2.a.v` 直接强停的分支。二者使用同一套铁桶、手动划卡与低内存裁决。 |
| **清理与冻结拦截** | `com.vivo.nrms.action.{i,j,l,p}.c`（`ForceStopAction` / `FullKillAction` / `KillAction` / `SignalAction→LmkdConnection`）+ 兜底 `g.a0.{t,i,c}`、`SpKillPackageHelper`、`z2.a.{o,b}` | 逐项过滤受保护应用，保留同批未保护应用的正常回收；铁桶可选阻断 `g.a0.c`（`freeze`） |
| **底层 OOM 护航** | 通过 `com.vivo.sps` 原生 `g.a0.q("oom_common_override", bundle)` 向 `OomCommonList` 写入独立策略 `policy="vivo_bg_guard"`（铁桶 `adj=445` / 常规 `adj=515`） | 内核 `lmkd` 低内存回收时优先清理普通缓存应用（700–999），不干扰系统原有 `app_pinner`/`static` 规则 |
| **AMS 清理跳过表** | 调用 `g.d.k().q("VIVO_BG_GUARD", list)`（`AmsKillingPolicySkipper` 独立 owner，不覆盖系统 `NRMS-PINNER`） | 通知 `system_server` AMS 跳过对受保护包的空进程/缓存进程自动查杀策略 |

### 可选 Root 零 Hook 温控调控（`v0.3.0+`）
- **默认零 Root 静默**：应用启动与后台保护页绝不主动申请 `su`；仅当用户主动点击启用后才连接 Root，随时可一键关闭回归纯无 Root 模式。
- **原生零侵入机制**：基于 PD2545 `/vendor/bin/thermal_core` 原生目录优先级（先读 `/data/vendor/thermal/<name>`、再回退 `/vendor/etc/thermal/<name>`）与原生明文首行 `[policy_type]` 识别，全程不 Hook `system_server`、不改只读 `/vendor`、不重启 `thermal_core`；以本机真实原厂策略解码底座动态合成，**强制保留 `[LTF]`、`[mtk-skin-control]`、`[mtk-cpu-isolate]`、`[charger-cooler]`、`[thermalhal-threshold]` 硬件防烫底线**，通过 `/vendor/bin/thermal_intf` 跳板秒级热重载。
- **四档预设 + 自定义起步温度 + 实时频限看板**：支持「原厂默认 / 日常丝滑（推荐，38°C 以下满血）/ 高能持久（41°C 起步）/ 跑分直通（鲁大师同款无表限频、免伪装包名）」以及 1°C 步进自定义 CPU（34~45°C）/ GPU（35~46°C）起步温度曲线；实时读取壳温 `tz_shell` / 芯片 / 电池温、`/proc/powerhal_cpu_ctrl/perfserv_freq` 三簇上限与 `/proc/gpufreqv2/` GPU 上限；可联动同步覆盖抖音专属档 `thermal_policy_06.conf` 与启动加速档 `thermal_policy_07.conf`。

### 安装免检自由装融合 + Root 配置直改 + 精确 PID 重启作用域（`v0.4.0` 新增）
- **融合安装免检 `0.1.1` 安全版**：完整合入 `com.android.packageinstaller`、`com.iqoo.secure`、`com.vivo.safecenter` 三路 Hook（保留系统确认与 ADB 会话结果回传，避免 0.1.0 误报权限拒绝），跳过商店风控、多引擎查毒等待、vivo 密码校验、事后查毒弹窗与隔离箱写入；自动检测旧版独立模块 `dev.ganvivo.installerunlocker` 并提醒在 LSPosed 取消勾选防重复 Hook。
- **Root 系统配置直改（免 ADB）**：实时读写 `Settings.Global` 中的安装免检开关（`ganvivo_installer_bypass_risk` / `ganvivo_installer_disable_quarantine`）、ADB 云端校验（`verifier_verify_adb_installs`）、系统包验证器（`package_verifier_user_consent`）与游戏温控开关（`vivo_gamethermal_switch`），并支持一键自授 `WRITE_SECURE_SETTINGS` 权限与直写后台保活配置 `ganvivo_bg_guard_cfg_v1`。
- **精确 PID 可选重启作用域**：仅白名单放行本模块 4 个作用域，两阶段 `/proc/<pid>/cmdline` 校验 + 精确 `kill -9 <pid>`（硬编码黑名单严禁触碰 `system_server` / `zygote` / `lspd` / 自身，禁用 `pkill` 与 `force-stop`），实时显示各作用域存活 PID，支持单点或勾选批量重启且强制二次确认。

## 4. 常驻配置登记（《设备不是草稿纸》合规清单）

本模块绝不向 `/data/local/tmp`、`/sdcard`、`/data/adb` 或目标系统应用私有目录写入任何临时文件，常驻持久化仅包含以下三处：

1. `/data/user/0/dev.ganvivo.bgguard/shared_prefs/bg_guard_prefs.xml`：本 App 私有偏好，保存用户保护名单配置、最近 200 条历史拦截记录与可选 Root 开关。
2. `Settings.Global` 键：`ganvivo_bg_guard_cfg_v1`（后台保活 JSON）、`ganvivo_installer_bypass_risk`、`ganvivo_installer_disable_quarantine` 及用户主动调整的系统验证/温控开关；可随时通过 `settings delete/put global` 恢复。
3. `/data/vendor/thermal/{thermal.conf,thermal_policy_06.conf,thermal_policy_07.conf}`（**仅在用户主动启用可选 Root 温控并选择非原厂档位时写入**）：带 `# generated-by=vivo-bg-guard preset=<id>` 标识的明文覆写策略，App 内点「恢复原厂」或「还原并停用 Root」即刻删除并热重载回 `/vendor/etc/thermal/`。

## 5. 构建方式

```powershell
$env:JAVA_HOME = "C:\Program Files\jdk-21.0.8+9"
$env:ANDROID_HOME = "C:\Users\jaqenze\AppData\Local\AndroidSdk"
cd original-modules\vivo-bg-guard
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:exportReleaseApk --daemon
```

产物输出至 `original-modules/vivo-bg-guard/dist/OriginOSPerfSavior-0.4.1.apk`（Git 忽略）。回执、配置迁移、清理回调、温控编解码与精确 PID 重启回归测试在本机 JVM 上运行，Robolectric 提供 Android 框架，测试桩对应 PD2545 的 SPS 2.5.39.0。

2026-12-02 本机验证通过 23 项测试（`ControlDeliveryTest` 3 + `RmsPolicyTest` 7 + `RmsReceiptTest` 4 + `ThermalConfCodecTest` 5 + `ScopeRestarterTest` 4）。`versionCode=7` 的 Release APK（`OriginOSPerfSavior-0.4.1.apk`，`3,021,584 B`）与 0.2.2 同签名，SHA-256 为 `66e8136c104e092dc0c92060ea70dd49e11d1eba546bd8bb03aefce3749165ba`；已于 `17:22:20` 通过 `adb install -r` 覆盖装机并完成逐位对账（`system_server=21888`、`lspd=21716`、`zygote64=21680` 不变）。

## 6. 启用与验证

1. 按主仓设备红线，在用户授权、在场且手机解锁时用 `adb install -r` 覆盖安装同签名 APK。原有铁桶名单随应用数据保留。
2. 在 LSPosed 中启用模块并勾选 `com.vivo.sps`。0.2.2 在宿主进程创建时加载。`com.vivo.sps:rms` 可能长期常驻，APK 更新后先确认 RMS 已重新创建，再打开模块或点刷新，旧名单会自动补发。以首页回执核对 RMS 是否已加载本版。
3. 首页显示「RMS 已确认保护名单」并列出 PID 和确认时间。回执核对 `Settings.Global` 中的实际内容；仅主进程回包、名单未写入、或 RMS 强停入口缺失时，首页显示对应状态。旧版 SPS 主进程仍可能覆盖 OOM 策略，所以只有两个进程都回报当前版本才展示 OOM 路径的数量。
4. 验证 QQ 时，记下确认时间，在「谁想杀我」查看此后的 QQ 强停请求和裁决。用 `adb shell dumpsys activity exit-info com.tencent.mobileqq` 对照这段时间的主进程和 `:MSF` 退出记录，单独区分 `:peak` 子进程。

2026-12-01 在 PD2545 上，0.2.0 的 QQ 铁桶选择仅存在于 App 偏好，系统配置键为空。21:18、22:31、23:26、23:43 的 QQ 主进程和 `:MSF` 强停均来自 `com.vivo.sps:rms`。vivo 的分组统计截至 23:36 记录了 11 次 QQ 主进程 `POWER-PEM`。0.2.2 已对照缓存的原厂 DEX 验证入口签名、调用关系与字段。

### 2026-12-02 真机复核

PD2545 运行原厂 SPS 2.5.39.0。09:40 覆盖安装 0.2.2（`versionCode=4`）后，SPS 和 RMS 的 PID 仍与安装前相同，系统配置键为空。约 09:55 用户自行软重启了 Android 框架，内核开机时间保持不变，SPS 主进程和 RMS 都注册了新版接口。10:00 读取系统配置，铁桶名单与 App 保存的选择一致，唯一的铁桶应用为 QQ。

10:12:55–10:15:55 每 15 秒取样一次。QQ 主进程和 `:MSF` 的 `oom_score_adj` 在 13 次后台采样中均为 `445`，ActivityManager 均标记为 `upgrade-vivo_bg_guard`。同一时段两个 PID 都保持不变，cgroup 均显示 `frozen 0`。10:25 复查时两个后台进程仍为 `445`。同一源码的 14 项本地回归测试已重跑通过。

截至 10:25，系统保留的软重启后 QQ 退出记录只有 10:04 的 `:peak` 子进程，原因为 `SIGNALED`（`status=9`），发起方未记录。此时 App 缓存未找到 QQ 拦截事件。上述采样验证了 QQ 后台 OOM 护航，RMS 强停和防冻结拦截仍待同一时段的实际请求及裁决记录。
