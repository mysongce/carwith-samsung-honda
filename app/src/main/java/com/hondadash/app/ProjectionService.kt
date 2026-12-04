package com.hondadash.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Surface
import com.hondadash.app.vendor.carlife.CarLifeLink
import com.hondadash.app.vendor.media.H264Decoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

internal const val VISIBLE_LOG_LIMIT = 300
internal const val PROJECTION_PREFERENCES = "projection"
internal const val AUTO_START_PROJECTION = "auto_start_projection"

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val savedHotspot: String? = null,
    val autoStartProjection: Boolean = false,
    val carLifeRunning: Boolean = false,
    /** CarLife 画面（协商结果）。 */
    val width: Int = 480,
    val height: Int = 624,
    /** 仪表画布（回包尺寸，默认 480×624，出画后按学习结果更新）。 */
    val dashWidth: Int = 480,
    val dashHeight: Int = 624,
    val outputRunning: Boolean = false,
    val exitSeconds: Int? = null,
    val stopping: Boolean = false,
    val exitRequested: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = 20,
    val learned: String = "",
    val scale: StreamProfile.Scale = StreamProfile.Scale.FIT,

    val logs: List<String> = emptyList(),
)

/**
 * 前台服务：持有本机 CarLife 会话、仪表路由与投屏会话。
 *
 * <p>只有一条投屏路径——本田 PXC：仪表开热点、手机加入，会话自己监听 10920/10921/10922。
 */
