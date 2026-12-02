# 内存与后台保留分析：vivo X Fold6（PD2545D / V2545A）

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

> 采集时间：初版 `2026-11-21 21:08–22:15`（Day 6）；二轮长续航与泄漏溯源 `2026-12-01 22:39–23:05`（Day 16），**全程只读**：没有改设置、没有写设备节点、没有 force-stop、没有重启。
> 现场：OriginOS 7 / Android 17 / `PD2545D_A_17.1.13.20.W10` / MT6993 / 16GB，
> 初版 `uptime ≈ 6 天`（KernelSU + Vector 3080，275 用户态进程）；二轮 `uptime = 16 天 1 小时`（KernelSU 3.3.1 + ZN 1.5.3 + 官方 LSPosed 2.2.1，288 用户态进程 / 12,356 线程）。
> 原始采样见 [`logs/`](logs/)（含二轮 [`logs/slab-leak-20261201.txt`](logs/slab-leak-20261201.txt)），复现脚本 [`tools/memdump.sh`](tools/memdump.sh)。

## 0. 结论

1. **不是"内存不够"，是"占得太满 + 策略互相打架"。** 物理内存 15.0 GiB 的去向能对账到 14.95 GiB，
   没有神秘黑洞；初版最大的单项是 **zram 自己（约 4.0–4.4 GiB）**。
2. **24GB zram 是 vivo 的公式算出来的**，不是配置错误：`RAM×2 − 磁盘 swap，封顶 24GB`
   （旧版本公式是 `RAM×1`）。这台 16GB → 24 GiB。
3. **写回（zram writeback）初版（Day 6）基本没用上，长续航（Day 16）已大幅写回**：Day 6 时 3GB 后端文件仅占 123 MB、`wb_limit = 0`；Day 16 时已写回 `eram_used = 1.59 GiB`（对应 `3.53 GiB` 原始冷页落在 UFS），叠加 `/data/vendor/swap/{z,h}swapfile` 362 MiB。
4. **X 的退出记录同时出现 `single-cleaner` 和 `low memory`。**
   SPS 单任务清理有独立过滤规则。PD2545 原厂 SPS 也会读取高耗电名单，供 `AppPinner` 筛选候选应用。12 月 2 日的日志记录过 X 主进程以 `adj=515` 被回收，详见 §5。
   11 月 21 日 21:44:43，小红书 3 个进程被同一次单任务清理强停。
5. **代码里存在天然豁免**：前台、小窗/分屏（`isProcInVivoMultiTask`）、多窗口活动根
   （`isTopProcessInActiveRoot`）命中的进程，`forceStopPackageByRms` 直接跳过。
6. `swappiness`、`mem_limit`、Doze/AppOps 白名单、cached_apps_freezer、phantom procs
   **全部不是这里的问题**，逐条证据见 §6。
7. **【2026-12-01 新增实锤】原厂内核驱动存在每日 `~80 MiB` 不可回收 Slab 慢性泄漏（16 天滚雪球至 `1.29 GiB`），与临时 Root 完全无关**：通过随机 `debugfs` 挂载点读取 **KFENCE** 活体调用栈，62 个未释放采样对象中 **29 个（47%）** 直接命中 **`mtk_spmi_pmic_adc.ko`** 的 `pmic_adc_read_raw()` 误用设备托管 API **`devm_regulator_get_optional()`**（每次读取温控 ADC 即在 `dev->devres_head` 永久死挂 `kmalloc-192` + `kmalloc-64`，16 天已堆出 `1,016 MB` / 555 万对象）；另有 **6 个** `kmalloc-64` 命中 vivo 自研调度驱动 **`vivo_rsc.ko`**（`[permanent]`）。**软重启对此 0 回收、严禁热解绑 `mtk-spmi-pmic-adc`**，完整溯源见 §11。

## 1. 物理内存预算（能对账）

`MemTotal 15,717,812 kB = 14.99 GiB`。逐项拆到 14.95 GiB（数据见 [`logs/memory.txt`](logs/memory.txt)）：

| 项 | GiB | 来源 |
|---|---|---|
| **zram 压缩池** | **4.02–4.19** | `/sys/block/zram0/mm_stat` 第 3 字段 `mem_used_total` |
| 匿名页 | 2.36 | `/proc/meminfo` AnonPages |
| 文件页 Cached | 2.36 | `/proc/meminfo` Cached |
| Slab | 1.50 | Slab 1,577,328 kB（SUnreclaim 1,293,344） |
| **GPU private** | **1.11** | `dumpsys meminfo` GPU 行的 private 段 |
| DMA-BUF 未映射 | ≈0.75 | DMA-BUF 总 − mapped |
| VmallocUsed | 0.60 | `/proc/meminfo` |
| PageTables | 0.32 | 对应约 55.6 万个 `vm_area_struct` |
| CMA | 0.19 | |
| KernelStack | 0.14 | 275 进程 |
| Free | 0.63 | |
| **合计** | **≈14.9** | vs 14.99 ✅ |

**注意 `dumpsys meminfo` 的两个口径陷阱**（源码在 `/system/framework/framework.jar`
的 `com.android.internal.util.MemInfoReader`）：

```java
public long getKernelUsedSizeKb() {
    long size = mInfos[4] + mInfos[7] + mInfos[12] + mInfos[13] + mInfos[27] + mInfos[28];
    if (!Debug.isVmapStack()) size += mInfos[14];
    long kernelCma = Debug.getKernelCmaUsageKb();
    long kernelGpu = getGpuKernelUsedSizeKb();      // = Debug.getGpuPrivateMemoryKb()
    if (kernelGpu > 0) return size + kernelGpu;     // ← GPU 私有内存被算进 "kernel"
}
```

- 所以 "kernel 4.7GB" **不是内核占用**，里面含 GPU private（本次 1.11–1.24 GiB）。
  真实内核侧按 `/proc/meminfo` 是 Slab + 栈 + 页表 + vmalloc ≈ 1.8–2.4 GiB。
- `dumpsys meminfo` 的 **PSS 合计把 swap 也算进去了**（微信那行 `TOTAL 1.91 GB` 里
  `SwapPss 1.81 GB`），所以它不能当物理占用读。

