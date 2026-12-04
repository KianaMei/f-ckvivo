# VivoWorkbench / OriginOS 交互工具箱（八合一增强套件）

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

面向 **vivo X Fold6（PD2545D / OriginOS 7 / Android 17）** 的纯 **libxposed API 102** 八合一交互工具箱（Vector / LSPosed 兼容）。

> 仅做内存 runtime hook；不写 `/system`、`/vendor`，不向设备落盘任何日志或临时文件，**不请求、不 hook `system`（`system_server`）作用域**。

## 实际构成（八个功能单元 + 一个进程内工具）

| # | 功能单元 | 源码 | 作用域 | 开关（`Settings.Global`，默认全开） |
|---|---|---|---|---|
| 1 | 原子工作台 + 外屏四分屏 + 扇形最近任务 | `SystemUiWorkbenchHooks` / `SystemUiSplitHooks` / `LauncherSplitHooks` / `FanRecentsHooks` / `RecentsWorkbenchHooks` / `PluginBridge` | `com.android.systemui` / `com.vivo.recents` / `com.bbk.launcher2` | `ganvivo_workbench_enabled` |
| 2 | 内屏堆叠取代平铺 + 跨折叠堆叠缓存修复 | `InnerStackToggleHooks` / `StackFoldCacheFixHooks` | `com.vivo.recents` / `com.bbk.launcher2`（插件 CL） | `ganvivo_workbench_enabled` |
| 3 | 跨页自动回图标 + 深层文件夹同步静默展开 | `LauncherHomeReturnHooks` | `com.bbk.launcher2` | `ganvivo_home_auto_page_enabled` / `ganvivo_home_auto_open_folder_enabled` |
| 4 | 全应用小窗 / 分屏解锁 | `MultiWindowUnlockHooks` | `com.android.systemui` / `com.vivo.recents` / `com.bbk.launcher2` | `ganvivo_mw_unlock_enabled`（系统应用另需 `ganvivo_mw_unlock_system_apps=1`） |
| 5 | 小窗无极自由调比例 | `FreeformResizeHooks` | `com.android.systemui` | `ganvivo_freeform_resize_enabled` |
| 6 | 纯净三指截屏 | `SmartShotCleanHooks` | `com.vivo.smartshot` | `ganvivo_smartshot_clean_wake` |
| 7 | 文件库动作栏扩展 VPortal Plus | `VPortalHooks` | `com.vivo.vportal`（仅主进程） | `ganvivo_vportal_enabled` |
| 8 | vivo 输入法 Pro 增强 | `VivoImeHooks` | `com.vivo.ai.ime.nex`（仅主进程） | `ganvivo_ime_enabled` |
| — | 精确 PID Root 重启作用域（6 个） | `ScopeRestarter` | — | App 内二次确认卡片 |

### 已吞并的独立模块（0.4.0 起，四个目录仍在主仓但不再单独构建）

| 原独立模块 | 现状 | 说明 |
|---|---|---|
| `original-modules/vivo-freeform-resize/` | **已并入**（单元 5） | 目录保留作历史台账，设备侧从未安装；后续改动一律改 `vivo-workbench` 内的 `FreeformResizeHooks` |
| `original-modules/vivo-smartshot-clean/` | **已并入**（单元 6） | 同上，workbench 内为精简重写版（`171` 行） |
| `original-modules/vivoportal/` | **已并入**（单元 7） | 包名由 `local.codex.vivoportal` 迁至 `dev.ganvivo.vivoworkbench`（API 102） |
| `original-modules/vivo-ime/` | **已并入**（单元 8） | 包名由 `local.codex.vivoime` 迁至 `dev.ganvivo.vivoworkbench`（API 102） |

> **仍保持独立的模块**（避免相互牵连）：`vivo-power-insight`、`drag-all`、`dm-silencer`、`vivo-tws-popup`、`xhook`、`fq-fold-pad`、`origin-tweaks`、`vivo-bg-guard`、`vivo-installer-unlocker`、`vivo-imaging-unlocker`。


## 定位与版本演进

- **`0.4.7`（2026-12-05 小窗手势语义严格化：角调大小、底边上滑关闭，`FreeformResizeHooks`）**：
  1. **新增 Hook 7**（`DragInputListener.isImeTarget(BaseDragCallback)` + `TaskDragInputEventReceiver.calculateTouchArea(float,float)`）：用 `ThreadLocal` 记下本次 ACTION_DOWN 的命中区，按命中区覆写 `isImeTarget`：
     - **下两角**（`SCALE_LEFT_BOTTOM` / `SCALE_RIGHT_BOTTOM`）→ 强制 `false`：原厂在键盘弹起且本任务为 IME 目标时会吞掉角落触摸（`mShouldHandleEvents=false`），放行后键盘弹起也能自由调宽高；
     - **底边**（`SCALE_BOTTOM`）→ 强制 `true`：使 `handleMotionEvent` 置 `mCheckUpSlide=true`，`VeiledScaleGestureEventHandler.onDragMove` 首行即 return（**底边绝不缩放**），`onDragEnd` 走原厂快甩关闭（`isSlideFastAndRightDis` 速度+位移 && 角度 < `DRAG_FAST_DELETE_ANGLE=60°` && 终点高于起点 → `exitFreeformAnimation`）；不满足则按起始尺寸收尾（无反应）；
     - 其余命中区（左右边）保持原厂判定。
  2. **双重保险**：`changeBounds` / `calculateFinalSize` 对 `dragRegion==3`（底边）直接回退——不改尺寸、不重算 scale（`changeBounds` 返回 `false`；`calculateFinalSize` 回传起始 bounds 的防御性拷贝并保留 `fillInDragScaleStartConfig` 写入的 `dragRtScale`/`taskBounds`）。即使 Hook 7 因 ROM 改动失效，底边也只会「无反应」而不会退回缩放。
  3. **不涉及上两角**：普通小窗顶部是标题栏拖动区，`DragInputListener.updateTouchRegion` 仅在桌面模式（`inDesktopMode`）创建顶部 5 块 Rect，普通小窗不存在。
  4. **已知限制**：底边关闭手势要求**手势导航**（`isSlideFastAndRightDis` 首行判 `mIsGestureMode`）；三键导航下底边快甩不关窗。
  5. **装机**：`versionCode=19` / `versionName=0.4.7`，SHA-256 `8A45B89BE26F5BD30CB493D919EAA9DBBB3E1E6504E3D91E88AA5C028F804ACE`，已 `adb install -r` 装入（屏幕解锁 + 用户在场），`system_server` / `lspd` / `zygote64` / `com.android.systemui` 四个 PID 装前装后一致。**⚠️ 截至 2026-12-05 尚未实机验证手势**：需打开一次 App 让 LSPosed 刷新 `modules.apk_path`（库内登记的旧路径已随 0.4.6 卸载失效）并重启 `com.android.systemui` 进程后才会生效。
