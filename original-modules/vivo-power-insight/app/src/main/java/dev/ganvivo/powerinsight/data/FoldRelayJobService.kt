package dev.ganvivo.powerinsight.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 轻量后台定时防清零接力同步任务（每 3 小时执行一次极简只读 su 探测，耗时 <100ms，不写任何设备临时文件）。
 * 即使连续多日未打开设备洞察，也会在系统每日清零 sdc_fold_info 前/后及时把折叠次数备份到本应用私有存储中。
 */
class FoldRelayJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        runningJob = scope.launch {
            runCatching {
                val script = """
                    SDC_FOLD=${'$'}(sqlite3 -readonly /data/system/vivo_sensor_sdc.db "SELECT value FROM sdc_fold_info WHERE key='0';" 2>/dev/null | head -n 1 | tr -d '\r\n')
                    FP_CNT=${'$'}(od -An -tu4 /data/vendor/fingerprint/fp_count.txt 2>/dev/null | tr -d ' \r\n')
                    if [ -z "${'$'}FP_CNT" ]; then
                      FP_CNT=${'$'}(hexdump -e '1/4 "%u\n"' /data/vendor/fingerprint/fp_count.txt 2>/dev/null | head -n 1 | tr -d ' \r\n')
                    fi
                    echo "SDC_FOLD=${'$'}SDC_FOLD"
                    echo "FP_COUNT=${'$'}FP_CNT"
                """.trimIndent()
                val res = RootShell.runScript(script, timeoutSec = 10L)
                if (res.stdout.isNotBlank()) {
                    var sdcRaw: String? = null
                    var fpRaw: Long? = null
                    res.stdout.lineSequence().forEach { rawLine ->
                        val line = rawLine.trim()
                        when {
                            line.startsWith("SDC_FOLD=") -> {
                                sdcRaw = line.substringAfter("SDC_FOLD=").trim().takeIf { it.isNotEmpty() }
                            }
                            line.startsWith("FP_COUNT=") -> {
                                fpRaw = line.substringAfter("FP_COUNT=").trim().toLongOrNull()
                            }
                        }
                    }
                    val cycle = FoldRelayStore.parseSdcValue(sdcRaw)
                    if (cycle != null || fpRaw != null) {
                        FoldRelayStore.ingest(applicationContext, cycle, fpRaw)
                    }
                }
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 2301
        private const val INTERVAL_MS = 3L * 60L * 60L * 1000L // 每 3 小时静默备份一次
        private const val FLEX_MS = 30L * 60L * 1000L

        fun scheduleIfNeeded(context: Context) {
            runCatching {
                val appCtx = context.applicationContext
                val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (scheduler.getPendingJob(JOB_ID) != null) return
                val component = ComponentName(appCtx, FoldRelayJobService::class.java)
                val info = JobInfo.Builder(JOB_ID, component)
                    .setPeriodic(INTERVAL_MS, FLEX_MS)
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                    .build()
                scheduler.schedule(info)
            }
        }
    }
}
