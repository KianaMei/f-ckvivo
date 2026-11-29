package dev.ganvivo.powerinsight.boost

import dev.ganvivo.powerinsight.data.RootShell
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 零设备临时文件、SIGKILL-proof 的常驻 Root 充电看门狗进程封装。
 *
 * 核心安全机制（失能即还原 / Dead-Man's Switch）：
 * 1. 通过单个 `su -c <script>` 启动，不向手机磁盘写任何临时脚本。
 * 2. stdin 专门用于每秒接收 Kotlin 发来的 TICK 心跳；脚本使用 `while read -r -t 4 cmd args`。
 * 3. 若 App 崩溃、ANR 超过 4 秒、被 LMK/用户强杀（SIGKILL），内核立刻关闭管道 fd，
 *    Root 子进程读到 EOF/超时后会无条件执行 `restore_all` 将全部 3 个覆盖节点写 0
 *    并把 MT6379 硬件 ICC/AICR 寄存器恢复到原厂 votable 有效值，随后自动退出。
 * 4. 所有温度/电量/电流硬天花板在 Root 脚本内部再次独立强制钳位（防上层误参）。
 */
class ChargeBoostWatchdog(
    private val onStateLine: (Map<String, String>) -> Unit,
    private val onStopped: (String?) -> Unit
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var process: Process? = null
    @Volatile
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private val writeLock = Any()

    fun isAlive(): Boolean {
        val p = process ?: return false
        return running.get() && p.isAlive
    }

    fun start(): Boolean {
        if (isAlive()) return true
        stop(waitRestore = true)
        return try {
            val proc = ProcessBuilder("su", "-c", BOOTSTRAP_CMD)
                .redirectErrorStream(false)
                .start()
            val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))
            writer.write(WATCHDOG_SCRIPT)
            writer.write("\n__WD_END__\n")
            writer.flush()
            process = proc
            stdinWriter = writer
            running.set(true)

            val lastErr = StringBuilder()
            stderrThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            if (lastErr.length < 512) {
                                if (lastErr.isNotEmpty()) lastErr.append('\n')
                                lastErr.append(line)
                            }
                        }
                    }
                }
            }, "ChargeBoostWatchdog-err").apply { isDaemon = true; start() }

            readerThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            if (line.startsWith("STATE ")) {
                                onStateLine(parseKvLine(line.removePrefix("STATE ")))
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    running.set(false)
                    val errText = lastErr.toString().trim().ifBlank { null }
                    onStopped(errText)
                }
            }, "ChargeBoostWatchdog-out").apply { isDaemon = true; start() }

            true
        } catch (e: Exception) {
            running.set(false)
            onStopped(e.message ?: "无法拉起 Root 看门狗进程")
            false
        }
    }

    fun sendTick(config: BoostConfig, screenOn: Boolean, sessionRemainingSec: Int): Boolean {
        val safe = config.sanitize()
        val scr = if (screenOn) 1 else 0
        val en9v = if (safe.enable9vBuckUnlock) 1 else 0
        val rem = sessionRemainingSec.coerceAtLeast(0)
        val cmd = "TICK ${safe.mode.wireId} ${safe.maxBatTempT10} ${safe.maxBoardTempT10} " +
            "${safe.maxChargerTempT10} ${safe.maxUsbTempT10} ${safe.maxSocPct} " +
            "${safe.fchgTargetMa} $en9v ${safe.buck9vAicrMa} ${safe.buck9vIccMa} $scr $rem"
        return sendRaw(cmd)
    }

    fun sendRestore(): Boolean = sendRaw("RESTORE")

    /**
     * 息屏/拔线/关机广播触发的毫秒级即时撤回（不清空高温冷却迟滞与弱头压降锁定，防止锁屏再解锁绕过保护）。
     */
    fun sendHold(): Boolean = sendRaw("HOLD")

    fun stop(waitRestore: Boolean = true) {
        running.set(false)
        val proc = process
        val writer = stdinWriter
        process = null
        stdinWriter = null

        synchronized(writeLock) {
            if (writer != null) {
                runCatching {
                    writer.write("STOP\n")
                    writer.flush()
                }
                runCatching { writer.close() }
            }
        }
        if (proc != null) {
            if (waitRestore) {
                runCatching {
                    if (!proc.waitFor(2500, TimeUnit.MILLISECONDS)) {
                        proc.destroy()
                        if (!proc.waitFor(1000, TimeUnit.MILLISECONDS)) {
                            proc.destroyForcibly()
                        }
                    }
                }
            } else {
                runCatching { proc.destroy() }
            }
        }
    }

    private fun sendRaw(line: String): Boolean {
        synchronized(writeLock) {
            val w = stdinWriter ?: return false
            val p = process ?: return false
            if (!p.isAlive) return false
            return try {
                w.write(line)
                w.write('\n'.code)
                w.flush()
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    companion object {
        private fun parseKvLine(body: String): Map<String, String> {
            val out = LinkedHashMap<String, String>(32)
            for (token in body.split('\t')) {
                val eq = token.indexOf('=')
                if (eq > 0) {
                    out[token.substring(0, eq)] = token.substring(eq + 1)
                }
            }
            return out
        }

        /**
         * 只读探测当前设备是否支持 vivo VFCS / MT6379 充电控温节点（零写入）。
         */
        suspend fun probeCapabilities(): BoostCapabilities {
            val res = RootShell.runScript(PROBE_SCRIPT, timeoutSec = 10L)
            if (!res.isSuccess && res.stdout.isBlank()) {
                return BoostCapabilities(checked = true, rootGranted = false)
            }
            val map = LinkedHashMap<String, String>()
            for (line in res.stdout.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq > 0) map[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
            }
            return BoostCapabilities(
                checked = true,
                rootGranted = map["uid0"] == "1",
                hasFchgNode = map["has_fchg"] == "1",
                hasBoardTempNode = map["has_btemp"] == "1",
                hasBuckLockNode = map["has_buck"] == "1",
                hasRealApNtc = !map["ap_ntc"].isNullOrBlank(),
                hasDebugfsVotables = !map["dbgfs"].isNullOrBlank(),
                apNtcPath = map["ap_ntc"].orEmpty(),
                chgNtcPath = map["chg_ntc"].orEmpty(),
                debugfsPath = map["dbgfs"].orEmpty()
            )
        }

        /**
         * 独立一次性紧急恢复原厂（兜底：哪怕常驻进程异常死亡，也可直接拉起单次 su 全部归零并恢复寄存器）。
         */
        suspend fun emergencyRestoreOnce(): Boolean {
            val res = RootShell.runScript(EMERGENCY_RESTORE_SCRIPT, timeoutSec = 8L)
            return res.isSuccess
        }

        private val PROBE_SCRIPT = """
            uid0=0
            [ "${'$'}(id -u 2>/dev/null)" = "0" ] && uid0=1
            echo "uid0=${'$'}uid0"
            has_fchg=0; [ -w /sys/class/vfcs_class/fchg_fcc_ma ] && has_fchg=1
            has_btemp=0; [ -w /sys/class/cms_class/primary_board_temp ] && has_btemp=1
            has_buck=0; [ -w /sys/class/power_supply/primary_chg/lock_icc_and_aicr_en ] && has_buck=1
            echo "has_fchg=${'$'}has_fchg"
            echo "has_btemp=${'$'}has_btemp"
            echo "has_buck=${'$'}has_buck"
            dbgfs=""
            for d in /sys/kernel/debug ${'$'}(awk '${'$'}3=="debugfs"{print ${'$'}2}' /proc/mounts 2>/dev/null); do
              if [ -d "${'$'}d/pmic-votable" ] && [ -r "${'$'}d/pmic-votable/USER_IBAT/status" ]; then
                dbgfs="${'$'}d/pmic-votable"
                break
              fi
            done
            echo "dbgfs=${'$'}dbgfs"
            ap_ntc=""
            chg_ntc=""
            for z in /sys/class/thermal/thermal_zone*; do
              [ -r "${'$'}z/type" ] || continue
              t=${'$'}(cat "${'$'}z/type" 2>/dev/null)
              case "${'$'}t" in
                ap_ntc) [ -z "${'$'}ap_ntc" ] && ap_ntc="${'$'}z/temp" ;;
                charger_ntc) [ -z "${'$'}chg_ntc" ] && chg_ntc="${'$'}z/temp" ;;
              esac
            done
            echo "ap_ntc=${'$'}ap_ntc"
            echo "chg_ntc=${'$'}chg_ntc"
        """.trimIndent()

        private val EMERGENCY_RESTORE_SCRIPT = """
            DBGFS=""
            for d in /sys/kernel/debug ${'$'}(awk '${'$'}3=="debugfs"{print ${'$'}2}' /proc/mounts 2>/dev/null); do
              if [ -d "${'$'}d/pmic-votable" ]; then
                DBGFS="${'$'}d/pmic-votable"
                break
              fi
            done
            if [ -w /sys/class/vfcs_class/fchg_fcc_ma ]; then
              echo 0 > /sys/class/vfcs_class/fchg_fcc_ma 2>/dev/null
            fi
            if [ -w /sys/class/cms_class/primary_board_temp ]; then
              echo 0 > /sys/class/cms_class/primary_board_temp 2>/dev/null
            fi
            if [ -w /sys/class/power_supply/primary_chg/lock_icc_and_aicr_en ]; then
              cur_lock=${'$'}(head -n 1 /sys/class/power_supply/primary_chg/lock_icc_and_aicr_en 2>/dev/null)
              echo 0 > /sys/class/power_supply/primary_chg/lock_icc_and_aicr_en 2>/dev/null
              case "${'$'}cur_lock" in
                "en: 1"*)
                  stock_fcc=2000
                  stock_icl=1300
                  if [ -n "${'$'}DBGFS" ] && [ -r "${'$'}DBGFS/FCC/status" ]; then
                    v=${'$'}(awk '/effective=/{for(i=1;i<=NF;i++) if(${'$'}i ~ /^v=/){sub(/^v=/,"",${'$'}i); gsub(/[^0-9]/,"",${'$'}i); print ${'$'}i; exit}}' "${'$'}DBGFS/FCC/status" 2>/dev/null)
                    [ -n "${'$'}v" ] && [ "${'$'}v" -ge 0 ] 2>/dev/null && [ "${'$'}v" -le 3500 ] && stock_fcc="${'$'}v"
                  fi
                  if [ -n "${'$'}DBGFS" ] && [ -r "${'$'}DBGFS/USB_ICL/status" ]; then
                    v=${'$'}(awk '/effective=/{for(i=1;i<=NF;i++) if(${'$'}i ~ /^v=/){sub(/^v=/,"",${'$'}i); gsub(/[^0-9]/,"",${'$'}i); print ${'$'}i; exit}}' "${'$'}DBGFS/USB_ICL/status" 2>/dev/null)
                    [ -n "${'$'}v" ] && [ "${'$'}v" -ge 0 ] 2>/dev/null && [ "${'$'}v" -le 2000 ] && stock_icl="${'$'}v"
                  fi
                  [ -w /sys/class/power_supply/primary_chg/constant_charge_current ] && echo ${'$'}((stock_fcc * 1000)) > /sys/class/power_supply/primary_chg/constant_charge_current 2>/dev/null
                  [ -w /sys/class/power_supply/primary_chg/input_current_limit ] && echo ${'$'}((stock_icl * 1000)) > /sys/class/power_supply/primary_chg/input_current_limit 2>/dev/null
                  ;;
              esac
            fi
            echo "RESTORED_OK"
        """.trimIndent()

        /**
         * 115 字节极短引导命令：绕开任何 su 实现的 -c 参数长度上限，不向设备写任何临时文件，
         * 按行读取脚本到 __WD_END__ 后立即 eval，stdin 随后专用于每秒心跳与失能即还原管道。
         */
        private const val BOOTSTRAP_CMD =
            "s=\"\"; nl=\$(printf \"\\n.\"); nl=\${nl%.}; " +
                "while IFS= read -r l; do [ \"\$l\" = \"__WD_END__\" ] && break; s=\"\$s\$l\$nl\"; done; " +
                "eval \"\$s\""

        /**
         * 常驻 Root 安全看门狗脚本（严格 mksh/POSIX 兼容，无任何设备落盘）。
         */
        private val WATCHDOG_SCRIPT = """
            PATH=/system/bin:/vendor/bin:/data/adb/ksu/bin:${'$'}PATH

            FCHG_NODE=/sys/class/vfcs_class/fchg_fcc_ma
            FCHG_SM_NODE=/sys/class/vfcs_class/debug_main_sm
            BTEMP_NODE=/sys/class/cms_class/primary_board_temp
            BUCK_LOCK_NODE=/sys/class/power_supply/primary_chg/lock_icc_and_aicr_en
            BUCK_ICC_NODE=/sys/class/power_supply/primary_chg/constant_charge_current
            BUCK_ICL_NODE=/sys/class/power_supply/primary_chg/input_current_limit

            HAS_FCHG=0; [ -w "${'$'}FCHG_NODE" ] && HAS_FCHG=1
            HAS_BTEMP=0; [ -w "${'$'}BTEMP_NODE" ] && HAS_BTEMP=1
            HAS_BUCK=0; [ -w "${'$'}BUCK_LOCK_NODE" ] && HAS_BUCK=1

            DBGFS=""
            for d in /sys/kernel/debug ${'$'}(awk '${'$'}3=="debugfs"{print ${'$'}2}' /proc/mounts 2>/dev/null); do
              if [ -d "${'$'}d/pmic-votable" ] && [ -r "${'$'}d/pmic-votable/USER_IBAT/status" ]; then
                DBGFS="${'$'}d/pmic-votable"
                break
              fi
            done

            CR=${'$'}(printf '\r')
            AP_NTC=""
            CHG_NTC=""
            for z in /sys/class/thermal/thermal_zone*; do
              [ -r "${'$'}z/type" ] || continue
              t=""
              IFS= read -r t < "${'$'}z/type" 2>/dev/null
              t="${'$'}{t%${'$'}CR}"
              case "${'$'}t" in
                ap_ntc) [ -z "${'$'}AP_NTC" ] && AP_NTC="${'$'}z/temp" ;;
                charger_ntc) [ -z "${'$'}CHG_NTC" ] && CHG_NTC="${'$'}z/temp" ;;
              esac
            done

            APPLIED_FCHG=0
            APPLIED_BTEMP=0
            APPLIED_BUCK=0
            APPLIED_BUCK_ICC=0
            APPLIED_BUCK_AICR=0
            BUCK_RAMP_STEP=0
            COOLDOWN=0
            DROOP_PENALTY=0
            DROOP_LOCKED=0

            # 零 fork 纯 Shell 整数读取（每轮心跳省去 ~40 次进程创建，极低 CPU 占用）
            read_int_var() {
              _riv_v=""
              if [ -r "${'$'}2" ] && IFS= read -r _riv_v < "${'$'}2" 2>/dev/null; then
                _riv_v="${'$'}{_riv_v#"${'$'}{_riv_v%%[! 	]*}"}"
                _riv_v="${'$'}{_riv_v%%[!0-9-]*}"
                case "${'$'}_riv_v" in
                  ""|-|?*[-]*|*[!0-9-]*) _riv_v="${'$'}3" ;;
                esac
              else
                _riv_v="${'$'}3"
              fi
              eval "${'$'}1=\${'$'}_riv_v"
            }

            clear_fchg() {
              if [ "${'$'}HAS_FCHG" = "1" ]; then
                _cf_cur=0
                [ "${'$'}APPLIED_FCHG" = "0" ] && read_int_var _cf_cur "${'$'}FCHG_NODE" 0
                if [ "${'$'}APPLIED_FCHG" != "0" ] || [ "${'$'}_cf_cur" != "0" ]; then
                  echo 0 > "${'$'}FCHG_NODE" 2>/dev/null
                fi
              fi
              APPLIED_FCHG=0
            }

            clear_btemp() {
              if [ "${'$'}HAS_BTEMP" = "1" ] && { [ "${'$'}APPLIED_BTEMP" != "0" ] || [ "${'$'}1" = "1" ]; }; then
                echo 0 > "${'$'}BTEMP_NODE" 2>/dev/null
              fi
              APPLIED_BTEMP=0
            }

            clear_buck() {
              if [ "${'$'}HAS_BUCK" = "1" ]; then
                need_restore=0
                if [ "${'$'}APPLIED_BUCK" != "0" ]; then
                  need_restore=1
                else
                  cur_lock=""
                  [ -r "${'$'}BUCK_LOCK_NODE" ] && IFS= read -r cur_lock < "${'$'}BUCK_LOCK_NODE" 2>/dev/null
                  case "${'$'}cur_lock" in "en: 1"*) need_restore=1 ;; esac
                fi
                if [ "${'$'}need_restore" = "1" ]; then
                  echo 0 > "${'$'}BUCK_LOCK_NODE" 2>/dev/null
                  sfcc=2000
                  sicl=1300
                  if [ -n "${'$'}DBGFS" ] && [ -r "${'$'}DBGFS/FCC/status" ]; then
                    v=${'$'}(awk '/effective=/{for(i=1;i<=NF;i++) if(${'$'}i ~ /^v=/){sub(/^v=/,"",${'$'}i); gsub(/[^0-9]/,"",${'$'}i); print ${'$'}i; exit}}' "${'$'}DBGFS/FCC/status" 2>/dev/null)
                    if [ -n "${'$'}v" ] && [ "${'$'}v" -ge 0 ] 2>/dev/null && [ "${'$'}v" -le 3500 ]; then
                      sfcc="${'$'}v"
                    fi
                  fi
                  if [ -n "${'$'}DBGFS" ] && [ -r "${'$'}DBGFS/USB_ICL/status" ]; then
                    v=${'$'}(awk '/effective=/{for(i=1;i<=NF;i++) if(${'$'}i ~ /^v=/){sub(/^v=/,"",${'$'}i); gsub(/[^0-9]/,"",${'$'}i); print ${'$'}i; exit}}' "${'$'}DBGFS/USB_ICL/status" 2>/dev/null)
                    if [ -n "${'$'}v" ] && [ "${'$'}v" -ge 0 ] 2>/dev/null && [ "${'$'}v" -le 2000 ]; then
                      sicl="${'$'}v"
                    fi
                  fi
                  [ -w "${'$'}BUCK_ICC_NODE" ] && echo ${'$'}((sfcc * 1000)) > "${'$'}BUCK_ICC_NODE" 2>/dev/null
                  [ -w "${'$'}BUCK_ICL_NODE" ] && echo ${'$'}((sicl * 1000)) > "${'$'}BUCK_ICL_NODE" 2>/dev/null
                fi
              fi
              APPLIED_BUCK=0
              APPLIED_BUCK_ICC=0
              APPLIED_BUCK_AICR=0
              BUCK_RAMP_STEP=0
            }

            restore_all() {
              clear_fchg
              clear_btemp "${'$'}1"
              clear_buck
            }

            RESTORED_EXIT=0
            on_exit_cleanup() {
              [ "${'$'}RESTORED_EXIT" = "1" ] && return
              RESTORED_EXIT=1
              restore_all 1
            }

            trap 'on_exit_cleanup' EXIT
            trap 'on_exit_cleanup; exit 0' INT TERM HUP PIPE

            # 确保启动瞬间强制归零，彻底清掉上次异常崩溃可能残留的任何覆盖状态
            restore_all 1

            # 单次 awk 合并解析全部 6 个 pmic-votable 状态文件（每轮仅 1 次 fork）
            parse_votables() {
              V_NORMAL=-1
              V_INTELL=-1
              V_SAFE_IBAT=-1
              V_SAFE_DCHG=14100
              V_SAFE_FCC=3500
              V_SAFE_ICL=2000
              V_EFF_DCHG=-1
              V_EFF_FCC=-1
              V_EFF_ICL=-1
              V_DCHG_DIS=1
              V_CHG_DIS=0
              V_KEEP_SOC_TRIP=0
              V_HV_IBUS_ACT=0
              V_LIMIT_VOTER=""

              [ -z "${'$'}DBGFS" ] && return
              vfiles=""
              for vf in USER_IBAT DCHG_FCC DCHG_DISABLE CHG_DISABLE FCC USB_ICL; do
                [ -r "${'$'}DBGFS/${'$'}vf/status" ] && vfiles="${'$'}vfiles ${'$'}DBGFS/${'$'}vf/status"
              done
              [ -z "${'$'}vfiles" ] && return

              eval "${'$'}(awk '
                BEGIN {
                  norm=-1; intel=-1; sibat=999999; keep=0; eff="";
                  sdchg=14100; edchg=-1; sfcc=3500; efcc=-1; sicl=2000; eicl=-1;
                  ddis=1; cdis=0; hv=0;
                }
                {
                  n=split(FILENAME, p, "/");
                  vt=(n>=2 ? p[n-1] : "");
                }
                /effective=/ {
                  ev=-1; en="";
                  for(i=1;i<=NF;i++) {
                    if(${'$'}i ~ /^v=/) { x=${'$'}i; sub(/^v=/,"",x); ev=x+0; }
                    if(${'$'}i ~ /^effective=/) { x=${'$'}i; sub(/^effective=/,"",x); gsub(/[^A-Za-z0-9_-]/,"",x); en=x; }
                  }
                  if (vt=="USER_IBAT") { if (en != "") eff=en; }
                  else if (vt=="DCHG_FCC") { edchg=ev; }
                  else if (vt=="DCHG_DISABLE") { ddis=ev; }
                  else if (vt=="CHG_DISABLE") { cdis=ev; }
                  else if (vt=="FCC") { efcc=ev; }
                  else if (vt=="USB_ICL") { eicl=ev; }
                  next;
                }
                /en=1/ {
                  name=${'$'}2; sub(/:${'$'}/,"",name);
                  val=-1;
                  for(i=1;i<=NF;i++) if(${'$'}i ~ /^v=/) { x=${'$'}i; sub(/^v=/,"",x); val=x+0; }
                  if (vt=="USER_IBAT") {
                    if (name == "NORMAL_CHG_EVENT") norm=val;
                    if (name == "INTELL_CHG_EVENT") intel=val;
                    if (name == "KEEP_CHG_SOC_EVENT" && val == 0) keep=1;
                    if (name != "INTELL_CHG_EVENT" && val >= 0 && val < sibat) sibat=val;
                  } else if (vt=="DCHG_FCC") {
                    if (name != "USER_FCC_EVENT" && name != "VFCS_CLASS_EVENT" && val >= 0 && val < sdchg) sdchg=val;
                  } else if (vt=="FCC") {
                    if (name != "USER_SET_INBAT_VOTER" && name != "MAX_100W_EVENT_FOR_BUCK" && val >= 0 && val < sfcc) sfcc=val;
                  } else if (vt=="USB_ICL") {
                    if (name == "HV_IBUS_LIMIT_VOTER") { hv=1; next; }
                    if (name != "USER_SET_INPUT_VOTER" && name != "MAX_100W_EVENT_FOR_BUCK" && name != "RERUN_VOTER" && name != "DEFAULT_VOTER" && val >= 0 && val < sicl) sicl=val;
                  }
                }
                END {
                  if (sibat == 999999) sibat=-1;
                  if (eff == "") eff="NONE";
                  printf "V_NORMAL=%d V_INTELL=%d V_SAFE_IBAT=%d V_KEEP_SOC_TRIP=%d V_LIMIT_VOTER=%s V_SAFE_DCHG=%d V_EFF_DCHG=%d V_DCHG_DIS=%d V_CHG_DIS=%d V_SAFE_FCC=%d V_EFF_FCC=%d V_SAFE_ICL=%d V_EFF_ICL=%d V_HV_IBUS_ACT=%d\n", norm, intel, sibat, keep, eff, sdchg, edchg, ddis, cdis, sfcc, efcc, sicl, eicl, hv;
                }
              ' ${'$'}vfiles 2>/dev/null)"
            }

            read_telemetry() {
              BAT_STATUS=""
              [ -r /sys/class/power_supply/battery/status ] && IFS= read -r BAT_STATUS < /sys/class/power_supply/battery/status 2>/dev/null
              BAT_STATUS="${'$'}{BAT_STATUS%${'$'}CR}"
              IS_CHG=0
              [ "${'$'}BAT_STATUS" = "Charging" ] && IS_CHG=1
              read_int_var SOC /sys/class/power_supply/battery/capacity -1
              read_int_var TBAT /sys/class/power_supply/battery/temp -999
              read_int_var VBUS /sys/class/cms_class/chg_voltage 0
              read_int_var IBUS /sys/class/cms_class/ibus 0
              read_int_var ADPT_W /sys/class/cms_class/adapter_power 0
              read_int_var VBAT_RAW /sys/class/power_supply/battery/voltage_now 0
              read_int_var IBAT_RAW /sys/class/power_supply/battery/current_now 0
              if [ "${'$'}VBAT_RAW" -gt 100000 ]; then
                VBAT=${'$'}((VBAT_RAW / 1000))
                IBAT_RAW_MA=${'$'}((IBAT_RAW / 1000))
              else
                VBAT="${'$'}VBAT_RAW"
                if [ "${'$'}IBAT_RAW" -gt 20000 ] || [ "${'$'}IBAT_RAW" -lt -20000 ]; then
                  IBAT_RAW_MA=${'$'}((IBAT_RAW / 1000))
                else
                  IBAT_RAW_MA="${'$'}IBAT_RAW"
                fi
              fi
              # vivo VFCS 电池节点约定：负值为净充入电芯，正值为净放电（含插电时整机重负载净掉电）
              IBAT=${'$'}((0 - IBAT_RAW_MA))

              read_int_var USB_ON /sys/class/power_supply/usb/online 0
              read_int_var WLS_ON /sys/class/power_supply/wls/online 0
              read_int_var WLS2_ON /sys/class/power_supply/wireless/online 0
              [ "${'$'}WLS2_ON" = "1" ] && WLS_ON=1

              REAL_BOARD=-999
              if [ -n "${'$'}AP_NTC" ]; then
                read_int_var mc "${'$'}AP_NTC" -99900
                if [ "${'$'}mc" -gt -40000 ] && [ "${'$'}mc" -lt 120000 ]; then
                  REAL_BOARD=${'$'}((mc / 100))
                fi
              fi

              read_int_var REP_BOARD "${'$'}BTEMP_NODE" -999
              # 仅在未修改 primary_board_temp 且独立 ap_ntc 缺失时，才允许以 REP_BOARD 作为温度参考
              EFF_BOARD="${'$'}REAL_BOARD"
              if [ "${'$'}EFF_BOARD" -le -900 ] && [ "${'$'}APPLIED_BTEMP" = "0" ] && [ "${'$'}REP_BOARD" -gt -400 ] && [ "${'$'}REP_BOARD" -lt 1200 ]; then
                EFF_BOARD="${'$'}REP_BOARD"
              fi

              CHG_TEMP=-999
              if [ -n "${'$'}CHG_NTC" ]; then
                read_int_var mc "${'$'}CHG_NTC" -99900
                if [ "${'$'}mc" -gt -40000 ] && [ "${'$'}mc" -lt 130000 ]; then
                  CHG_TEMP=${'$'}((mc / 100))
                fi
              fi

              read_int_var USB_TEMP /sys/class/cms_class/usb_conn_temp -999
              if [ "${'$'}USB_TEMP" -gt 1000 ]; then USB_TEMP=${'$'}((USB_TEMP / 100)); fi

              parse_votables
              # 用 vfcs-core 真实主状态机判定电荷泵直充是否激活，避免把普通 5V/9V 降压充（DCHG_DISABLE=0, main_sm=INIT/CHG）误判为闪充
              MAIN_SM=""
              [ -r "${'$'}FCHG_SM_NODE" ] && IFS= read -r MAIN_SM < "${'$'}FCHG_SM_NODE" 2>/dev/null
              MAIN_SM="${'$'}{MAIN_SM%${'$'}CR}"
              IS_FCHG=0
              if [ "${'$'}IS_CHG" = "1" ]; then
                case "${'$'}MAIN_SM" in
                  *VFCP*|*UFCS*|*PPS*|*WLS_FCHG*|*" PD"*|*" QC"*)
                    IS_FCHG=1
                    ;;
                  "")
                    if [ "${'$'}V_DCHG_DIS" = "0" ] && [ "${'$'}VBUS" -ge 7000 ] && { [ "${'$'}IBAT" -ge 3600 ] || [ "${'$'}IBUS" -ge 2200 ]; }; then
                      IS_FCHG=1
                    fi
                    ;;
                esac
              fi
            }

            emit_state() {
              act="${'$'}1"
              detail="${'$'}2"
              reason="${'$'}3"
              printf "STATE act=%s\tdetail=%s\treason=%s\tchg=%s\tfchg=%s\twls=%s\tsoc=%s\tvbus=%s\tibus=%s\tibat=%s\tvbat=%s\ttbat=%s\trboard=%s\trepboard=%s\tchgt=%s\tusbt=%s\tnorm=%s\tintel=%s\tsibat=%s\tsdchg=%s\tedchg=%s\tefcc=%s\teicl=%s\tvoter=%s\tcool=%s\tdroop=%s\tafchg=%s\tabtemp=%s\tabuck=%s\n" \
                "${'$'}act" "${'$'}detail" "${'$'}reason" "${'$'}IS_CHG" "${'$'}IS_FCHG" "${'$'}WLS_ON" "${'$'}SOC" "${'$'}VBUS" "${'$'}IBUS" "${'$'}IBAT" "${'$'}VBAT" "${'$'}TBAT" "${'$'}EFF_BOARD" "${'$'}REP_BOARD" "${'$'}CHG_TEMP" "${'$'}USB_TEMP" "${'$'}V_NORMAL" "${'$'}V_INTELL" "${'$'}V_SAFE_IBAT" "${'$'}V_SAFE_DCHG" "${'$'}V_EFF_DCHG" "${'$'}V_EFF_FCC" "${'$'}V_EFF_ICL" "${'$'}V_LIMIT_VOTER" "${'$'}COOLDOWN" "${'$'}DROOP_LOCKED" "${'$'}APPLIED_FCHG" "${'$'}APPLIED_BTEMP" "${'$'}APPLIED_BUCK"
            }

            handle_tick() {
              mode="${'$'}1"
              max_bat="${'$'}2"
              max_board="${'$'}3"
              max_chg="${'$'}4"
              max_usb="${'$'}5"
              max_soc="${'$'}6"
              fchg_tgt="${'$'}7"
              en_9v="${'$'}8"
              buck_aicr="${'$'}9"
              buck_icc="${'$'}{10}"
              scr_on="${'$'}{11}"
              rem_sec="${'$'}{12}"

              # 二次独立不可突破硬天花板钳位（防止任何上层误参）
              [ "${'$'}max_bat" -gt 420 ] && max_bat=420
              [ "${'$'}max_bat" -lt 370 ] && max_bat=370
              [ "${'$'}max_board" -gt 450 ] && max_board=450
              [ "${'$'}max_board" -lt 390 ] && max_board=390
              [ "${'$'}max_chg" -gt 560 ] && max_chg=560
              [ "${'$'}max_chg" -lt 460 ] && max_chg=460
              [ "${'$'}max_usb" -gt 480 ] && max_usb=480
              [ "${'$'}max_usb" -lt 400 ] && max_usb=400
              [ "${'$'}max_soc" -gt 88 ] && max_soc=88
              [ "${'$'}max_soc" -lt 65 ] && max_soc=65
              [ "${'$'}fchg_tgt" -gt 7500 ] && fchg_tgt=7500
              [ "${'$'}fchg_tgt" -lt 3500 ] && fchg_tgt=3500
              [ "${'$'}buck_aicr" -gt 1900 ] && buck_aicr=1900
              [ "${'$'}buck_aicr" -lt 1400 ] && buck_aicr=1400
              [ "${'$'}buck_icc" -gt 3500 ] && buck_icc=3500
              [ "${'$'}buck_icc" -lt 2200 ] && buck_icc=2200

              read_telemetry

              # 拔线或非充电态时清空本轮压降锁定与冷却状态
              if [ "${'$'}IS_CHG" != "1" ]; then
                restore_all
                COOLDOWN=0
                DROOP_PENALTY=0
                DROOP_LOCKED=0
                emit_state "SAFE_HOLD_STOCK" "原厂待机" "未在充电"
                return
              fi

              if [ "${'$'}mode" = "STOCK" ]; then
                restore_all
                COOLDOWN=0
                emit_state "NONE" "原厂模式" "原厂策略运行中"
                return
              fi

              if [ "${'$'}rem_sec" -le 0 ]; then
                restore_all
                emit_state "SAFE_HOLD_STOCK" "超时自动还原" "已达单次超时上限"
                return
              fi

              if [ "${'$'}scr_on" != "1" ]; then
                restore_all
                emit_state "SAFE_HOLD_STOCK" "息屏自动还原" "灭屏走原厂快充更优"
                return
              fi

              if [ "${'$'}V_KEEP_SOC_TRIP" = "1" ] || [ "${'$'}V_CHG_DIS" = "1" ]; then
                restore_all
                emit_state "SAFE_HOLD_STOCK" "充电上限已达" "已触发停充保护"
                return
              fi

              if [ -n "${'$'}DBGFS" ] && [ "${'$'}V_SAFE_IBAT" -eq 0 ]; then
                restore_all
                emit_state "SAFE_HOLD_STOCK" "内核安全停充" "遵循原厂异常保护投票"
                return
              fi

              if [ "${'$'}SOC" -lt 0 ] || [ "${'$'}SOC" -ge "${'$'}max_soc" ]; then
                restore_all
                emit_state "SAFE_HOLD_STOCK" "高电量保护" "电量已达恒压保护阈值"
                return
              fi

              # 传感器缺失必须 fail-closed
              if [ "${'$'}TBAT" -lt 0 ] || [ "${'$'}TBAT" -gt 900 ]; then
                restore_all
                emit_state "SAFE_HOLD_STOCK" "温度异常保护" "电池温度读数异常"
                return
              fi

              # 四路硬温度熔断 + 2.0℃ 迟滞防抖恢复
              hot=0
              hot_why=""
              if [ "${'$'}TBAT" -ge "${'$'}max_bat" ]; then hot=1; hot_why="电池温度触顶"; fi
              if [ "${'$'}EFF_BOARD" -gt -900 ] && [ "${'$'}EFF_BOARD" -ge "${'$'}max_board" ]; then hot=1; hot_why="真实主板温度触顶"; fi
              if [ "${'$'}CHG_TEMP" -gt -900 ] && [ "${'$'}CHG_TEMP" -ge "${'$'}max_chg" ]; then hot=1; hot_why="充电IC温度触顶"; fi
              if [ "${'$'}USB_TEMP" -gt -900 ] && [ "${'$'}USB_TEMP" -ge "${'$'}max_usb" ]; then hot=1; hot_why="USB接口温度触顶"; fi

              if [ "${'$'}hot" = "1" ]; then
                COOLDOWN=1
                restore_all
                emit_state "COOLDOWN_STOCK" "已切还原厂降温" "${'$'}hot_why"
                return
              fi

              if [ "${'$'}COOLDOWN" = "1" ]; then
                cool_ok=1
                [ "${'$'}TBAT" -gt ${'$'}((max_bat - 20)) ] && cool_ok=0
                if [ "${'$'}EFF_BOARD" -gt -900 ] && [ "${'$'}EFF_BOARD" -gt ${'$'}((max_board - 20)) ]; then cool_ok=0; fi
                if [ "${'$'}CHG_TEMP" -gt -900 ] && [ "${'$'}CHG_TEMP" -gt ${'$'}((max_chg - 30)) ]; then cool_ok=0; fi
                if [ "${'$'}USB_TEMP" -gt -900 ] && [ "${'$'}USB_TEMP" -gt ${'$'}((max_usb - 20)) ]; then cool_ok=0; fi
                if [ "${'$'}cool_ok" = "0" ]; then
                  restore_all
                  emit_state "COOLDOWN_STOCK" "等待降温回落2℃" "高温冷却迟滞保护中"
                  return
                fi
                COOLDOWN=0
              fi

              # 根据真实独立传感器计算主板低温放行偏置（原厂 VDE 亮屏表 34.3℃ 即压至 4000mA；所有硬熔断仍由真实传感器独立把关）
              compute_btemp_target() {
                if [ "${'$'}REAL_BOARD" -lt 385 ] && [ "${'$'}TBAT" -lt 380 ]; then
                  TGT_BT=280
                elif [ "${'$'}REAL_BOARD" -lt 415 ] && [ "${'$'}TBAT" -lt 395 ]; then
                  TGT_BT=310
                else
                  TGT_BT=335
                fi
              }

              apply_btemp_bias_only() {
                if [ "${'$'}HAS_BTEMP" != "1" ] || [ "${'$'}REAL_BOARD" -le -900 ]; then
                  clear_btemp
                  return 1
                fi
                compute_btemp_target
                if [ "${'$'}REAL_BOARD" -le "${'$'}TGT_BT" ]; then
                  clear_btemp
                  return 2
                fi
                if [ "${'$'}APPLIED_BTEMP" != "${'$'}TGT_BT" ]; then
                  echo "${'$'}TGT_BT" > "${'$'}BTEMP_NODE" 2>/dev/null
                  APPLIED_BTEMP="${'$'}TGT_BT"
                fi
                return 0
              }

              # ═══════ 模式 1：CONSERVATIVE（主板温控低温放行偏置） ═══════
              apply_conservative_btemp() {
                clear_fchg
                clear_buck
                apply_btemp_bias_only
                bt_rc=${'$'}?
                if [ "${'$'}bt_rc" = "1" ]; then
                  emit_state "SAFE_HOLD_STOCK" "原厂待机" "缺少独立主板传感器"
                  return
                fi
                if [ "${'$'}bt_rc" = "2" ]; then
                  emit_state "SAFE_HOLD_STOCK" "低温原厂满档" "真实主板已低于偏置目标"
                  return
                fi
                bt_i=${'$'}((TGT_BT / 10))
                bt_f=${'$'}((TGT_BT % 10))
                if [ "${'$'}V_NORMAL" -gt 0 ] && [ "${'$'}V_INTELL" -gt 0 ] && [ "${'$'}V_NORMAL" -gt ${'$'}((V_INTELL + 500)) ]; then
                  emit_state "BOARD_TEMP_BIAS" "主板偏置${'$'}{bt_i}.${'$'}{bt_f}℃" "已解主板温控（亮屏表${'$'}{V_INTELL}mA，可切精准模式继续抬升）"
                else
                  emit_state "BOARD_TEMP_BIAS" "主板偏置${'$'}{bt_i}.${'$'}{bt_f}℃" "温和提速生效中（原厂电芯保护全保留）"
                fi
              }

              if [ "${'$'}mode" = "CONSERVATIVE" ]; then
                apply_conservative_btemp
                return
              fi

              # ═══════ 模式 2：PRECISE（电荷泵动态钳位 + 普通 9V 解锁 1.3A） ═══════
              if [ "${'$'}mode" = "PRECISE" ]; then
                # 必须可读 debugfs votable 且 NORMAL_CHG_EVENT 有效（fail-closed）
                if [ -z "${'$'}DBGFS" ] || [ "${'$'}V_NORMAL" -le 0 ] || [ "${'$'}V_SAFE_IBAT" -le 0 ]; then
                  apply_conservative_btemp
                  return
                fi

                # Path A: 电荷泵闪充激活（原装 80W / PPS / UFCS / 原装无线闪充）
                if [ "${'$'}IS_FCHG" = "1" ] && [ "${'$'}HAS_FCHG" = "1" ]; then
                  clear_buck
                  # 同步施加主板低温偏置，防止 VDE 在主板温升后将 INTELL_CHG_EVENT 压过低触发 EXIT_FCHG_CURR_MIN_EVENT 踢出闪充
                  apply_btemp_bias_only
                  btemp_active=${'$'}?

                  step_ma="${'$'}fchg_tgt"
                  if [ "${'$'}TBAT" -ge 395 ] || { [ "${'$'}EFF_BOARD" -gt -900 ] && [ "${'$'}EFF_BOARD" -ge 425 ]; }; then
                    [ "${'$'}step_ma" -gt 4200 ] && step_ma=4200
                  elif [ "${'$'}TBAT" -ge 380 ] || { [ "${'$'}EFF_BOARD" -gt -900 ] && [ "${'$'}EFF_BOARD" -ge 405 ]; }; then
                    [ "${'$'}step_ma" -gt 5200 ] && step_ma=5200
                  fi
                  final_ma="${'$'}step_ma"
                  [ "${'$'}V_SAFE_IBAT" -lt "${'$'}final_ma" ] && final_ma="${'$'}V_SAFE_IBAT"
                  [ "${'$'}V_SAFE_DCHG" -lt "${'$'}final_ma" ] && final_ma="${'$'}V_SAFE_DCHG"
                  [ "${'$'}final_ma" -gt 7500 ] && final_ma=7500

                  # 当目标高于原厂 INTELL_CHG_EVENT + 150mA 时，通过 fchg_fcc_ma 走内核 force_active_votable 直接覆写 DCHG_FCC
                  if [ "${'$'}final_ma" -ge 2500 ] && { [ "${'$'}V_INTELL" -le 0 ] || [ "${'$'}final_ma" -gt ${'$'}((V_INTELL + 150)) ]; }; then
                    if [ "${'$'}APPLIED_FCHG" != "${'$'}final_ma" ]; then
                      echo "${'$'}final_ma" > "${'$'}FCHG_NODE" 2>/dev/null
                      APPLIED_FCHG="${'$'}final_ma"
                    fi
                    if [ "${'$'}final_ma" -eq "${'$'}V_SAFE_IBAT" ] && [ "${'$'}V_SAFE_IBAT" -lt "${'$'}step_ma" ]; then
                      emit_state "FCHG_FCC_OVERRIDE" "闪充${'$'}{final_ma}mA(电芯顶)" "已顶满当前电芯安全阶梯上限"
                    else
                      emit_state "FCHG_FCC_OVERRIDE" "闪充覆写${'$'}{final_ma}mA" "精准提速生效中（DCHG_FCC+低温偏置）"
                    fi
                  else
                    clear_fchg
                    if [ "${'$'}btemp_active" = "0" ]; then
                      bt_i=${'$'}((TGT_BT / 10))
                      bt_f=${'$'}((TGT_BT % 10))
                      emit_state "BOARD_TEMP_BIAS" "已达电芯阶梯(${'$'}{V_SAFE_IBAT}mA)" "主板偏置${'$'}{bt_i}.${'$'}{bt_f}℃保稳，遵循电芯阶梯"
                    else
                      emit_state "SAFE_HOLD_STOCK" "已达电芯安全阶梯" "电芯当前上限${'$'}{V_SAFE_IBAT}mA（高压段保护）"
                    fi
                  fi
                  return
                fi

                # 先于 7.5V 范围门控检测已锁 9V 时的严重压降，防弱头跌压后解锁→回升→再锁死循环
                if [ "${'$'}APPLIED_BUCK" = "1" ] && [ "${'$'}VBUS" -lt 7800 ]; then
                  DROOP_LOCKED=1
                  clear_buck
                  emit_state "SAFE_HOLD_STOCK" "9V严重压降回退" "VBUS低于7.8V已锁定原厂"
                  return
                fi

                # Path B: 有线普通 9V 降压充（6重门控解锁 1.3A 硬顶）
                if [ "${'$'}en_9v" = "1" ] && [ "${'$'}HAS_BUCK" = "1" ] && [ "${'$'}IS_FCHG" = "0" ] && [ "${'$'}WLS_ON" = "0" ] && [ "${'$'}VBUS" -ge 7500 ] && [ "${'$'}VBUS" -le 11500 ]; then
                  clear_fchg
                  clear_btemp
                  if [ "${'$'}DROOP_LOCKED" = "1" ]; then
                    clear_buck
                    emit_state "SAFE_HOLD_STOCK" "9V压降已回退" "检测到充电头压降"
                    return
                  fi
                  # 已锁定时监测轻度 VBUS 压降（7.8V~8.2V 逐步降档）
                  if [ "${'$'}APPLIED_BUCK" = "1" ] && [ "${'$'}VBUS" -lt 8200 ]; then
                    DROOP_PENALTY=${'$'}((DROOP_PENALTY + 200))
                  fi

                  t_aicr=${'$'}((buck_aicr - DROOP_PENALTY))
                  # 若适配器上报额定功率(<18W)，额外按 9V 额定电流封顶
                  if [ "${'$'}ADPT_W" -ge 10 ] && [ "${'$'}ADPT_W" -lt 18 ]; then
                    adpt_cap=${'$'}((ADPT_W * 1000 / 9))
                    [ "${'$'}adpt_cap" -lt "${'$'}t_aicr" ] && t_aicr="${'$'}adpt_cap"
                  fi
                  # 软启动爬坡：首次接入从 1500mA → 1700mA → 目标值逐步爬升，配合压降监测防冲击弱头
                  if [ "${'$'}APPLIED_BUCK" = "0" ]; then
                    BUCK_RAMP_STEP=1
                  elif [ "${'$'}BUCK_RAMP_STEP" -lt 3 ]; then
                    BUCK_RAMP_STEP=${'$'}((BUCK_RAMP_STEP + 1))
                  fi
                  if [ "${'$'}BUCK_RAMP_STEP" = "1" ] && [ "${'$'}t_aicr" -gt 1500 ]; then t_aicr=1500; fi
                  if [ "${'$'}BUCK_RAMP_STEP" = "2" ] && [ "${'$'}t_aicr" -gt 1700 ]; then t_aicr=1700; fi

                  t_icc="${'$'}buck_icc"
                  # 降压 IC 温升阶梯保护
                  if [ "${'$'}TBAT" -ge 395 ] || { [ "${'$'}CHG_TEMP" -gt -900 ] && [ "${'$'}CHG_TEMP" -ge 480 ]; }; then
                    [ "${'$'}t_aicr" -gt 1500 ] && t_aicr=1500
                    [ "${'$'}t_icc" -gt 2600 ] && t_icc=2600
                  fi
                  [ "${'$'}V_SAFE_ICL" -lt "${'$'}t_aicr" ] && t_aicr="${'$'}V_SAFE_ICL"
                  [ "${'$'}t_aicr" -gt 1900 ] && t_aicr=1900
                  [ "${'$'}V_SAFE_IBAT" -lt "${'$'}t_icc" ] && t_icc="${'$'}V_SAFE_IBAT"
                  [ "${'$'}V_SAFE_FCC" -lt "${'$'}t_icc" ] && t_icc="${'$'}V_SAFE_FCC"
                  [ "${'$'}t_icc" -gt 3500 ] && t_icc=3500

                  if [ "${'$'}t_aicr" -ge 1400 ] && [ "${'$'}t_icc" -ge 2000 ]; then
                    if [ "${'$'}APPLIED_BUCK" != "1" ] || [ "${'$'}APPLIED_BUCK_ICC" != "${'$'}t_icc" ] || [ "${'$'}APPLIED_BUCK_AICR" != "${'$'}t_aicr" ]; then
                      echo "1 ${'$'}((t_icc * 1000)) ${'$'}((t_aicr * 1000))" > "${'$'}BUCK_LOCK_NODE" 2>/dev/null
                      APPLIED_BUCK=1
                      APPLIED_BUCK_ICC="${'$'}t_icc"
                      APPLIED_BUCK_AICR="${'$'}t_aicr"
                    fi
                    emit_state "BUCK_9V_LOCK" "9V锁${'$'}{t_aicr}mA/${'$'}{t_icc}mA" "普通9V解锁生效中"
                  else
                    clear_buck
                    emit_state "SAFE_HOLD_STOCK" "原厂限流更安全" "按原厂阶梯运行"
                  fi
                  return
                fi

                # Path C: 普通 5V 或第三方无线充，绝不强锁 AICR，柔和回落到主板温控偏置
                apply_conservative_btemp
                return
              fi

              restore_all
              emit_state "NONE" "原厂模式" "未知模式自动归零"
            }

            while read -r -t 4 cmd args; do
              case "${'$'}cmd" in
                STOP)
                  restore_all 1
                  echo "STOPPED"
                  break
                  ;;
                RESTORE)
                  restore_all 1
                  COOLDOWN=0
                  read_telemetry
                  emit_state "NONE" "已恢复原厂" "手动恢复原厂策略"
                  ;;
                HOLD)
                  restore_all 1
                  read_telemetry
                  if [ "${'$'}IS_CHG" != "1" ]; then
                    COOLDOWN=0
                    DROOP_PENALTY=0
                    DROOP_LOCKED=0
                  fi
                  emit_state "SAFE_HOLD_STOCK" "即时还原原厂" "息屏或拔线自动保护"
                  ;;
                TICK)
                  handle_tick ${'$'}args
                  ;;
              esac
            done

            on_exit_cleanup
        """.trimIndent()
    }
}