## 2. zram 24GB 是怎么来的

`/vendor/bin/zramsize_reconfig.sh` 里的 `zwb_size_v5()`：

```sh
zRamSizeMBShow=`expr $RamSizeGB \* 2048`     # 16 × 2048 = 32768 MB
zRamSizeMB=$zRamSizeMBShow
[ -n "$hSwapFileMB" ] && zRamSizeMB=`expr $zRamSizeMB - $hSwapFileMB`   # -2560
[ -n "$zSwapFileMB" ] && zRamSizeMB=`expr $zRamSizeMB - $zSwapFileMB`   # -1536
if [ $zRamSizeMB -gt 24576 ]; then let zRamSizeMB=24576; fi            # 封顶 24GB
```

实测对账：

```text
MemTotal          15,717,812 kB     (16 GB 机型)
zram disksize     25,769,803,776 B  = 24 GiB      ✅
persist.vendor.vivo.zramwb.size = 32768 (MB)      ✅ 扣减前的值
```

**版本差异**（同一脚本）：

| 版本 | zram 大小 | 16GB 机器的结果 |
|---|---|---|
| `zwb_size_v4_1` | `min(RAM×1, 16GB)` | 16 GB，后端 `RAM/4 = 4GB` |
| `zwb_size_v5`（本机） | `RAM×2 − 磁盘swap，封顶 24GB` | **24 GB**，后端 3 GB |

这就是"同样 16G、不同机型体感不同"最硬的结构差异候选。

## 3. 写回：3GB 后端只用了 220MB

厂商自己的控制面在 `/sys/block/zram0/zram_wb/`（不是主线那套 `writeback`），
统计见 [`logs/zram.txt`](logs/zram.txt)：

```text
disksize             25,769,803,776 B   6,291,456 page   (24 GiB)
orig_stored          11,114,586,112 B   2,713,522 page   (10.35 GiB 被换出)
eram_size             3,221,225,472 B      49,152 extent  (3 GiB 后端)
eram_used               128,974,848 B       1,968 extent  (123 MB，4%)
orig_in_backing_dev     231,043,072 B      56,407 page    (220 MB 真在磁盘上)
orig_in_ram          10,883,543,040 B   2,657,115 page   (10.1 GiB 仍在 RAM)
bd_max_used(clean)      235,565,056 B      57,511 page    (225 MB，历史峰值)
wb_limit_enable: 1     wb_limit: 0 page
bd_stat(w/r): 0 / 1104 page
```

结论：**3GB 是上限不是配额，96% 从没用过**。但它是 `/data` 上的文件（分区 930GB，剩 395GB），
**不占内存**，所以它对体感零影响。真正的问题是写回额度为 0、10.1 GiB 冷数据只能压在 RAM 里。

主线文档说明（`Documentation/admin-guide/blockdev/zram.rst`）：

> 一旦设置了 writeback_limit_enable，在管理员通过 writeback_limit 设置预算之前，zram 不允许任何写回。
> 如果闪存设备有大量的写入 IO，它可能会产生闪存磨损问题……

UFS 寿命 `life_time_a/b = 0x01`（JEDEC 最好档），脚本里"寿命 > 0x05 就关 writeback"的分支没触发，
所以这不是磨损保护导致的关闭。

## 4. 谁在吃内存

进程 PSS 榜见 [`logs/top-pss.txt`](logs/top-pss.txt)。按"PSS 含 swap"读会严重高估，正确读法举例：

**微信 `com.tencent.mm`**（pid 16094，采集时）：

```text
VmPeak/VmSize  175 GiB      ← 64 位地址预留，零成本
VmData          8.5 GiB     ← 私有映射，绝大部分从未触碰
VmRSS           396 MB      ← 真正驻留
VmSwap          1.76 GiB    ← 换出到 zram
Threads         382
```

1.48 GB 来自 scudo 分配器且全部换出：

```text
[anon:scudo:secondary]  1,049 MB / 724 段 / 驻留 1 MB
[anon:scudo:primary]      435 MB /  66 段 / 驻留 8 MB
```

→ 微信的真实物理代价 ≈ 105MB 驻留 + 1.76GB/2.6 ≈ **780 MB**，不是 2.4 GB。

线程数对比值得单独记一笔：**小红书 476、微信 382、QQ 363**。

## 5. 后台被杀的链路：single-cleaner

`exit-info` 证据（[`logs/exit-info.txt`](logs/exit-info.txt)）：

```text
X        11:33:10 / 12:00:13 / 13:58:58   stop ... due to single-cleaner
小红书    21:44:43                        3 个进程同一秒被 force-stop
B站      11-20 22:25:04 / 11-21 00:15:51  三个进程同一秒
抖音      18:03:17                        三个进程同一秒
```

代码链路（反编译产物，**不在本仓库**，机器上可复现，见 §9）：

```java
// /system/framework/vivo-services.jar → com.android.server.am.VivoAmsImpl
public void forceStopPackageByRms(String pkg, int userId, String reason, boolean secure) {
    if (applicationInfo != null && isForegroundApp(...))                     z2 = true;  // 跳过
    if (applicationInfo != null && ("cleaner".equals(reason) || "single-cleaner".equals(reason))) {
        if (process.isProcInVivoMultiTask())                                  z2 = true;  // 小窗/分屏
    }
    if (("cleaner".equals(reason) || "single-cleaner".equals(reason))
            && mAms.mWindowManager...isTopProcessInActiveRoot(pkg, i))        z2 = true;  // 多窗口
    if (z2) return;
    mAms.forceStopPackage(pkg, userId, 0, reason, true, null, 1);
}
```

发起方在 `com.vivo.sps`（`/system/app/SuperProcessSystem`，`android.uid.system` + `PERSISTENT`）：

```java
// com.sp.sdk.ams.SpKillPackageHelper
doKillPackage() → SpServiceBinderMgr.getInstance().getAms().killPackage(caller, pkg, reason, ...)
                  // reason 就是字符串 "single-cleaner"
```