- **`0.4.6`（2026-12-04 全应用小窗 / 分屏解锁：`MultiWindowUnlockHooks`）**：
  1. **门禁全在客户端，零 `system_server`**：`TaskInfo.readTaskFromParcel(Parcel)` 之后把 `isResizeable` / `supportsMultiWindow` / `supportsMultiWindowWithoutConstraints` / `supportsSplitScreenMultiWindow` 置 true、`topActivityInfo.resizeMode=2`（分屏：WMShell 7 处读字段 + Recents `isDockable`）；SystemUI `FreeFromUtils.isTaskSupportFreeform` 直接返回 true（它本是 binder 问 server 的 `isVivoFreeFormSupportsTask`，过渡 1510 服务端不复查，已运行任务可切小窗）；`com.bbk.launcher2` `WhiteListManager.C(String)` 返回 true（最近任务长按菜单「小窗」按钮，原数据源 `freeform_appinfo` 白名单）；
  2. **安全底线**：仅放行第三方应用（系统应用需 `ganvivo_mw_unlock_system_apps=1`），并复用 `OuterScreenGuard.isPkgAllowedByConstants` 保留原厂多任务黑名单与密码 / 指纹页拦截；宿主壳进程（systemui / launcher2 / recents / upslide / card）永不放行；
  3. **已知缺口（server 侧，不 hook）**：`VivoActivityStarterImpl.computeLaunchParamsForVivoFreeform` 对名单外 App 冷启动不算小窗 bounds，侧边栏拖**未运行**的名单外 App 仍全屏打开；先运行再从最近任务切小窗即可；
  4. 开关 `ganvivo_mw_unlock_enabled`（默认开，改后重新打开最近任务生效，无需重启进程）；`build.sh` 先剔除 `res/` 下被同步工具塞入的 `desktop.ini` 再喂 aapt2。产物 `dist/VivoWorkbench-0.4.6.apk`（`131,989 B`，SHA-256 `D276E48D5208E84CFA9B8738BCEAAEDF24008ADBA0C90B92D6A74EAB4CD35070`；版本号写死在 `AndroidManifest.xml`，升版必须同时改清单与 `build.sh`）。**尚未实机验证**。
- **`0.4.5`（2026-12-02 深层文件夹静默展开同步化与视觉/翻页修复：`LauncherHomeReturnHooks`）**：
  1. **同步切换 `USER_FOLDER` 状态与并发态复位**：改用 `LauncherMain#e9(..., z13=true)` 走 `g2.a#m` 同步切态，根治原先 `LauncherMain#u0` 硬编码 `z13=false` 把 `vc.h1#U1 → OriginFolderMain#X6` 推迟到下一帧导致本帧 `isOpen()==false`、目标图标查找失败且下帧在 `SILENT_OP_DEPTH` 外播放展开动画的问题；进入前主动检测残留 `USER_FOLDER` 态（同一文件夹直接复用并定位子页，异文件夹先静默关闭或复位回 `WORKSPACE`），若同步切态后仍未打开则回退动态模糊与 `WORKSPACE` 状态；
  2. **补齐动画类静音与延迟移除守卫**：补充 Hook `b3.t2#n1(boolean)` 与 `b3.l0#Z0(boolean)` 强制 `animated=false`，新增 `b3.t2#x1(DragLayer, String)` 拦截 `P0(false)` 延迟投递的 `"close"` 防止下一手势重开同一文件夹后被误剥离视图，并补齐 `apptransition.b3#A0()` 与 `apptransition.b3#z1()` 防打断回桌面动画（总 Hook 数由 `20` 增至 `25`）；
  3. **完整补齐静默展开视觉与子页定位**：在 `restoreOpenedFolderVisuals` 补调 `OriginFolderMain#R6()`、`OriginFolderPagedView#P9()`，遍历重置每页与子图标 transform/alpha，恢复标题/指示器/`getSwitchInLiveFolder` 可点击态并同步 `OriginFolderIcon` 隐藏态（`setItemIconDrawableAlpha(0)` / `s3(false)` / `z3(false)`）；在 `Workspace` 与 `FolderPagedView` 切页前先调用 `PagedView#setNextPage(-1)` 清除 `X6#S(0)` 遗留的 `mNextPage=0` 防止下帧弹回第 0 页；新增 `logOpenedFolderDiag` / `logCommitFolderIconDiag` 限频内存日志便于验收排障。产物 `dist/VivoWorkbench-0.4.5.apk`（`127,893 B`，SHA-256 `436FC2D1310C8E08E04ED9388382E54044AC5B20FF80D679CBA5C3EEB268F2E5`）。
- **`0.4.4`（2026-11-30 鸿蒙式跨页自动回图标 + 深层文件夹自动展开定位：`LauncherHomeReturnHooks`）**：
  1. **原生优先 + 跨页第 1 帧静默翻页**：适配 `com.bbk.launcher2 17.0.0.405`（纯 `com.bbk.launcher2` 主进程，零 `system_server`）。返回桌面时先调用原生 `d1.a.p().s(...)` 检查当前可见页（含折叠屏内屏双页 `Cd()`）、Hotseat 底栏、内屏 Taskbar 推荐位与小组件；若命中直接图标/大文件夹前排可直点图标（`P4==true`）/底栏/Taskbar/小组件则保持原生直回，若当前完全未命中则跨页扫描其余 `Workspace` 页面（`launchCookieItemId` 精确匹配优先，其次包名 + 分身 `itemType==31`，同优先级直显图标优于深层文件夹），在手势第 1 帧调用 `Workspace#w9(targetPage, false)` + `C8()` 静默翻页直回图标；
  2. **深层文件夹 & 1×1 小文件夹自动静默展开定位**：无论目标位于当前页/Hotseat 还是跨页，只要命中的是闭合文件夹（大文件夹深层槽位 `P4==false` 或任意 1×1 / 经典文件夹），即在同步 `SILENT_OP_DEPTH` 作用域内调用 `LauncherMain#u0(USER_FOLDER, ...)` 静默展开（强制 `OriginFolderMain#X6(false)` / `FolderMain#p7(false)`，拦截 `SwipeSharedState#isGoingToLauncher`、`apptransition.b3#C0/H0`、`apptransition.i/f#f` 防止打断回桌面动画），补挂 `NewVivoDynamicBlurView` 满半径模糊并同步 `measure+layout` 后切至目标应用所在子页，落地后保持打开态；若从已打开的目标文件夹启动再返回，跳过 `recoverToNormalState` 关文件夹直接原地对准子页；同步通过 `j.k#F` 放行第 0 帧由本模块同步排布触发的 `isLayoutRequested`（200ms 自动解除）；
  3. **全入口覆盖 + 非回桌面静默回滚 + 内屏横屏快甩防回中心**：
     - 覆盖底部上滑手势（`prepareLauncherUI` → `recoverToNormalState` 之后、`setLauncherScale` 之前）、底栏横滑快切再上滑（`j.k#q0(..., "switchTaskToHandle")`）与侧滑返回/三键 Home（`apptransition.b#p`）；避开负一屏（`isInHiboard`）、抽屉态（`d3()`）、编辑态（`I1()`）、菜单设置态（`X2()`）与控制中心（`com.vivo.upslide`）；
     - 手势未落回桌面（取消回当前 App、悬停进多任务、拖入小窗或分屏）时自动静默关闭本手势展开的文件夹并恢复原桌面页码；
     - 内屏横屏快甩时若 `mIsFolderScreenOpenState && !mForceReturnToCenter && getForceReturnHomeCenter()`，在 `handleNormalGestureEnd` 通过 `DragLayer` 的 `OnDrawListener` 等待旋转重绘（160ms 硬上限），并在 `onGestureEndToHome` 前重排展开文件夹与调用 `c1.e#N()` 刷新旋转后目标坐标；
  4. **双独立实时开关**：控制面板升级为 **6 大功能卡片**，第 6 卡内置两枚独立实时 `Settings.Global` 开关（默认开启，免重启生效）：`ganvivo_home_auto_page_enabled`（跨页自动翻页）与 `ganvivo_home_auto_open_folder_enabled`（深层/小文件夹自动展开定位）。
