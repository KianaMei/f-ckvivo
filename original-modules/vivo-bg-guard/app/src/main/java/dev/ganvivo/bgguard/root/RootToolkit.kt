package dev.ganvivo.bgguard.root

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.Immutable
import dev.ganvivo.bgguard.ConfigSnapshot
import dev.ganvivo.bgguard.GuardConfig
import dev.ganvivo.bgguard.LibXposedEntry
import dev.ganvivo.bgguard.installer.InstallerSwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String)

object RootShell {
    fun runScript(script: String, timeoutSec: Long = 10L): ShellResult {
        return try {
            val proc = ProcessBuilder("su", "-c", "sh -s").start()
            proc.outputStream.use { os ->
                os.write(script.toByteArray(StandardCharsets.UTF_8))
                os.write('\n'.code)
                os.flush()
            }
            val stdoutBuf = ByteArrayOutputStream()
            val stderrBuf = ByteArrayOutputStream()
            val outThread = Thread { proc.inputStream.copyTo(stdoutBuf) }.apply { isDaemon = true; start() }
            val errThread = Thread { proc.errorStream.copyTo(stderrBuf) }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(500)
                errThread.join(500)
                return ShellResult(-1, "", "Root 命令执行超时")
            }
            outThread.join(1000)
            errThread.join(1000)
            ShellResult(
                exitCode = proc.exitValue(),
                stdout = stdoutBuf.toString(StandardCharsets.UTF_8.name()),
                stderr = stderrBuf.toString(StandardCharsets.UTF_8.name())
            )
        } catch (e: Throwable) {
            ShellResult(-1, "", e.message ?: "未找到 su 或无法启动 Root 进程")
        }
    }
}

/**
 * 本模块 4 个零 system_server 作用域的精确 PID 重启引擎。
 *
 * 安全红线：
 * 1. 严禁自动触发，仅在用户点击并二次确认后执行；
 * 2. 严格白名单（与 scope.list / arrays.xml 完全一致）；
 * 3. 严禁触碰 system_server / zygote / zygote64 / surfaceflinger / servicemanager / adbd / lspd / vectord / init / 自身；
 * 4. 严禁 pkill / killall / am force-stop / setprop / reboot，仅通过 /proc/<pid>/cmdline 两阶段精确匹配后 kill -9 <exact_pid>。
 */
object ScopeRestarter {

    const val OWN_PACKAGE = "dev.ganvivo.bgguard"

    data class ScopeDef(
        val pkg: String,
        val displayName: String,
        val roleDesc: String,
        val cautionNote: String? = null
    )

    val SCOPES: List<ScopeDef> = listOf(
        ScopeDef(
            pkg = LibXposedEntry.TARGET_PKG,
            displayName = "vivo 后台管家（SPS / RMS）",
            roleDesc = "重载后台铁桶保活、防强停与防冻结 Hook（含 :rms 子进程）",
            cautionNote = "终止后由系统在数秒内自动重建，重建后请返回首页刷新确认回执。"
        ),
        ScopeDef(
            pkg = LibXposedEntry.PKG_INSTALLER,
            displayName = "软件包安装程序",
            roleDesc = "重载安装免检、去扫描等待与密码跳过 Hook",
            cautionNote = "请确保当前没有正在进行的 APK 安装任务，以免中断安装会话。"
        ),
        ScopeDef(
            pkg = LibXposedEntry.PKG_IQOO_SECURE,
            displayName = "i管家（安全查毒）",
            roleDesc = "重载多引擎查毒短路与事后病毒弹窗拦截 Hook"
        ),
        ScopeDef(
            pkg = LibXposedEntry.PKG_SAFECENTER,
            displayName = "安全中心（隔离箱）",
            roleDesc = "重载隔离箱写入阻断与弹窗拦截 Hook"
        )
    )

    val ALLOWED_PACKAGES: Set<String> = SCOPES.map { it.pkg }.toSet()

    val FORBIDDEN_PROCESS_PREFIXES: List<String> = listOf(
        "system_server",
        "zygote",
        "zygote64",
        "surfaceflinger",
        "servicemanager",
        "hwservicemanager",
        "vndservicemanager",
        "adbd",
        "lspd",
        "vectord",
        "init",
        OWN_PACKAGE
    )

    private val FORBIDDEN_SET: Set<String> = FORBIDDEN_PROCESS_PREFIXES.toSet()

    fun isAllowedScope(pkg: String?): Boolean =
        pkg != null && pkg in ALLOWED_PACKAGES && !isForbiddenProcessName(pkg)

