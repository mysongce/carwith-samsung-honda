package com.hondadash.app

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 本机车联 App 的探测。
 *
 * <p>HondaDash 的 CarLife 会话是「假装车机」去连本机 `127.0.0.1` 上的车联组件，
 * 协议按 **OPPO Car+** 逆向。这里只列**用户能启动的车联 App**：
 *
 * <ul>
 *   <li>`com.oplus.ocar` —— OPPO / 一加 的「Car+ 车联」（首选，智慧车载里可自定义分辨率）；</li>
 *   <li>`com.baidu.carlife` —— 百度 CarLife 独立 App（若用户自己装了）。</li>
 * </ul>
 *
 * <p>刻意**不列** `com.baidu.carlife.oppo` 之类的包：那是 Car+ 内部的 CarLife 模块，
 * 没有启动入口，列出来只会让人以为可以单独用。
 */
internal object CarLifeSource {

    data class Component(val packageName: String, val title: String, val activity: String? = null, val samsung: Boolean = false)

    const val SAMSUNG_PACKAGE = "com.samsung.android.carlink"
    const val SAMSUNG_ENGINE = "com.baidu.carlife.samsung"
    const val SAMSUNG_WIRELESS_ACTION = "com.samsung.android.carlink.carlife.WIRELESS_CONNECT"
    private const val SAMSUNG_WIRELESS_ACTIVITY =
        "com.samsung.android.carlink.connection.activity.CarLinkWirelessConnectActivity"

    private val CANDIDATES = listOf(
        Component(SAMSUNG_PACKAGE, "三星车联 / 百度 CarLife+", samsung = true),
        Component("com.oplus.ocar", "OPPO Car+", "com.oplus.ocar.CarlifeActivity"),
        Component("com.baidu.carlife", "百度 CarLife", null),
    )

    /** 只返回「装了且能启动」的车联 App。 */
    fun installed(context: Context): List<Component> = CANDIDATES.filter { launchable(context, it) }

    fun primary(context: Context): Component? = installed(context).firstOrNull()

    /** 首页副标题用。 */
    fun describe(context: Context): String =
        primary(context)?.title ?: "未检测到可用的车联 App"

    fun launchSamsungWireless(context: Context): Intent? {
        // 该入口的过滤器没有 CATEGORY_DEFAULT，需要指定 Activity。
        val intent = Intent(SAMSUNG_WIRELESS_ACTION).setClassName(SAMSUNG_PACKAGE, SAMSUNG_WIRELESS_ACTIVITY)
        return startSamsungActivity(context, intent)
    }

    private fun startSamsungActivity(context: Context, intent: Intent): Intent? {
        val activity = context.packageManager.resolveActivity(intent, 0)?.activityInfo
        if (activity?.packageName != SAMSUNG_PACKAGE || !activity.exported || !activity.enabled) return null
        return if (runCatching { context.startActivity(intent) }.isSuccess) intent else null
    }

    fun launch(context: Context, component: Component): Intent? {
        if (component.samsung) {
            launchSamsungWireless(context)?.let { return it }
            val settings = Intent(Intent.ACTION_VIEW, Uri.parse("carlink://com.samsung.carlink/setting"))
                .setPackage(SAMSUNG_PACKAGE)
            startSamsungActivity(context, settings)?.let { return it }
        }
        val direct = component.activity?.let {
            Intent().setComponent(android.content.ComponentName(component.packageName, it))
        }
        if (direct != null && runCatching { context.startActivity(direct) }.isSuccess) return direct
        val menu = context.packageManager.getLaunchIntentForPackage(component.packageName)
        if (menu != null && runCatching { context.startActivity(menu) }.isSuccess) return menu
        return null
    }

    fun launchAny(context: Context): Intent? {
        for (component in installed(context)) {
            launch(context, component)?.let { return it }
        }
        return null
    }

    private fun launchable(context: Context, component: Component): Boolean {
        val present = runCatching {
            context.packageManager.getPackageInfo(component.packageName, 0).applicationInfo?.enabled == true
        }.getOrDefault(false)
        if (!present) return false
        if (component.samsung) return true // 即使系统版本没有公开捷径，仍可经手机设置手动进入。
        if (component.activity != null) return true
        return runCatching { context.packageManager.getLaunchIntentForPackage(component.packageName) != null }
            .getOrDefault(false)
    }
}