- **`0.4.3`（2026-11-30 内屏堆叠彻底取代平铺 + 跨折叠堆叠缓存修复：`StackFoldCacheFixHooks` / `InnerStackToggleHooks`）**：
  1. **修复内外屏同堆叠切换导致外屏卡片严重右偏（`StackFoldCacheFixHooks`）**：修复开启内屏堆叠最近任务（`recents_layout_mode_inner=128`）后，内外屏均为堆叠态时 `TaskStackView.onLayoutModeChanged()` 因 `mIsStackMode == zIsStackMode` 提前返回复用同一个 `StackingTaskStackLayoutAlgorithm`，且该子类未覆写 `clearCachedWindowSize()` 清空私有缓存 `mStackedTaskMetaDataMap`（键 `TaskLayoutState` 不含屏宽与折叠态），导致内屏 `2312px` 算出的 `peekWidth≈1239px` / `screenEdgeDistance≈567px` 串用到 `1120px` 外屏、把当前应用弹到远超右边界（外屏切内屏则反向偏挤）的原厂缓存缺陷。在 `QuickstepPlugin` 侧双 Hook `TaskStackLayoutAlgorithm.clearCachedWindowSize()` 与 `initialize(TaskLayoutState, Rect, Rect)`，切屏或窗口尺寸变化时自动清空 `mStackedTaskMetaDataMap`；
  2. **内屏堆叠取代平铺 & 左下角/双指实时无缝切换 `堆叠（128） ↔ 宫格（4）`（`InnerStackToggleHooks`）**：
     - 内屏展开态将 `RecentsPreferences.getPageOrGridLayoutMode()` 的 `0`（平铺）统一映射为 `128`（堆叠），`4`（宫格）原样保留，外屏零影响；同时修正 `TaskLayoutState.setLayoutMode(128)` 残留 bit `4` 导致 `mLayoutFlags=132` 缓存键分裂的问题；
     - 改写内屏 `RecentsView.doChangeLayoutMode()` / `getNextLayoutMode(int)` 为 `128 ↔ 4` 循环，不再回落 `0`（永不取消堆叠）；
     - 接管 `RecentsAnimation$SwitchLayoutModeHandler.handleSwitchLayout` 的跨算法切换（`128 ↔ 4`）：同步切换 `StackingTaskStackLayoutAlgorithm ↔ TaskStackLayoutAlgorithm`、`StackedTaskView ↔ TaskView`、光源重置/重建与 `ScaledTaskLayoutHelper`（`FEATURE_RECENTS_OPT`）尺寸偏移，把旧算法坐标重映射到新 `taskLayoutBounds` 空间，复用原厂 400ms 弹簧 `transform()` 完成无跳变过渡；并挂 `ViewPool.pickUpViewFromPool` 防快速连点时异步 `reInitPool()` 串型；
     - 修正内屏底栏左下角按钮（`SeparateRecentsBottomActions`）在 `128` 态下的图标、切换淡入淡出动画与无障碍描述（堆叠态显示宫格图标、宫格态显示卡片图标）；同步放开内屏堆叠态双指捏合切宫格（`128 → 4`）与宫格双指张开切回堆叠（`4 → 128`）。全程零 `system_server` Hook。
- **`0.4.2`（2026-11-30 作用域管理与精确 PID 重启）**：在工具箱控制面板新增二次确认保护的 **「作用域管理（需 Root）」** 卡片（`ScopeRestarter`）：
  - 启动期绝不调用 `su`，仅在用户显式点击并确认弹窗后校验 Root（`su -c id`）；
  - 严格硬编码 6 作用域白名单（与 `scope.list` 完全一致），强制过滤关键系统进程（`system_server`、`zygote`/`zygote64`、`surfaceflinger`、`servicemanager`、`adbd`、`lspd`、`vectord`、`PackageInstaller`、`PID <= 1` 与自身 PID），禁用任何 `reboot` / `setprop` / `pkill` / `am force-stop`；
  - 支持单作用域免闪屏快捷重启与「一键重启所有作用域（6 个）」（先按 `/proc/<pid>/cmdline` 精确匹配 `pkg`/`pkg:*` 结束 5 个非 SystemUI 作用域，停顿 250ms 后最后重启 `com.android.systemui`，状态栏仅短暂黑屏 1~2 秒，绝不硬重启），卡片内实时展示结果与未运行作用域清单。
- **`0.4.1`（2026-11-30 vivo 输入法 Pro `3.9.5.2611252` 适配）**：补齐 `com.vivo.ai.ime.nex` `3.9.5.2611252`（`39542`）新版 R8 映射 Profile（`zg.b#f -> tc.f`、`aj.g`/`aj.b`、`nl.t`），修复宿主升级后英文 M 键长按 `/`、顶栏 6 槽/文本编辑与触控板方向键全部失效的问题，同时向下兼容 `3.9.5.2611202` 与 `3.9.3`。
- **`0.4.0`（2026-11-29 五合一合体版 · 「OriginOS 交互工具箱」）**：沿用 `dev.ganvivo.vivoworkbench` 包名与签名就地升级，将原本分散的 5 个轻量 `build.sh` OriginOS 系统微调模块合体为一个带统一开关面板的套件（共 6 个作用域，依然零 `system_server`，SystemUI 与小窗调比例共用一次进程注入）：
  1. **原子工作台 + 外屏四分屏 + 扇形最近任务**（`com.android.systemui` / `com.vivo.recents` / `com.bbk.launcher2`，开关 `ganvivo_workbench_enabled`）；
  2. **小窗无极自由调比例**（原 `vivo-freeform-resize`，`com.android.systemui`，开关 `ganvivo_freeform_resize_enabled`，新开小窗免重启生效）；
  3. **纯净三指截屏**（原 `vivo-smartshot-clean`，`com.vivo.smartshot`，零混淆跳过 3dp 引导线 + 保留 9151 震动，开关 `ganvivo_smartshot_clean_wake`，下次触发免重启生效）；
  4. **文件库动作栏扩展 VPortal Plus**（原 `vivoportal` 迁至 API 102，`com.vivo.vportal` 仅主进程，内置 3 枚矢量图标，开关 `ganvivo_vportal_enabled`，下次选中免重启生效）；
  5. **vivo 输入法 Pro 增强**（原 `vivo-ime 0.2.3` 同步迁至 API 102，`com.vivo.ai.ime.nex` 仅主进程，支持 XF6 `3.9.5.2611252` / `3.9.5.2611202` & XF3P `3.9.3` 多版本 Profile，开关 `ganvivo_ime_enabled`）。
  - 模块主界面升级为 **5 大功能卡片实时开关面板**；可选通过 `adb shell pm grant dev.ganvivo.vivoworkbench android.permission.WRITE_SECURE_SETTINGS` 授权后直接在 App 内点击开关实时生效（未授权时自动复制 `settings put global` 命令）。
  - 独立业务/重工程模块（`vivo-power-insight`、`drag-all`、`dm-silencer`、`vivo-tws-popup`）继续保持独立，避免相互牵连。

