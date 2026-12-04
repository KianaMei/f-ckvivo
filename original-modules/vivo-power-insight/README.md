# 设备洞察（原耗电洞察 / Vivo Power Insight）

> 原创 Android Root 应用（Jetpack Compose + Material You Dynamic Color），**双机型自适应架构**，支持 **OriginOS 7 / vivo**（直连底层 PIE 功耗数据库与内核 `fuelsummary`）及 **HyperOS / MIUI / 小米**（流式直读 `dumpsys batterystats`、`dumpsys netstats` 与内核 `xm_power` / `qcom-battery` 节点），同时兼容通用 Root Android 机型，全程只读零设备临时文件。
>
> **v2.5.2（2026-12-04）充电协议透明化**：①当前握手协议 + 实时申请/回签合同；②充电头能力清单。

## 1. 基本信息

| 项目 | 值 |
|---|---|
| 应用名称 | 设备洞察（原耗电洞察，包名不变以无缝保留历史数据） |
| 包名 | `dev.ganvivo.powerinsight` |
| 签名 Keystore | `shared/signing/vivopowerinsight.keystore`（alias `vivopowerinsight`，SHA-256 `3F:88:13:…:70:F4`） |
| 图标 | 「惊鸿一瞥」自适应图标（`drawable-nodpi/ic_launcher_foreground.png` `432×432` + `#FBFBFB` 底色 + `mipmap-xxhdpi` `192×192` 回退） |
| 权限需求 | Root（KernelSU / Magisk，执行只读 `su` 查询，以及 vivo 亮屏控温悬浮守护按需写入 3 个可逆内核节点）+ `QUERY_ALL_PACKAGES`（解析应用中文名）+ `SYSTEM_ALERT_WINDOW` / `FOREGROUND_SERVICE_SPECIAL_USE` / `POST_NOTIFICATIONS`（可选，仅启用亮屏控温悬浮按钮时使用）；**无需联网权限、无需外部存储权限、零系统 Hook** |
| 适配形态 | Material You（Android 12+ 壁纸动态取色、图标中心羽化晕染日夜间切换动效），全屏统一 **5 Tab 悬浮真液态玻璃底栏**（`总览 · 耗电 · 充电 · 流量 · 温度`，参照 LiquidTab 光学管线独立实现：28dp 实景出血 + Vibrancy 1.45× + 4dp 清透模糊 + 24dp/-24dp 球面折射 + 按压/拖拽 0dp 零模糊 7 波段彩虹棱镜色散水滴放大破框 + 五路弹簧物理），耗电/充电/流量/温度四大板块各自独立支持「日 / 周 / 月 / 年」统计，历史快照存档与双快照 Δ 对比收进顶栏入口 |

## 2. 数据源与只读采集机制（零设备临时文件）

所有系统数据均通过单次 `su -c "sh -s"` 只读管道流式读取，**不在手机任何路径写临时文件或锁定系统库**：

