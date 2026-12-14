package dev.alizard.zongpill.data

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

object RootShell {

    private const val TAG = "ZongRootShell"

    data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

    data class DbUsageRead(val mtimeSec: Long, val usageJson: String)

    fun execRoot(command: String, timeoutSec: Long = 10L): CommandResult {
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-M", "-c", command)
                .redirectErrorStream(false)
                .start()
            val outBuilder = StringBuilder()
            val errBuilder = StringBuilder()
            val outThread = Thread {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (outBuilder.isNotEmpty()) outBuilder.append('\n')
                        outBuilder.append(line)
                    }
                }
            }
            val errThread = Thread {
                BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (errBuilder.isNotEmpty()) errBuilder.append('\n')
                        errBuilder.append(line)
                    }
                }
            }
            outThread.start()
            errThread.start()

            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return CommandResult(-1, outBuilder.toString(), "timeout after ${timeoutSec}s")
            }
            outThread.join(1000)
            errThread.join(1000)
            CommandResult(process.exitValue(), outBuilder.toString(), errBuilder.toString())
        } catch (e: Exception) {
            Log.w(TAG, "su exec failed: ${e.message}")
            CommandResult(-1, "", e.message ?: "su failed")
        } finally {
            process?.destroy()
        }
    }

    fun hasRoot(): Boolean {
        val res = execRoot("id", timeoutSec = 4L)
        return res.exitCode == 0 && res.stdout.contains("uid=0")
    }

    fun setMobileDataEnabled(enabled: Boolean): Boolean {
        val arg = if (enabled) "enable" else "disable"
        val res = execRoot("svc data $arg", timeoutSec = 6L)
        if (res.exitCode != 0) {
            Log.w(TAG, "svc data $arg failed (${res.exitCode}): ${res.stderr}")
        }
        return res.exitCode == 0
    }

    fun readMyZongDbUsage(): DbUsageRead? {
        val cmd = """
            DB=/data/data/com.zong.customercare/databases/myzong_db
            WAL=/data/data/com.zong.customercare/databases/myzong_db-wal
            [ -r "${'$'}DB" ] || exit 2
            MT=${'$'}(stat -c %Y "${'$'}WAL" "${'$'}DB" 2>/dev/null | sort -nr | head -n 1)
            JSON=${'$'}(sqlite3 "${'$'}DB" "SELECT usage_details FROM user_usage ORDER BY rowid DESC LIMIT 1;" 2>/dev/null)
            case "${'$'}JSON" in \{*) ;; *) JSON=${'$'}(sqlite3 "${'$'}DB" "SELECT usage_details FROM user_usage LIMIT 1;" 2>/dev/null) ;; esac
            printf '%s\n%s\n' "${'$'}MT" "${'$'}JSON"
        """.trimIndent()
        val res = execRoot(cmd, timeoutSec = 10L)
        if (res.exitCode != 0) {
            Log.d(TAG, "readMyZongDbUsage failed (${res.exitCode}): ${res.stderr}")
            return null
        }
        val lines = res.stdout.lines()
        if (lines.size < 2) return null
        val mtime = lines[0].trim().toLongOrNull() ?: 0L
        val json = lines.drop(1).joinToString("\n").trim()
        if (!json.startsWith("{")) return null
        return DbUsageRead(mtimeSec = mtime, usageJson = json)
    }

    fun triggerMyZongWidgetBroadcast(): Boolean {
        // MyZongWidget.onReceive only starts its WidgetResponse server fetch when the
        // action is APPWIDGET_UPDATE (the same action its ivRefresh PendingIntent uses).
        // `myywidget.MyAppWidgetProvider.ACTION_CLICK` is ignored by the receiver, which
        // made every "live" sync a silent no-op.
        val cmd =
            "cmd deviceidle tempwhitelist -d 25000 com.zong.customercare >/dev/null 2>&1; " +
                "am broadcast -a android.appwidget.action.APPWIDGET_UPDATE " +
                "-n com.zong.customercare/.widget.MyZongWidget --receiver-foreground"
        val res = execRoot(cmd, timeoutSec = 8L)
        if (res.exitCode != 0) {
            Log.d(TAG, "triggerMyZongWidgetBroadcast failed (${res.exitCode}): ${res.stderr}")
        }
        return res.exitCode == 0
    }
}