- **阶段一（`0.1.3` ~ `0.2.0`，2026-11-26 外屏实测通过）**：零 `system_server` 风险，解锁折叠屏**外屏**原子工作台，直接复用 OriginOS 7 WMShell 原生内置的直板机竖屏工作台布局（`VivoMultiTaskHelper.isPhoneState()`）。
- **阶段 1.5（`0.3.0` ~ 当前 `0.3.5`，2026-11-28 ~ 2026-11-29）**：在保持**零 `system_server` 作用域**的前提下新增三大能力并完成真机修补：
  1. **外屏解锁四分屏（最多 4 窗）**：打通桌面多分屏选择器（`com.bbk.launcher2` 2 槽 → 4 槽）+ SystemUI WMShell 多分屏门禁（`com.android.wm.shell.vivomultiwindow.*` 3~4 窗外屏放行、顶栏补开「添加分屏」、小窗拖入追加第 3~4 窗、内屏 3~4 窗合盖保活重排）。
  2. **通知栏 / 控制中心磁贴「打开工作台」**：标准 `TileService` 快捷开关（模块 App 内还提供 Android 13+ 一键添加磁贴按钮），**外屏点进外屏工作台、内屏点进内屏工作台**，最小化态点磁贴自动还原、前台态再点即退出。
  3. **`0.3.1` 崩溃修复与历史策略优化**：
     - 修复桌面态点击磁贴恢复历史时误传 `enterWay=8`（手势进入），导致 `VivoMultiTaskUiModel.initAppWindowUi` 跳过 `VivoMultiTaskUiManager.init()`、`mLeash==null` 进而在 `applyFinishTransition` 触发 `SurfaceControl` 空指针致 `com.android.systemui` 闪退重启的问题；改为 `enterWay=6` + `enterReason=1`（强制初始化 UiManager 并校验有效历史），并补齐 `deviceState` 切屏同步与构造早期空指针守卫。
     - **进入只开当前应用**：在 `Coordinator.moveTasksToVivoMultiTask`（7 参主入口）带入前台/选中应用时临时置 `IGNORE_ALL_HISTORY=true`（不拉回上次历史组合）；仅在桌面无当前应用（走 `mayNeedColdStartInHistory`）、最近任务点工作台组合卡片（`enterWay=6/7`）或桌面快捷组合图标（`enterWay=9`）时保留历史/组合恢复。
  4. **`0.3.2` ~ `0.3.4` 折叠屏底栏扇形最近任务增强（`FanRecentsHooks`）**：
     - **左右双向横向滑删 + 半圆弧平滑补位动画**：不干扰原厂纵向弧形滚动与长按拖小窗，沿卡片法向轴拖拽、轻度纸牌倾角与越阈震动反馈，松手飞出后零闪烁沿半圆弧重排剩余卡片，同时调官方 `KillAppManagerHelper.removeTask` 真杀并失效 `RecentsModel` 缓存；
     - **过滤已死僵尸任务**：加载时过滤进程已死或任务栈已关闭（`numActivities==0`）的历史残留，保留仍在后台或被系统冻结存活的应用；
     - **`0.3.3` 修复**：修正全部 jadx 重命名字段回真实 DEX 字段名（`FanTaskAdapter.a`/`b`、`FanTaskItemView.a`/`b`、`FanCardTouchHelper.a`/`f`、`FanTasksView.c0`）并补类型扫描兜底；修复飞出动画结束后在 `notifyItemRemoved` 剥离视图前恢复 `alpha=1.0` 导致卡片滞留悬停的问题；收紧左滑向内飞出距离与删除阈值，补充暗黑模式描边同步渐隐与 `FanTaskItemView` 复用可见性兜底；
     - **`0.3.4` 修复**：修复开启内屏堆叠最近任务（`recents_layout_mode_inner=128`）后点击扇形卡片启动不放大过渡而直接闪烁的原厂冲突（`RecentsAppLaunchAnimController.onAppLaunch` 读 `isPageLayout() || isGridMode()` 均为 `false` 误置 `z14=true`，导致 `applyTransform` 被延迟到 `f10>0.9` 而 `FanTaskItemView` 在 `0.3` 就已淡出）。在 `mIsFromFan==true` 的 `onAppLaunch` 同步 `ThreadLocal` 作用域内让 `RecentsPluginImpl.isPageLayout()` 返回 `true`，既保留内屏堆叠最近任务，又恢复原厂从小窗平滑放大的过渡动画。
  5. **`0.3.5` 外屏小窗顶栏弹出菜单补齐「原子工作台」入口（2026-11-29）**：
     - 定位原厂小窗顶栏小白条菜单（`com.android.wm.shell.vivofreeform.caption.popmenu.ResidentMultiWindow#loadDimensions`）通过 `!this.mWindowManager.isFoldState()`（`CapSubWindowManager#isFoldState()` 硬编码 `"local:secondary"`）在外屏隐藏 `R.id.multitask`，而点击链 `CaptionTouchEventHandler → VivoMultiTaskProxy.enterVivoMultiTask(2) → VivoMultiTaskManagerService.enterVivoMultiTask(2, null)` 在 `system_server` 侧无任何外屏拦截；
     - 新增 `ThreadLocal` 作用域 Hook（`ResidentMultiWindow#loadDimensions` + `CapSubWindowManager#isFoldState`），仅在构建小窗顶栏弹层期间对外屏返回 `false`，原厂黑名单/应用兼容校验（`isSupportMultiTask()`）完全保留，零 `system_server` Hook。
- **阶段二（计划）**：通过 libxposed RemotePreferences 增加配置开关，并吸收 `WorkbenchTuner` 的合理布局调参思路（主窗缩放/偏移、侧栏缩放/隐藏、图标独立偏移等，同时适配左右/上下/外屏模式）。

## 作用域与打包契约

| 字段 | 值 |
|---|---|
| 包名 | `dev.ganvivo.vivoworkbench` |
| 当前版本 | `0.4.7`（`versionCode=19`） |
| 模块格式 | 纯 modern libxposed API 102（`minApiVersion=102`、`targetApiVersion=102`、`staticScope=true`，**无 `assets/xposed_init`**） |
| 入口 | `dev.ganvivo.vivoworkbench.LibXposedEntry`（`META-INF/xposed/java_init.list`） |
| 作用域 | `com.android.systemui`、`com.vivo.recents`、`com.bbk.launcher2`、`com.vivo.smartshot`、`com.vivo.vportal`、`com.vivo.ai.ime.nex`（**不含 `system`**） |
| 签名 | `shared/signing/vivoworkbench.keystore`（alias `vivoworkbench`） |

> 说明：`com.bbk.launcher2` 同时承担两项职责：① 桌面自身进程内解锁外屏四分屏选应用（2 → 4 槽）；② 桌面进程内嵌动态加载了 `QuickstepPlugin.apk`（`com.vivo.recents`），需要靠 `PluginBridge` 拿到插件 ClassLoader 挂载最近任务菜单 Hook。

