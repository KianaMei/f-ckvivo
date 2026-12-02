# VivoInstallerUnlocker（安装免检自由装）

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。
> **联动提示**：本模块 `0.1.1` 安全版全部 3 路安装免检 Hook 已同步融合进 [`original-modules/vivo-bg-guard/`](../vivo-bg-guard/README.md)（**OriginOS性能救星 `0.4.0+`**）；启用合体版时请在 LSPosed 中取消勾选本独立模块以免重复 Hook。

面向 **vivo X Fold6（PD2545D / OriginOS 7）** 的纯 **libxposed API 102** 安装自由化模块。

- **零 `system_server` 作用域、免重启生效**（仅作用域 `com.android.packageinstaller`、`com.iqoo.secure`、`com.vivo.safecenter`）。
- **零设备落盘**：全部运行期开关通过 `Settings.Global`（默认全开 = `1`）读取，调试日志仅输出至 logcat（标签 `VivoInstallerUnlocker`），不向目标目录或设备存储写任何临时文件。

## 机制溯源（实机样本反编译确认）

OriginOS 7 安装拦截、报毒等待与“放入隔离箱”由三方协同完成：

1. **主控与风控网关：`com.android.packageinstaller`**（实测 `12.4.2.4.0`）
   - 入口 `InstallStart` 默认路由到 `PackageInterceptActivity`（`InterceptViewModel`），并行调度 `r1.C0854i` 两条策略：
     - `InterceptServiceStrategy`（`r1.C0851f` + `o1.c` + `X0.s0`）：向 `https://az.appstore.vivo.com.cn/third-service/ready` 与 `https://az.appstore.vivo.com.cn/third-service-aes` 请求云端风控（`safeLevel`、`interceptModel`、是否需 vivo 账号/指纹确认 `isAuthenticationRequired`、隔离箱配置 `isolationBoxInfo` 等）。
     - `VirusScanStrategy`（`r1.C0856k` + `VirusDealingService`）：绑定 i管家 `com.iqoo.secure/.service.VirusScanService` 深查；若 i管家报错（`errCode=1000`）则兜底直连 `https://isecure.vivo.com.cn/secure/app/check`。
   - **假等倒计时**：`RiskScanAnimatorCalculator` 对非腾讯白名单且联网、非 ADB 安装强制插入 `6 * 500~1000ms`（3~6 秒）扫描动画，哪怕已判定安全仍须等待。
   - **隔离箱联动**：`QuarantineView` 查询 `content://com.vivo.safecenter.provider.secureprovider` 的 `isInstallerIsolationSupport`，并在 `NewInstallInstalling` 安装完成后通过 `InstallViewModel.setAppToIsolationBox` 落盘隔离。
2. **多引擎查杀与事后弹窗：`com.iqoo.secure`（i管家）**
   - `VirusScanService` 校验调用方签名后，经 `po.y`（`VirusEngineManager`）并发调用腾讯 `TMS`（`po.g`）、安天 `AVL`（`po.c`）、360 `QVS`（`po.e`）、vivo 云检测（`https://isecure.vivo.com.cn/secure/sample/app/detection.do`）及本地 AI 模型 `static_apk_virus_model.bin`；仅 vivo 签名或 `bo.c` 白名单可跳过扫描。
   - `ScanActionReceiver` 接收安装器广播 `com.vivo.packageinstaller.riskapk` 与系统 `PACKAGE_ADDED`，负责拉起 `ShowVirusDialogActivity` 风险提示及后续强制处置。
3. **隔离执行：`com.vivo.safecenter`（安全中心）**
   - `SecureProvider` 响应 `isInstallerIsolationSupport`、`method_set_app_to_isolationBox` 与 `method_batch_move_in_isolation_box`；`md.g`（`Safecenter_IsolationUtils`）写入 `isolation_app_list_table` 并反射调用 `com.vivo.services.security.client.VivoPermissionManager.setIsolationBoxApps(...)` 在权限层隔离应用，必要时拉起 `ShowIsolationDialogActivity`。

## 安装确认与结果

0.1.0 的直装 Hook 会让 ADB 确认页提前退出。确认页按未确认处理并报告权限拒绝，已经启动的安装流程仍可能完成。实机会话 `1072105727` 同时记录了 `-115 / User rejected permissions` 和 `1 / Session installed`，系统包记录确认更新已完成。

0.1.1 移除了直装和未知来源放行的改写。文件管理器打开 APK 和需要确认的 ADB 会话由系统安装器处理确认、取消和结果回传，旧版对应开关值不再读取。

## Hook 能力与运行期开关

| 功能开关（`Settings.Global`，默认 `1`） | 作用 |
|---|---|
| `ganvivo_installer_bypass_risk` | **拦截病毒 / 风控 / 密码**：清洗 `InterceptViewModel.onStrategyResult` 响应与 `VirusInfo`、归零 `RiskScanAnimatorCalculator` 延迟、跳过 `PackageInterceptActivity` 父类密码认证 `o()`、阻断 `com.vivo.packageinstaller.riskapk` 广播；并在 i管家侧短路 `po.y.p` / 清空 `VirusScanService` 回传列表、屏蔽 `ScanActionReceiver` 与 `ShowVirusDialogActivity` |
| `ganvivo_installer_disable_quarantine` | **彻底禁用隔离箱**：短接 `QuarantineView`、`InstallViewModel.setAppToIsolationBox`、`NewInstallInstalling.v` 引导条，并在安全中心 `SecureProvider`、`ShowIsolationDialogActivity` 阻断自动/安装移入（保留手动移出已有隔离应用能力） |

## 构建

```sh
cd original-modules/vivo-installer-unlocker
sh build.sh
# 产物: original-modules/vivo-installer-unlocker/dist/VivoInstallerUnlocker-0.1.1.apk
```