| 维度 | 数据源 | 说明 |
|---|---|---|
| **① 应用耗电明细（全量不截断）** | `/data/system/pie/YYYYMMDD-PIE-*.db` (`raw_battery_gas_gauge` + `raw_foreground` + `raw_screen_brightness`) | 通过 `/system/bin/sqlite3 -readonly -json` 只读查询，按分钟桶对齐前台时长、掉电量、掉电速率、库仑计平均电流（mA）、加权平均亮度（nit） |
| **② 今日按小时时间分布** | `raw_battery_gas_gauge` + `raw_battery_state` | 不排除充电时段，逐小时统计充入%、放出%、亮屏时长、灭屏时长与状态，配交互式柱状图 |
| **③ 近 7 天 / 近 30 天耗电趋势** | `/data/user/0/com.vivo.pie/cache_databases/YYYY-MM-DD/overviewBatteryLife.bin` + 本应用持久化 `daily_archive` 表 | 开箱自动内存解码系统最近 8~9 天 `.bin` 缓存，同时每日沉淀进本应用私有数据库，突破系统仅保留 9 天的限制 |
| **④ 网络流量消耗（v2.5.1 双向代理穿透 + 系统拆包 + 7890 诊断）** | `dumpsys netstats detail full`（单遍 POSIX `awk` 同时解析 `UID stats` 与 OriginOS `Pack stats`，保留 RX/TX 分向字节与最高 366 天历史，失败自动回退 `detail`）+ `detailed_applications_wifi_data` / `detailed_applications_modem`（vivo 兜底） | 支持 **全部流量 / WiFi 流量 / 移动数据** 三通道切换与 **日 / 周 / 月 / 年** 全周期视图；自动识别 VPN/代理应用并**按日独立 + RX/TX 分向**补齐未迁移 `tun0` 字节还给真实应用；利用 `Pack stats` 自动把 `uid=1000`（Android 系统）实名拆分为 `com.vivo.vdfs`（跨端互联）、`system_server`、蓝心小V、联发科定位、智能引擎等子组件（总量严格守恒）；同步检测 VPN 是否挂载了本地系统 HTTP 代理（如 `127.0.0.1:7890`）并点明回环 `lo` 吞流量黑洞原因 |
| **⑤ 电池健康度 & 循环次数** | `/sys/class/fuelsummary/{soh,soh_from_battery_health,cycle,capacity_mah_from_battery_health}` + `daily_battery_info` | 实时内核节点与 PIE 每日健康表双保险 |
| **⑥ 详细充电数据 & 协议全景（v2.5.2 协议透明化）** | `/sys/class/power_supply/battery/*` + `/sys/class/fuelsummary/{item,data,item_ex,data_ex}`（+ dmesg `vfcs` 充电引擎证据）+ `/sys/class/cms_class/{chg_voltage,ibus,usable_soh}` + `/sys/class/typec/port0/usb_power_delivery_revision` + `raw_battery_state` + `thermal_charge_info` | **① 当前握手协议**：协议名 + 电荷泵直充状态（泪数/激活）+ 主状态机（dmesg `MAIN_SM` 权威源，修复旧版误把 `debug_main_sm=INIT` 当无闪充的缺陷）+ 向充电头申请的电压电流（`FC_REQ`）+ 充电头实际回签合同（`ADPT_VBUS/IBUS`，含合同功率）；**② 充电头能力清单**：逐协议列出 VFCP/UFCS/PPS/PD/QC/无线各自申报功率上限、APDO 电压电流、协商退出码（诚实标注头未提供/未握手，不臆造）与线缆阻抗；PDX 额定不再当作握手功率误导主显（输入实测功率优先）；另新增充电页 **4 秒轻量实时轮询**（`LiveChargePoller`，仅前台活跃，单次 su 管道 <200ms，修复旧版实时功率实为冻结快照的问题） |
| **⑦ 全天 30 秒级温度采样** | `thermal_temperature_info` + `raw_battery_state` + `raw_foreground` | 直接输出电池温度 / 机身壳温 / 主板温度具体数值（℃），自动区分充电阶段与放电阶段温度区间，精确关联每一时刻的前台应用 |
| **⑧ 硬件黑匣子：双电芯均衡、防清零折叠接力与指纹生涯计数（v2.4.0）** | `/sys/class/power_supply/{fg_sh366101_main,fg_sh366101_sub,bq_bms}` + `/sys/class/power_supply/{bat_encryptor,bat_encryptor_sub}/battery_info` + `/sys/class/power_supply/fg_common/qmax` + `/sys/class/cms_class/{mbat_*,sbat_*,cell1_voltage,cell2_voltage,battery0_r_25,battery1_r_25,bat_btb_r,si_battery_info,magnetic_hall_mode}` + `/sys/class/vfcs_class/{cable_mohm,cable_matched}` + `/sys/class/fuelsummary/{ID_BIT__BALANCE_CHG,ID_INT__FG_BALANCE_CNT,ID_INT__CHG_TERM_VCELL1_MV,ID_INT__CHG_TERM_VCELL2_MV}` + `/data/system/vivo_sensor_sdc.db`（`sdc_fold_info`）+ `/data/vendor/fingerprint/fp_count.txt` + `/sys/module/hall_sensor/parameters/hall_status` + `Sensor.TYPE_HINGE_ANGLE` | 双电芯均衡留在「充电」页，**折叠屏铰链与指纹生涯黑匣子迁回「总览」页**；`v2.4.0` 全面精简五大页面信息密度：24 小时逐条明细、30 秒逐时刻温度采样、电芯出厂档案、次要充电协议参数、双电芯底层参数及 Top10 之外的应用列表统一改为默认折叠按需展开 |
| **⑨ 充电协议三轴曲线录制仪（v2.2.0）** | 单条纯只读 `su` 流式管道（1s / 2s / 5s 采样）+ PIE `thermal_charge_info` 开箱回放 | 同步绘制「功率 (W) · 电压 (V) · 温度 (℃)」三轴交互式曲线（支持电芯功率/输入功率、VBUS/VBAT 切换与滑动十字准星），支持按充电头命名永久存档、任意双曲线叠加横评对比与 CSV 导出 |
| **附加：待机与网络唤醒** | `raw_screen_off_section` + `raw_wake_up_source` + `raw_net_wakeup` | 长/短待机统计、总唤醒次数、Top 网络唤醒应用 |