## 已解锁功能与入口（均不触碰 `system_server`）

### 一、原子工作台（外屏解锁 + 通知栏/控制中心磁贴）

1. **通知栏 / 控制中心磁贴 →「打开工作台」**（`WorkbenchTileService` + SystemUI `VivoMultiTaskController` 进程内桥接）
   - **内外屏自适应**：外屏点击自动补刷外屏 `1120×2528` 参数并进入直板竖屏工作台；内屏点击直接进入原厂内屏工作台。
   - **场景智能分支**：
     - 当前在前台普通 App / 分屏 / 小窗中：直接把当前可见 App 带入工作台（`0.3.1` 起仅打开当前应用，不再自动拼接上次历史）；
     - 当前在桌面：优先调用 `mayNeedColdStartInHistory` 恢复上次工作台历史组合，若无历史则拉起最近一个后台支持应用，仍无则 Toast 提示；
     - 当前已在工作台内：磁贴同步高亮（读取 `Settings.System["vivo_multi_task_mode"]`），再点一次直接退出工作台（`exitFromVivoMultiTask(1)`）。
   - **安全校验**：SystemUI 侧接收广播时通过 `PendingIntent.getCreatorPackage()` 强校验发送方必为 `dev.ganvivo.vivoworkbench`，防止第三方应用伪造触发。
2. **后台最近任务卡片菜单 →「原子工作台」**（`com.vivo.recents` / `QuickstepPlugin`）
3. **小窗顶部小白条 / 最小化缩略图菜单 →「原子工作台」**（`com.android.systemui` / WMShell）
4. **分屏 / 全屏顶部小白条菜单 →「原子工作台」**（`com.android.systemui` / WMShell，`0.3.0` 额外补齐 `ListPopMenuView` 的外屏入口可见性）
5. **桌面原子工作台快捷组合图标**（`com.android.systemui` / WMShell）

> 不启用外屏右下角上滑手势：该手势需经 `system_server` 的 `VivoMultiTaskGestureAnimServerController.initialize()`；保持不 hook `system` 时，外屏右下角上滑只会按原厂逻辑静默不触发，无崩溃或异常风险。

### 二、外屏四分屏（3~4 窗，上限 4 窗）

1. **桌面多分屏选择器 2 槽 → 4 槽**（`com.bbk.launcher2`：`LauncherSplitHooks`）：外屏在桌面选应用分屏时展示 4 槽位 +「启动」按钮，选满 2 个即可手动点启动，最多选 4 个自动启动，同时放行 `reasonCode=34`。
2. **外屏 3~4 窗准入放行**（`com.android.systemui`：`SystemUiSplitHooks`）：放行 `MultiWindowController.isScenesNotAllowEnterMultiwindow`（仅限 `windowNum ∈ [3, 4]`）与小窗拖入已有分屏追加第 3~4 窗。
3. **外屏顶栏「添加分屏」与横竖切换**（`com.android.systemui`）：在分屏激活态补开 `ListPopMenuView` 的「添加分屏」（`< 4` 窗）与 2 窗横竖切换，并放行 `MultiWindowRoot.isSupportEnterMinimized()`。
4. **外屏旋转/配置兼容与合盖保活**：放行 `MultiStandardLayout.isSupportedSceneWhenConfigChanged()`（2~4 窗），且内屏 3~4 窗标准分屏合盖切外屏时保留不解散，按外屏尺寸重新排布（2+1 或 2×2）。

> **为什么上限 4 窗无法靠简单 Hook 突破？**（基于本机 `com.android.wm.shell.jar` 与 `framework.jar` 源码实证）：
> 1. **WMShell 布局引擎是双组 2×2 四格树**：`MultiStandardLayout` 只有 `mGroupA` 与 `mGroupB` 两个 `RoomGroup`（每组最多 2 个 `Room`，即 `2×2 = 4`），全部排布/缩放/交换/恢复逻辑均硬编码 `size == 2 / 3 / 4` 与四象限位置表 `{10, 12, 20, 18}`，底层没有 5 窗几何算法；
> 2. **框架能力开关硬校验 `== 4`**：`VivoMwUtils.IS_FEATURE_MULTIWINDOW_6O = (ADVANCED_MULTI_WINDOW_MAX_NUM == 4)`，强改上限会反而关闭 6O 多窗特性；
> 3. 因此即使 Hook `system_server` 也无法靠改数字超过 4 窗，4 是原厂多分屏架构的结构上限。

## Hook 锚点清单（基于本机 `com.android.wm.shell.jar`、`QuickstepPlugin` 与 `com.bbk.launcher2` 实证）

### A. 原子工作台与控制中心磁贴（`SystemUiWorkbenchHooks` / `RecentsWorkbenchHooks` / `PluginBridge`）

| # | 进程 / 目标包 | 类与精确签名 | 作用与安全边界 |
|---|---|---|---|
| 1 | `com.android.systemui` | `VivoMultiTaskProxy#isSupportVivoMultiTask()` | 仅当原值 `false`、折叠屏、外屏且非受限模式时返回 `true` |
| 2 | `com.android.systemui` | `MinimizeThumbnailContainerView#isSupportVivoMultiTask()` | 同上，放行小窗缩略图入口 |
| 3 | `com.android.systemui` | `VivoMultiTaskController#moveTasksToVivoMultiTask(Bundle, ArrayList)` + `VivoMultiTaskCoordinator#getFoldState()` | 仅在同步 `ThreadLocal` 作用域内放行桌面快捷组合外屏拦截 |
| 4 | `com.android.systemui` | `VivoMultiTaskLocationManager#initResource()` | 保留 `sIsFold=true` 复用直板机 `Phone*` 参数；外屏态将 `mDisplayWidth/Height` 纠偏为外屏物理宽高 |
| 5 | `com.android.systemui` | `VivoMultiTaskCoordinator$DeviceStateListener#onDeviceStateChanged(DeviceState)` | 折叠/展开切换后补刷资源、bounds、`mIsSupportTopBottomUI` 与 `updateMaxAvailableIfNeeded(true)` |
| 6 | `com.android.systemui` | `VivoMultiTaskCoordinator#onDisplayConfigurationChanged(int, Configuration)` | 外屏态不再跳过 `UiModel.onDisplayChange(config, prevRotation)`，并同步 bounds |
| 7 | `com.android.systemui` | `VivoMultiTaskCoordinator#moveTasksToVivoMultiTask`（7 参主入口） | ① 进入前幂等兜底校验外屏参数与 bounds 已就绪；② 带入当前应用时临时置 `IGNORE_ALL_HISTORY=true` 只打开当前应用（放行桌面无应用恢复、`enterWay=6/7` 组合卡与 `enterWay=9` 快捷组合） |
| 8 | `com.android.systemui` | `VivoMultiTaskUiUtil#getCornerRadiusMainTask()` | 外屏态动态返回 `dp2px(18f)` |
| 9 | `com.android.systemui` | `VivoMultiTaskController#onInit()` + `VivoMultiTaskCoordinator#setVivoMultiTaskController(...)` | 捕获运行中控制器实例并注册带 `PendingIntent` 校验的内部广播接收器，响应控制中心「打开工作台」磁贴 |
| 10 | `com.android.systemui` | `ResidentMultiWindow#loadDimensions(Context, int, int)` + `CapSubWindowManager#isFoldState()` | `0.3.5` 新增：同步 `ThreadLocal` 作用域放行外屏小窗顶栏弹出菜单中的「原子工作台」按钮（`R.id.multitask`），保留原厂应用黑名单与受限模式拦截 |
| 11 | `com.vivo.recents`（插件 CL） | `VivoTaskMenuView#showAtomicTask(Task)` + `FoldedStateMonitor#isFoldableOpenState()` | 同步 `ThreadLocal` 作用域放行折叠态，本地复核黑名单后强制保留菜单项 |
| 12 | `com.vivo.recents`（插件 CL） | `SystemUiProxy#isPkgSupportEnterMultitask(Object[])` | 仅在 `showAtomicTask` 作用域 + 外屏态，本地复核 `VivoMultiTaskConstants` 后放行 |
| 13 | `com.bbk.launcher2` | `PluginBridge`（`PluginActionManager#onPluginConnected` + `PluginInstance#loadPlugin` + 后台扫描） | 绕过 Vector 在 launcher 进程给出的空壳 ClassLoader，拿到真正的 `QuickstepPlugin` ClassLoader |