    fun isForbiddenProcessName(proc: String?): Boolean {
        if (proc.isNullOrEmpty()) return true
        if (proc in FORBIDDEN_SET) return true
        val colon = proc.indexOf(':')
        return colon > 0 && proc.substring(0, colon) in FORBIDDEN_SET
    }

    /**
     * 只读查询白名单 4 个作用域当前存活的精确 PID 与进程名。
     */
    fun buildInspectScript(targetPackages: List<String>): String {
        require(targetPackages.isNotEmpty()) { "targetPackages 不能为空" }
        val validated = targetPackages.map { pkg ->
            require(isAllowedScope(pkg)) { "拒绝非白名单作用域: $pkg" }
            pkg
        }
        val sb = StringBuilder()
        sb.append("for p in /proc/[0-9]*; do\n")
        sb.append("  pid=\"\${p#/proc/}\"\n")
        sb.append("  case \"\$pid\" in ''|*[!0-9]*) continue ;; esac\n")
        sb.append("  [ \"\$pid\" -le 1 ] && continue\n")
        sb.append("  raw=\"\"\n")
        sb.append("  { IFS= read -r raw < \"\$p/cmdline\"; } 2>/dev/null || true\n")
        sb.append("  [ -z \"\$raw\" ] && continue\n")
        sb.append("  matched_pkg=\"\"\n")
        sb.append("  case \"\$raw\" in\n")
        for (pkg in validated) {
            sb.append("    ").append(pkg).append('|').append(pkg)
                .append(":*) matched_pkg=\"").append(pkg).append("\" ;;\n")
        }
        sb.append("    *) continue ;;\n")
        sb.append("  esac\n")
        sb.append("  cmd=\$(tr '\\0' '\\n' < \"\$p/cmdline\" 2>/dev/null | head -n 1)\n")
        sb.append("  [ -z \"\$cmd\" ] && continue\n")
        sb.append("  case \"\$cmd\" in\n")
        sb.append("    \"\$matched_pkg\"|\"\$matched_pkg\":*)\n")
        sb.append("      echo \"PROC|\$matched_pkg|\$pid|\$cmd\" ;;\n")
        sb.append("  esac\n")
        sb.append("done\n")
        sb.append("echo \"DONE\"\n")
        return sb.toString()
    }

    /**
     * 生成两阶段精确 cmdline 校验 + 精确 PID kill -9 脚本（严禁 pkill / killall / force-stop）。
     */
    fun buildKillScript(targetPackages: List<String>, myPid: Int): String {
        require(targetPackages.isNotEmpty()) { "targetPackages 不能为空" }
        val validated = targetPackages.map { pkg ->
            require(isAllowedScope(pkg)) { "拒绝非白名单作用域: $pkg" }
            pkg
        }
        val sb = StringBuilder()
        sb.append("MY_PID=").append(myPid).append('\n')
        sb.append("for p in /proc/[0-9]*; do\n")
        sb.append("  pid=\"\${p#/proc/}\"\n")
        sb.append("  case \"\$pid\" in ''|*[!0-9]*) continue ;; esac\n")
        sb.append("  [ \"\$pid\" -le 1 ] && continue\n")
        sb.append("  [ \"\$pid\" -eq \"\$MY_PID\" ] && continue\n")
        sb.append("  [ \"\$pid\" -eq \"\$\$\" ] && continue\n")
        sb.append("  [ \"\$pid\" -eq \"\$PPID\" ] && continue\n")
        sb.append("  raw=\"\"\n")
        sb.append("  { IFS= read -r raw < \"\$p/cmdline\"; } 2>/dev/null || true\n")
        sb.append("  [ -z \"\$raw\" ] && continue\n")
        sb.append("  matched_pkg=\"\"\n")
        sb.append("  case \"\$raw\" in\n")
        for (pkg in validated) {
            sb.append("    ").append(pkg).append('|').append(pkg)
                .append(":*) matched_pkg=\"").append(pkg).append("\" ;;\n")
        }
        sb.append("    *) continue ;;\n")
        sb.append("  esac\n")
        sb.append("  cmd=\$(tr '\\0' '\\n' < \"\$p/cmdline\" 2>/dev/null | head -n 1)\n")
        sb.append("  [ -z \"\$cmd\" ] && continue\n")
        sb.append("  case \"\$cmd\" in\n    ")
        FORBIDDEN_PROCESS_PREFIXES.forEachIndexed { i, fp ->
            if (i > 0) sb.append('|')
            sb.append(fp).append('|').append(fp).append(":*")
        }
        sb.append(")\n      continue ;;\n  esac\n")
        sb.append("  case \"\$cmd\" in\n")
        sb.append("    \"\$matched_pkg\"|\"\$matched_pkg\":*)\n")
        sb.append("      if kill -9 \"\$pid\" 2>/dev/null; then\n")
        sb.append("        echo \"KILLED|\$matched_pkg|\$pid|\$cmd\"\n")
        sb.append("      else\n")
        sb.append("        echo \"FAILED|\$matched_pkg|\$pid|\$cmd\"\n")
        sb.append("      fi\n")
        sb.append("      ;;\n")
        sb.append("  esac\n")
        sb.append("done\n")
        sb.append("echo \"DONE\"\n")
        return sb.toString()
    }

