# vivo后台保护计划（VivoBgGuard）

> 原创 OriginOS 7 后台保活与防误杀控制模块（modern **libxposed API 102** + **Jetpack Compose Material You Dynamic Color**，当前 `0.2.0`）。
> **严格单作用域 `com.vivo.sps`**，**零 `system_server` Hook**，**无需 Root 权限**，每次配置修改毫秒级实时生效、免重启；结合 `com.vivo.sps` 全链路清理/冻结拦截与 OriginOS 原生 Binder 通道（`oom_common_override` + `AmsKillingPolicySkipper`），在不碰系统框架的前提下实现双层真保活与三大防卡死安全阀。

## 1. 基本信息

| 项目 | 值 |
|---|---|
| 应用名称 | vivo后台保护计划 |
| 包名 | `dev.ganvivo.bgguard` |
| 作用域 | **仅 1 个**：`com.vivo.sps`（绝不勾选 `system_server`） |
| 框架与界面 | libxposed API 102（`minApiVersion=102`，`staticScope=true`，无 `assets/xposed_init`）+ Gradle / Jetpack Compose Material 3 Dynamic Color（壁纸动态取色、深浅自适应） |
| 签名 Keystore | `shared/signing/vivobgguard.keystore`（alias `vivobgguard`，SHA-256 `F6:77:D6:…:A3:5F:3`） |
| 权限需求 | 仅 `QUERY_ALL_PACKAGES`（用于列出应用名称与图标）；**无需 Root**、无需联网、零后台常驻服务 |

## 2. 功能与用户体验设计

### 首页清爽聚焦 + 独立管理抽屉（`v0.2.0` 重构）
- **保护（首页）**：顶部 Material You 主控卡（实时可用内存进度条、保护总开关、一键释放常规护航、铁桶/常规/拦下三项核心指标）+ **仅展示已受保护应用**（分为「铁桶保活」与「常规护航」两组，超过 6 项自动折叠），绝不在首页平铺全部上百个未选应用；点击任意应用弹出底部操作抽屉即刻调整级别。
- **管理保护应用（独立选择器）**：通过首页右下角悬浮按钮进入，支持搜索与「全部 / 已保护 / 运行中 / 系统高耗电 / 最近任务已锁 / 系统特权」六维筛选，分段按钮一键切换三档并实时下发。
- **为什么免 Root 也能实时生效**：模块本身注入运行在系统后台管理服务（`com.vivo.sps`，`uid=1000`）内；你在 App 里的每次增删都会通过 `FLAG_RECEIVER_REGISTERED_ONLY` 本地有序广播实时推给 `com.vivo.sps`，它当场刷新内存拦截表、同步 `OomCommonList`/`AmsKillingPolicySkipper` 并写入 `Settings.Global` 持久化，全程无需 Root、无需重启。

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
| **清理与冻结拦截** | `com.vivo.nrms.action.{i,j,l,p}.c`（`ForceStopAction` / `FullKillAction` / `KillAction` / `SignalAction→LmkdConnection`）+ 兜底 `g.a0.{t,i,c}`、`SpKillPackageHelper`、`z2.a.{o,b}` | 逐项过滤受保护应用，保留同批未保护应用的正常回收；铁桶可选阻断 `g.a0.c`（`freeze`） |
| **底层 OOM 护航** | 通过 `com.vivo.sps` 原生 `g.a0.q("oom_common_override", bundle)` 向 `OomCommonList` 写入独立策略 `policy="vivo_bg_guard"`（铁桶 `adj=445` / 常规 `adj=515`） | 内核 `lmkd` 低内存回收时优先清理普通缓存应用（700–999），不干扰系统原有 `app_pinner`/`static` 规则 |
| **AMS 清理跳过表** | 调用 `g.d.k().q("VIVO_BG_GUARD", list)`（`AmsKillingPolicySkipper` 独立 owner，不覆盖系统 `NRMS-PINNER`） | 通知 `system_server` AMS 跳过对受保护包的空进程/缓存进程自动查杀策略 |

## 4. 常驻配置登记（《设备不是草稿纸》合规清单）

本模块绝不向 `/data/local/tmp`、`/sdcard`、`/data/adb` 或 `com.vivo.sps` 私有目录写入任何文件，常驻持久化仅包含以下两处：

1. `/data/user/0/dev.ganvivo.bgguard/shared_prefs/bg_guard_prefs.xml`：本 App 私有偏好，保存用户保护名单配置与最近 200 条历史拦截记录。
2. `Settings.Global` 键 `ganvivo_bg_guard_cfg_v1`：由 `com.vivo.sps`（`uid=1000`）在收到本 App 配置下发时写入的纯 JSON 字符串，用于 `com.vivo.sps` 重启后在未打开 UI 前自动恢复保活策略；卸载或清理时可执行 `adb shell settings delete global ganvivo_bg_guard_cfg_v1` 一键清除。

## 5. 构建方式

```powershell
$env:JAVA_HOME = "C:\Program Files\jdk-21.0.8+9"
$env:ANDROID_HOME = "C:\Users\jaqenze\AppData\Local\AndroidSdk"
cd original-modules\vivo-bg-guard
.\gradlew.bat :app:exportReleaseApk --no-daemon
```

产物输出至 `original-modules/vivo-bg-guard/dist/VivoBgGuard-0.2.0.apk`（`.gitignore` 屏蔽，不入库）。

## 6. 启用与验证

1. 手机解锁状态下通过 `adb install -r original-modules/vivo-bg-guard/dist/VivoBgGuard-0.2.0.apk` 安装；
2. 在 LSPosed / Vector 管理器中启用「vivo后台保护计划」，确认作用域**仅勾选 `com.vivo.sps`**；
3. 重启 `com.vivo.sps`（或下次框架重载生效）后打开「vivo后台保护计划」，顶部显示「● 双层后台保护运行中」即已激活；
4. 只读日志核验：`adb shell su -c "logcat -d -s VivoBgGuard"`。