### B. 外屏四分屏（`SystemUiSplitHooks` / `LauncherSplitHooks`）

| # | 进程 / 目标包 | 类与精确签名 | 作用与安全边界 |
|---|---|---|---|
| 13 | `com.android.systemui` | `RootManager#isUnFolded()` + `MultiWindowController#isScenesNotAllowEnterMultiwindow(int, int, int)` | 仅当 `windowNum ∈ [3, 4]` 且非受限模式时在同步 `ThreadLocal` 内放行，保留 PC 模式与 `>4` 窗拦截 |
| 14 | `com.android.systemui` | `MultiWindowController#enterMultiWindowFromFreeform`（4 参） | 同步 `ThreadLocal` 内放行外屏小窗拖入已有双/三分屏追加第 3~4 窗 |
| 15 | `com.android.systemui` | `MultiWindowRoot#isSupportEnterMinimized()` | 同步 `ThreadLocal` 内放行外屏分屏顶栏「添加分屏」进入最小化选应用态 |
| 16 | `com.android.systemui` | `RootLayout#isUnfold()` + `MultiWindowRoot#onChildTaskStatusChanged`（4 参） | 外屏 3~4 窗分屏时正常触发 `updateGroupedTaskInfo()` 维护最近任务组合 |
| 17 | `com.android.systemui` | `MultiWindowRoot#onFoldStateChange`（2 参） | 仅当内屏 3~4 窗标准分屏（`isStandard()`）合盖切外屏时保活重排，不改 Hover/Minimized 退出逻辑 |
| 18 | `com.android.systemui` | `MultiStandardLayout#isSupportedSceneWhenConfigChanged()` | 外屏 2~4 窗配置变更（旋转/折叠）时返回 `true` 触发正常 `relayout()` |
| 19 | `com.android.systemui` | `ListPopMenuView#updateAdapter(Scene, Bundle)` | 外屏补开顶栏「原子工作台」按钮可见性；分屏活跃态补开 `isUnfold=true` 显示「添加分屏」（`<4` 窗）与双窗横竖切换 |
| 20 | `com.bbk.launcher2` | `com.bbk.launcher2.launcherBasic.splitwindow.a`（`B/2`, `V/0`, `W/5`, `c/10`, `d/1`）+ `LauncherEnvironmentManagerMain#G()` | 同步 `ThreadLocal` 作用域内将外屏桌面分屏选应用视作内屏（4 槽 + 启动按钮 + `reasonCode=34`），绝不干扰桌面正常外屏布局 |

### C. 内屏堆叠取代平铺与跨折叠缓存修复（`StackFoldCacheFixHooks` / `InnerStackToggleHooks`，`0.4.3`）

| # | 进程 / 目标包 | 类与精确签名 | 作用与安全边界 |
|---|---|---|---|
| 21 | `com.vivo.recents` / `com.bbk.launcher2`（插件 CL） | `TaskStackLayoutAlgorithm#clearCachedWindowSize()` + `initialize(TaskLayoutState, Rect, Rect)` | 若 `this` 为 `StackingTaskStackLayoutAlgorithm`，折合切屏或窗口尺寸变更时清空 `mStackedTaskMetaDataMap`，根治外屏右偏/内屏偏挤 |
| 22 | 同上 | `RecentsPreferences#getPageOrGridLayoutMode()` | 仅在内屏真实展开态（`isMonitorFoldOpen==true` 且非 Pad）将 `0`（平铺）映射为 `128`（堆叠），`4`（宫格）保留，外屏零影响 |
| 23 | 同上 | `TaskLayoutState#setLayoutMode(int)` | 设为 `128` 时顺带清掉残留 bit `4`，避免 `4 → 128` 后 `mLayoutFlags=132` 造成缓存键分裂 |
| 24 | 同上 | `RecentsView#doChangeLayoutMode()` + `getNextLayoutMode(int)` | 内屏同步 `ThreadLocal` 作用域内切换循环改为 `128 ↔ 4`，永不回落 `0` |
| 25 | 同上 | `RecentsAnimation$SwitchLayoutModeHandler#handleSwitchLayout(int, int, ReferenceCountedTrigger)` | 仅接管 `128 ↔ 4` 跨算法切换：重建算法/视图池/光源、同步 `ScaledTaskLayoutHelper` 测排、重映射 `taskLayoutBounds` 坐标系并复用原厂 400ms 弹簧 `transform()` |
| 26 | 同上 | `ViewPool#pickUpViewFromPool(Object, Object)` | 仅当 `mViewCreator` 为 `TaskStackView` 时过滤 `mPool`/`mPreInitPool` 中与 `mIsStackMode` 不匹配的旧视图，防快速连点异步 `reInitPool()` 串型 |
| 27 | 同上 | `SeparateRecentsBottomActions#updateLayoutModeImage()` + `onLayoutModeChanged()` | `128` 态对齐原 `0` 态图标（显示宫格图标）、150ms 淡入淡出动画与 TalkBack 描述 |
| 28 | 同上 | `RecentsView#isGestureChangeLayoutModeSupport()` + `TaskStackViewTouchHandler#onScale()` | 内屏堆叠态开放双指捏合切宫格（`128 → 4`），忽略已堆叠时继续张开（`factor >= 1.0`）；宫格双指张开切回堆叠（`4 → 128`） |

### D. 跨页自动回图标与深层文件夹定位（`LauncherHomeReturnHooks`，`0.4.4–0.4.5`）

