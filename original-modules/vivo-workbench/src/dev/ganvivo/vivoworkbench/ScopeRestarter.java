package dev.ganvivo.vivoworkbench;

import android.os.Process;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 作用域精确 PID 重启器（仅由用户显式点击并二次确认后调用 Root）。
 *
 * 安全红线：
 * 1. 严禁在应用启动期调用 su；
 * 2. 严格白名单：仅允许重启本模块 scope.list 声明的 6 个用户态作用域；
 * 3. 严禁触碰 system_server / zygote / zygote64 / surfaceflinger / servicemanager /
 *    adbd / lspd / vectord / PackageInstaller / PID<=1 / 自身 PID；
 * 4. 严禁任何 reboot / setprop / pkill / killall / am force-stop，只按 /proc/<pid>/cmdline
 *    精确匹配（pkg 或 pkg:*）后执行 kill -9 <exact_pid>；
 * 5. 一键重启全部作用域时，先重启 5 个非 SystemUI 作用域，停顿 250ms 后最后重启 SystemUI。
 */
final class ScopeRestarter {

    static final String PKG_SYSTEMUI = "com.android.systemui";
    static final String PKG_RECENTS = "com.vivo.recents";
    static final String PKG_LAUNCHER = "com.bbk.launcher2";
    static final String PKG_SMARTSHOT = "com.vivo.smartshot";
    static final String PKG_VPORTAL = "com.vivo.vportal";
    static final String PKG_IME = "com.vivo.ai.ime.nex";

    private static final String OWN_PACKAGE = "dev.ganvivo.vivoworkbench";
    private static final long SYSTEMUI_DELAY_MS = 250L;
    private static final long ROOT_CHECK_TIMEOUT_SEC = 5L;
    private static final long KILL_BATCH_TIMEOUT_SEC = 10L;

    static final class ScopeEntry {
        final String packageName;
        final String displayName;
        final String hint;
        final boolean isSystemUi;

        ScopeEntry(String packageName, String displayName, String hint, boolean isSystemUi) {
            this.packageName = packageName;
            this.displayName = displayName;
            this.hint = hint;
            this.isSystemUi = isSystemUi;
        }
    }

    /**
     * 规范 6 作用域白名单（与 module-meta/scope.list、res/values/arrays.xml 严格一致）。
     * 顺序已按安全重启序排列：5 个非 SystemUI 作用域在前，com.android.systemui 严格在最后。
     */
    static final ScopeEntry[] SCOPES = {
        new ScopeEntry(PKG_IME, "vivo 输入法 Pro", "重载 M 键 / 与工具栏", false),
        new ScopeEntry(PKG_SMARTSHOT, "纯净三指截屏", "按需拉起，通常未常驻", false),
        new ScopeEntry(PKG_VPORTAL, "文件库 VPortal", "按需拉起，通常未常驻", false),
        new ScopeEntry(PKG_RECENTS, "最近任务插件", "卡片菜单与扇形任务", false),
        new ScopeEntry(PKG_LAUNCHER, "OriginOS 桌面", "四分屏选择与扇形任务", false),
        new ScopeEntry(PKG_SYSTEMUI, "系统界面 SystemUI", "状态栏短暂黑屏 1~2 秒", true),
    };

    private static final Set<String> ALLOWED_PACKAGES = buildAllowedSet();

    private static final String[] FORBIDDEN_PROCESS_PREFIXES = {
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
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.vivo.packageinstaller",
        OWN_PACKAGE,
    };

