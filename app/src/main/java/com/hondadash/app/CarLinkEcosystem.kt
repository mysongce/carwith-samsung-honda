package com.hondadash.app

import android.content.Context

/**
 * 车联生态识别：告诉你这台手机装的是哪一类车联，以及**能不能用**。
 *
 * <p>现实情况（决定了这个 App 的能力边界）：
 * <ul>
 *   <li><b>CarLife（百度）</b>：OPPO/一加 的 Car+ 用的就是它，HU 侧协议已逆向，本项目支持；</li>
 *   <li><b>ICCOA CarLink</b>：小米 CarWith、vivo Jovi InCar 走这套，协议实现在闭源
 *       `icar-sdk.dex`（公开项目只有签名桩），没有 SDK 无法实现；</li>
 *   <li><b>HiCar</b>：华为私有协议 + 需华为认证 SDK，无法实现。</li>
 * </ul>
 *
 * <p>包名是「尽力而为」的：系统里没有就什么都不显示，识别到了则明确标注可用性，
 * 避免用户以为是配置问题而反复折腾。
 */
internal object CarLinkEcosystem {

    enum class Kind(val title: String) { CARLIFE("CarLife（百度）"), ICCOA("ICCOA CarLink"), HICAR("HiCar（华为）"), OTHER("其它") }

    data class Entry(
        val packageName: String,
        val title: String,
        val kind: Kind,
        val usable: Boolean,
        val note: String,
    )

    private val KNOWN = listOf(
        Entry(CarLifeSource.SAMSUNG_PACKAGE, "三星车联", Kind.CARLIFE, true,
            "请进入三星车联 → 百度 CarLife+ → 无线连接；以实际握手和首帧为准"),
        Entry(CarLifeSource.SAMSUNG_ENGINE, "三星内置百度 CarLife+ 组件", Kind.CARLIFE, false,
            "由三星车联启动"),
        Entry("com.oplus.ocar", "OPPO Car+", Kind.CARLIFE, true,
            "可用。CarLife 内核由 Car+ 提供；分辨率在 Car+ → 智慧车载 → 自定义分辨率 里设成车机尺寸"),
        Entry("com.baidu.carlife", "百度 CarLife（独立版）", Kind.CARLIFE, true,
            "可用。打开后进「车机互联」让它开始监听 7 个端口"),
        Entry("com.baidu.carlife.oppo", "Car+ 内置 CarLife 模块", Kind.CARLIFE, false,
            "不能单独启动：它由 Car+ 通过 AIDL 调用，画布也由 Car+ 决定"),
        Entry("com.xiaomi.carwith", "小米 CarWith", Kind.ICCOA, false,
            "协议在闭源 icar-sdk.dex，没有 SDK 无法实现（不是配置问题）"),
        Entry("com.miui.carwith", "小米 CarWith", Kind.ICCOA, false,
            "协议在闭源 icar-sdk.dex，没有 SDK 无法实现"),
        Entry("com.vivo.incar", "vivo Jovi InCar", Kind.ICCOA, false,
            "协议在闭源 icar-sdk.dex，没有 SDK 无法实现"),
        Entry("com.vivo.car.networking", "vivo Jovi InCar", Kind.ICCOA, false,
            "协议在闭源 icar-sdk.dex，没有 SDK 无法实现"),
        Entry("com.huawei.hicar", "华为 HiCar", Kind.HICAR, false,
            "华为私有协议 + 需华为认证 SDK，无法实现"),
        Entry("com.huawei.auto", "华为 HiCar", Kind.HICAR, false,
            "华为私有协议 + 需华为认证 SDK，无法实现"),
    )

    fun detected(context: Context): List<Entry> = KNOWN.filter { present(context, it.packageName) }

    fun usable(context: Context): List<Entry> = detected(context).filter { it.usable }

    /** 诊断/导出用的多行说明。 */
    fun report(context: Context): String {
        val found = detected(context)
        return buildString {
            if (found.isEmpty()) {
                appendLine("车联生态：未检测到已知车联 App（本机需要 OPPO Car+ 或百度 CarLife）")
            } else {
                found.forEach { entry ->
                    appendLine("车联生态：" + entry.title + "（" + entry.kind.title + "，" + entry.packageName + "）"
                        + (if (entry.usable) " ✅ 可用" else " ❌ 不可用") + " —— " + entry.note)
                }
            }
            appendLine("说明：本应用只实现 CarLife 的 HU 侧协议；ICCOA（小米/ vivo）与 HiCar 协议闭源，暂无法支持。")
        }.trim()
    }

    private fun present(context: Context, packageName: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess
}
