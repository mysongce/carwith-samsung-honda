package com.hondadash.app

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub 访问（国内网络经常很慢/被墙），支持用公共加速前缀中转。
 *
 * <p>安全边界：**代理只负责传输，不负责可信**。
 * 更新清单仍直连 `api.github.com` 获取，APK 下载后才做
 * sha256 校验（见 [UpdateInstaller]）与「签名与已安装版本一致」校验，
 * 所以代理即使作恶也只能让下载失败，无法让我们安装别的包。
 */
internal object GithubFetch {
    private const val PREFS = "github_fetch"
    private const val ACCELERATE = "accelerate"
    private const val LAST_PREFIX = "last_prefix"

    /** 加速前缀：拼在完整 GitHub URL 前面，例如 https://ghfast.top/https://github.com/... */
    private val MIRRORS = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
    )

    private val PROXIED_HOSTS = listOf(
        "https://github.com/",
        "https://api.github.com/",
        "https://raw.githubusercontent.com/",
        "https://objects.githubusercontent.com/",
    )

    fun accelerated(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ACCELERATE, true)

    fun setAccelerated(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ACCELERATE, enabled).apply()
    }

    /** 依次尝试的完整 URL 列表：上次成功的优先，其次其它加速前缀，直连兜底。 */
    fun candidates(context: Context, url: String): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getString(LAST_PREFIX, "") ?: ""
        return candidatesFor(url, accelerated(context), last, MIRRORS)
    }

    /** 纯函数版本，便于单测：只对 GitHub 域名加前缀。 */
    internal fun candidatesFor(url: String, accelerated: Boolean, last: String, mirrors: List<String> = MIRRORS): List<String> {
        if (PROXIED_HOSTS.none { url.startsWith(it) }) return listOf(url)
        if (!accelerated) return listOf(last + url)
        val prefixes = buildList {
            if (last.isNotEmpty()) add(last)
            addAll(mirrors.filter { it != last })
            add("")
        }
        return prefixes.map { prefix -> prefix + url }.distinct()
    }

    fun remember(context: Context, url: String, applied: String) {
        val prefix = if (applied == url) "" else applied.removeSuffix(url)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(LAST_PREFIX, prefix).apply()
    }

    fun label(url: String): String = when {
        url.startsWith("https://ghfast.top/") -> "ghfast.top 加速"
        url.startsWith("https://gh-proxy.com/") -> "gh-proxy 加速"
        else -> "直连 GitHub"
    }

    /** 依次尝试所有候选地址，返回第一个成功的结果。 */
    fun <T> withFallback(context: Context, url: String, block: (String) -> T): T {
        var lastError: Exception? = null
        for (candidate in candidates(context, url)) {
            try {
                val value = block(candidate)
                remember(context, url, candidate)
                return value
            } catch (failure: Exception) {
                lastError = failure
                Diagnostics.append(context, "更新下载：${label(candidate)} 失败（${failure.message ?: failure.javaClass.simpleName}）")
            }
        }
        throw lastError ?: IOException("没有可用的下载地址")
    }

    /** 简单 GET，带大小上限与超时；用于读取更新清单。 */
    fun readText(context: Context, url: String, limit: Int): String = withFallback(context, url) { candidate ->
        val connection = (URL(candidate).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", Brand.NAME + "/" + BuildConfig.VERSION_NAME)
        }
        try {
            val code = connection.responseCode
            if (code != 200) throw IOException("HTTP $code")
            connection.inputStream.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8 * 1024)
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (buffer.size() + read > limit) throw IOException("响应超出大小限制")
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray().toString(Charsets.UTF_8)
            }
        } finally {
            connection.disconnect()
        }
    }
}