单任务清理使用 `w/l.java`（`DefaultFilters`）定义的过滤规则，包括：

```java
a(10, "not force stop")            a(11, "not kill")
a(11, "accessibility services")    a(15, "single protect process")
a(20, "single only remove task apps")   a(21, "single only notify apps")
a(100, "static protect task")      a(100, "protect voip state task")
```

filter 数据来自 `CleanerConfig`（`w/j.java`）：`process_list.not_clean_apps` /
`not_kill_process` / `task_list.single_protect_process` 等，由 NRMS 配置下发，
本地只有解析器，没有可写的配置文件。

**用户设置实际写进了哪**（只读可查）：

```text
content://com.vivo.abe.highpower.provider/malicelist   → 后台高耗电名单（需 com.vivo.abe.permission.hp.read）
content://com.vivo.permissionmanager.provider.permission/bg_start_up_apps → 自启动名单
```

实测 X 在名单里：`userKill=0 isUserChoice=1 level=4 maxPower=8.0`，
但 12:00 / 13:58 仍被 `single-cleaner` 杀。进入高耗电名单仍可能被单任务清理。

PD2545 原厂 `SuperProcessSystem.apk` 2.5.39.0 中，`BgHighPowerNameList`（`j.d`）初始化时读取 `malicelist` 的 `package` 列，过滤条件为 `userKill=0`，并注册变更监听。名单管理器 `j.s` 将该表登记为 `high_power`（1024），`AppPinner`（`n1.a.D0/i0`）将其中符合条件的包纳入保活候选。此链路属于原厂实现，安装保活模块前也存在。`isUserChoice` 记录是否手选，`buttonStatus` 的档位编号需对照对应版本的电池界面。