class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private var previewSurface: Surface? = null
    private var route: Route? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var localWifiCallback: ConnectivityManager.NetworkCallback? = null
    private var systemWifiCallback: ConnectivityManager.NetworkCallback? = null
    private val wifiStore by lazy { InstrumentWifiStore(this) }
    private var savedWifi: InstrumentWifiStore.Hotspot? = null
    private var wifiAttempt = 0
    private val wifiRetry = Runnable {
        mutableState.update { it.copy(connecting = false) }
        attemptSavedWifi()
    }
    private var source: CarLifeSession? = null
    private var output: InstrumentOutput? = null
    private var foreground = false
    private val projectionWakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:projection")
    }
    private var autoOutput = false
    private var projectedRoute: Route? = null
    private var exitDeadline = 0L
    private val exitTick = Runnable { updateExitCountdown() }
    private val stopTimeout = Runnable {
        record("等待三星车联断开超时，结束本地投屏")
        completeExit()
    }
    private val settings by lazy { getSharedPreferences(PROJECTION_PREFERENCES, MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        savedWifi = runCatching { wifiStore.load() }.onFailure {
            record("仪表热点配置无法读取，请重新输入热点名和密码")
        }.getOrNull()
        mutableState.update {
            it.copy(
                savedHotspot = savedWifi?.ssid,
                autoStartProjection = settings.getBoolean(AUTO_START_PROJECTION, false),
                fps = settings.getInt("fps", 20).takeIf { fps -> fps in listOf(20, 25, 30) } ?: 20,
                // 预览框和向 CarLife 申请的画布都用仪表的纵横比（本田常见 3:4 竖屏）
                width = HondaProfile.profile.width(),
                height = HondaProfile.profile.height(),
                dashWidth = HondaProfile.profile.width(),
                dashHeight = HondaProfile.profile.height(),
                learned = learnedLabel(),
                scale = when (settings.getString("scale", StreamProfile.Scale.FIT.name)) {
                    StreamProfile.Scale.CROP.name -> StreamProfile.Scale.CROP
                    StreamProfile.Scale.STRETCH.name -> StreamProfile.Scale.STRETCH
                    else -> StreamProfile.Scale.FIT
                },
            )
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> stopAndExit()
            CANCEL_EXIT -> {
                cancelAutoExit()
                if (!foreground) stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------ 仪表路由

    /**
     * 本田仪表自己开热点、手机加入，所以不需要扫描：直接取当前 Wi-Fi 的本机 IPv4 与网关（.1）。
     * 对应 iOS 端 PxcConnection.gateway(for:)。
     */
    internal fun connectWifi() {
        if (state.value.connecting) return
        record(WifiRoute.describe(this))
        mutableState.update { it.copy(connecting = true, connection = "正在读取当前 Wi-Fi…") }
        runCatching { WifiRoute.current(this) }
            .onSuccess {
                applyRoute(it, "当前 Wi-Fi")
                watchSystemWifi(it)
            }
            .onFailure { reportWifiFailure(it.message ?: "无法使用当前 Wi-Fi") }
    }

    internal fun connectLocalWifi(ssid: String, password: String) {
        connectLocalWifi(InstrumentWifiStore.Hotspot(ssid, password), saveOnConnect = true)
    }

    internal fun connectSavedWifi() {
        if (state.value.connecting || route != null) return
        wifiAttempt = 0
        attemptSavedWifi()
    }

    private fun attemptSavedWifi() {
        val hotspot = savedWifi ?: return
        if (Build.VERSION.SDK_INT < 29 || state.value.connecting || route != null) return
        if (state.value.exitRequested) return
        stopWatchingSystemWifi()
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
            else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            reportWifiFailure("请在「仪表」页重新授权热点连接")
            return
        }
        wifiAttempt++
        connectLocalWifi(hotspot, saveOnConnect = false)
    }

    private fun connectLocalWifi(hotspot: InstrumentWifiStore.Hotspot, saveOnConnect: Boolean) {
        if (Build.VERSION.SDK_INT < 29 || state.value.connecting || route != null) return
        mutableState.update { it.copy(connecting = true, connection = "正在连接仪表热点 ${hotspot.ssid}…") }
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var shouldSave = saveOnConnect

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (localWifiCallback !== this) return
                val next = runCatching { WifiRoute.fromLinkProperties(network, properties) }
                    .getOrNull() ?: return
                applyRoute(next, "仅本地 Wi-Fi")
                if (shouldSave) {
                    shouldSave = false
                    runCatching { wifiStore.save(hotspot) }.onSuccess {
                        savedWifi = hotspot
                        mutableState.update { it.copy(savedHotspot = hotspot.ssid) }
                        record("已保存仪表热点 ${hotspot.ssid}")
                    }.onFailure { record("仪表热点已连接，但热点配置保存失败") }
                }
            }

            override fun onUnavailable() {
                if (localWifiCallback !== this) return
                localWifiFailed("仪表热点连接未完成 · 请确认仪表热点已打开", retry = !saveOnConnect)
            }

            override fun onLost(network: Network) {
                if (localWifiCallback !== this) return
                if (route == null) localWifiFailed("获取仪表网络地址前热点已断开", retry = !saveOnConnect)
                else onWifiLost(network)
            }
        }
        localWifiCallback = callback
        runCatching {
            val specifier = WifiNetworkSpecifier.Builder().setSsid(hotspot.ssid).apply {
                if (hotspot.password.isNotEmpty()) setWpa2Passphrase(hotspot.password)
            }.build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val timeout = when {
                saveOnConnect -> 30_000
                exitDeadline != 0L -> 4_000
                else -> 12_000
            }
            connectivity.requestNetwork(request, callback, main, timeout)
            main.postDelayed({
                if (localWifiCallback === callback && route == null) {
                    localWifiFailed("等待仪表热点分配网络地址超时", retry = !saveOnConnect)
                }
            }, timeout.toLong())
        }.onFailure { error ->
            closeLocalWifi()
            reportWifiFailure("仪表热点连接请求失败 · ${error.javaClass.simpleName}")
        }
    }

    private fun localWifiFailed(message: String, retry: Boolean) {
        closeLocalWifi()
        val delay = wifiAttempt * 1_000L
        if (retry && wifiAttempt < 3 && !state.value.exitRequested &&
            (exitDeadline == 0L || SystemClock.elapsedRealtime() + delay < exitDeadline)
        ) {
            val next = wifiAttempt + 1
            val status = "仪表热点连接未完成 · 即将第 $next 次尝试（共 3 次）"
            record("$message；$status")
            mutableState.update { it.copy(connecting = true, connection = status) }
            main.postDelayed(wifiRetry, delay)
        } else {
            reportWifiFailure(message)
        }
    }

    private fun applyRoute(next: Route, mode: String) {
        clearExitCountdown()
        val changed = next != route
        if (changed) {
            stopOutput()
            route = next
            record("仪表路由（$mode）：$next")
            if (localWifiCallback != null) record(WifiRoute.describe(this))
        }
        mutableState.update {
            it.copy(connected = true, connecting = false, connection = "已连接 ${next.name()}（$mode）")
        }
        if (changed) tryStartAutoOutput()
        releaseForegroundIfIdle()
    }

    private fun reportWifiFailure(message: String) {
        record(message)
        mutableState.update { it.copy(connecting = false, connected = route != null, connection = message) }
    }

    private fun closeLocalWifi() {
        val callback = localWifiCallback ?: return
        localWifiCallback = null
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private fun watchSystemWifi(target: Route) {
        stopWatchingSystemWifi()
        val network = target.network() ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(lost: Network) {
                if (systemWifiCallback === this && lost == network) onWifiLost(lost)
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        runCatching { connectivity.registerNetworkCallback(request, callback, main) }
            .onSuccess {
                systemWifiCallback = callback
                if (connectivity.getLinkProperties(network) == null) onWifiLost(network)
            }
            .onFailure { record("无法监听系统 Wi-Fi 断开 · ${it.javaClass.simpleName}") }
    }

    private fun stopWatchingSystemWifi() {
        val callback = systemWifiCallback ?: return
        systemWifiCallback = null
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private fun onWifiLost(network: Network) {
        val lost = route ?: return
        if (lost.network() != network) return
        if (lost == projectedRoute) {
            exitDeadline = SystemClock.elapsedRealtime() + EXIT_DELAY_MS
            record("仪表热点已断开，10 秒后自动停止投屏并退出")
            updateExitCountdown()
        }
        releaseInstrumentRoute()
        reportWifiFailure("仪表热点已断开")
        if (autoOutput && source != null) connectSavedWifi()
    }

    internal fun disconnect() {
        clearExitCountdown()
        autoOutput = false
        releaseInstrumentRoute()
        record("已断开仪表路由")
        releaseForegroundIfIdle()
    }

    private fun releaseInstrumentRoute() {
        main.removeCallbacks(wifiRetry)
        projectedRoute = null
        route = null
        stopOutput()
        closeLocalWifi()
        stopWatchingSystemWifi()
        mutableState.update { it.copy(connected = false, connecting = false, connection = "仪表未连接", output = "投屏已停止") }
    }

    // ------------------------------------------------------------ 设置

    internal fun setAutoStartProjection(enabled: Boolean) {
        settings.edit().putBoolean(AUTO_START_PROJECTION, enabled).apply()
        mutableState.update { it.copy(autoStartProjection = enabled) }
    }

    private fun learnedLabel(): String =
        LearnedSizes.lookup(this)?.let {
            it.width.toString() + "×" + it.height + (if (it.name.isBlank()) "" else " · " + it.name)
        }.orEmpty()

    /** 尺寸完全自适应：回包尺寸交由仪表协商；这里只决定「CarLife 画面怎么放进仪表画布」。 */
    private fun profileFor(): StreamProfile {
        val base = HondaProfile.profile
        val scale = when (settings.getString("scale", StreamProfile.Scale.FIT.name)) {
            StreamProfile.Scale.CROP.name -> StreamProfile.Scale.CROP
            StreamProfile.Scale.STRETCH.name -> StreamProfile.Scale.STRETCH
            else -> StreamProfile.Scale.FIT
        }
        return if (scale == base.scale()) base
        else StreamProfile(base.width(), base.height(), base.fps(), base.bitrate(), 0, 0, scale)
    }

    internal fun selectScale(scale: StreamProfile.Scale) {
        if (state.value.outputRunning) return
        settings.edit().putString("scale", scale.name).apply()
        mutableState.update { it.copy(scale = scale) }
        record("画面适配：" + when (scale) {
            StreamProfile.Scale.FIT -> "适应（留黑边，画面完整）"
            StreamProfile.Scale.CROP -> "铺满（等比裁掉两侧/上下）"
            StreamProfile.Scale.STRETCH -> "拉伸（填满但会变形）"
        })
    }

    internal fun clearLearned() {
        LearnedSizes.clear(this)
        mutableState.update {
            it.copy(learned = learnedLabel(),
                dashWidth = HondaProfile.profile.width(),
                dashHeight = HondaProfile.profile.height())
        }
        record("已清除仪表尺寸记忆，下次连接重新学习")
    }

    /** 清空日志：文件 + 内存列表 + 历史导出文件，全都清掉，然后留一条"已清空"。 */
    /** 逐个请求候选画布，把 CarLife 真正接受的尺寸记下来。 */
    internal fun probeCanvas() {
        if (source != null) {
            record("请先停止 CarLife 会话再探测画布（当前会话会占用 CarLife 的连接）")
            return
        }
        record("开始探测 CarLife 画布（需要 Car+ 在 CarLife 界面，约 20~30 秒）")
        receiver.execute {
            runCatching {
                CanvasProbe.probe(this) { line -> record(line) }
            }.onFailure { record("画布探测失败：" + (it.message ?: it.javaClass.simpleName)) }
            record("画布探测结束，当前使用：" + CarLifeCanvases.preferred(
                this,
                HondaProfile.profile.width(),
                HondaProfile.profile.height(),
            ).let { it.first.toString() + "×" + it.second })
        }
    }

    internal fun clearLogs() {
        Diagnostics.clear(this)
        mutableState.update { it.copy(logs = emptyList()) }
        record("日志已清空")
    }

    internal fun exportDiagnostics() {
        receiver.execute {
            runCatching { Diagnostics.export(this) { diagnosticsText() } }
                .onSuccess { file ->
                    record("诊断日志已导出：" + file.name + "（" + file.length() / 1024 + " KiB）")
                    main.post {
                        runCatching { Diagnostics.share(applicationContext, file) }
                            .onFailure { record("分享失败：" + (it.message ?: it.javaClass.simpleName)) }
                    }
                }
                .onFailure { record("导出失败：" + (it.message ?: it.javaClass.simpleName)) }
        }
    }

    /** 导出文件头部用的状态快照。 */
    internal fun diagnosticsText(): String = buildString {
        val current = state.value
        val active = route
        appendLine("输出: 本田 · " + HondaProfile.profile.label())
        appendLine("已学习尺寸: " + current.learned.ifBlank { "无" })
        appendLine("CarLife: " + (if (current.carLifeRunning) "运行中" else "未运行") + " · " + current.source)
        appendLine("CarLife 画布: " + current.width + "x" + current.height + " · 目标帧率 " + current.fps)
        appendLine("仪表路由: " + (active?.let { it.iface() + " " + it.local().hostAddress + " → " + it.remote().hostAddress } ?: "未连接")
            + " · " + current.connection)
        appendLine("投屏: " + current.output + " · 运行=" + current.outputRunning + " · 测试图=" + current.testPattern)
        appendLine("CarLife 端口: " + CarLifeProbe.describe())
        appendLine(CarLinkEcosystem.report(this@ProjectionService).prependIndent(""))
        appendLine("CarLife 组件: " + CarLifeSource.installed(this@ProjectionService).joinToString("、") { it.title + "(" + it.packageName + ")" }
            .ifBlank { "未检测到" })
    }

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in listOf(20, 25, 30)) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    // ------------------------------------------------------------ CarLife

    internal fun startCarLife(withInstrument: Boolean = false, directSamsungLaunch: Boolean = false) {
        if (source != null) return
        val samsung = CarLifeSource.primary(this)?.samsung == true
        if (state.value.testPattern) stopOutput()
        keepRunning()
        // 向 CarLife 申请的画布：优先用「画布探测」实测被接受的尺寸（CarLife 只认白名单），
        // 没有实测结果时，仪表尺寸若在白名单内就用它，否则兜底 848×480。
        val learned = LearnedSizes.lookup(this)
        val canvas = if (samsung) {
            learned?.let { it.width to it.height } ?: (1280 to 720)
        } else CarLifeCanvases.preferred(
            this,
            learned?.width ?: HondaProfile.profile.width(),
            learned?.height ?: HondaProfile.profile.height(),
        )
        val canvasWidth = canvas.first
        val canvasHeight = canvas.second
        val title = if (samsung) "三星 CarLife+" else "CarLife"
        record("向 $title 申请画布 ${canvasWidth}×${canvasHeight}")
        val session = CarLifeSession(canvasWidth, canvasHeight, state.value.fps, samsung)
        source = session
        autoOutput = withInstrument
        session.attach(previewSurface)
        val waiting = if (samsung) "等待三星 CarLife+ 建立无线连接" else "等待本机 CarLife 连接"
        mutableState.update { it.copy(carLifeRunning = true, source = waiting) }
        if (directSamsungLaunch) {
            // 三星打开无线连接时会重置本机端口，避免连到上一轮尚未关闭的套接字。
            main.postDelayed({
                if (source === session) receiver.execute { session.input.connect(45_000) }
            }, 1_000)
        } else {
            receiver.execute { session.input.connect(45_000) }
        }
        if (autoOutput) prepareInstrument()
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.requestFrame() }
            }
        }, 50_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                finishSource(session, "等待 $title 首帧超时，请检查手机上的无线连接页面和诊断日志")
            }
        }, 75_000)
    }

    private fun prepareInstrument() {
        if (route != null) {
            tryStartAutoOutput()
            return
        }
        mutableState.update { it.copy(output = if (state.value.connecting) "等待连接仪表" else "正在连接仪表热点") }
        if (state.value.connecting) return
        if (savedWifi != null && Build.VERSION.SDK_INT >= 29) {
            record("CarLife 自动输出 · 尝试连接已保存的仪表热点")
            connectSavedWifi()
        } else {
            record("CarLife 自动输出 · 使用当前 Wi-Fi 仪表热点")
            connectWifi()
        }
    }

    private fun tryStartAutoOutput() {
        if (autoOutput && source?.hasPicture == true && !state.value.stopping) startOutput("car")
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        source = null
        autoOutput = false
        if (!state.value.testPattern) {
            stopOutput()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        mutableState.update { it.copy(carLifeRunning = false, source = message) }
        record(message)
        if (state.value.stopping) {
            completeExit()
            return
        }
        releaseForegroundIfIdle()
    }

    // ------------------------------------------------------------ 投屏

    internal fun startCalibration() = startOutput("calibration")

    internal fun startOutput(testPattern: Boolean) {
        if (!testPattern && route != null && source != null && output == null) autoOutput = true
        startOutput(if (testPattern) "test" else "car")
    }

    private fun startOutput(mode: String) {
        val testPattern = mode != "car"
        val calibration = mode == "calibration"
        val target = route ?: return
        if ((mode == "car" && source == null) || output != null) return
        keepRunning()
        lateinit var session: InstrumentOutput
        var failed: String? = null
        session = InstrumentOutput(
            this, target, profileFor(), if (testPattern) null else preview,
            onStatus = { status ->
                main.post {
                    if (output === session) mutableState.update { it.copy(output = status) }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) {
                        if (message.contains("失败")) failed = message
                        record(message)
                    }
                }
            },
            onFinished = {
                main.post {
                    if (output === session) stopOutput(failed ?: "仪表投屏会话已结束")
                }
            },
            calibration = calibration,
            onLearned = { width, height, huid, name ->
                main.post {
                    // PXC 首帧发送成功后才会上报学习尺寸。
                    if (!testPattern && output === session && route == target) projectedRoute = target
                    LearnedSizes.remember(this, huid, name, width, height)
                    mutableState.update {
                        it.copy(learned = learnedLabel(), dashWidth = width, dashHeight = height)
                    }
                    record("已学习仪表尺寸：" + width + "×" + height + (if (name.isBlank()) "" else " · " + name))
                }
            },
        )
        output = session
        session.touchSink { action, x, y -> touch(action, x, y) }
        if (!testPattern) {
            source?.enableInstrument(true)
            record("画面：" + state.value.width + "×" + state.value.height + "（CarLife）→ 仪表 "
                + state.value.dashWidth + "×" + state.value.dashHeight
                + " · " + when (state.value.scale) {
                    StreamProfile.Scale.FIT -> "适应"
                    StreamProfile.Scale.CROP -> "铺满裁切"
                    StreamProfile.Scale.STRETCH -> "拉伸"
                })
        }
        mutableState.update {
            it.copy(
                outputRunning = true,
                testPattern = testPattern,
                output = when (mode) {
                    "calibration" -> "正在发送校准图（圆应为正圆）"
                    "test" -> "正在发送动态测试图"
                    else -> "等待 CarLife 画面"
                },
            )
        }
        sender.execute { session.run() }
    }

    internal fun pauseOutput() {
        projectedRoute = null
        autoOutput = false
        stopOutput()
    }

    private fun stopOutput(message: String = "投屏已停止") {
        val session = output ?: return
        output = null
        session.stop()
        source?.enableInstrument(false)
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        releaseForegroundIfIdle()
    }

    // ------------------------------------------------------------ 预览与触控

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
        val session = source ?: return false
        val (width, height) = session.input.canvasSize
        if (!session.hasPicture || width <= 0 || height <= 0) return false
        return session.input.touch(action, (x * width).toInt().coerceIn(0, width - 1),
            (y * height).toInt().coerceIn(0, height - 1))
    }

    internal fun record(message: String) {
        if (message.isBlank()) return
        android.util.Log.i(Brand.LOG_TAG, message)
        Diagnostics.append(this, message)
        mutableState.update { it.copy(logs = (listOf(message) + it.logs).take(VISIBLE_LOG_LIMIT)) }
    }

    // ------------------------------------------------------------ 前台通知

    private fun keepRunning() {
        if (foreground) return
        startService(Intent(this, ProjectionService::class.java))
        startForeground(NOTIFICATION_ID, projectionNotification())
        projectionWakeLock.acquire()
        foreground = true
    }

    private fun projectionNotification(seconds: Int? = null): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle(Brand.NAME)
            .setContentText(if (seconds == null) Brand.TAGLINE + " · 会话运行中" else "仪表 Wi-Fi 已断开，${seconds} 秒后退出")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (seconds != null) {
            val cancel = PendingIntent.getService(this, 0,
                Intent(this, ProjectionService::class.java).setAction(CANCEL_EXIT), PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, "取消自动退出", cancel).build())
        }
        return builder.addAction(Notification.Action.Builder(null, "停止并退出", stop).build()).build()
    }

    private fun updateExitCountdown() {
        val remaining = exitDeadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) {
            stopAndExit()
            return
        }
        val seconds = ((remaining + 999) / 1000).toInt()
        mutableState.update { it.copy(exitSeconds = seconds) }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, projectionNotification(seconds))
        main.postDelayed(exitTick, remaining - (seconds - 1) * 1000L)
    }

    private fun clearExitCountdown() {
        if (exitDeadline == 0L) return
        exitDeadline = 0L
        main.removeCallbacks(exitTick)
        mutableState.update { it.copy(exitSeconds = null) }
        val notifications = getSystemService(NotificationManager::class.java)
        if (foreground && !state.value.exitRequested) {
            notifications.notify(NOTIFICATION_ID, projectionNotification())
        } else {
            notifications.cancel(NOTIFICATION_ID)
        }
    }

    internal fun cancelAutoExit() {
        if (exitDeadline == 0L) return
        clearExitCountdown()
        record("已取消本次自动退出")
        releaseForegroundIfIdle()
    }

    internal fun stopAndExit() {
        if (state.value.exitRequested || state.value.stopping) return
        val session = source
        if (session?.samsung == true && session.hasPicture && CarLinkNotificationListener.requestDisconnect(
            onDisconnected = {
                if (state.value.stopping) {
                    record("三星车联连接通知已移除")
                    completeExit()
                }
            },
            log = ::record,
        )) {
            autoOutput = false
            projectedRoute = null
            clearExitCountdown()
            mutableState.update { it.copy(stopping = true, source = "正在断开三星车联…") }
            record("已请求三星车联主动断开")
            main.postDelayed(stopTimeout, 2_000)
        } else {
            completeExit()
        }
    }

    private fun completeExit() {
        main.removeCallbacks(stopTimeout)
        CarLinkNotificationListener.clearPendingDisconnect()
        mutableState.update { it.copy(exitRequested = true, stopping = false) }
        disconnect()
        source?.let { finishSource(it, "CarLife 已停止") }
        stopSelf()
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && output == null && exitDeadline == 0L && !state.value.stopping && foreground) {
            foreground = false
            if (projectionWakeLock.isHeld) projectionWakeLock.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        CarLinkNotificationListener.clearPendingDisconnect()
        clearExitCountdown()
        closeLocalWifi()
        stopWatchingSystemWifi()
        if (foreground && projectionWakeLock.isHeld) projectionWakeLock.release()
        output?.stop()
        output = null
        val session = source
        source = null
        session?.close()
        receiver.shutdownNow()
        sender.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------ 本机 CarLife 会话

    private inner class CarLifeSession(canvasWidth: Int, canvasHeight: Int, fps: Int, val samsung: Boolean) :
        CarLifeLink.Callback, H264Decoder.Listener {
        val input: CarLifeInput = if (samsung) {
            SamsungCarLifeInput(this, canvasWidth, canvasHeight, fps, ::onActualSize)
        } else {
            LegacyCarLifeInput(this, canvasWidth, canvasHeight, fps)
        }
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private var received = 0L
        private var lastReceived = 0L
        private var lastRendered = 0L
        private var lastRequested = 0L
        private var width = canvasWidth
        private var height = canvasHeight
        private var actualSizeKnown = false
        private var lastPts = 0L
        private var lastReport = 0L
        private var closed = false
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            mutableState.update { it.copy(source = message) }
            record(message)
        }

        @Synchronized
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            if (!actualSizeKnown) setSize(width, height)
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
        }

        @Synchronized
        private fun onActualSize(width: Int, height: Int) {
            if (closed) return
            actualSizeKnown = true
            setSize(width, height)
        }

        private fun setSize(width: Int, height: Int) {
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            settings.edit().putFloat("carlife_aspect", width.toFloat() / height).apply()
        }

        @Synchronized
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            if (closed) return
            try {
                val bytes = Avc.annexB(data)
                lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                received++
                val key = Avc.hasNal(bytes, 5)
                sps = Avc.parameterSet(bytes, 7) ?: sps
                pps = Avc.parameterSet(bytes, 8) ?: pps
                if (key && sps != null && pps != null && !hasPicture) {
                    hasPicture = true
                    dispatch {
                        record("CarLife 已接收首个完整关键帧")
                        tryStartAutoOutput()
                    }
                }
                surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        override fun onClosed(reason: String) = dispatch {
            finishSource(this, if (state.value.stopping) "三星车联已结束连接" else reason)
        }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        override fun onDecoderError(message: String) = dispatch {
            stopOutput("仪表转码失败 · " + message)
            record(message)
        }

        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed) surfaceDecoder.attach(surface)
        }

        fun requestFrame() {
            input.requestKeyframe()
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            instrumentDecoder?.release()
            instrumentDecoder = if (enabled) H264Decoder(this) else null
            instrumentWaitingForKey = enabled
            preview.clear()
            if (enabled) receiver.execute { requestFrame() }
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean) {
            val decoder = instrumentDecoder ?: return
            var frame = bytes
            if (instrumentWaitingForKey) {
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
            }
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
        }

        private fun report() {
            val now = SystemClock.elapsedRealtime()
            if (lastReport == 0L) {
                lastReport = now
                return
            }
            val duration = now - lastReport
            if (duration < 1000) return
            val rendered = surfaceDecoder.framesRendered
            val actualWidth = surfaceDecoder.width.takeIf { it > 0 } ?: width
            val actualHeight = surfaceDecoder.height.takeIf { it > 0 } ?: height
            val description = String.format(
                java.util.Locale.ROOT,
                "CarLife %d×%d · 接收 %.1f / 预览 %.1f FPS",
                actualWidth, actualHeight,
                (received - lastReceived) * 1000.0 / duration,
                (rendered - lastRendered) * 1000.0 / duration,
            )
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i(Brand.LOG_TAG + "Preview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close() {
            closed = true
            input.stop()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            preview.clear()
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val NOTIFICATION_ID = 1
        private const val EXIT_DELAY_MS = 10_000L
        private const val STOP = "com.hondadash.app.STOP_PROJECTION"
        private const val CANCEL_EXIT = "com.hondadash.app.CANCEL_AUTO_EXIT"
    }
}
