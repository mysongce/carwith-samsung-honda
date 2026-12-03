package com.hondadash.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.SystemClock
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 本机车联组件的探测与调试工具。
 *
 * <p>HondaDash 的 CarLife 会话是「假装车机」去连本机 `127.0.0.1` 上的 7 个端口，
 * 协议按 **OPPO Car+** 逆向。换厂商（小米 CarWith / vivo Jovi InCar 等）走的是 ICCOA CarLink，
 * 协议实现在闭源 `icar-sdk.dex` 里，公开仓库只有桩，所以这里不做协议猜测，
 * 只提供两件事：**端口是否在监听**、**哪个 Activity 能让端口打开**。
 *
 * <p>思路来自归档项目 Andrew8102/CarWithin-for-android 的 CarAppLauncher：
 * 未导出的组件 `resolveActivity` 恒为 null，但直接 `startActivity` 常常仍能拉起；
 * 厂商组件的入口类名会随版本变化，所以要枚举 + 逐个试 + 轮询端口。
 */
internal object CarLifeProbe {

    /** CarLife 车机端协议的 7 个端口。 */
    val PORTS = intArrayOf(7240, 8240, 9240, 9241, 9242, 9340, 9440)

    fun open(timeoutMs: Int = 150): List<Int> = PORTS.filter { portOpen(it, timeoutMs) }

    fun portOpen(port: Int, timeoutMs: Int = 150): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }

    fun describe(open: List<Int> = open()): String {
        val detail = PORTS.joinToString(" ") { if (it in open) "$it✓" else "$it✗" }
        return "${open.size}/${PORTS.size} · $detail"
    }

    /** 枚举某个包声明的全部 Activity（未导出也列出来，标注出来）。 */
    fun activities(context: Context, packageName: String): List<ActivityEntry> {
        val info: PackageInfo = runCatching {
            context.packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_ACTIVITIES)
        }.getOrNull() ?: return emptyList()
        val enabled = runCatching {
            context.packageManager.getPackageInfo(packageName, 0).applicationInfo?.enabled != false
        }.getOrDefault(true)
        return info.activities.orEmpty().map { activity ->
            ActivityEntry(
                packageName = packageName,
                className = activity.name,
                exported = activity.exported,
                enabled = enabled && activity.enabled,
                candidate = isCandidate(activity.name),
            )
        }
    }

    data class ActivityEntry(
        val packageName: String,
        val className: String,
        val exported: Boolean,
        val enabled: Boolean,
        val candidate: Boolean,
    )

    /** 名字里含这些字样的大概率就是车联/投屏入口。 */
    private fun isCandidate(name: String): Boolean {
        val lower = name.lowercase()
        return listOf("carlife", "carplay", "cast", "mirror", "link", "projection", "ocar")
            .any { lower.contains(it) }
    }

    /** 直接 startActivity（不做 resolveActivity 门禁，未导出组件也能尝试）。 */
    fun launch(context: Context, entry: ActivityEntry): Boolean = runCatching {
        context.startActivity(
            Intent().setComponent(android.content.ComponentName(entry.packageName, entry.className))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess

    /**
     * 逐个尝试候选 Activity，直到 7 个端口全部监听。
     *
     * @return 成功的 Activity；都没成功返回 null（并已把过程写进 [log]）。
     */
    fun enterCarLife(
        context: Context,
        packageName: String,
        log: (String) -> Unit,
        waitPerActivityMs: Long = 3_000,
        pollMs: Long = 400,
    ): ActivityEntry? {
        val all = activities(context, packageName)
        if (all.isEmpty()) {
            log("$packageName 没有可枚举的 Activity（可能被系统隐藏）")
            return null
        }
        log("$packageName 共 ${all.size} 个 Activity，端口当前 " + describe())
        val ordered = all.filter { it.candidate && it.enabled } + all.filter { !(it.candidate && it.enabled) }
        for (entry in ordered.take(8)) {
            log("尝试启动 ${entry.className}" + if (entry.exported) "" else "（未导出）")
            if (!launch(context, entry)) {
                log("  启动被系统拒绝")
                continue
            }
            val deadline = SystemClock.elapsedRealtime() + waitPerActivityMs
            while (SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(pollMs)
                if (open().size == PORTS.size) {
                    log("  ✓ 7/7 端口全部监听，入口就是它：${entry.className}")
                    return entry
                }
            }
            log("  端口仍为 " + describe())
        }
        log("没有任何入口让 7 个端口全部打开：" + describe())
        return null
    }
}
