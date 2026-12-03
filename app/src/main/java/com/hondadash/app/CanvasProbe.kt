package com.hondadash.app

import android.content.Context
import com.hondadash.app.vendor.carlife.CarLifeLink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * CarLife 画布探测：逐个请求候选尺寸，看 MD（Car+ 内的 CarLife 组件）到底接受哪些。
 *
 * 每一轮都重新连一次 7 个端口并走完握手（约 1~2 秒），拿到 `MD_VIDEO_INIT_DONE` 就立刻断开。
 * 需要 Car+ 已经在跑（设置 → 诊断 → CarLife 端口应为 7/7），否则全部会记成「无回应」。
 *
 * 目的：CarLife 只认白名单尺寸，如果白名单里有竖屏尺寸，就能让它按仪表的比例重排 UI，
 * 从根上解决「16:9 横画面塞进 3:4 竖屏」的变形/黑边问题。
 */
internal object CanvasProbe {

    data class Result(val requested: Pair<Int, Int>, val actual: String, val honored: Boolean)

    /** 阻塞执行，请在后台线程调用。 */
    fun probe(context: Context, fps: Int = 30, onLine: (String) -> Unit): List<Result> {
        val results = mutableListOf<Result>()
        val open = CarLifeProbe.open()
        if (open.size < CarLifeProbe.PORTS.size) {
            onLine("CarLife 端口只有 ${open.size}/${CarLifeProbe.PORTS.size}，探测中止。")
            onLine("请先：首页点「启动 Honda CarLife」→ 在 Car+ 里进到 CarLife 界面 → 回本页确认端口 7/7 → 再探测。")
            return results
        }
        onLine("端口 7/7，开始逐个请求候选画布…")
        for ((width, height) in CarLifeCanvases.CANDIDATES) {
            if (CarLifeProbe.open().size < CarLifeProbe.PORTS.size) {
                onLine("端口已关闭，探测停止（已试 ${results.size} 个）。重新进一次 Car+ 后可再探。")
                break
            }
            val done = CountDownLatch(1)
            val reported = AtomicReference<Pair<Int, Int>?>(null)
            val actual = AtomicReference<String?>(null)
            val lastState = AtomicReference("未开始")
            val link = CarLifeLink(
                object : CarLifeLink.Callback {
                    override fun onState(state: String) {
                        lastState.set(state)
                    }

                    override fun onVideoInit(w: Int, h: Int, f: Int) {
                        reported.set(w to h)
                        actual.set("${w}×$h@$f")
                        done.countDown()
                    }

                    override fun onVideoFrame(data: ByteArray, timestampSec: Long) = Unit
                    override fun onClosed(reason: String) = done.countDown()
                },
                width,
                height,
                fps,
            )
            try {
                link.connect(6_000)
                done.await(8, TimeUnit.SECONDS)
            } catch (_: Exception) {
                // 连不上就记为无回应
            } finally {
                runCatching { link.stop() }
            }
            val got = actual.get() ?: ("无回应（最后一步：" + lastState.get() + "）")
            val honored = reported.get()?.let { it.first == width && it.second == height } == true
            onLine("请求 ${width}×$height → $got" + if (honored) "  ✅ 接受" else "")
            results += Result(width to height, got, honored)
            Thread.sleep(600)
        }
        // 优先记住被接受的竖屏尺寸（能从根上解决比例问题）；没有就记住任意被接受的尺寸
        val portrait = results.firstOrNull { it.honored && it.requested.first < it.requested.second }
        (portrait ?: results.firstOrNull { it.honored })?.let { winner ->
            CarLifeCanvases.remember(context, winner.requested.first, winner.requested.second)
            onLine(
                "已记住 CarLife 画布：${winner.requested.first}×${winner.requested.second}"
                    + if (winner === portrait) "（竖屏，CarLife 会按它重排 UI）" else "（横屏）",
            )
        }
        return results
    }
}
