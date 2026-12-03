package com.hondadash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 加速前缀只作用于 GitHub 域名，且直连永远作为最后兜底。 */
class GithubFetchTest {
    private val apk = "https://github.com/gcjer/HondaDash/releases/download/v0.5.1/HondaDash-0.5.1.apk"

    @Test
    fun directFirstWhenAccelerationOff() {
        assertEquals(listOf(apk), GithubFetch.candidatesFor(apk, accelerated = false, last = "", mirrors = listOf("https://ghfast.top/")))
    }

    @Test
    fun mirrorsPrecedeDirectWhenAccelerationOn() {
        val list = GithubFetch.candidatesFor(apk, accelerated = true, last = "", mirrors = listOf("https://ghfast.top/"))
        assertEquals(listOf("https://ghfast.top/$apk", apk), list)
        assertTrue(list.last() == apk) // 直连兜底
    }

    @Test
    fun lastWorkingPrefixIsTriedFirst() {
        val list = GithubFetch.candidatesFor(apk, accelerated = true, last = "https://gh-proxy.com/",
            mirrors = listOf("https://ghfast.top/", "https://gh-proxy.com/"))
        assertEquals("https://gh-proxy.com/$apk", list.first())
        assertEquals(3, list.size)
        assertEquals(apk, list.last())
    }

    @Test
    fun nonGithubHostsAreNeverProxied() {
        for (url in listOf("https://example.com/a.apk", "https://cdn.example.org/releases/x.apk")) {
            assertEquals(listOf(url), GithubFetch.candidatesFor(url, accelerated = true, last = "https://ghfast.top/"))
        }
    }

    @Test
    fun labelsAreReadable() {
        assertEquals("直连 GitHub", GithubFetch.label(apk))
        assertEquals("ghfast.top 加速", GithubFetch.label("https://ghfast.top/$apk"))
    }
}
