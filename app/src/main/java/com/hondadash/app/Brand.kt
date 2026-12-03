package com.hondadash.app

/**
 * 品牌与仓库常量集中在这里：改品牌只需动本文件 + res/values/strings.xml + 图标资源。
 * 详见仓库根目录 BRANDING.md。
 */
internal object Brand {
    const val NAME = "三星本田投屏"
    const val TAGLINE = "三星车联 → 本田原厂仪表"
    const val LOG_TAG = "HondaDash"

    /** 本 fork 自己的仓库（自更新、关于页、版本记录都读这里）。 */
    const val GITHUB_SLUG = "mysongce/carwith-samsung-honda"
    const val REPO = "https://github.com/" + GITHUB_SLUG
    const val API = "https://api.github.com/repos/" + GITHUB_SLUG + "/releases"

    /** 上游项目：协议实现来自这里，AGPL-3.0 要求保留出处。 */
    const val UPSTREAM = "https://github.com/xmz28/CarWithin"

    /** 关于页的抖音入口：优先唤起抖音 App 搜索，没装则用网页搜索。 */
    const val DOUYIN_NAME = "贝贝南瓜狗"
    val DOUYIN_URL: String
        get() = "https://www.douyin.com/search/" + java.net.URLEncoder.encode(DOUYIN_NAME, "UTF-8")
}