## 3. 常驻本地数据登记

按主仓《设备不是草稿纸》规范登记本应用私有持久化数据：

- `/data/user/0/dev.ganvivo.powerinsight/databases/power_insight.db`：
  - `snapshots` 表：用户每次手动点击「存为历史快照」保存的完整静态历史存档（与主界面「● 实时模式」严格分离；回看历史时顶部全局横幅提醒并可一键切回实时，支持同天多次存档、备注、回看、双快照 Δ 对比、删除）
  - `daily_archive` 表（DB v4 非破坏性升级）：每日四维全量趋势归档（耗电/放电、充电次数与时长、真实剥离代理流量及 WiFi/移动各自前后台与 `tun0` 归因字节、充放电温度区间与高温次数），支撑耗电/充电/流量/温度四大板块独立「日 / 周 / 月 / 年」统计与近 12 个月按月聚合
  - `charge_curve_sessions` 表（DB v3 非破坏性升级，v2.2.0+）：用户录制的各充电头「功率 / 电压 / 温度 + 双电芯」三轴曲线存档，支持历史回放、双曲线叠加对比与 CSV 导出
- `/data/user/0/dev.ganvivo.powerinsight/shared_prefs/charge_boost_prefs.xml`（v2.1.0+）：仅持久化用户的亮屏控温安全阈值（电池/主板/IC/USB 停提温度、SOC 上限、闪充/9V 限流目标、单次超时）与悬浮按钮贴边位置；**绝不持久化激进提速开关**，冷启动一律默认 `STOCK` 原厂模式。
- `/data/user/0/dev.ganvivo.powerinsight/shared_prefs/fold_relay_v1.xml`（v2.3.0+）：本地防清零折叠接力台账，持久留存本机起算日期、累计合盖/展开/悬停次数与内外屏时长、拦截系统清零次数、近 365 天按日折叠备份记录与出厂累计指纹解锁缓存（配合 `FoldRelayJobService` 每 3 小时极简只读 `su` 备份，零设备临时文件）。
- 导出 HTML / JSON 报告通过 Android Storage Access Framework（`CreateDocument`）由用户主动选择保存位置。

## 3.1 零 Hook 亮屏充电控温（Material You 应用内悬浮菜单 + 可选桌面悬浮球，v2.1.0+，仅 vivo VFCS 机型）

在「充电」Tab 右下角（及守护运行期间的任意 Tab）提供 **Material You Expressive 应用内悬浮菜单**（非 vivo 机型自动隐藏），**零 LSPosed / `system_server` Hook**，默认无需桌面悬浮窗权限，通过单个常驻 Root 管道看门狗（零设备临时文件）工作：

- **应用内悬浮菜单交互（默认）**：右下角 Material You 悬浮按钮实时显示当前功率与电池温度，点击以弹簧动效展开三档模式胶囊、实时四路温度卡片与设置抽屉；**切回原厂或拔线 5 秒后自动退出后台守护（0 后台残留）**。
- **可选桌面悬浮球（独立开关）**：悬浮菜单与设置抽屉内保留「桌面悬浮球」独立开关（默认关闭）；仅在用户主动打开时申请 `SYSTEM_ALERT_WINDOW` 并显示跨应用可拖拽贴边胶囊（单击展开迷你卡、长按 600ms 急停恢复原厂、折叠屏自动重算贴边）。
- **三档模式（v2.1.2 实测重构）**：
  - `原厂`（默认）：3 个内核覆盖节点全部归零，100% 交还系统原厂策略。
  - `温和提速`（推荐）：基于 X Fold6 `VDE_INTELL_CHARGING_PARAM` 实测（主板仅 `34.3℃` 即对亮屏限流至 `4000 mA`），按真实主板温度与电池温度分级向 `/sys/class/cms_class/primary_board_temp` 写入低温偏置（`28.0℃` / `31.0℃` / `33.5℃`，仅在真实主板温度高于目标时生效），真正解除亮屏主板限流，同时 100% 保留原厂电芯阶梯（`NORMAL_CHG_EVENT`）、USB 温控、CV 末端降流与 95% 充电上限。
  - `精准提速 + 9V 解锁`：改用 `/sys/class/vfcs_class/debug_main_sm`（`VFCP/UFCS/PPS/PD/QC/WLS_FCHG`）精确识别电荷泵闪充状态（修复旧版用 `DCHG_DISABLE==0` 误判导致 9V 分支不可达的缺陷）；电荷泵闪充在 `fchg_fcc_ma`（内核 `force_active_votable` 覆写 `DCHG_FCC`）基础上**同步联动主板低温偏置**，防止 VDE 压低 `INTELL_CHG_EVENT` 触发 `EXIT_FCHG_CURR_MIN_EVENT` 掉出快充，并严格钳位 `≤ min(目标阶梯, USER_IBAT 全部非亮屏安全投票, DCHG_FCC 全部非用户/非类投票, 7500 mA)`；普通有线 9V 降压头（非闪充、非无线、`7.5–11.5V`）通过 `/sys/class/power_supply/primary_chg/lock_icc_and_aicr_en` 解锁 `1.3A` 硬顶（`1.5A → 1.7A → 目标` 软爬坡 + `<8.2V` 压降降档 + `<7.8V` 立即锁定原厂，解锁瞬间强制回写原厂 `FCC`/`USB_ICL` 硬件寄存器）。
