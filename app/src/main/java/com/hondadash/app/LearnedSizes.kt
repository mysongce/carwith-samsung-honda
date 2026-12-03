package com.hondadash.app

/**
 * 仪表尺寸的自动学习记录。
 *
 * <p>只有「仪表真的开始拉帧」之后才写入——协商成功但没出画的比例可能是错的。
 * 记录按「型号 + 仪表 HUID」保存，多台车机互不污染；下次连接时把它当作回包尺寸上限，
 * 于是换车机不需要改代码，同一台车机也不会因为偶发上报异常而永久变错（可清除）。
 */
internal object LearnedSizes {
    private const val PREFS = "pxc_learned"

    data class Learned(val huid: String, val name: String, val width: Int, val height: Int, val at: Long)

    /** 记录格式：宽x高，例如 480x624。 */
    fun format(width: Int, height: Int) = "${width}x$height"

    /** 解析并校验：偶数、64–1920；任何不合规都返回 null（宁可不学，也不学坏）。 */
    fun parse(text: String?): Pair<Int, Int>? {
        if (text == null) return null
        val parts = text.trim().lowercase().split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        if (width < 64 || height < 64 || width > 1920 || height > 1920) return null
        if (width % 2 != 0 || height % 2 != 0) return null
        return width to height
    }

    fun remember(context: android.content.Context, huid: String, name: String, width: Int, height: Int) {
        if (parse(format(width, height)) == null) return
        val label = if (name.isBlank() || name == "-") huid.take(12) else name
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
            .putString("size.$huid", format(width, height))
            .putString("name.$huid", label)
            .putLong("at.$huid", System.currentTimeMillis())
            .putString("last", "${format(width, height)}|$huid|$label")
            .apply()
    }

    /** 最近一次成功出画的尺寸，用作下次的上限。 */
    fun lookup(context: android.content.Context): Learned? {
        val prefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        val raw = prefs.getString("last", null) ?: return null
        val parts = raw.split('|')
        val size = parse(parts.getOrNull(0)) ?: return null
        val huid = parts.getOrNull(1).orEmpty()
        return Learned(huid, parts.getOrNull(2).orEmpty(), size.first, size.second,
            prefs.getLong("at.$huid", 0))
    }

    fun clear(context: android.content.Context) {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().clear().apply()
    }

}
