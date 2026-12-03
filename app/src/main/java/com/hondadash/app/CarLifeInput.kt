package com.hondadash.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import com.hondadash.app.vendor.carlife.CarLifeLink
import io.github.shaonialife.carptocar.carlife.CarLifeHuClient
import java.util.concurrent.atomic.AtomicBoolean

/** A local head-unit session. Both inputs feed the same Honda video output. */
internal interface CarLifeInput {
    val canvasSize: Pair<Int, Int>
    fun connect(timeoutMs: Long)
    fun requestKeyframe()
    fun touch(action: Int, x: Int, y: Int): Boolean
    fun stop()
}

internal class LegacyCarLifeInput(
    callback: CarLifeLink.Callback,
    width: Int,
    height: Int,
    fps: Int,
) : CarLifeInput {
    private val link = CarLifeLink(callback, width, height, fps)

    override val canvasSize get() = link.canvasWidth to link.canvasHeight
    override fun connect(timeoutMs: Long) { link.connect(timeoutMs) }
    override fun requestKeyframe() { if (!link.isClosed) link.requestKeyframe() }
    override fun touch(action: Int, x: Int, y: Int) = link.touch(action, x, y)
    override fun stop() = link.stop()
}

internal class SamsungCarLifeInput(
    private val callback: CarLifeLink.Callback,
    width: Int,
    height: Int,
    fps: Int,
    onActualSize: (Int, Int) -> Unit,
) : CarLifeInput {
    private val closed = AtomicBoolean(false)
    private val media = CarLifePcmOutput(AudioAttributes.USAGE_MEDIA, callback::onState)
    private val navigation = CarLifePcmOutput(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, callback::onState)
    private val client = CarLifeHuClient(
        log = callback::onState,
        onVideoFrame = { bytes, _, timestampMs ->
            if (!closed.get()) callback.onVideoFrame(bytes, timestampMs / 1000)
        },
        onVideoParams = { w, h, rate -> if (!closed.get()) callback.onVideoInit(w, h, rate) },
        onStreamSize = { w, h -> if (!closed.get()) onActualSize(w, h) },
        onAudioFormat = media::configure,
        onAudioPcm = media::write,
        onTtsFormat = navigation::configure,
        onTtsPcm = navigation::write,
        connectTimeoutMs = 600,
        requestedFps = fps,
        initialWidth = width,
        initialHeight = height,
        allowInitial720pFallback = true,
        onControlDisconnected = {
            if (!closed.get()) callback.onClosed("三星 CarLife+ 已断开，请重新启动投屏")
        },
    )

    override val canvasSize get() = client.videoSize

    override fun connect(timeoutMs: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        try {
            while (!closed.get() && SystemClock.elapsedRealtime() < deadline) {
                if (CarLifeProbe.portOpen(7240, 150)) {
                    if (!closed.get() && !client.start() && !closed.get()) {
                        callback.onClosed("三星 CarLife+ 握手失败，请返回无线连接页后重试")
                    }
                    return
                }
                Thread.sleep(600)
            }
            if (!closed.get()) callback.onClosed("未等到三星车联，请进入「百度 CarLife+ → 无线连接」")
        } catch (error: Exception) {
            if (!closed.get()) callback.onClosed("三星 CarLife+ 连接失败 · ${error.message}")
        } finally {
            if (closed.get()) client.stop()
        }
    }

    override fun requestKeyframe() {
        if (!closed.get()) client.requestKeyFrame()
    }

    override fun touch(action: Int, x: Int, y: Int): Boolean {
        if (!client.isRunning || closed.get()) return false
        when (action) {
            MotionEvent.ACTION_DOWN -> client.touchDown(x, y)
            MotionEvent.ACTION_MOVE -> client.touchMove(x, y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> client.touchUp(x, y)
            else -> return false
        }
        return true
    }

    override fun stop() {
        if (!closed.compareAndSet(false, true)) return
        client.stop()
        navigation.close()
        media.close()
    }
}

/** The instrument displays video. CarLife PCM is played on the phone's active audio route. */
private class CarLifePcmOutput(private val usage: Int, private val log: (String) -> Unit) {
    private var track: AudioTrack? = null
    private var closed = false
    private var sampleRate = 0
    private var channels = 0

    @Synchronized
    fun configure(rate: Int, count: Int) {
        if (closed || rate !in 8_000..192_000 || count !in 1..2) return
        if (track != null && rate == sampleRate && count == channels) return
        release()
        val channelMask = if (count == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        runCatching {
            val minimum = AudioTrack.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0)
            val attributes = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(if (usage == AudioAttributes.USAGE_MEDIA) {
                    AudioAttributes.CONTENT_TYPE_MUSIC
                } else {
                    AudioAttributes.CONTENT_TYPE_SPEECH
                })
            if (Build.VERSION.SDK_INT >= 29) attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            val output = AudioTrack.Builder()
                .setAudioAttributes(attributes.build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(channelMask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minimum, rate * count * 2 / 5))
                .build()
            track = output
            check(output.state == AudioTrack.STATE_INITIALIZED)
            output.play()
            sampleRate = rate
            channels = count
        }.onFailure {
            release()
            log("本机 CarLife 音频初始化失败 · ${it.message}")
        }
    }

    @Synchronized
    fun write(data: ByteArray, size: Int) {
        val output = track ?: return
        val result = output.write(data, 0, size.coerceIn(0, data.size), AudioTrack.WRITE_NON_BLOCKING)
        if (result < 0) {
            log("本机 CarLife 音频写入失败 · $result")
            release()
        }
    }

    @Synchronized
    fun close() {
        closed = true
        release()
    }

    private fun release() {
        track?.let { output ->
            runCatching { output.pause() }
            output.release()
        }
        track = null
    }
}
