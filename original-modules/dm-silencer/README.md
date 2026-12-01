# DmSilencer（运营商遥测静音）

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

面向 **vivo X Fold6（PD2545D / OriginOS 7）** 的纯 **libxposed API 102** 原创隐私防护模块。

- **零 `system_server` 作用域、免重启生效**（仅作用域 `com.vivo.devicereg` 与 `com.mobiletools.systemhelper`）。
- **按需内存快照看板（`0.2.0`）**：目标进程内仅维护 160 条纯内存环形缓冲，不写任何目标目录或公共存储文件；打开本模块 App 或点「立即刷新」时，通过 `FLAG_RECEIVER_REGISTERED_ONLY` 定向有序广播按需拉取活跃进程统计与拦截明细（休眠中的进程绝不会被唤醒）。
- **常驻配置登记**：仅在用户进入本模块 App 刷新时，将已拉回的拦截历史去重缓存在 `dev.ganvivo.dmsilencer` 自身私有 `SharedPreferences`（`dm_silencer_history`，上限 200 条，App 内可一键清空）；目标进程与设备公共目录零落盘。

## 拦截范围

1. **`com.vivo.devicereg`**（`DeviceReg.apk 5.5.0.0`，实测库内收集 660 App 使用时长/启动次数、34 个周边 Wi-Fi BSSID、明文双卡 IMSI/ICCID/5G 基站、充放电温度，发往 `a.fxltsbl.com` / `zzhc.vnet.cn`）：
   - 关闭总开关（`DeviceRegActivity.e`、`ctrl.a.p/t/k`）
   - 拦截全部 18/18 `cn.richinfo.dm.DMController` 采集/上报方法与 `DbManager` 全部写入方法
   - 拦截 `CmRegReceiver`、`DmAlarmReceiver`、`DmOnlineConfigReceiver`、`DmOnlineConfigJobService`、`DMBroadCastReceiver`、`DynamicBroadcast`、`RegReceiver`（保留暗码查询页面）
2. **`com.mobiletools.systemhelper`**（`SystemHelper.apk 3.0.1-20251230`，实测每 15 分钟写一条 6 位小数精确 GPS + 5G SA 基站记录到 `signalhelper.db`，已累计 `#13440`）：
   - 拦截全部 7 个采集广播接收器、`RegisterIntentService`、`RegisterJobService`、百度定位启动 `GetSignalInfoReceiver.d` 与核心上报入口 `e1.b.a`
3. **进程级系统 API 围栏（`RuntimeFence`，仅作用于上述两个进程，绝不影响其他应用）**：
   - 拦截 `URL.openConnection`、`Socket.connect`（放行回环）、`SQLiteDatabase.insert*/replace*`、`LocationManager.*`、`WifiManager.startScan/getScanResults`、`AlarmManager.set*`、`SmsManager.send*`、`JobSchedulerImpl.schedule`。

## 构建

```sh
cd original-modules/dm-silencer
sh build.sh
# 产物: original-modules/dm-silencer/dist/DmSilencer-0.2.0.apk
```

## 真机验证记录（2026-11-28）

- 设备：vivo X Fold6（`PD2545D` / OriginOS 7 / Android 17，官方 LSPosed `2.2.1 (7912)` API 102）
- 同签覆盖升级 `0.1.0` → `0.2.0`（`adb install -r`，证书 SHA-256 `82:DF:…:62:7D`），按精确 PID 重载 `com.vivo.devicereg`（`com.mobiletools.systemhelper` 保持休眠未唤醒）：
  - `DeviceRegBlocker installed=38` + `RuntimeFence installed hooks=63` = `101 Hooks`
  - `StatsResponder registered in com.vivo.devicereg`
  - 启动瞬间拦截 `BLOCK[devicereg.master #1] DeviceRegActivity.e -> false`，随后进程进入休眠
  - 打开 App 按需刷新可正常拉取实时内存统计与拦截时间线，休眠目标进程不被唤醒，设备零新增临时文件。

## 2026-11-30 复查（无线 adb 只读核查：工作正常，两库冻结实锤）

- **LSPosed 现势**：`modules_config.db` 本地复检 `dev.ganvivo.dmsilencer enabled=1`、scope 仍为两目标包；`lspd` 存活（PID 2967，11-29 15:47 重启过一次，之后两目标进程从未被拉起，故无新注入记录属正常）。
- **效果实锤（比配置更有力）**：两个采集库全部冻结——
  - `cmcc_dm.db`（devicereg）mtime 停在 `2026-11-28 12:20`（装机前最后一批：660 App 使用记录、Wi-Fi/网络/电量批量），两天零写入；
  - `signalhelper`（systemhelper）mtime 停在 `2026-11-28 14:04`，最后一条 ID=13444（原节奏 15 分钟/条 ≈ 96 条/天），两天零新增。
