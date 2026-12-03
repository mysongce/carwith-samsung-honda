package com.hondadash.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 读取 GitHub Releases 里的更新清单（`update.json`）。
 *
 * <p>清单本身始终从 GitHub 获取（直连，失败才走加速前缀），并且对内容做严格校验：
 * tag 必须等于 `v<versionName>`，附件里必须有清单与 APK，地址/大小/sha256 必须对得上。
 * APK 下载完还要再校验 sha256 与包签名，所以加速代理无法投毒。
 */
internal object AndroidUpdates {
    const val REPO = Brand.REPO
    private const val API = Brand.API
    private const val MANIFEST = "update.json"
    private const val DAY = 24 * 60 * 60 * 1000L
    private const val RETRY = 15 * 60 * 1000L
    private val safeTag = Regex("v[0-9]+(?:\\.[0-9]+){1,2}")
    private val safeApk = Regex("[a-zA-Z0-9._-]+\\.apk")
    private val digest = Regex("[a-fA-F0-9]{64}")

    data class Release(val tag: String, val name: String, val notes: String) {
        val url get() = "$REPO/releases/tag/$tag"
    }

    data class Update(
        val release: Release,
        val version: String,
        val build: Int,
        val minSdk: Int,
        val notes: String,
        val download: String,
        val sha256: String,
        val size: Long,
    )

    private data class Candidate(val release: Release, val assets: JSONArray)

    fun isDue(context: Context): Boolean {
        val next = context.getSharedPreferences("android_updates", Context.MODE_PRIVATE).getLong("next_check", 0)
        val now = System.currentTimeMillis()
        return next <= now || next - now > DAY
    }

    fun markChecked(context: Context, success: Boolean) {
        context.getSharedPreferences("android_updates", Context.MODE_PRIVATE).edit()
            .putLong("next_check", System.currentTimeMillis() + if (success) DAY else RETRY)
            .apply()
    }

    suspend fun inspect(context: Context): Update? = withContext(Dispatchers.IO) {
        val latest = JSONObject(GithubFetch.readText(context, "$API/latest", 1024 * 1024))
        candidate(latest)?.let { metadata(context, it) }
    }

    private fun candidate(entry: JSONObject): Candidate? {
        val tag = entry.getString("tag_name")
        if (entry.optBoolean("draft") || entry.optBoolean("prerelease") || !safeTag.matches(tag)) return null
        val assets = entry.optJSONArray("assets") ?: return null
        if (assets.asset(MANIFEST) == null) return null
        return Candidate(Release(tag, entry.optString("name", tag), entry.optString("body")), assets)
    }

    private fun metadata(context: Context, candidate: Candidate): Update {
        val tag = candidate.release.tag
        val manifest = checkNotNull(candidate.assets.asset(MANIFEST))
        val manifestUrl = "$REPO/releases/download/$tag/$MANIFEST"
        check(manifest.getString("browser_download_url") == manifestUrl && manifest.getLong("size") in 1..131_072) {
            "更新清单地址或大小无效"
        }
        val json = JSONObject(GithubFetch.readText(context, manifestUrl, 131_072))
        val version = json.getString("versionName")
        val build = json.getInt("versionCode")
        val minSdk = json.optInt("minSdk", 26)
        val apk = json.getString("apkName")
        val sha256 = json.getString("sha256")
        check(
            tag == "v$version" &&
                build > 0 && minSdk >= 26 && safeApk.matches(apk) && digest.matches(sha256)
        ) { "更新清单内容无效" }
        val download = "$REPO/releases/download/$tag/$apk"
        val asset = checkNotNull(candidate.assets.asset(apk)) { "发布中缺少 APK 附件" }
        val assetDigest = asset.optString("digest")
        val size = asset.getLong("size")
        check(
            asset.getString("browser_download_url") == download && size > 0 &&
                (!json.has("size") || json.getLong("size") == size) &&
                (assetDigest.isBlank() || assetDigest == "null" || assetDigest.equals("sha256:$sha256", true))
        ) { "APK 附件与更新清单不一致" }
        return Update(candidate.release, version, build, minSdk, json.optString("notes"), download, sha256, size)
    }

    private fun JSONArray.asset(name: String): JSONObject? =
        (0 until length()).map { getJSONObject(it) }.singleOrNull { it.optString("name") == name }
}