2026-12-01，QQ 主进程和 `:MSF` 在 23:43 被 `com.vivo.sps:rms` 强停。约 23:50 查询的 `userKill` 值为 QQ `0`、微信 `1`。截至 23:36 的 vivo 统计另有 11 次 QQ 主进程退出归为 `POWER-PEM`。这两次取样都缺少与单次退出同时记录的界面档位和 PEM 规则编号。模块 0.2.0 的名单下发故障见 [VivoBgGuard 台账](../../original-modules/vivo-bg-guard/README.md#6-启用与验证)。

2026-12-02 07:21–09:17，设备记录 X 主进程 7 次 `LOW_MEMORY` 退出。其中 08:23、08:39、09:04、09:17 的 ActivityManager 日志均写有 `Killing … (adj 515): low memory`。同日上午的采样显示 X 的 `adj=515` 来源为 `upgrade-vivo_bg_guard`。常规护航提高了进程的保留优先级，系统仍可回收该进程。前一晚 23:30、23:31 的 `single-cleaner` 强停是另外两次事件。

同日在 VivoBgGuard 0.2.2 接收 QQ 铁桶名单后，QQ 主进程和 `:MSF` 后台实测均为 `adj=445`，系统标为 `upgrade-vivo_bg_guard`。样本时段及退出记录见 [0.2.2 真机复核](../../original-modules/vivo-bg-guard/README.md#2026-12-02-真机复核)。

## 6. 已排除的假设（别重复踩）

| 假设 | 实测 | 结论 |
|---|---|---|
| Doze/AppOps 白名单不够 | 4 个 App 的 standby bucket 全是 `5 = EXEMPTED`；X 的 appops 是 `Default mode: allow` | 已满级，不是问题 |
| 缺 `deviceidle whitelist` | `user` 名单已含 X/小红书/B站/微信/QQ/抖音/Shizuku/Scene/GKD | 已做完 |
| cached app freezer 冻结 | `settings get global cached_apps_freezer` = `device_default` | 不是冻结问题 |
| phantom process killer | `settings_enable_monitor_phantom_procs` = `null`（默认） | 未触发 |
| `swappiness` 太高 | 100；内核文档：默认 60，**对 zram 建议可 >100**（"2x faster → 133"） | **降 60 无依据，已撤回** |
| `mem_limit` 能回收内存 | 文档：超限后写入返回 `-ENOMEM`，**不清理已有页** | 只会更早 OOM，已撤回 |
| 内核真吃了 4.7GB | `getKernelUsedSizeKb()` 把 GPU private 算进去了 | 显示口径问题 |
| 写回 3GB 白给在内存 | `eram_used` 123 MB，占的是 `/data` 磁盘 | 不影响内存 |
| 有人做过 sps 拦截 | `"com.vivo.sps" "single-cleaner"` 搜索 **0 条**；`SuperProcessSystem` 仅 15 条通用问答；AppRetentionHook / ProcessKeepAlive 都不适配 vivo | 无先例 |

## 7. 与 X Fold3 Pro 的差异（待验证）

用户体感：同样 16GB、同样用法，X Fold3 Pro 保后台明显更好。目前只有假设，未实测：

| 项 | X Fold6（本机 / OS7） | X Fold3 Pro（待测） |
|---|---|---|
| zram 策略 | v5：`RAM×2` 封顶 24GB | 若 OS 较老则是 v4：`RAM×1` = 16GB |
| SoC | MT6993 | 高通（型号待记） |
| 清理器 | `com.vivo.sps` + single-cleaner | 待查 |
| 模块栈 | Vector 3080 + Zygisk + Shamiko + GKD + Scene + clash + Shizuku | 大概率原厂 |

**必须用同一套只读采样**，比这 6 个量：`disksize`（判断 v4/v5）、`zram_wb` 的
`wb_limit`/`orig_in_backing_dev`、`swappiness`、`page-cluster`、`mem_used_total`、
`exit-info` 里 single-cleaner 的次数。

## 8. 计划

- **P1｜两台对比**：Fold3 Pro 插上后跑 `tools/memdump.sh`，产出并排表，确认差异来自
  zram 公式、清理策略还是模块栈。这是唯一能把体感变成证据的做法。
- **P2｜探针（未授权，先不做）**：若 P1 确认 OS7 是主因，再考虑在 `com.vivo.sps` 内挂
  **只打日志**的探针，验证 `SpKillPackageHelper.doKillPackage` 在 X 被杀那一刻确实被调用。
  注意：`com.vivo.sps` 是 `android.uid.system` + `PERSISTENT`，崩了会重启但会连累清理/加速功能；
  全网无先例，风险自担。
- **P3｜不做的事**：hook AMS/system_server（红线）、改 zram 大小/`mem_limit`（需重启且丢 root）、
  反复补 `writeback_limit`（拿 UFS 寿命换 RAM，且本机 3GB 后端只用了 4%）。

## 9. 复现

```sh
# 只读采样（本目录）
./tools/memdump.sh

# 关键节点
adb shell 'dumpsys meminfo | tail -9'
adb shell "su -c 'cat /sys/block/zram0/zram_wb/stat_readable'"
adb shell "su -c 'cat /proc/swaps'"
adb shell "su -c 'cat /sys/ufs/life_time_a'"
adb shell 'dumpsys activity exit-info com.twitter.android | grep -B8 single-cleaner'

# zram 策略脚本
adb shell "su -c 'cat /system/bin/zramsize_reconfig.sh'"

# 反编译 vivo-services.jar 看 single-cleaner 链路（本机临时目录，不入库）
adb pull /system/framework/vivo-services.jar
jadx --single-class com.android.server.am.VivoAmsImpl vivo-services.jar
```

## 10. 弯路记录

- 先用 `dumpsys meminfo` 的 "kernel 4.7GB" 判断内核异常 → 实际是 `MemInfoReader`
  把 GPU private 加进来了。
- 用 "PSS 合计 15.2 GiB" 判断进程占满物理内存 → PSS 含 swap，不能这么读。
- 建议"降 swappiness / 设 mem_limit 回收 1GB" → 两条都被内核文档否定。
- 把 zram writeback 说成"vivo 配了却关着、白给 3GB" → 实际是上限文件、占磁盘，
  只用了 4%，且当前额度 0。
- 判断"内存不够" → 实际是 275 进程 + 24GB zram + 图形 2GB 的组合，不是容量问题。

**教训：`dumpsys` 的数字先确认口径，再下结论；内核行为和厂商策略要分开看。**

---

## 11. 16 天长续航卡顿与内核 Slab 持续泄漏完整溯源（2026-12-01）

> **采集现场**：`2026-12-01 22:39–23:05 CST`，无线 ADB（`192.168.10.198:36923`，已校验 `ro.serialno=10AG632QLS002CF`），**100% 只读、设备零落盘**。
> **设备基线**：`PD2545D_A_17.1.13.20.W10`（`vivo/PD2545/PD2545:17/CP2A.260605.016_V000L1/261106215803:user/release-keys`） / 内核 `6.12.58-android16-6-gdd6fd5c98918-abogki543627742-4k` / KernelSU `3.3.1-1-g013b0448` + Zygisk Next `1.5.3` + 官方 LSPosed `2.2.1 (7912)`。
> **运行时长**：`btime = 1794749423`（`2026-11-15 21:30:23 CST`），已连续开机 **`16 天 1 小时`**（realtime `1,388,129 s` / awake `~1,033,800 s`），`288` 个用户态进程、`886` 个内核线程、`12,356` 个线程。
> **原始证据归档**：[`logs/slab-leak-20261201.txt`](logs/slab-leak-20261201.txt)。

### 11.1 一句话定性

本次体感重度卡顿由**两条独立问题叠加**造成，且均**与临时 Root（`kiroot` / `KernelSU` / `Zygisk` / `LSPosed`）无关**：

1. **直接卡顿元凶（瞬时）**：VFCP 快充（92%，边充边用）触发原厂 **`powerhal_cpu_ctrl`** 将 8 核频率上限全部腰斩至约 50%（`1.3–1.5 / 1.8 / 2.15–2.3 GHz`），同时 127 个后台进程被 `cpuset` 锁死在 4 颗半速小核上，叠加后台显存/CPU 大户，导致 `PSI CPU some = 68%–73%`、`loadavg = 22–27` 与 `pgmajfault = 3,398/s` 剧烈换页抖动。
2. **长期不可回收内存黑洞（慢性）**：联发科/vivo 原厂温控供电采样驱动 **`mtk_spmi_pmic_adc.ko`**（`pmic_adc_read_raw` 误用设备托管 API `devm_regulator_get_optional`）与 vivo 原厂调度驱动 **`vivo_rsc.ko`** 存在内核级 Slab 内存泄漏，以 **`~80 MiB/天`** 的恒定速度持续泄漏 `kmalloc-192` 与 `kmalloc-64`，16 天已永久钉死 **`1.29 GiB`** 物理内存。临时 Root 的唯一间接关联在于“为保内存态 LKM 而连跑 16 天不重启”，把原厂慢性泄漏放大到了 GB 级。

### 11.2 Day 6 vs Day 16 物理内存全量对账（14.99 GiB 无盲区）

| 物理去向 | Day 6 基线 (`11-21`) | Day 16 实测 (`12-01`) | 变化 | 关键细节 |
|---|---:|---:|---:|---|
| **zram0 压缩池（RAM 内）** | 4.19 GiB | **2.67 GiB** (`2,732 MiB`) | -1.52 GiB | `orig=10.69 GiB`（压比 `4.01x`），其中 **`3.53 GiB` 已写回 UFS**（`eram_used=1.59 GiB`），`7.16 GiB` 仍在 RAM；另有磁盘 swapfile `zswapfile 146 MiB` + `hswapfile 216 MiB` |
| **用户态驻留匿名页 `AnonPages`** | 2.36 GiB | **2.42 GiB** (`2,474 MiB`) | +0.06 GiB | 正常 |
| **内核 Slab（`SUnreclaim` 为主）** | 1.50 GiB (`1.23` 不可回收) | **2.27 GiB (`2.02` 不可回收)** | **+0.77 GiB (`+802 MiB` 不可回收)** | **`kmalloc-192 = 1,016.4 MB`（555.1 万对象）+ `kmalloc-64 = 276.5 MB`（451.2 万对象）= `1.29 GiB`** |
| **文件页缓存 `Cached`** | 2.36 GiB | **1.91 GiB** (`1,953 MiB`) | **-0.45 GiB** | `Active(file)+Inactive(file) = 1,130 MiB` 几乎与活跃代码映射 `Mapped (1,048 MiB)` 持平，造成频繁驱逐重读 |
| **GPU 私有内存 (`GL mtrack`)** | 1.11 GiB | **1.69 GiB** (`1,734 MiB`) | **+0.58 GiB** | **不可压缩，100% 占死物理内存** |
| **DMA-BUF 未映射（含 pool）** | ≈0.75 GiB | **1.25 GiB** (`1,255 MiB`) | **+0.50 GiB** | `DMA-BUF Heaps = 1,637 MiB`（`mapped 383 MiB` + `unmapped 1,255 MiB`，含 `pool 798 MiB`） |
| **内核栈 / 页表 / Vmalloc / CMA / Free** | ≈1.88 GiB | **1.70 GiB** | — | `Vmalloc 654M` + `PageTables 312M` + `KernelStack 223M (+84M)` + `CMA 196M` + `Free 359M`；`Lost RAM = -25 MiB` |

> **小结**：`SUnreclaim (+802 MiB)` + `GPU private (+593 MiB)` + `DMA-BUF (+403 MiB)` + `KernelStack (+84 MiB)` 四项**不可压缩物理内存**较 Day 6 暴涨 **`+1.88 GiB`**，直接把 `Cached` 与 `MemFree` 压到临界线；同时 `Cached` OOM 区仅剩 `74.5 MiB`（绝大部分大 App 被压在 `Visible / Heavy Weight / A Services / Previous`），LMK 腾不出文件缓存空间。

#### 进程级真实物理占用 Top 榜（剥离 SwapPss 虚高，按 `PhysPSS + SwapPss/4.01` 估算）

| 进程 | 表面 Total PSS | 驻留物理 (`PhysPSS`) | 不可压缩显存 (`GL+EGL`) | `SwapPss` | 折算物理代价 | 现场异常点 |
|---|---:|---:|---:|---:|---:|---|
| `com.tencent.mm`（+`appbrand1`/`push`） | 2,975 M | ~750 M | 201 M GL | 2,302 M | **~1.32 GiB** | 456 线程、1,809 FD、11,819 Views；`Heavy Weight` |
| **`org.BroTech.gege.pilibro`** | 932 M | **565 M** | **546.5 M**（463M GL + 83.5M EGL） | 366 M | **~656 M** | **后台独占半个 G 纯物理 GPU 显存 + `vdec_bs`/`vdec_frame` 硬解缓存** |
| **`com.exteraless.app`** | 1,809 M | **251 M** | **237.0 M**（149M GL + 88M EGL） | **1,558 M** | **~640 M** | 虽已 `frozen`，但 **237M 显存未释放 + 1.56G 堆压在 zram** |
| `system` (`system_server`, PID 3113) | 660 M | 573 M | 102 M（7M GL + 95M EGL） | 88 M | **~595 M** | 634 线程、1,620 FD |
| `surfaceflinger` (PID 2883) | 611 M | 519 M | **487.9 M**（143M GL + 345M EGL） | 91 M | **~542 M** | 16 天长续航合成器图形缓冲 |
| `com.tencent.mobileqq`（+`MSF`） | 790 M | ~530 M | 145 M（103M GL + 43M EGL） | 287 M | **~600 M** | 前台动图渲染高 CPU |
| `com.xingin.xhs`（+3 子进程） | 1,137 M | ~400 M | 106 M GL | 800+ M | **~600 M** | 后台一度飙至 **78% CPU**（累计烧 52 分钟 CPU） |
| **`com.vivo.aiservice:ir`** | 326 M | ~280 M | **255.3 M APU DMA-BUF** | ~45 M | **~290 M** | `dmabuf_dump` 实测独占 `255.3 M` `APUCB0` 物理内存 |
| `com.bbk.launcher2` + `systemui` | 1,025 M | 527 M | 244 M | 499 M | **~651 M** | 常驻系统界面 |
| `com.baidu.tieba`（+3 子进程） | 875 M | ~160 M | 96 M GL | 715 M | **~340 M** | 4 个进程全驻留 |
| `camerahalserver` (PID 1814) | 521 M | 3 M | 2 M | **517 M** | **~132 M** | 开机 16 天同一 PID，517M 匿名页全压在 swap |

### 11.3 实时卡顿成因定位（CPU 锁频 + 调度拥堵 + 换页抖动）

1. **原厂 `powerhal_cpu_ctrl` 半速锁频（实锤非 Scene 所为）**：
   - `/sys/devices/system/cpu/cpufreq/policy*/scaling_max_freq` 实测 8 核全部腰斩：`policy0 (cpu0-3) = 1.30–1.50 GHz / 2.70 GHz`、`policy4 (cpu4-6) = 1.80 GHz / 3.50 GHz`、`policy7 (cpu7) = 2.15–2.30 GHz / 4.21 GHz`；GPU 同步处于 `/proc/gpufreqv2/gpufreq_status` 的 `PPM Ceiling LimitIndex: 32, Limiter: 12`。
   - `/proc/mtk_freq_qos/max_dominant` 直接指认唯一生效上限请求方为 **`init_module+0x370/0xf6c [powerhal_cpu_ctrl]`**（`/proc/powerhal_cpu_ctrl/perfserv_freq` 与之完全一致）。
   - **排除 Scene (`com.omarea.vtools`)**：① Scene `profile.json` 中 `powersave` 档位是 `1.8/1.9/2.1 GHz`、`balance` 是 `2.1/2.4/2.6 GHz`，均与 `1.3–1.5/1.8/2.15–2.3 GHz` 不符；② `mount` 确认 `/proc/powerhal_cpu_ctrl/perfserv_freq` 未被 Scene `powercfg.sh` bind-mount；③ `store_scaling_max_freq` QoS 请求仍为满频 `2.7/3.5/4.21 GHz`；④ `/dev/cpuctl/*/cpu.cfs_quota_us` 全部为 `-1`（无 CFS 配额节流）。
   - **真实触发条件**：VFCP 92% 边充边用（`9.48V / 1.52A`），机身 `soc_ntc = 40.4°C`、`battntc_raw = 40.7°C`、`soc_max = 50.4°C`，`SKIN = 37.4–37.7°C` 贴近 `38.0°C` 温控一档（`dumpsys thermalservice` 记录 22:38:10 刚发生状态切换）。
2. **`cpuset` 小核拥堵导致高 PSI CPU**：
   - `/dev/cpuset` 将 `background (89)` + `l-background (22)` + `system-background (16)` 共 **127 个后台进程**锁在 `cpu0-3`（已被限频 1.3–1.5 GHz），3 秒采样期间 `cpu0-3` 忙度达 **`50.3%–77.1%`**，而中大核仅 `24%–35%`；整机总忙度虽仅 `47.8%`，但 **`PSI CPU some = 67.83% (10s) / 69.69% (60s) / 72.91% (300s)`**，`load average = 22.16 / 27.31 / 26.37`。
   - 前台 QQ 正在渲染聊天动图（`RenderThread 48%` + 主线程 `23%` + 4 个 `GifRenderingExe`，合计 `89% CPU`），`dumpsys gfxinfo com.tencent.mobileqq` 记录 `Number High input latency: 109614`；后台小红书在首轮 `top` 中飙到 `78% CPU`。
3. **文件缓存见底引发剧烈 Swap / Refault 抖动（3 秒 `/proc/vmstat` 实时速率）**：
   - `pgfault = 19,626/s`、**`pgmajfault = 3,398/s`**、**`pswpin = 3,360 页/s`**（≈ `13.4 MB/s`）、`pswpout = 2,196 页/s`（≈ `8.8 MB/s`）
   - `pgscan_kswapd = 9,868 页/s`、`pgsteal_kswapd = 5,946 页/s`、**`pgsteal_direct = 117 页/s`**、**`allocstall_normal = 2 次/s`**、**`compact_stall = 2 次/s`**
   - **`workingset_refault_file = 1,764 页/s`**、`workingset_refault_anon = 767 页/s`、**`pgpgin = 25.9 MB/s`**
   - 同时 `dmesg` 每 200ms 持续打印 `devfreq 16810000.ufshci: dvfs failed with (-22) error`。因已有 `3.53 GiB` zram 冷页 + `362 MiB` swapfile 落在 UFS，缺页命中磁盘时直接造成 UI 掉帧卡顿。

### 11.4 不可回收 Slab（`1.29 GiB`）四阶段完整溯源过程

#### 阶段 1｜发现异常 Slab 与同次开机增长

`/proc/slabinfo` 中，`kmalloc-192` 与 `kmalloc-64` 是两条体量较大的通用不可回收缓存。`aliases = 0`，`reclaim_account = 0`。

同一次开机内，Day 6 至 Day 16 的 `SUnreclaim` 增加约 `802 MiB`，区间均值约 `80 MiB/天`。

| 时间点 | 数据来源 | `kmalloc-192` 活跃对象数 | `kmalloc-64` 活跃对象数 | `SUnreclaim` 总计 |
|---|---|---:|---:|---:|
| `11-15 12:33`，早于本轮开机 | [快照时间](../root/device-dump/pd2545-B-17.1.13.20/runtime/INVENTORY.md#L1)与 [`runtime-slabinfo.txt`](../root/device-dump/pd2545-B-17.1.13.20/runtime/runtime-slabinfo.txt#L341-L342) | `807,098` | `895,753` | — |
| Day 6 (`11-21 21:08`) | [`logs/memory.txt`](logs/memory.txt#L29) | — | — | `1,263 MiB` |
| Day 16 (`12-01 22:39`) | [`logs/slab-leak-20261201.txt`](logs/slab-leak-20261201.txt) | `5,545,809` | `4,506,932` | `2,065 MiB` |
| `12-02 09:29` | §11.7 现场复查 | `5,724,516` | `4,621,811` | `2,099 MiB` |

Day 16 当晚的分钟级采样也记录到两个缓存增长。日均值采用同次开机的长区间数据，11-15 中午的快照留作前一次开机的参考。

#### 阶段 2｜系统性排除常见嫌疑与临时 Root 路径（全部实测否决）

常规分配追踪手段在量产 GKI 内核上被关（无 `/proc/allocinfo`，且 `/sys/kernel/slab/kmalloc-192/store_user = 0`、`alloc_calls` 不可用），因此先做逐项排除：

1. **排除 Binder 泄漏**：`/dev/binderfs/binder_logs/stats` 累计事务虽达 13.8 亿，但活跃对象仅 `proc 251 / thread 5,341 / node 15,548 / ref 22,756 / death 8,596`，远非百万级。
2. **排除 Rift 式 ftrace 缓冲未复位 / `x300s` 寄生池**（对照 [originos/root/README.md](../root/README.md#L223-L248)）：`/sys/kernel/tracing/tracing_on = 0`、`buffer_size_kb = 7`、`buffer_total_size_kb = 56`（`instances/bootreceiver = 56 KB`、`instances/mmstat = 152 KB`）；`ps -A` 无 `t61269-hold` 或孤儿 worker。
3. **排除 Dying cgroup / FD / Socket / Inotify / Epoll / Netfilter**：`memory cgroup = 1,216`、`file-nr = 60,149`、`sockets = 1,930`、`nf_conntrack = 3,886`、`eventpoll_epi = 4,862`、`inotify_inode_mark = 2,958`，均正常。
4. **控制变量实验排除 `fork` / `execve` / `su` / KernelSU 钩子泄漏**（22:57 实测）：

| 控制组（纯只读） | `procs` 增量 | `kmalloc-192` 净增量 | `kmalloc-64` 净增量 | 结论 |
|---|---:|---:|---:|---|
| 1. 静置 3 秒（背景噪声） | `+87` | `+36` | `+283` | 背景噪声基线 |
| 2. 50× `exec /system/bin/true`（UID 2000） | `+73` | **`-11`** | `+208` | 普通 `execve` 不漏 |
| 3. 50× `exec /system/bin/true`（`su` root） | `+63` | **`-9`** | `+51` | `su` / root `execve` 不漏 |
| 4. 50× 纯 subshell `fork`（root） | `+58` | **`0`** | `+153` | `fork` 不漏 |
| 5. 50× `[ -e /system/bin/su ]`（stat hook） | `+9` | **`0`** | `+19` | KSU `sucompat` 探测不漏 |
| 6. 50× `ls /proc/1/fd`（root） | `+66` | **`+1`** | `-371` | `procfs` 遍历不漏 |

#### 阶段 3｜突破口：定位随机化 `debugfs` 并读取 KFENCE 活体调用栈

通过 `mount | grep debugfs` 发现 vivo 将 `debugfs` 挂载在随机路径 **`/dev/mddgiobq/nyfsykks`**，且量产内核默认启用了低开销随机采样调试器 **KFENCE**（`/dev/mddgiobq/nyfsykks/kfence/stats`：`enabled=1`, `currently allocated=62`, `total allocations=1,187,414`, `total frees=1,187,352`）。

> **为什么 KFENCE 能一锤定音**：KFENCE 按随机周期抽样拦截全机 `kmalloc`/slab 分配，并为每个尚未被释放的采样对象完整保存**分配时间戳 + 完整内核函数调用栈**。如果内核存在持续数百万次的永久泄漏，泄漏对象会随着时间推移占据极大比例的 KFENCE 活跃槽位。

直接只读拉取 `/dev/mddgiobq/nyfsykks/kfence/objects`（全量 62 个未释放对象，完整摘要见 [`logs/slab-leak-20261201.txt`](logs/slab-leak-20261201.txt)），**真凶当场现形**：

| 命中槽位数（共 62 活槽） | Slab 缓存 | 分配调用栈 | 所属模块与性质 |
|---:|---|---|---|
| **26 槽** | `kmalloc-192` (`size=192`) | `__devres_alloc_node+0x6c/0x130` ← **`devm_regulator_get_optional+0x3c/0xa0`** ← **`pmic_adc_read_raw+0x204/0x704 [mtk_spmi_pmic_adc]`** ← `iio_read_channel_processed_scale` / `iio_read_channel_raw` | **🚨 主凶（原厂驱动 Bug）** |
| **2 槽** | `kmalloc-192` (`size=136`) | `create_regulator+0xb0/0x2b8` ← `_regulator_get_common` ← `_regulator_get` ← **`devm_regulator_get_optional+0x54/0xa0`** ← **`pmic_adc_read_raw+0x204/0x704 [mtk_spmi_pmic_adc]`** | **🚨 主凶（同源连带泄漏）** |
| **1 槽** | `kmalloc-64` (`size=29`) | `kstrdup+0x54/0xd0` ← `create_regulator+0x74/0x2b8` ← `_regulator_get_common` ← **`devm_regulator_get_optional+0x54/0xa0`** ← **`pmic_adc_read_raw+0x204/0x704 [mtk_spmi_pmic_adc]`** | **🚨 主凶（同源连带泄漏）** |
| **6 槽** | `kmalloc-64` (`size=64`) | `rsc_reset_max_cpufreq+0x38` (2×) / `rsc_intra_hrtimer_handler+0x760` (1×) / `rsc_inter_hrtimer_handler+0xa4` (1×) / `rsc_create_frame_info_locked+0x2bc` (1×) / `storm_kp_pre+0x198` (1×) **`[vivo_rsc]`** | **🚨 帮凶（vivo 调度/FAS 驱动慢漏）** |
| **1 槽** | `kmalloc-256` (`size=200`) | `policydb_read+0x1a0c` ← `ksu_dup_sepolicy+0xb4 [kernelsu]` ← `apply_kernelsu_rules+0x54 [kernelsu]` ← `do_one_initcall` | **✅ 正常（KSU 初始化一次性策略）** |
| 其余 26 槽 | 各类正常缓存 | 进程 VMA / 内核线程栈 / zram / ext4 / f2fs / netlink 等正常长驻对象（各 1 槽） | 正常基线 |

#### 阶段 4｜根因代码级机理与清白实证

1. **主凶机理（`mtk_spmi_pmic_adc.ko`，`coresize=36864`，`taint=O`，`platform:mtk-spmi-pmic-adc`，位于 `vendor_boot` ramdisk）**：
   - 在 Linux 内核驱动模型中，`devm_*`（Device-Managed Resource）专为 `probe()` 阶段设计：调用 `devm_regulator_get_optional(dev, ...)` 会通过 `__devres_alloc_node()` 在 `kmalloc-192` 分配节点并挂入该设备的 `dev->devres_head` 链表；**设计上永不随函数返回而释放，直到设备 `unbind` / 驱动卸载或关机重启才由 `devres_release_all()` 统一回收**。
   - 联发科/vivo 在每次读取 PMIC ADC 通道的热路径函数 **`pmic_adc_read_raw+0x204/0x704`** 中错误调用了 `devm_regulator_get_optional()`（应改为在 `probe()` 时只获取一次并缓存，或改用配对的 `regulator_get_optional()` + `regulator_put()`）。
   - 该接口被多条高频温控/充电内核线程持续轮询：
     - `tshell_works [vivo_tshell]`（壳温）
     - `board_ntc_get_temp [board_temp]` ← `thermal_zone_get_temp` ← `tshell_works`（主板 NTC）
     - `battery_lib_get_tboard / battery_lib_get_parallel_tboard [vfcs_battery]` ← `vfcs_vpsy` / `vfcs_cms_main_work [vfcs_cms_core]`（电池与快充板温）
   - **每次轮询至少永久漏出 `1× kmalloc-192`（`devres`）；成功拿到 regulator 时还会经 `create_regulator()` 再漏出 `1× kmalloc-192`（`struct regulator`, 136B）与 `1× kmalloc-64`（`kstrdup`, 29B）**。
   - KFENCE 时间戳显示最早命中对象分配于开机后 **`193.09 s`**（`kfence-#1`，已驻留 12 天 awake / 16 天 realtime 仍未释放），最新对象分配于采样前 **`737 s`**（`kfence-#17`），证实从开机第一分钟起持续全天候漏血。
2. **帮凶机理（`vivo_rsc.ko`，`coresize=1269760`，`refcnt=15`，`[permanent]`，`taint=O`）**：
   - 6 个 `kmalloc-64` 活槽全部落在 `vivo_rsc` 的 FAS 滑动帧监控、最大频重置、定时器及 kprobe 回调路径，其中 4 个（`kfence-#35/40/53/59/61`）已死挂 **7.7～10.8 天 awake** 未释放，是 `kmalloc-64` 涨至 `276.5 MB` 的另一大源头。
3. **临时 Root（`kernelsu.ko`）彻底洗清嫌疑**：
   - 全机 62 槽 KFENCE 中 `[kernelsu]` 仅占 1 槽，且调用栈明确为 `do_one_initcall → apply_kernelsu_rules → ksu_dup_sepolicy → policydb_read`（开机 203.8 s 注入模块时一次性拷贝 SELinux 策略），**无任何运行时持续泄漏**。
   - 没 Root 的原厂 X Fold6（同固件 `PD2545D_A_17.1.13.20.W10` / 内核 `6.12.58`）只要连续 16 天不重启，也会一模一样漏掉 `~1.3 GiB` 不可回收 Slab。

### 11.5 回收手段评估、红线禁区与长续航预期

| 手段 | 对这 `1.29 GiB` 内核泄漏是否有效 | 风险与操作口径 |
|---|---|---|
| **软重启（`setprop ctl.restart zygote` / `ksud soft-reboot`）** | ❌ **0 回收** | 软重启只重启 Android 用户态，内核与 `mtk_spmi_pmic_adc` / `vivo_rsc` 均不重载，`devres_head` 上的 555 万对象原封不动；反而平白增加框架/无障碍波动风险（见 [临时root下的LSP软件调研.md](../root/临时root下的LSP软件调研.md)）。**禁止为了清 Slab 去软重启。** |
| **`echo 3 > /proc/sys/vm/drop_caches`** | ❌ **无效** | 只清可回收文件页与 `SReclaimable`（仅 `259 MiB`），动不了 `SUnreclaim`。 |
| **运行时 `unbind` 解绑 `platform:mtk-spmi-pmic-adc`** | ❌ **绝对禁止！** | ① `vfcs_battery` / `vivo_tshell` / `board_temp` 每秒高频调用其 IIO 通道，热解绑极易直接空指针/UAF Kernel Panic；② `devres_release_all()` 需在关中断自旋锁（`spin_lock_irqsave(&dev->devres_lock)`）下遍历释放 555 万节点，会瞬间卡死核心触发 MTK 硬件看门狗（`wdtk` / `hang_detect`）硬重启 → **直接丢临时 Root**；③ `vivo_rsc` 为 `[permanent]` 不可卸载。 |
| **清理高显存后台 App + 解除快充温控** | ⚠️ 不清内核 Slab，但**立刻恢复流畅** | 拔掉快充解除 `powerhal_cpu_ctrl` 50% 锁频，手动划掉/停掉 PiliBro（`546M` 显存）、ExteraLess（`237M` 显存 + `1.56G` Swap）、小红书（后台 CPU 飙升），可零风险收回 `~1.5 GiB` 用户态物理与显存空间。 |
| **整机硬重启 + `kiroot` 重注入** | ✅ **唯一彻底清零方式** | 硬重启会丢内存态 `kernelsu.ko`，需提前备好 `kiroot` 重跑注入（**切勿为此升 OTA**，换内核即失 `6.12.58` 临时 Root 通道）。 |

**长续航 Slab 泄漏衰减参考（按 `~80 MiB/天` 估算）**：
- 开机 15 天：`~1.2 GiB`（15G 实余 `~13.8G`，日常无压力）
- 开机 30 天：`~2.4 GiB`（15G 实余 `~12.6G`，开始轻微压缩缓存裕量）
- 开机 45 天：`~3.6 GiB`（15G 实余 `~11.4G`，建议择机做一次计划内重启 + 重注入清零）

### 11.6 纯只读复现命令（设备零落盘）

```sh
# 1. 看 kmalloc-192 / kmalloc-64 当前规模与 SUnreclaim
adb shell "su -c 'grep -E \"^(Slab|SReclaimable|SUnreclaim):\" /proc/meminfo; grep -E \"^kmalloc-(192|64) \" /proc/slabinfo'"

# 2. 自动找随机化 debugfs 挂载点并读 KFENCE 活体对象统计与调用栈（100% 只读）
adb shell "su -c 'DBG=\$(awk \"\\\$3==\\\"debugfs\\\" {print \\\$2; exit}\" /proc/mounts); echo DBG=\$DBG; cat \"\$DBG/kfence/stats\"; cat \"\$DBG/kfence/objects\"'" > cache/kfence-live.txt

# 3. 查 CPU 锁频真正主导方（区分 powerhal_cpu_ctrl vs Scene vs 温控）与实时 PSI
adb shell "su -c 'cat /proc/mtk_freq_qos/max_dominant; cat /proc/pressure/cpu /proc/pressure/memory'"
```

### 11.7 2026-12-02 同次开机复查

09:28–09:33 对同一固件做了无线 ADB 只读采样。内核开机时间仍是 11 月 15 日 21:30。3 次 `MemAvailable` 为 `2.35–2.74 GiB`，`SUnreclaim` 为 `2,098.6–2,099.9 MiB`，比前晚增加约 `33–34 MiB`。

09:29 的 zram 逻辑容量仍为 `24 GiB`，压缩池占 `3.38 GiB` 物理内存。写回后端用了 `0.86 GiB` 空间，存放约 `1.82 GiB` 原始冷页。09:29:27–09:30:38 的 `/proc/vmstat` 差值按 `4 KiB` 页换算，平均换入 `19.5 MiB/s`、换出 `16.2 MiB/s`，主缺页约 `4,584 次/s`。这组数值反映采样时段，与上午 X、QQ 子进程退出的时间不同。