- **进程与包状态**：两目标进程休眠未运行；`com.vivo.devicereg` 包状态正常（enabled=DEFAULT，未停用），纯靠模块压制；`com.mobiletools.systemhelper` 另被 root `pm suspend` 挂起（`suspendingPackage=<0>root`，11-28 14:04 前后执行、无档可查）——双层保险，模块失效它也起不来。
- **看板「几乎没统计」是预期行为**：统计为目标进程内纯内存计数器（进程死/冻结即清零）；模块在源头掐死全部唤醒源 → 进程根本不被拉起 → 无动作可拦；App 端 `FLAG_RECEIVER_REGISTERED_ONLY` 只查活进程不唤醒。缓存历史仅 1 条（11-28 14:31:22 `devicereg.master`）。**本模块的健康度判据 = 两库 mtime 冻结，不是看板拦截计数。**
- 证据脚本与库副本：`cache/scratch/dm-check/`（`pull.py` / `analyze.py`，全程 exec-out 管道直拉，设备零落盘）。

## 2026-11-30 上报内容代码级深挖（jadx 反编译两 APK，字段全清单）

> 反编译产物：`cache/scratch/dm-check/jadx-devicereg` / `jadx-syshelper`（不入库）。以下每一条路径均在模块拦截范围内（URL/Socket 围栏 + SmsManager + 接收器短路）。

**DeviceReg（彩讯 DM SDK 4.0.8）**，服务端 `https://a.fxltsbl.com` + `auc.fxltsbl.com` + `zzhc.vnet.cn`，公共 URL 参数每请求都带 `appkey&timestr&imei1&token(MD5)`；报文体 AES/GZIP（EncryptJsonRequest）。端点全清单（`cn.richinfo.dm.net.UrlConstant`）：

| 端点 | 内容 |
|---|---|
| `postreglog` 自注册 | 57 字段：imei1/2、iccid1/2、imsi1/2、**phoneNumber1/2（本机号）**、mac、bluetoothMac、cellId/lac×2、brand/model/cpu/rom/ram/currentRam/ROM、firmwareVer/systemVer、5G 状态与开关×2（status5g、networkMode5g、smsSwitch5g、vonrSwitch、R16_5G、software/hardware SA、700M）、batteryCapacity(Curr)、verify…每字段由服务端配置开关（`ifCollect`） |
| `posthblog` 心跳（默认 24h） | 上述 57 字段 + volte/volte2 + totalFlowW/D/D2；心跳成功后另触发 `checkUpdate` 与 `logReport` |
| `postapplylog` 应用报文（7 天） | `logAppAry`：660 包 × {pkgName/uid/应用名/启动次数/前台时长/移动 RX TX/WiFi RX TX}（UsageStatsManager 反射 `mLaunchCount` + `NetworkStatsManager.queryDetailsForUid`） |
| `preInstalledApp` 预装应用（一次性） | appArray × {appName/pkgName/appVersion/installTime/**signatureInfo**/appFlag} |
| `wifiInfo` | `{bssid,ssid,rssi}` × 周边扫描 |
| `network` | 40 列 networkInfoArray：双卡 imsi/iccid/cellid/lac/信号、4G+5G 各自 ARFCN/band/rsrp/rsrq/sinr、当前 WiFi BSSID/SSID/信道 |
| `batteryCharging` | {charingStatus, electricity, temperature, timestamp} |
| `bluetooth:postBluetoothInfo` | {deviceName, mac, logArray(connectTime/disconnectTime)} 周边蓝牙设备 |
| `flowcollect` 分时流量 | logAppAry + totalFlowW/D 按时段 |
| `internationalRoaming` | netChangeLog 漫游切换 |
| `errorDiagnosis` | 诊断 logArray |
| **`logReport` 日志文件上传** | multipart 上传 `files/.DMLog/` 全部文件，文件名含 imei1，URL 带 imei1/imei2/brand（仅 WiFi + 开关放行）。**2026-11-30 实测本机该目录不存在**（此 vivo 构建写入口休眠）→ 当前是休眠通道非实际泄露；ROM 未来点亮后仍被出网围栏掐死 |
| **`photoReg` 第三方快照** | 任意带 appId/sign/requestId 的第三方请求 → z.java 全套设备身份（含 meid/appId/promotionId/requestId）发往 `auc.fxltsbl.com/AuthCenter/datareport` |
| `termimalfullconfig` | 服务端下发字段级采集开关/间隔/上报开关（服务端全程可调） |
| `getIpAddr` | 公网 IP 探测 |
| **SMS 10659401** | 二进制短信（端口 1000）自注册 + 卫星注册，按卡槽发送 |
| `zzhc.vnet.cn` | 移动自注册平台同步 |

