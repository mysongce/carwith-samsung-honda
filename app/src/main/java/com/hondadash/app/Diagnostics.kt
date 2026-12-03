package com.hondadash.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断日志：当前文件和上一份轮转文件各约 2 MiB，并且能把「设备信息 + 当前状态 + 完整日志」
 * 导出成一个文本文件直接分享出去。
 */
internal object Diagnostics {
    private const val FILE = "diagnostics.log"
    private const val PREFS = "diagnostics"
    private const val CLEARED_AT = "cleared_at"
    private const val LIMIT = 2 * 1024 * 1024

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val iso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val lock = Any()

    private fun file(context: Context) = File(context.filesDir, FILE)

    fun append(context: Context, message: String) {
        if (message.isBlank()) return
        synchronized(lock) {
            try {
                val target = file(context)
                if (target.length() >= LIMIT) {
                    val old = File(context.filesDir, "$FILE.1")
                    old.delete()
                    target.renameTo(old)
                }
                target.appendText("[" + stamp.format(Date()) + "] " + message + "\n")
            } catch (_: Exception) {
                // 日志失败不能影响投屏
            }
        }
    }

    /** 彻底清空：滚动出来的旧文件、历史导出文件、以及清空时间一起处理。 */
    fun clear(context: Context) {
        synchronized(lock) {
            file(context).delete()
            File(context.filesDir, "$FILE.1").delete()
            File(context.cacheDir, "logs").listFiles()?.forEach { it.delete() }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(CLEARED_AT, System.currentTimeMillis()).apply()
        }
    }

    fun clearedAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(CLEARED_AT, 0)

    /** 生成导出文件：设备与状态快照在前，日志在后。 */
    fun export(context: Context, state: () -> String): File {
        val directory = File(context.cacheDir, "logs").apply { mkdirs() }
        val name = "hondadash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        val out = File(directory, name)
        out.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("HondaDash 诊断日志\n")
            writer.write("导出时间: " + iso.format(Date()) + "\n")
            writer.write("应用: " + Brand.NAME + " " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n")
            writer.write("设备: " + Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.SDK_INT
                + " (API " + Build.VERSION.SDK_INT + ")\n")
            writer.write("系统品牌: " + Build.BRAND + " / 指纹: " + Build.FINGERPRINT + "\n")
            writer.write(state())
            val cleared = clearedAt(context)
            writer.write(
                "\n---- 日志 ----\n" + if (cleared > 0) "（上次清空于 " + iso.format(Date(cleared)) + "，以下应为该时间之后的记录）\n" else "",
            )
            listOf("$FILE.1" to "更早的日志（滚动保留）", FILE to "当前日志").forEach { (candidate, title) ->
                val part = File(context.filesDir, candidate)
                if (part.isFile) {
                    writer.write("# " + title + " · " + candidate + "（" + part.length() / 1024 + " KiB）\n")
                    part.forEachLine { writer.write(it + "\n") }
                }
            }
        }
        return out
    }

    fun share(context: Context, file: File) {
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "HondaDash 诊断日志")
            clipData = ClipData.newRawUri("diagnostics", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // 从 Service 的 applicationContext 启动必须带 NEW_TASK，否则静默失败
        context.startActivity(Intent.createChooser(send, "导出日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

}
