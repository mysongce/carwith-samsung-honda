package com.hondadash.app

import android.content.Context

/**
 * CarLife 手机端（Car+ 内的组件）**只认白名单里的画布尺寸**。
 *
 * 依据：另一个 Android 移植项目（Andrew8102/CarWithin-for-android）的注释——
 * CarLife 的 `HU_VIDEO_INIT` 只接受 848×480 / 800×480 / 1280×720 这类标准尺寸，
 * 非白名单尺寸会被忽略并回落到它自己的画布（我们实测：请求 480×640 → 回 768×432）。
 *
 * 所以「让 CarLife 按仪表比例重排 UI」能不能做到，取决于白名单里有没有竖屏尺寸。
 * 这需要实测：[CanvasProbe] 会逐个请求并把 MD 的真实回包打出来，命中的尺寸会被记住。
 */
internal object CarLifeCanvases {
    private const val PREFS = "carlife_canvas"
    private const val WIDTH = "width"
    private const val HEIGHT = "height"

    /** 候选：横向标准尺寸 + 常见竖屏尺寸。 */
    val CANDIDATES: List<Pair<Int, Int>> = listOf(
        480 to 640, 480 to 800, 540 to 960, 600 to 1024, 720 to 1280, 800 to 1280, 1080 to 1920,
        848 to 480, 800 to 480, 768 to 432, 1024 to 600, 1280 to 720,
    )

    /** 没有任何实测结果时的兜底：CarNine 在真机上验证过 848×480。 */
    private val FALLBACK = 848 to 480

    fun saved(context: Context): Pair<Int, Int>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val width = prefs.getInt(WIDTH, 0)
        val height = prefs.getInt(HEIGHT, 0)
        return if (width >= 64 && height >= 64) width to height else null
    }

    fun remember(context: Context, width: Int, height: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(WIDTH, width).putInt(HEIGHT, height).apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /**
     * 优先用探测确认被接受的尺寸，其次**直接用仪表上报的分辨率**（Car+ 智慧车载里可以自定义，
     * 把它设成同一个值，CarLife 就会按这个比例重排 UI），最后才兜底 848×480。
     */
    fun preferred(context: Context, dashWidth: Int, dashHeight: Int): Pair<Int, Int> {
        saved(context)?.let { return it }
        if (dashWidth >= 240 && dashHeight >= 240) return (dashWidth and 1.inv()) to (dashHeight and 1.inv())
        return FALLBACK
    }
}