    fun parseInspectOutput(output: String): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        for (s in SCOPES) map[s.pkg] = ArrayList()
        for (line in output.lineSequence()) {
            if (!line.startsWith("PROC|")) continue
            val parts = line.split('|', limit = 4)
            if (parts.size < 4) continue
            val pkg = parts[1]
            val pid = parts[2]
            val cmd = parts[3]
            val suffix = if (cmd == pkg) pid else "$pid(${cmd.removePrefix(pkg)})"
            map[pkg]?.add(suffix)
        }
        return map
    }

    data class KillOutcome(
        val ok: Boolean,
        val killedCount: Int,
        val summary: String
    )

    fun parseKillOutput(targets: List<String>, output: String, exitCode: Int): KillOutcome {
        val killedByPkg = LinkedHashMap<String, MutableList<String>>()
        for (pkg in targets) killedByPkg[pkg] = ArrayList()
        val failed = ArrayList<String>()
        for (line in output.lineSequence()) {
            when {
                line.startsWith("KILLED|") -> {
                    val parts = line.split('|', limit = 4)
                    if (parts.size >= 4) {
                        killedByPkg[parts[1]]?.add(parts[2])
                    }
                }
                line.startsWith("FAILED|") -> {
                    val parts = line.split('|', limit = 4)
                    if (parts.size >= 4) {
                        failed.add("${parts[1]}(PID ${parts[2]})")
                    }
                }
            }
        }
        val total = killedByPkg.values.sumOf { it.size }
        if (exitCode != 0 && total == 0) {
            return KillOutcome(false, 0, "Root 执行失败（exit=$exitCode），请确认超级用户授权")
        }
        val msg = buildString {
            if (total > 0) {
                append("已按精确 PID 重启 $total 个进程（")
                append(
                    killedByPkg.entries
                        .filter { it.value.isNotEmpty() }
                        .joinToString("、") { (pkg, pids) ->
                            val name = SCOPES.firstOrNull { it.pkg == pkg }?.displayName ?: pkg
                            "$name:${pids.joinToString(",")}"
                        }
                )
                append("）")
            } else {
                append("所选作用域当前均未运行（下次触发自动加载新版 Hook）")
            }
            if (failed.isNotEmpty()) {
                append("；未能结束：").append(failed.joinToString("、"))
            }
        }
        return KillOutcome(true, total, msg)
    }
}

@Immutable
data class SystemTweaksState(
    val bypassRisk: Boolean = true,
    val disableQuarantine: Boolean = true,
    val verifyAdbInstalls: Boolean = false,
    val packageVerifierEnabled: Boolean = false,
    val vivoGameThermalEnabled: Boolean = true,
    val hasWriteSecureSettings: Boolean = false,
    val legacyUnlockerInstalled: Boolean = false,
    val scopeVersions: Map<String, String> = emptyMap(),
    val scopeRunningPids: Map<String, List<String>> = emptyMap(),
    val isBusy: Boolean = false,
    val lastMessage: String = ""
)

/**
 * 安装免检开关、Root 系统配置直改与精确 PID 作用域重启控制器。
 */
