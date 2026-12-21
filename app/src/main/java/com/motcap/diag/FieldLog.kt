package com.motcap.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.util.Log
import com.motcap.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * A diagnostic log kept on the phone, so field use can be reviewed afterwards (logcat
 * overwrites itself within minutes). One text file per day under
 * `Android/data/com.motcap/files/logs/` (readable with `adb pull`, or sent with the
 * Logs button on the Recordings screen).
 *
 * Each line: `time  level  tag  message`, stack traces indented below. Also records why
 * the app's previous runs ended (crash, ANR, killed for memory…), the app's own logcat
 * warnings and errors (CameraX, MediaPipe, codecs), and free storage and battery.
 * Never throws: logging must not break the app.
 */
object FieldLog {
    private const val TAG = "FieldLog"
    private const val KEEP_DAYS = 30L
    /** Per day; past this only warnings and errors are written. */
    private const val SOFT_CAP_BYTES = 8L * 1024 * 1024

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "field-log").apply { isDaemon = true } }
    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    @Volatile private var dir: File? = null
    @Volatile private var app: Context? = null
    /** Logcat already copied up to this time (logcat `-T` format). */
    @Volatile private var logcatSince: String? = null

    val logDir: File? get() = dir

    fun init(context: Context) {
        if (dir != null) return
        val c = context.applicationContext
        app = c
        dir = File(c.getExternalFilesDir(null) ?: c.filesDir, "logs").apply { mkdirs() }
        logcatSince = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS"))
        installCrashHandler()
        io.execute { prune() }
        i("app", "start ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) on ${Build.MANUFACTURER} ${Build.MODEL}, " +
            "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}); ${status(c)}")
        io.execute { previousExits(c) }
    }

    fun i(tag: String, msg: String) = write("I", tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = write("W", tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = write("E", tag, msg, t)

    /** Free storage and battery, for log lines at moments that matter (start, recording). */
    fun status(context: Context? = app): String {
        val c = context ?: return ""
        val free = runCatching {
            val st = StatFs((c.getExternalFilesDir(null) ?: c.filesDir).absolutePath)
            "%.1f GB free".format(st.availableBytes / 1e9)
        }.getOrDefault("free space unknown")
        val battery = runCatching {
            val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            "battery ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" +
                if (bm.isCharging) " charging" else ""
        }.getOrDefault("battery unknown")
        return "$free, $battery"
    }

    /** Copy this app's logcat warnings/errors since the last copy (call at stop points). */
    fun captureLogcat(reason: String) {
        io.execute {
            try {
                val since = logcatSince
                val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS"))
                val args = mutableListOf("logcat", "-d", "-v", "time", "*:W")
                if (since != null) { args += "-T"; args += since }
                val p = ProcessBuilder(args).redirectErrorStream(true).start()
                val lines = p.inputStream.bufferedReader().readLines()
                    .filter { it.isNotBlank() && !it.startsWith("---------") && !it.contains(TAG) }
                p.waitFor()
                logcatSince = now
                if (lines.isNotEmpty()) {
                    append("I", "logcat", "${lines.size} warning/error lines ($reason)", null)
                    for (l in lines.takeLast(400)) appendRaw("    $l\n")
                }
            } catch (e: Exception) {
                Log.w(TAG, "logcat copy failed", e)
            }
        }
    }

    private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        when (level) {
            "E" -> Log.e(tag, msg, t)
            "W" -> Log.w(tag, msg, t)
            else -> Log.i(tag, msg)
        }
        io.execute { append(level, tag, msg, t) }
    }

    private fun append(level: String, tag: String, msg: String, t: Throwable?) {
        val f = today() ?: return
        if (level == "I" && f.length() > SOFT_CAP_BYTES) return
        val sb = StringBuilder()
        sb.append(LocalDateTime.now().format(time)).append("  ").append(level).append("  ")
            .append(tag).append("  ").append(msg.replace("\n", "\n    ")).append('\n')
        if (t != null) sb.append(stack(t).prependIndent("    ")).append('\n')
        appendRaw(sb.toString())
    }

    private fun appendRaw(text: String) {
        try {
            today()?.appendText(text)
        } catch (e: Exception) {
            Log.w(TAG, "write failed", e)
        }
    }

    private fun today(): File? = dir?.let { File(it, "motcap-${LocalDate.now()}.log") }

    private fun stack(t: Throwable): String = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().trimEnd()

    /** Write the crash synchronously (the process is about to die), then let Android handle it. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            try {
                val sb = "${LocalDateTime.now().format(time)}  E  crash  uncaught in thread ${thread.name}; ${status()}\n" +
                    stack(ex).prependIndent("    ") + "\n"
                today()?.appendText(sb)
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, ex)
        }
    }

    /** Why earlier runs of the app ended (Android 11+): crash, ANR, low memory, user… */
    private fun previousExits(c: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val prefs = c.getSharedPreferences("field_log", Context.MODE_PRIVATE)
            val seen = prefs.getLong("last_exit_ts", 0L)
            val exits = am.getHistoricalProcessExitReasons(c.packageName, 0, 10).filter { it.timestamp > seen }
            for (x in exits.sortedBy { it.timestamp }) {
                val whenStr = java.time.Instant.ofEpochMilli(x.timestamp).atZone(java.time.ZoneId.systemDefault())
                    .toLocalDateTime().format(time)
                val level = if (x.reason in setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                        ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_LOW_MEMORY)) "W" else "I"
                append(level, "exit", "earlier run ended $whenStr: ${reasonName(x.reason)}" +
                    (x.description?.let { " ($it)" } ?: "") + ", pss ${x.pss / 1024} MB", null)
            }
            exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("last_exit_ts", it).apply() }
        } catch (e: Exception) {
            Log.w(TAG, "exit reasons failed", e)
        }
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_ANR -> "ANR (app not responding)"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "killed for low memory"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by signal"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by user"
        ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_FREEZER -> "frozen"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason $r"
    }

    private fun prune() {
        val cutoff = LocalDate.now().minusDays(KEEP_DAYS).toString()
        dir?.listFiles()?.filter { it.name.startsWith("motcap-") && it.name.removePrefix("motcap-").take(10) < cutoff }
            ?.forEach { it.delete() }
    }
}