| # | 进程 / 目标包 | 类与精确签名 | 作用与安全边界 |
|---|---|---|---|
| 29 | `com.bbk.launcher2` | `VivoOtherActivityGestureProcessor#prepareLauncherUI(boolean)` + `VivoLauncherHelper$3#recoverToNormalState(boolean, boolean)` | 识别返回应用与已打开目标文件夹保留条件；在 `recoverToNormalState` 之后、`setLauncherScale` 之前完成原生优先查询、跨页静默翻页与深层文件夹同步静默展开（`LauncherMain#e9(..., z13=true)`） |
| 30 | `com.bbk.launcher2` | `j.k#q0(String, String, int, boolean, long, String)` + `apptransition.b#p(...)`（9 参） | 补齐底栏横滑快切再上滑（`switchTaskToHandle`）与侧滑返回/三键 Home 两条非标准入口 |
| 31 | `com.bbk.launcher2` | `OriginFolderMain#X6(boolean)` / `close(boolean)` + `b3.t2#n1(boolean)` / `P0(boolean, Runnable)` / `x1(DragLayer, String)` + `FolderMain#p7(boolean)` + `b3.l0#Z0(boolean)` | 仅在同步 `SILENT_OP_DEPTH` 作用域内强制 `animated=false`，其余所有用户手动点击保持原生弹簧动画；`b3.t2#x1` 拦截异步延迟 `"close"` 防止已重开文件夹被误剥离 |
| 32 | `com.bbk.launcher2` | `SwipeSharedState#isGoingToLauncher()` + `apptransition.b3#A0()` / `C0()` / `H0(String)` / `z1()` + `apptransition.i#f()` / `apptransition.f#f()` | 仅在同步 `SILENT_OP_DEPTH` 作用域内阻止静默开关文件夹误杀正在进行的回桌面动画 |
| 33 | `com.bbk.launcher2` | `j.k#F(boolean, j.a)` | 仅在同步 `measure+layout` 且 `DragLayer` 宽高未变（200ms 过期）时放行第 0 帧 `isLayoutRequested` 拦截，确保原图标正确隐藏 |
| 34 | `com.bbk.launcher2` | `VivoOtherActivityGestureProcessor#handleNormalGestureEnd`（8 参）+ `onGestureEndToHome`（7 参） | 内屏横屏快甩经 `DragLayer` `OnDrawListener` 等待重绘（160ms 硬上限）；落回桌面提交会话，旋转后重排展开文件夹并调用 `c1.e#N()` 刷新坐标 |
| 35 | `com.bbk.launcher2` | `VivoOtherActivityGestureProcessor#recoverLauncherUI(boolean)` / `onGestureEndToRecents` / `onGestureEndToSmallWindowReal` / `onGestureEndToSplitScreen` | 非回桌面结束时静默关闭本手势展开的文件夹并恢复 `Workspace` 原页码 |

### E. 全应用小窗 / 分屏解锁（`MultiWindowUnlockHooks`，`0.4.6`）

| # | 进程 / 目标包 | 类与精确签名 | 作用与安全边界 |
|---|---|---|---|
| 36 | `com.android.systemui` / `com.bbk.launcher2` / `com.vivo.recents`（bootclasspath，每进程一次） | `android.app.TaskInfo#readTaskFromParcel(Parcel)` after | 原值为 false 且任务包在安全底线内时，置四个 supports 字段 true + `topActivityInfo.resizeMode=2` |
| 37 | `com.android.systemui` | `com.android.wm.shell.vivomultiwindow.utils.FreeFromUtils#isTaskSupportFreeform(RunningTaskInfo)` after | 原值 false 且任务包在安全底线内时返回 true，替代对 server 的 binder 查询 |
| 38 | `com.bbk.launcher2`（仅主进程） | `com.bbk.launcher2.environment.whitelist.WhiteListManager#C(String)` after | 原值 false 且包在安全底线内时返回 true（最近任务菜单「小窗」按钮） |

> 门禁链实证（`cache/mw-unlock/`）：侧边栏 `com.vivo.card` 的 `SmallWindowMonitor` 同样读 `freeform_appinfo` 白名单，本版**未** hook（侧边栏冷启动名单外 App 会因 server 不算 bounds 而全屏，做了也白做）。

### F. 小窗无极自由调比例（`FreeformResizeHooks`，原 `vivo-freeform-resize` 0.1.0 并入，0.4.7 手势严格化）

| # | 进程 / 目标包 | 类与精确签名 | 作用与安全边界 |
|---|---|---|---|
| 39 | `com.android.systemui` | `DragInputListener.<init>`（9 参）after | 非桌面模式且开关开启时，将 `mScaleCallback` 换成 `VeiledScaleGestureEventHandler`（7 参），并重建共享同一 `DragScaleAnimationController` 的 `mMiniScaleCallback` / `mGestureDetector` |
| 40 | `com.android.systemui` | `ScaleHelper.getBoundaryDimens(int[], Rect, int, boolean)` | 按当前屏幕尺寸（内/外屏）下发独立宽高最小/最大范围；左右边只放行宽、底边只放行高 |
| 41 | `com.android.systemui` | `ScaleHelper.changeBounds(float, float, DragScaleStateConfig, float, float)` | 左/右边独立调宽、下两角独立自由调宽高、越界软阻尼；**`dragRegion==3`（底边）直接返回 `false`** |
| 42 | `com.android.systemui` | `ScaleHelper.calculateFinalSize(DragScaleStateConfig, Rect, boolean)` | 取消平板 S/M/L 三档比例吸附，按实际尺寸算 `finalDisplayBounds` / `scale`（严格 `0 < scale < 1.0f`）/ `taskBounds`；**底边回传起始 bounds 的防御性拷贝** |
| 43 | `com.android.systemui` | `VeiledScaleGestureEventHandler.resizeTask(RunningTaskInfo, Rect, Bundle, int, boolean)` | 尺寸变化时将 `startWindowLevel` 置 `-99` 强制下发 `WCT.setBounds`，确保 App 真实重新排版 |
| 44 | `com.android.systemui` | `VeiledScaleGestureEventHandler.onDragScaleStateChanged(...)` + `FreeformDefaultSizeManage.isLessThanFreeformMiniWindowCritical(int, int, int, boolean)` | 仅四角同时缩至极小才进迷你挂起窗；单边拉扁（横屏视频）/ 拉窄（竖屏聊天）不误触 |
| 45 | `com.android.systemui` | `DragInputListener.isImeTarget(BaseDragCallback)` + `TaskDragInputEventReceiver.calculateTouchArea(float, float)` | `0.4.7` 新增：下两角强制 `false`（键盘弹起也能调）、底边强制 `true`（武装原厂上滑关闭）；仅对本模块接管的 handler 生效，迷你窗 / 桌面模式 / 原厂 handler 不受影响 |

> 区域编号（`TouchRegionUtil.TouchAreaToDragRegion`）：`1=左 2=左下 3=底 4=右下 5=右 6=迷你小窗内容 7=上 8=左上 9=右上`。

## ClassLoader 陷阱（0.1.1 之前的「装了等于没装」根因）

`com.bbk.launcher2` 进程里，Vector 回调 `onPackageReady(pkg=com.vivo.recents)` 时给到的 ClassLoader 是 **`PathClassLoader[DexPathList[[], ...]]` 这种空壳**（一个 dex 都没有），`Class.forName("com.vivo.recents.views.VivoTaskMenuView", false, cl)` 必然失败，于是三个 Recents Hook 全部静默装不上——表现就是「模块明明加载了、外屏还是没有原子工作台菜单项」。

