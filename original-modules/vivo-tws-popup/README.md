# VivoTwsPopup（原生蓝牙全系弹窗）

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

面向 **vivo X Fold6（PD2545D / OriginOS 7 / `VivoTws 9.2.41.6`）** 的纯 **libxposed API 102** 原创模块（当前 **`0.2.0` / `versionCode 2`**）。

- **单作用域 `com.android.vivo.tws.vivotws`，绝不 Hook `com.android.bluetooth`、绝不触碰 `system_server`，免重启生效**。
- 常驻配置登记：模块在自身应用私有目录存 `twspopup_ui` 偏好，并在 `com.android.vivo.tws.vivotws` 私有 `SharedPreferences` 存 `ganvivo_twspopup_cfg`（用于重拉进程后保留外观模型与过滤配置）；严禁写入 `/sdcard` 或 `/data/local/tmp`。

## 特性

1. **进程内蓝牙直连监听**：在 `com.android.vivo.tws.vivotws` 主进程内直接注册 `A2DP / HEADSET` 连接状态、`ACL_DISCONNECTED` 断连与 `BATTERY_LEVEL_CHANGED` 广播监听，自动为任意非 vivo 第三方蓝牙音频耳机弹出原生快连/电量卡片（并自动给原生 vivo/iQOO 耳机让位防重复）。
2. **四层分体电量栈（`0.2.0` 融合增强）**：
   - **L1 — Android 原生分体元数据**（`AndroidMetadataBatteryReader`）：零射频开销反射读取 `BluetoothDevice.getMetadata(10..15)`（`UNTETHERED_LEFT/RIGHT/CASE_BATTERY` 与 `CHARGING`），开箱支持 Google Fast Pair / Sony / Pixel Buds / Galaxy Buds / Nothing 等耳机，单键失败不影响其余键；
   - **L2 — OPPO Enco / 一加 Buds / Realme 有界直连 RFCOMM**（`EncoRfcommClient`，借鉴 `AnyBuds-OriginOS@feature/anybuds-development` OPOv1 协议）：免安装/免 Hook 欢律（HeyMelody），先查已缓存 SDP UUID `00001107-D102-11E1-9B23-00025B00A5A5` 或名称匹配（不误扫其他耳机），单次连接严格限定 20 秒 / 128 包 / 64 分片 / 4096 B，无重试循环；
   - **L3 — AirPods BLE 8 秒短扫**（`AirPodsBleScanner`）：解析 Apple `0x004C` Continuity 广播，实时升级为左/右/盒三电量与充电态，拿到一帧或超时即刻停扫，平时零耗电；
   - **L4 — HFP 总电量兜底**（`getBatteryLevel()` + `BATTERY_LEVEL_CHANGED`）：在已锁定分体电量时绝不让聚合 HFP 广播反向覆盖分体读数。
3. **生命周期与竞态防线（`0.2.0` 新增）**：
   - `BatteryReading.DeliveryCache` 维护 16 台设备短期缓存（10s TTL）与断连单调时间戳，彻底拦截旧连接的过期异步回报；
   - 断连（`ACL_DISCONNECTED` / `STATE_DISCONNECTED`）立即取消待执行的 `1.1s` settle 与 `650ms` rebind 延迟弹窗、中止 BLE/RFCOMM 会话；
   - 渲染前再刷一次短期缓存，及时吸收 rebind 窗口内到达的分体电量；关闭弹窗前严格校验 `mData == s.dataRef` 归属权，避免误关后到的原厂 vivo TWS 弹窗；异步电量更新仅原地刷新当前已打开卡片，绝不复弹用户已手动关闭的弹窗。
4. **14 款已验内置动画样式 + 一键预览 UI**：App 内直接切换 14 款已核验内置 `assets/flash_connect/` 素材的官方样式与各项分体电量开关，并可一键发送广播预览「电量卡」或「配对 → 连接中 → 电量」完整三段动画。

## 构建

```sh
cd original-modules/vivo-tws-popup
sh build.sh
# 产物: original-modules/vivo-tws-popup/dist/VivoTwsPopup-0.2.0.apk
```

## 验证记录

- **`0.2.0` (`versionCode 2`，2026-11-29，已编译验签待授权装机)**：
  - 产物副本：`cache/scratch/VivoTwsPopup-0.2.0.apk`（45,649 B，SHA-256 `85e1056c66f7bf4e697358867d4b038faae0be09971b278c3d591886b532f709`）
  - 验签：`zipalign -c -p 4` PASS、`apksigner verify` v3 PASS，同签证书 SHA-256 `173a21a3…5244f57`（可原地覆盖升级）
- **`0.1.0` (`versionCode 1`，2026-11-28 真机验证)**：
  - 设备：vivo X Fold6（`PD2545D` / OriginOS 7 / `VivoTws 9.2.41.6`，官方 LSPosed `2.2.1 (7912)` API 102）
  - 仅勾选 `com.android.vivo.tws.vivotws`（免 Hook `com.android.bluetooth`，免重启），14 款内置 `assets/flash_connect/` 模型素材与 `TwsFastPairDeviceBean` 反射签名均与本机 `VivoTws 9.2.41.6` 逐项核对一致。