class SystemControlManager(
    context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val PERM_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"
        private const val LEGACY_UNLOCKER_PKG = "dev.ganvivo.installerunlocker"
        const val KEY_VERIFY_ADB = "verifier_verify_adb_installs"
        const val KEY_PKG_VERIFIER = "package_verifier_user_consent"
        const val KEY_GAME_THERMAL = "vivo_gamethermal_switch"
        const val KEY_BG_GUARD_CFG = "ganvivo_bg_guard_cfg_v1"
    }

    private val appCtx = context.applicationContext
    private val _state = MutableStateFlow(readLocalSnapshot())
    val state: StateFlow<SystemTweaksState> = _state.asStateFlow()

    fun refresh(rootOptedIn: Boolean) {
        val local = readLocalSnapshot()
        _state.update { cur ->
            local.copy(
                scopeRunningPids = if (rootOptedIn) cur.scopeRunningPids else emptyMap(),
                lastMessage = cur.lastMessage
            )
        }
        if (!rootOptedIn) return

        scope.launch {
            _state.update { it.copy(isBusy = true) }
            val pids = withContext(Dispatchers.IO) {
                val script = ScopeRestarter.buildInspectScript(ScopeRestarter.SCOPES.map { it.pkg })
                val res = RootShell.runScript(script)
                if (res.exitCode == 0) ScopeRestarter.parseInspectOutput(res.stdout) else emptyMap()
            }
            val latestLocal = readLocalSnapshot()
            _state.update { cur ->
                latestLocal.copy(
                    scopeRunningPids = pids,
                    isBusy = false,
                    lastMessage = cur.lastMessage
                )
            }
        }
    }

    private fun readLocalSnapshot(): SystemTweaksState {
        val cr = appCtx.contentResolver
        val pm = appCtx.packageManager
        val canWrite = appCtx.checkSelfPermission(PERM_WRITE_SECURE) == PackageManager.PERMISSION_GRANTED
        val versions = LinkedHashMap<String, String>()
        for (s in ScopeRestarter.SCOPES) {
            versions[s.pkg] = runCatching { pm.getPackageInfo(s.pkg, 0).versionName.orEmpty() }.getOrDefault("")
        }
        val legacyInstalled = runCatching { pm.getPackageInfo(LEGACY_UNLOCKER_PKG, 0); true }.getOrDefault(false)
        val bypassRisk = InstallerSwitches.isBypassRisk(appCtx)
        val disableQuarantine = InstallerSwitches.isDisableQuarantine(appCtx)
        val verifyAdb = runCatching { Settings.Global.getInt(cr, KEY_VERIFY_ADB, 0) != 0 }.getOrDefault(false)
        val pkgVerifier = runCatching { Settings.Global.getInt(cr, KEY_PKG_VERIFIER, -1) > 0 }.getOrDefault(false)
        val gameThermal = runCatching { Settings.Global.getInt(cr, KEY_GAME_THERMAL, 1) != 0 }.getOrDefault(true)
        return SystemTweaksState(
            bypassRisk = bypassRisk,
            disableQuarantine = disableQuarantine,
            verifyAdbInstalls = verifyAdb,
            packageVerifierEnabled = pkgVerifier,
            vivoGameThermalEnabled = gameThermal,
            hasWriteSecureSettings = canWrite,
            legacyUnlockerInstalled = legacyInstalled,
            scopeVersions = versions
        )
    }

    /**
     * 修改 Settings.Global 整数键：优先直写（已获 WRITE_SECURE_SETTINGS 时免 Root），否则在用户启用可选 Root 时通过 su 写入。
     */
    fun setGlobalIntSetting(
        key: String,
        value: Int,
        label: String,
        rootOptedIn: Boolean,
        onDone: (Boolean, String) -> Unit
    ) {
        if (_state.value.hasWriteSecureSettings) {
            val ok = runCatching { Settings.Global.putInt(appCtx.contentResolver, key, value) }.getOrDefault(false)
            val snap = readLocalSnapshot()
            _state.update { it.copy(
                bypassRisk = snap.bypassRisk,
                disableQuarantine = snap.disableQuarantine,
                verifyAdbInstalls = snap.verifyAdbInstalls,
                packageVerifierEnabled = snap.packageVerifierEnabled,
                vivoGameThermalEnabled = snap.vivoGameThermalEnabled,
                lastMessage = if (ok) "已更新「$label」" else "写入「$label」失败"
            ) }
            onDone(ok, if (ok) "已更新「$label」" else "写入「$label」失败")
            return
        }

        if (!rootOptedIn) {
            val msg = "请先在「温控」或本页启用可选 Root 通道，即可免 ADB 直接修改配置"
            _state.update { it.copy(lastMessage = msg) }
            onDone(false, msg)
            return
        }

        scope.launch {
            _state.update { it.copy(isBusy = true) }
            val safeKey = key.replace(Regex("[^a-zA-Z0-9_.-]"), "")
            val res = withContext(Dispatchers.IO) {
                RootShell.runScript("settings put global $safeKey $value")
            }
            val ok = res.exitCode == 0
            val snap = readLocalSnapshot()
            val msg = if (ok) "已通过 Root 更新「$label」" else "Root 修改失败：${res.stderr.ifBlank { "exit=${res.exitCode}" }}"
            _state.update { cur ->
                snap.copy(
                    scopeRunningPids = cur.scopeRunningPids,
                    isBusy = false,
                    lastMessage = msg
                )
            }
            onDone(ok, msg)
        }
    }

    /** 一键通过 Root 给本应用授予 WRITE_SECURE_SETTINGS，后续修改开关零 su 延迟。 */
    fun grantWriteSecureViaRoot(rootOptedIn: Boolean, onDone: (Boolean, String) -> Unit) {
        if (!rootOptedIn) {
            onDone(false, "请先启用可选 Root 通道")
            return
        }
        scope.launch {
            _state.update { it.copy(isBusy = true) }
            val res = withContext(Dispatchers.IO) {
                RootShell.runScript("pm grant ${appCtx.packageName} $PERM_WRITE_SECURE")
            }
            val snap = readLocalSnapshot()
            val ok = res.exitCode == 0 && snap.hasWriteSecureSettings
            val msg = if (ok) "已自动授予 WRITE_SECURE_SETTINGS，此后改开关免 su 秒生效" else "授权未生效：${res.stderr.ifBlank { "exit=${res.exitCode}" }}"
            _state.update { cur ->
                snap.copy(scopeRunningPids = cur.scopeRunningPids, isBusy = false, lastMessage = msg)
            }
            onDone(ok, msg)
        }
    }

    /** 通过 Root 直接把当前后台保护名单写入 Settings.Global（用于 SPS 未回执时直接落盘）。 */
    fun pushBgGuardConfigViaRoot(config: ConfigSnapshot, rootOptedIn: Boolean, onDone: (Boolean, String) -> Unit) {
        if (!rootOptedIn) {
            onDone(false, "请先启用可选 Root 通道")
            return
        }
        scope.launch {
            _state.update { it.copy(isBusy = true) }
            val json = config.toGuardConfig().toJsonString()
            val escaped = json.replace("'", "'\"'\"'")
            val res = withContext(Dispatchers.IO) {
                RootShell.runScript("settings put global $KEY_BG_GUARD_CFG '$escaped'")
            }
            val ok = res.exitCode == 0
            val msg = if (ok) {
                "已将后台保活配置直写 Settings.Global（铁桶 ${config.ironPackages.size} 个）"
            } else {
                "直写失败：${res.stderr.ifBlank { "exit=${res.exitCode}" }}"
            }
            _state.update { it.copy(isBusy = false, lastMessage = msg) }
            onDone(ok, msg)
        }
    }

    /** 按用户选择的白名单作用域执行精确 PID 重启，并在短暂延迟后刷新实时 PID。 */
    fun restartScopes(targetPackages: List<String>, rootOptedIn: Boolean, onDone: (Boolean, String) -> Unit) {
        if (!rootOptedIn) {
            onDone(false, "请先启用可选 Root 通道")
            return
        }
        val filtered = targetPackages.filter { ScopeRestarter.isAllowedScope(it) }
        if (filtered.isEmpty()) {
            onDone(false, "请至少选择一个有效作用域")
            return
        }
        scope.launch {
            _state.update { it.copy(isBusy = true, lastMessage = "正在按精确 PID 重启所选作用域…") }
            val outcome = withContext(Dispatchers.IO) {
                val script = ScopeRestarter.buildKillScript(filtered, Process.myPid())
                val res = RootShell.runScript(script, timeoutSec = 12L)
                ScopeRestarter.parseKillOutput(filtered, res.stdout, res.exitCode)
            }
            // 等待系统重建常驻进程后复采最新 PID
            val refreshedPids = withContext(Dispatchers.IO) {
                runCatching { Thread.sleep(450L) }
                val inspect = RootShell.runScript(ScopeRestarter.buildInspectScript(ScopeRestarter.SCOPES.map { it.pkg }))
                if (inspect.exitCode == 0) ScopeRestarter.parseInspectOutput(inspect.stdout) else emptyMap()
            }
            _state.update { it.copy(isBusy = false, scopeRunningPids = refreshedPids, lastMessage = outcome.summary) }
            onDone(outcome.ok, outcome.summary)
        }
    }
}