`VivoTaskMenuView` 只存在于 `QuickstepPlugin.apk`（包名 `com.vivo.recents`），不在 launcher2 的 `base.apk` 里；launcher 通过 `createPackageContext` 拿到它的真正 ClassLoader。`PluginBridge` 的做法：

1. 先按宿主 ClassLoader 试一次；
2. 挂 `PluginActionManager#onPluginConnected(PluginInstance)` 与 `PluginInstance#loadPlugin()`，插件连上后从 `getPlugin()` / `getPluginContext()` 取 ClassLoader；
3. 再用后台线程（1s 间隔、最多 120 次）扫描 `ActivityThread#mPackages` / `mResourcePackages` 里所有 `LoadedApk#getClassLoader()`，谁能 `Class.forName` 到 `VivoTaskMenuView` 就用谁装 Hook。

> 排查口径：`VivoWorkbench` 日志里出现 `Recents: VivoTaskMenuView not visible from this ClassLoader` 就说明踩了这个坑；正常时应该是 `PluginBridge: plugin ClassLoader ready ...` 紧跟 `Recents: hooked VivoTaskMenuView.showAtomicTask`。

## 构建

```sh
cd original-modules/vivo-workbench
sh build.sh
# 产物: original-modules/vivo-workbench/dist/VivoWorkbench-0.4.7.apk
# 注意：在 agent 会话里直接跑 Git Bash 可能报 "xargs: environment is too large for exec"，
# 需用最小环境启动（仅保留 PATH / TEMP / USERPROFILE / APPDATA / SystemRoot / JAVA_HOME / ANDROID_*）。
```

> ⚠️ **版本号双处写死**：同时写在 `AndroidManifest.xml`（`android:versionCode` / `android:versionName`）与 `build.sh`（`version_code` / `version_name`）。**`AndroidManifest.xml` 里的值会覆盖 `aapt2 link --version-code/--version-name`**，只改 `build.sh` 不改清单会导致构建产物仍是旧版本号（曾于 0.4.7 踩坑：APK 文件名变 0.4.7 但 `dumpsys package` 仍报 0.4.6，装机等于没更新）。升版后务必用 `aapt2 dump badging <apk> | grep '^package:'` 核验。

## 真机验证链（需用户解锁亮屏在场操作）

> 遵循根 `AGENTS.md` §1 红线：安装 APK 必须亮屏解锁、用户在场、仅用 `adb install`；不主动触发软重启或 kill 系统进程。

1. 安装 `VivoWorkbench-0.4.7.apk`（`adb install -r`，必须亮屏解锁 + 用户在场）；
2. 在 LSPosed 中启用模块，确认勾选 `com.android.systemui`、`com.vivo.recents`、`com.bbk.launcher2`、`com.vivo.smartshot`、`com.vivo.vportal`、`com.vivo.ai.ime.nex`（**不勾 `system`**）；
3. 打开「OriginOS 交互工具箱」App，按需开启功能卡片，并可点顶部按钮一键添加「打开工作台」磁贴（或在控制中心编辑页手动拖出）；
4. 待目标进程重启生效后，通过只读 logcat 核验（注意普通 `adb logcat` 看不到 launcher 进程，需 `su -c logcat`）：
   ```sh
   adb exec-out su -c 'logcat -d -v time | grep -a VivoWorkbench'
   ```
   期望看到：
   - `OriginToolbox 0.4.7 loaded process=com.android.systemui ...`
   - `FreeformResize: hooks=9`（6 个原有 + mini 临界 2 个 + 0.4.7 新增 StrictEdge 2 个）
   - `HomeReturn hooks installed count=25`
   - `SystemUI workbench hooks installed count=13`
   - `SystemUI split-4 hooks installed count=9`
   - `SystemUI: captured VivoMultiTaskController for QS tile` / `SystemUI: registered QS tile receiver`
   - `Launcher split-4 hooks installed count=6 (scopes=5)`
   - `FanRecents launcher-side launch anim hook installed count=1`
   - `FanRecents hooks installed count=5`
   - `StackCacheFix hooks installed count=2`
   - `InnerStackToggle hooks installed count=10`
   - `Recents workbench hooks installed count=20`
5. 真机功能核验：
   - **控制中心磁贴**：分别在外屏 App 内、外屏桌面、内屏 App 内点「打开工作台」，确认外屏进外屏直板工作台、内屏进内屏工作台；已在工作台内时磁贴高亮，再点一次退出工作台。
   - **外屏四分屏**：
     - 外屏进双分屏 → 点顶栏小白条确认出现「添加分屏」→ 继续追加到第 3、第 4 个应用（观察 2+1 与 2×2 排布）；
     - 外屏桌面触发多分屏选应用 → 确认显示 4 个槽位 +「启动」按钮，选 3 或 4 个 App 启动；
     - 外屏双/三分屏状态下拖入小窗 → 确认可追加为第 3 / 第 4 窗；
     - 内屏 3~4 窗分屏合盖切外屏 → 确认不断开并按外屏重排。

## 排障判据：先证明「模块被加载过」，再怀疑 Hook

`dev.ganvivo.vivoworkbench` 的 `onModuleLoaded` 必然输出一行 `VivoWorkbench <ver> loaded process=...`（不依赖任何 hook、不依赖 OriginOS 判定）。**这一行不存在 = 模块根本没被加载**，此时一切 Hook 结论都不成立，不要再对着源码猜。

> **2026-11-26 更正（重要）**：本机这份 Vector 的 `/data/adb/lspd/log/modules_*.log` 会停在 `----part 1 start----` 不再增长，与真实加载状态**不一致**，不可作为判据。请统一改用 `adb exec-out su -c 'logcat -d -v time | grep -a VivoWorkbench'`。

## 2026-11-26 外屏实测结果（0.1.3 基线）

0.1.3 在真机外屏（`DeviceState=CLOSED`，外屏 `1120×2528`）验证通过：

```text
15:39:44.602 I/VivoWorkbench(11461): Recents: showAtomicTask fold gate -> true (outer) (#1)
15:39:44.605 I/VivoWorkbench(11461): Recents: isPkgSupportEnterMultitask -> true (outer) pkg=com.tencent.mobileqq (#1)
15:39:44.606 I/VivoWorkbench(11461): Recents: showAtomicTask -> true (host allowed) (#1)
15:39:46.226 I/VivoWorkbench(14318): SystemUI: preEnter outer ready needReinit=false bounds=Rect(0, 0 - 1120, 2528) (#2)
```

同时记下两条 vivo 自身的坑（都不要踩）：

- `adb shell wm shell vivoMultiTask`（不带子命令）会直接让 **SystemUI 崩**：`VivoMultiTaskShellCommandHandler.onShellCommand:34 → ArrayIndexOutOfBoundsException: length=0`。要调这条调试通道必须带子命令（`moveTasksToVivoMultiTask <id[,id]>` / `enterVivoMultiTask` / `exitFromVivoMultiTask`）。
- 官方 UI 在外屏**不存在**原子工作台入口：`VivoMultiTaskManagerService.isSupportVivoMultiTask()` 写死 `IS_FOLD && uniqueId=="local:secondary" → false`，无任何用户开关；桌面「组合图标」路径还会弹 `string_vivo_multitask_not_support_for_outside_screen`。所以只能靠本模块放行。