- **功率口径统一（v2.1.2）**：悬浮按钮、通知栏、悬浮菜单与「充电」Tab 统一主显**电芯实充功率 `VBAT × IBAT`**（与 Scene 读取 `/sys/class/power_supply/battery` 同口径，保留充放电正负号，不再拿 `VBUS × IBUS` 总线输入功率替代），同时并列展示总线输入功率与电芯阶梯上限；守护运行时「充电」Tab 自动同步实时遥测，今日充电时段明确标注「峰值输入」。
- **实测口径鉴戒（v2.5.2）**：PD 固定档额定（如 60W）不等于实际合同功率——实测 60W PD 头在 11V/5A APDO 档上手机合同功率仅 ≈26W（`chg_adapter_power=2600`）。App 不再以 PD 额定充当「握手功率」主显，改以输入实测功率优先。
- **6 重独立本地熔断（无需连接电脑/ADB）**：4 秒失能即归零心跳管道（App 崩溃/卡死/被 SIGKILL 立刻全节点写 0 并恢复 MT6379 寄存器）+ 四路真实传感器硬红线与 `2℃` 冷却迟滞 + 息屏/拔线/关机广播毫秒级撤回 + 拔线 5 秒自动复位原厂并退出后台 + `≥88%` 高电量 / `KEEP_CHG_SOC_EVENT` 强制退出 + 单次超时自动归零。

## 4. 单位规范

- 时长：`< 60 分钟` 用分钟，`≥ 60 分钟` 用小时，`≥ 24 小时` 用天，均保留 2 位小数
- 流量：`< 1 MB` 用 KB，`≥ 1 MB` 用 MB，`≥ 1 GB` 用 GB，均保留 2 位小数
- 温度：直接展示具体摄氏度数值（`XX.X ℃`）
- 缺失数据：统一标注 `该项暂无记录`，不编造估算值

## 5. 构建方式

```powershell
$env:JAVA_HOME = "C:\Program Files\jdk-21.0.8+9"
$env:ANDROID_HOME = "C:\Users\jaqenze\AppData\Local\AndroidSdk"
cd original-modules\vivo-power-insight
.\gradlew.bat :app:exportReleaseApk --no-daemon
```

产物输出至 `original-modules/vivo-power-insight/dist/vivo-power-insight-2.5.2.apk`（`.gitignore` 屏蔽，不入库）。

## 6. 跨机型支持（v1.2.0+）

应用启动后由 `AdaptivePowerCollector` 自动识别机型：
- **vivo / iQOO（OriginOS）**：走 `PiePowerCollector`（`/data/system/pie` + `/sys/class/fuelsummary` + `/sys/class/cms_class`）；
- **Xiaomi / Redmi / POCO（HyperOS / MIUI）** 及通用 Root Android：走 `XiaomiPowerCollector`（单次只读 `su` 流式管道读取 `dumpsys batterystats --history/--daily`、`dumpsys netstats detail`、`/sys/class/xm_power/*` 与 `/sys/class/qcom-battery/*`），自动补充 Qmax、电芯厂商、出厂/首次启用日期、生涯极温与两位小数电量。