    private static final Set<String> FORBIDDEN_SET =
            Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(FORBIDDEN_PROCESS_PREFIXES)));

    static final class RestartResult {
        final boolean rootGranted;
        final boolean timedOut;
        final String errorMessage;
        final Map<String, List<String>> killedByScope;
        final List<String> idleScopes;
        final List<String> failedDetails;
        final int totalKilled;

        RestartResult(boolean rootGranted, boolean timedOut, String errorMessage,
                Map<String, List<String>> killedByScope, List<String> idleScopes,
                List<String> failedDetails) {
            this.rootGranted = rootGranted;
            this.timedOut = timedOut;
            this.errorMessage = errorMessage;
            this.killedByScope = killedByScope;
            this.idleScopes = idleScopes;
            this.failedDetails = failedDetails;
            int sum = 0;
            for (List<String> pids : killedByScope.values()) {
                sum += pids.size();
            }
            this.totalKilled = sum;
        }

        static RestartResult rootDenied(String detail) {
            return new RestartResult(
                    false,
                    false,
                    detail,
                    Collections.<String, List<String>>emptyMap(),
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList());
        }

        static RestartResult error(String detail, boolean timedOut) {
            return new RestartResult(
                    true,
                    timedOut,
                    detail,
                    Collections.<String, List<String>>emptyMap(),
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList());
        }

        String formatSummary() {
            if (!rootGranted) {
                return "未获得 Root 权限：请在 KernelSU / Magisk 管理器中为「OriginOS 交互工具箱」授予超级用户权限后重试。";
            }
            if (errorMessage != null && !errorMessage.isEmpty() && totalKilled == 0 && idleScopes.isEmpty()) {
                return "执行失败：" + errorMessage;
            }
            StringBuilder sb = new StringBuilder();
            if (totalKilled > 0) {
                sb.append("已按精确 PID 重启 ").append(totalKilled).append(" 个进程（");
                boolean first = true;
                for (Map.Entry<String, List<String>> e : killedByScope.entrySet()) {
                    if (e.getValue().isEmpty()) {
                        continue;
                    }
                    if (!first) {
                        sb.append("、");
                    }
                    first = false;
                    sb.append(shortName(e.getKey()));
                    if (e.getValue().size() > 1) {
                        sb.append("×").append(e.getValue().size());
                    }
                }
                sb.append("）");
            } else {
                sb.append("目标作用域当前均未运行（下次触发自动生效）");
            }
            if (!idleScopes.isEmpty() && totalKilled > 0) {
                sb.append("\n当前未运行：");
                for (int i = 0; i < idleScopes.size(); i++) {
                    if (i > 0) {
                        sb.append("、");
                    }
                    sb.append(shortName(idleScopes.get(i)));
                }
            }
            if (!failedDetails.isEmpty()) {
                sb.append("\n未能结束：");
                for (int i = 0; i < failedDetails.size(); i++) {
                    if (i > 0) {
                        sb.append("，");
                    }
                    sb.append(failedDetails.get(i));
                }
            }
            if (timedOut) {
                sb.append("\n（部分批次等待超时，请稍候检查状态）");
            } else if (errorMessage != null && !errorMessage.isEmpty()) {
                sb.append("\n（附注：").append(errorMessage).append("）");
            }
            return sb.toString();
        }
    }

    private ScopeRestarter() {
    }

    private static Set<String> buildAllowedSet() {
        Set<String> set = new HashSet<String>();
        for (ScopeEntry e : SCOPES) {
            set.add(e.packageName);
        }
        return Collections.unmodifiableSet(set);
    }

    static boolean isAllowedScope(String pkg) {
        return pkg != null && ALLOWED_PACKAGES.contains(pkg) && !isForbiddenProcessName(pkg);
    }

    static boolean isForbiddenProcessName(String proc) {
        if (proc == null || proc.isEmpty()) {
            return true;
        }
        if (FORBIDDEN_SET.contains(proc)) {
            return true;
        }
        int colon = proc.indexOf(':');
        if (colon > 0 && FORBIDDEN_SET.contains(proc.substring(0, colon))) {
            return true;
        }
        return false;
    }

    static ScopeEntry findEntry(String pkg) {
        if (pkg == null) {
            return null;
        }
        for (ScopeEntry e : SCOPES) {
            if (e.packageName.equals(pkg)) {
                return e;
            }
        }
        return null;
    }

    static String shortName(String pkg) {
        ScopeEntry e = findEntry(pkg);
        return e != null ? e.displayName : pkg;
    }

    /**
     * 仅重启全部 6 个白名单作用域：先杀 5 个非 SystemUI，停顿 250ms 后最后杀 SystemUI。
     */
    static RestartResult restartAllScopes() {
        if (!checkRootAccess()) {
            return RestartResult.rootDenied("su -c id 未返回 uid=0");
        }
        List<String> nonSysUi = new ArrayList<String>();
        List<String> sysUi = new ArrayList<String>();
        for (ScopeEntry e : SCOPES) {
            if (e.isSystemUi) {
                sysUi.add(e.packageName);
            } else {
                nonSysUi.add(e.packageName);
            }
        }

        int myPid = Process.myPid();
        BatchOutcome first = runKillBatch(nonSysUi, myPid);
        try {
            Thread.sleep(SYSTEMUI_DELAY_MS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        BatchOutcome second = runKillBatch(sysUi, myPid);

        Map<String, List<String>> killed = new LinkedHashMap<String, List<String>>();
        killed.putAll(first.killedByScope);
        killed.putAll(second.killedByScope);

        List<String> idle = new ArrayList<String>();
        idle.addAll(first.idleScopes);
        idle.addAll(second.idleScopes);

        List<String> failed = new ArrayList<String>();
        failed.addAll(first.failedDetails);
        failed.addAll(second.failedDetails);

        String err = first.error != null ? first.error : second.error;
        boolean timedOut = first.timedOut || second.timedOut;
        return new RestartResult(true, timedOut, err, killed, idle, failed);
    }

    /**
     * 仅重启单个白名单作用域（含其 :子进程）。
     */
    static RestartResult restartSingleScope(String pkg) {
        if (!isAllowedScope(pkg)) {
            return RestartResult.error("拒绝非白名单作用域：" + pkg, false);
        }
        if (!checkRootAccess()) {
            return RestartResult.rootDenied("su -c id 未返回 uid=0");
        }
        BatchOutcome out = runKillBatch(Collections.singletonList(pkg), Process.myPid());
        return new RestartResult(true, out.timedOut, out.error,
                out.killedByScope, out.idleScopes, out.failedDetails);
    }

    /**
     * 生成仅使用 /proc/[0-9]* /cmdline 精确匹配 + 精确 PID kill -9 的 POSIX/mksh 脚本。
     * 两阶段过滤：先零 fork 的 read 预筛，再对命中的候选 PID 用 tr '\0' '\n' | head -n 1
     * 精确校验 argv[0]（规避 mksh read 吞 NUL），并再次经过关键系统进程黑名单校验。
     */
    static String buildKillScript(List<String> targetPackages, int myPid) {
        if (targetPackages == null || targetPackages.isEmpty()) {
            throw new IllegalArgumentException("targetPackages is empty");
        }
        List<String> validated = new ArrayList<String>(targetPackages.size());
        for (String pkg : targetPackages) {
            if (!isAllowedScope(pkg)) {
                throw new IllegalArgumentException("Disallowed scope: " + pkg);
            }
            validated.add(pkg);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("MY_PID=").append(myPid).append('\n');
        sb.append("for p in /proc/[0-9]*; do\n");
        sb.append("  pid=\"${p#/proc/}\"\n");
        sb.append("  case \"$pid\" in ''|*[!0-9]*) continue ;; esac\n");
        sb.append("  [ \"$pid\" -le 1 ] && continue\n");
        sb.append("  [ \"$pid\" -eq \"$MY_PID\" ] && continue\n");
        sb.append("  [ \"$pid\" -eq \"$$\" ] && continue\n");
        sb.append("  [ \"$pid\" -eq \"$PPID\" ] && continue\n");
        sb.append("  raw=\"\"\n");
        sb.append("  { IFS= read -r raw < \"$p/cmdline\"; } 2>/dev/null || true\n");
        sb.append("  [ -z \"$raw\" ] && continue\n");
        sb.append("  matched_pkg=\"\"\n");
        sb.append("  case \"$raw\" in\n");
        for (String pkg : validated) {
            sb.append("    ").append(pkg).append('|').append(pkg)
                    .append(":*) matched_pkg=\"").append(pkg).append("\" ;;\n");
        }
        sb.append("    *) continue ;;\n");
        sb.append("  esac\n");
        sb.append("  cmd=$(tr '\\0' '\\n' < \"$p/cmdline\" 2>/dev/null | head -n 1)\n");
        sb.append("  [ -z \"$cmd\" ] && continue\n");
        sb.append("  case \"$cmd\" in\n    ");
        for (int i = 0; i < FORBIDDEN_PROCESS_PREFIXES.length; i++) {
            if (i > 0) {
                sb.append('|');
            }
            String fp = FORBIDDEN_PROCESS_PREFIXES[i];
            sb.append(fp).append('|').append(fp).append(":*");
        }
        sb.append(")\n      continue ;;\n  esac\n");
        sb.append("  case \"$cmd\" in\n");
        sb.append("    \"$matched_pkg\"|\"$matched_pkg\":*)\n");
        sb.append("      if kill -9 \"$pid\" 2>/dev/null; then\n");
        sb.append("        echo \"KILLED|$matched_pkg|$pid|$cmd\"\n");
        sb.append("      else\n");
        sb.append("        echo \"FAILED|$matched_pkg|$pid|$cmd\"\n");
        sb.append("      fi\n");
        sb.append("      ;;\n");
        sb.append("  esac\n");
        sb.append("done\n");
        sb.append("echo \"DONE\"\n");
        return sb.toString();
    }

    private static boolean checkRootAccess() {
        java.lang.Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", "id");
            pb.redirectErrorStream(true);
            proc = pb.start();
            final StringBuilder out = new StringBuilder();
            Thread reader = startOutputCollector(proc, out);
            boolean finished = proc.waitFor(ROOT_CHECK_TIMEOUT_SEC, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return false;
            }
            joinQuietly(reader, 500L);
            return proc.exitValue() == 0 && out.toString().contains("uid=0(");
        } catch (Throwable t) {
            Logx.w("ScopeRestarter: checkRootAccess failed", t);
            return false;
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static final class BatchOutcome {
        final Map<String, List<String>> killedByScope;
        final List<String> idleScopes;
        final List<String> failedDetails;
        final boolean timedOut;
        final String error;

        BatchOutcome(Map<String, List<String>> killedByScope, List<String> idleScopes,
                List<String> failedDetails, boolean timedOut, String error) {
            this.killedByScope = killedByScope;
            this.idleScopes = idleScopes;
            this.failedDetails = failedDetails;
            this.timedOut = timedOut;
            this.error = error;
        }
    }

    private static BatchOutcome runKillBatch(List<String> targets, int myPid) {
        Map<String, List<String>> killedByScope = new LinkedHashMap<String, List<String>>();
        for (String pkg : targets) {
            killedByScope.put(pkg, new ArrayList<String>());
        }
        List<String> failed = new ArrayList<String>();
        Set<String> seenAny = new HashSet<String>();
        java.lang.Process proc = null;
        try {
            String script = buildKillScript(targets, myPid);
            ProcessBuilder pb = new ProcessBuilder("su");
            pb.redirectErrorStream(true);
            proc = pb.start();

            final StringBuilder out = new StringBuilder();
            Thread reader = startOutputCollector(proc, out);

            OutputStream stdin = proc.getOutputStream();
            stdin.write((script + "exit\n").getBytes(StandardCharsets.UTF_8));
            stdin.flush();
            stdin.close();

            boolean finished = proc.waitFor(KILL_BATCH_TIMEOUT_SEC, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                joinQuietly(reader, 500L);
                parseBatchOutput(out.toString(), killedByScope, failed, seenAny);
                List<String> idle = collectIdle(targets, seenAny);
                return new BatchOutcome(killedByScope, idle, failed, true, "Root 命令执行超时");
            }
            joinQuietly(reader, 1000L);
            String output = out.toString();
            parseBatchOutput(output, killedByScope, failed, seenAny);
            List<String> idle = collectIdle(targets, seenAny);
            String err = proc.exitValue() == 0 ? null : ("su exit=" + proc.exitValue());
            return new BatchOutcome(killedByScope, idle, failed, false, err);
        } catch (Throwable t) {
            Logx.w("ScopeRestarter: runKillBatch failed", t);
            return new BatchOutcome(killedByScope, Collections.<String>emptyList(), failed,
                    false, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void parseBatchOutput(String output, Map<String, List<String>> killedByScope,
            List<String> failed, Set<String> seenAny) {
        if (output == null || output.isEmpty()) {
            return;
        }
        String[] lines = output.split("\\r?\\n");
        for (String line : lines) {
            if (line.startsWith("KILLED|")) {
                String[] parts = line.split("\\|", 4);
                if (parts.length >= 4) {
                    String pkg = parts[1];
                    String pid = parts[2];
                    String cmd = parts[3];
                    List<String> list = killedByScope.get(pkg);
                    if (list != null) {
                        list.add(pid + "(" + cmd + ")");
                        seenAny.add(pkg);
                    }
                }
            } else if (line.startsWith("FAILED|")) {
                String[] parts = line.split("\\|", 4);
                if (parts.length >= 4) {
                    String pkg = parts[1];
                    String pid = parts[2];
                    seenAny.add(pkg);
                    failed.add(shortName(pkg) + "(PID " + pid + ")");
                }
            }
        }
    }

    private static List<String> collectIdle(List<String> targets, Set<String> seenAny) {
        List<String> idle = new ArrayList<String>();
        for (String pkg : targets) {
            if (!seenAny.contains(pkg)) {
                idle.add(pkg);
            }
        }
        return idle;
    }

    private static Thread startOutputCollector(final java.lang.Process proc, final StringBuilder out) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (out.length() < 16384) {
                            out.append(line).append('\n');
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "ScopeRestarter-io");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void joinQuietly(Thread t, long ms) {
        try {
            t.join(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