权限背书：`READ_LOGS`、`QUERY_ALL_PACKAGES`、`PACKAGE_USAGE_STATS`、`READ_PRIVILEGED_PHONE_STATE`、`ACCESS_BACKGROUND_LOCATION`、`SEND_SMS`、`LOCAL_MAC_ADDRESS`、`MODIFY_PHONE_STATE` 全 granted。

**SystemHelper（信号助手 3.0.1）**：默认注册地址 `http://dm.wo.com.cn:18080/register`（**明文 HTTP**，prefs `serverAddress` 可被服务端改），报文 RSA+AES；总开关 = `Settings.Secure "operator_service_improve_plan"`（运营商服务改进计划）。类型：

- **R**（注册/SIM 变化）：Manuf/Model/HWVer/SWVer/OS/OSVersion + 双卡各 {IMEI/ICCID/IMSI/MNC/NetworkType/TAC/CID/PCI/Volte/5G/VoNR} + DataSlot/**BSSID**/Esim/InactiveEsimMNC/AccType/IPv6/SubType + **附加 signal 数组整批上传**；
- **S**（默认 30 分钟）：GPS 记录 29 字段（6 位小数经纬度、5G SA 全套、CQI/CSI、掉话原因、Uspeed/Dspeed 测速、EPSFallback），定位来自内置**百度 LBS SDK**（自身还上行 `loc.map.baidu.com`、`daup.map.baidu.com/cltr/rcvr`）；
- **A**（24h）：每应用 {pkgName/uid/应用名/前台分钟/**按 IMSI 分卡流量 KB**/WiFi 流量 MB}；
- **B/F/T**：开机/兜付/换卡（本地存 ICCID 指纹，换卡触发 R）；
- 非目标网络时**写库排队重试**——`signalhelper` 库就是加密报文的离线队列。

## 2026-11-30 外部公开情报对账

- **同 SDK 跨厂商**：彩讯 `cn.richinfo.dm` 在 OnePlus/OPPO ColorOS 15 上为 `com.coloros.regservice`（公开静态分析 v4.0.7，端点/字段/cmcc_dm.db/传感器指纹串/patch.jar 与本机逐项一致，见 hagezi/dns-blocklists#12233、AdguardFilters#246569）；本机 vivo 版 **v4.0.8 更新一代，且端点 17 个 vs 公开报告的 8 个**（多出 logReport/photoReg/SMS 10659401/getIpAddr/errorDiagnosis/roaming 等）。`patch.jar` 动态热替换 DMFuncImpl 在本机构建同样存在（`DMService` DexClassLoader，MD5 校验）——被 RuntimeFence 的 API 层围栏覆盖，热替换出来的代码同样出不了网。
- **三运营商域名归属**：`fxltsbl.com`＝中国移动通信集团终端有限公司（京ICP备17049465号，v2fly#3921）；`zzhc.vnet.cn`＝中国电信自注册服务器（ZZHC＝自注册拼音缩写；Nokia 7 挪威未加密上报事件曾引发芬兰数据监察局调查）；`dm.wo.com.cn`＝联通 DM（NodeSeek 有 KSU systemless hosts 屏蔽教程）；`10659401`＝电信自注册短信通道。
- **公开反制时间线**：v2fly 2026-08-07 收编 fxltsbl.com → hagezi 2026-11-08 deny → AdGuard DNS 2026-11-12 屏蔽；TelemetryCleaner 专杀 vivo 组件，#38 证实 OriginOS PMS 保护名单拦免 root 停用（须 root，与本项目经验一致）。**公开手段只断网（DNS/hosts），采集照旧落库；本模块四层阻断连采集/写库/定位一起断，两库 mtime 冻结是公开方案做不到的。**
- **屏蔽后果实测**：公开经验（EnoTZ 等）「多数人卸载后无影响，小概率影响 APN/VoLTE」；本机冻结 2 天后双卡 IMS APN 全部 `CONNECTED`（5QI=5 语音 QoS、5G SA、P-CSCF 在线），VoLTE/VoNR 正常。
