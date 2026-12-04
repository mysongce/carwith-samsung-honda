package com.hondadash.app

import android.Manifest
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import com.hondadash.app.ui.theme.HondaDashTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var autoStartPending by mutableStateOf(false)
    private var lockedLaunch by mutableStateOf(false)
    private var lockScreenMessage by mutableStateOf("正在启动仪表投屏…")
    private var lockScreenTimeout: Job? = null
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private var bound = false
    private var exitObserver: Job? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as ProjectionService.LocalBinder).service
            projection = service
            exitObserver?.cancel()
            exitObserver = lifecycleScope.launch {
                service.state.first { it.exitRequested }
                finishAndRemoveTask()
            }
            if (!service.state.value.exitRequested) service.connectSavedWifi()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            exitObserver?.cancel()
            projection = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoStartPending = savedInstanceState == null &&
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        if (autoStartPending) prepareLockedLaunch()
        enableEdgeToEdge()
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { HondaDashTheme { Interface() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            autoStartPending = true
            prepareLockedLaunch()
        }
    }

    override fun onResume() {
        super.onResume()
        clearLockScreenIfUnlocked()
    }

    private fun prepareLockedLaunch() {
        if (!keyguard.isKeyguardLocked ||
            !getSharedPreferences(PROJECTION_PREFERENCES, MODE_PRIVATE).getBoolean(AUTO_START_PROJECTION, false)
        ) return

        lockedLaunch = true
        lockScreenMessage = "正在启动仪表投屏…"
        allowLockScreenWindow(true)
        lockScreenTimeout?.cancel()
        lockScreenTimeout = lifecycleScope.launch {
            delay(10_000)
            allowLockScreenWindow(false)
        }
    }

    private fun clearLockScreenIfUnlocked() {
        if (!lockedLaunch || keyguard.isKeyguardLocked) return
        allowLockScreenWindow(false)
        lockScreenTimeout?.cancel()
        lockedLaunch = false
    }

    @Suppress("DEPRECATION")
    private fun allowLockScreenWindow(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(enabled)
            setTurnScreenOn(enabled)
        } else {
            val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            if (enabled) window.addFlags(flags) else window.clearFlags(flags)
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }

    private enum class Page { HOME, INSTRUMENT, SETTINGS, LOGS, ABOUT }

    private data class Detail(
        val title: String,
        val message: String,
        val url: String? = null,
    )

    @Composable
    private fun Interface() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        var fullscreen by rememberSaveable { mutableStateOf(false) }
        var detail by remember { mutableStateOf<Detail?>(null) }
        var ports by remember { mutableStateOf("—") }
        var probing by remember { mutableStateOf(false) }

        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        val lifecycleState by lifecycle.currentStateFlow.collectAsState()
        LaunchedEffect(lockedLaunch, lifecycleState) {
            if (lifecycleState == Lifecycle.State.RESUMED) {
                // 解锁时 Activity 可能先恢复，随后 Keyguard 才更新状态。
                while (lockedLaunch) {
                    clearLockScreenIfUnlocked()
                    if (lockedLaunch) delay(250)
                }
            }
        }
        val idle = service != null && !state.carLifeRunning && !state.outputRunning && !state.connecting
        val landscapePreview = fullscreen && state.width > state.height
        fun beginProjection() {
            service?.let {
                val directSamsungLaunch = openCarLife(it)
                it.startCarLife(withInstrument = true, directSamsungLaunch = directSamsungLaunch)
            }
        }
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            beginProjection()
        }
        fun startProjection() {
            val preferences = getPreferences(MODE_PRIVATE)
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !preferences.getBoolean("asked_projection_notifications", false)
            ) {
                preferences.edit().putBoolean("asked_projection_notifications", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                beginProjection()
            }
        }
        LaunchedEffect(service, lifecycleState, autoStartPending, lockedLaunch) {
            if (service != null && lifecycleState == Lifecycle.State.RESUMED && autoStartPending) {
                val active = service.state.value
                if (!active.autoStartProjection || active.carLifeRunning || active.exitRequested) {
                    autoStartPending = false
                } else if (lockedLaunch) {
                    if (CarLifeSource.launchSamsungWireless(this@MainActivity) != null) {
                        autoStartPending = false
                        service.record("锁屏启动 · 已调用三星 CarLife+ 无线连接")
                        service.startCarLife(withInstrument = true, directSamsungLaunch = true)
                    } else {
                        lockScreenMessage = "请解锁手机以继续投屏"
                    }
                } else {
                    autoStartPending = false
                    startProjection()
                }
            }
        }

        if (lockedLaunch) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(lockScreenMessage, style = MaterialTheme.typography.titleMedium)
                }
            }
            return
        }

        fun probePorts() {
            if (probing) return
            probing = true
            lifecycleScope.launch {
                val open = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { CarLifeProbe.open() }
                ports = "${open.size}/${CarLifeProbe.PORTS.size}"
                service?.record("CarLife 端口：" + CarLifeProbe.describe(open))
                if (open.isEmpty()) service?.record("CarLife 端口尚未监听，请先打开车联 App 的无线连接页")
                probing = false
            }
        }

        LaunchedEffect(page) {
            if (page == Page.SETTINGS && ports == "—") probePorts()
        }

        fun parent(target: Page): Page? = when (target) {
            Page.HOME -> null
            Page.INSTRUMENT, Page.SETTINGS -> Page.HOME
            Page.LOGS, Page.ABOUT -> Page.SETTINGS
        }
        fun back() {
            if (fullscreen) {
                fullscreen = false
            } else {
                parent(page)?.let { page = it }
            }
        }
        BackHandler(enabled = fullscreen || page != Page.HOME) { back() }

        // 全屏时隐藏状态栏/导航栏，退出时恢复
        LaunchedEffect(fullscreen) {
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreen) {
                controller.systemBarsBehavior =
                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }

        LaunchedEffect(fullscreen, service, landscapePreview) {
            if (fullscreen && service == null) return@LaunchedEffect
            val orientation = if (landscapePreview) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (requestedOrientation != orientation) requestedOrientation = orientation
        }

        LaunchedEffect(service, state.carLifeRunning) {
            if (service != null && !state.carLifeRunning) fullscreen = false
        }

        if (fullscreen && service != null) {
            Column(Modifier.fillMaxSize().background(UiColor(0xFF06070A)).displayCutoutPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { fullscreen = false }) { Text("完成", color = UiColor.White) }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val ratio = state.width.toFloat() / state.height.coerceAtLeast(1)
                    val width = androidx.compose.ui.unit.min(maxWidth, maxHeight * ratio)
                    AndroidView(
                        modifier = Modifier.align(Alignment.Center).width(width).aspectRatio(ratio),
                        factory = { PreviewView(it, service) },
                    )
                }
            }
        } else {
            Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
                // 注意：Scaffold 的 padding 已包含状态栏 inset，这里不能再 statusBarsPadding()，否则顶部空一大块
                Column(Modifier.fillMaxSize().padding(padding)) {
                    TopBar(page, onBack = { back() }, onSettings = { page = Page.SETTINGS })
                    AnimatedContent(
                        targetState = page,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val forward = targetState.ordinal > initialState.ordinal
                            val direction = if (forward) 1 else -1
                            (slideInHorizontally(tween(220)) { direction * it / 6 } + fadeIn(tween(180))) togetherWith
                                (slideOutHorizontally(tween(200)) { -direction * it / 8 } + fadeOut(tween(140)))
                        },
                        label = "page",
                    ) { visible ->
                        if (visible == Page.LOGS) {
                            Logs(state, service)
                            return@AnimatedContent
                        }
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = if (visible == Page.HOME) 8.dp else 20.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            when (visible) {
                                Page.HOME -> if (service == null) Waiting()
                                else Home(service, state, startProjection = ::startProjection,
                                    fullscreen = { fullscreen = true }, openInstrument = { page = Page.INSTRUMENT })
                                Page.INSTRUMENT -> if (service != null) Instrument(service, state)
                                Page.SETTINGS -> Settings(
                                    state = state, idle = idle,
                                    service = service, onLogs = { page = Page.LOGS }, onAbout = { page = Page.ABOUT },
                                    ports = ports, probing = probing,
                                    onProbePorts = { probePorts() },
                                    onShow = { title, message, url -> detail = Detail(title, message, url = url) },
                                )
                                Page.LOGS -> Unit
                                Page.ABOUT -> About(service) { title, message, url -> detail = Detail(title, message, url = url) }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
        val exitSeconds = state.exitSeconds
        if (exitSeconds != null && service != null) {
            AlertDialog(
                onDismissRequest = service::cancelAutoExit,
                title = { Text("仪表 Wi-Fi 已断开") },
                text = { Text("正在等待仪表恢复连接。若未恢复，${exitSeconds} 秒后停止投屏并退出。") },
                confirmButton = { TextButton(onClick = service::cancelAutoExit) { Text("取消自动退出") } },
                dismissButton = { TextButton(onClick = service::stopAndExit) { Text("立即退出") } },
            )
        } else detail?.let { shown ->
            AlertDialog(
                onDismissRequest = { detail = null },
                title = { Text(shown.title) },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(shown.message)
                    }
                },
                confirmButton = {
                    if (shown.url != null) {
                        TextButton(onClick = { detail = null; open(shown.url) }) { Text("打开链接") }
                    } else {
                        TextButton(onClick = { detail = null }) { Text("完成") }
                    }
                },
                dismissButton = if (shown.url != null) {
                    { TextButton(onClick = { detail = null }) { Text("关闭") } }
                } else null,
            )
        }
    }

    // ------------------------------------------------------------------ 顶部与通用件

    @Composable
    private fun TopBar(page: Page, onBack: () -> Unit, onSettings: () -> Unit) {
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (page == Page.HOME) {
                Spacer(Modifier.width(12.dp))
                Text(Brand.NAME, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
                Spacer(Modifier.width(10.dp))
                Text("本田", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onSettings) {
                    Icon(Icons.Outlined.Settings, "设置", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回",
                        tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(2.dp))
                Text(
                    when (page) {
                        Page.INSTRUMENT -> "仪表"
                        Page.SETTINGS -> "设置"
                        Page.LOGS -> "日志"
                        Page.ABOUT -> "关于"
                        Page.HOME -> ""
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
            }
        }
    }

    @Composable
    private fun Waiting() {
        Card {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("正在启动投屏服务…", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    @Composable
    private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) { Column(Modifier.fillMaxWidth(), content = content) }
    }

    @Composable
    private fun Section(text: String) {
        Text(
            text,
            Modifier.padding(start = 4.dp, top = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    @Composable
    private fun Pill(text: String, color: UiColor) {
        Surface(shape = CircleShape, color = color.copy(alpha = 0.12f)) {
            Text(
                text,
                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    @Composable
    private fun Item(
        label: String,
        detail: String? = null,
        enabled: Boolean = true,
        trailing: (@Composable () -> Unit)? = null,
        onClick: (() -> Unit)? = null,
    ) {
        val modifier = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
        androidx.compose.foundation.layout.Row(
            modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // label 是唯一带权重的子项：尾部（值/开关/箭头）先按自身宽度测量，
            // 剩下的空间全给 label，够长就不省略，太长才省略号截断。
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (detail != null) {
                Text(
                    detail,
                    Modifier.padding(start = 12.dp).widthIn(max = 132.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            } else if (onClick != null) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null,
                    tint = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.size(18.dp))
            }
        }
    }

    // ------------------------------------------------------------------ 首页

    @Composable
    private fun Home(
        service: ProjectionService,
        state: ProjectionState,
        startProjection: () -> Unit,
        fullscreen: () -> Unit,
        openInstrument: () -> Unit,
    ) {
        val maxPreviewHeight = LocalConfiguration.current.screenHeightDp.dp * 0.55f
        val statusStyle = MaterialTheme.typography.bodySmall
        val statusHeight = with(LocalDensity.current) { statusStyle.lineHeight.toDp() } * 2 + 2.dp
        Card {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("车联画面", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (state.source == "CarLife 未连接") CarLifeSource.describe(this@MainActivity) else state.source,
                            // 中英文混排的实际行高可能不同，预览上方始终使用固定的文字区域。
                            modifier = Modifier.fillMaxWidth().height(statusHeight).clipToBounds(),
                            style = statusStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (state.carLifeRunning) {
                        Pill(if (state.outputRunning) "投送中" else "运行中", MaterialTheme.colorScheme.primary)
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val previewWidth = maxWidth
                    val previewHeight = androidx.compose.ui.unit.min(previewWidth * 0.75f, maxPreviewHeight)
                    Box(
                        Modifier.fillMaxWidth().height(previewHeight).background(UiColor(0xFF0B0D12)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.carLifeRunning) {
                            val ratio = state.width.toFloat() / state.height.coerceAtLeast(1)
                            val width = androidx.compose.ui.unit.min(previewWidth, previewHeight * ratio)
                            AndroidView(
                                modifier = Modifier.width(width).aspectRatio(ratio),
                                factory = { PreviewView(it, service) },
                            )
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Image(painterResource(R.drawable.brand_mark), null,
                                    Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)))
                                Text("点下方按钮开始", color = UiColor.White.copy(alpha = 0.45f),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                TextButton(onClick = fullscreen, enabled = state.carLifeRunning,
                    modifier = Modifier.align(Alignment.End).padding(end = 8.dp)) {
                    Text("全屏操作")
                }
                Button(
                    onClick = {
                        if (state.carLifeRunning) service.stopAndExit() else startProjection()
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    enabled = !state.stopping,
                ) {
                    Text(when {
                        state.stopping -> "正在停止…"
                        state.carLifeRunning -> "停止并退出"
                        else -> "启动投屏"
                    },
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Card {
            val instrumentStatus = when {
                state.connected -> "已连接"
                state.connecting -> "连接中…"
                state.savedHotspot == null -> "设置热点"
                else -> "未连接"
            }
            Item("仪表", instrumentStatus, onClick = openInstrument)
            if (state.connected) {
                Separator()
                Item(
                    if (state.outputRunning) "停止投送" else "投送到仪表",
                    if (state.outputRunning) "进行中" else null,
                    enabled = state.carLifeRunning || state.outputRunning,
                ) {
                    if (state.outputRunning) service.pauseOutput() else service.startOutput(false)
                }
            }
        }
    }

    // ------------------------------------------------------------------ 仪表

    @Composable
    private fun Instrument(service: ProjectionService, state: ProjectionState) {
        var showLocalWifi by remember { mutableStateOf(false) }
        var reconnectAfterPermission by remember { mutableStateOf(false) }
        var ssid by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        val requiredPermissions = remember {
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        fun connectLocal() {
            service.connectLocalWifi(ssid, password)
            password = ""
            showLocalWifi = false
        }
        val permissionRequest = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) {
            val reconnect = reconnectAfterPermission
            reconnectAfterPermission = false
            if (checkSelfPermission(requiredPermissions.first()) == PackageManager.PERMISSION_GRANTED) {
                if (reconnect) service.connectSavedWifi()
                else if (showLocalWifi) connectLocal()
            }
        }
        if (showLocalWifi) {
            AlertDialog(
                onDismissRequest = { password = ""; showLocalWifi = false },
                title = { Text("连接仪表热点") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("连接成功后记住热点和密码，下次启动投屏时自动连接。")
                        OutlinedTextField(
                            ssid, { ssid = it }, label = { Text("热点名称") }, singleLine = true,
                        )
                        OutlinedTextField(
                            password, { password = it }, label = { Text("热点密码（开放热点留空）") },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = ssid.isNotBlank() && (password.isEmpty() || password.length in 8..63),
                        onClick = {
                            if (checkSelfPermission(requiredPermissions.first()) == PackageManager.PERMISSION_GRANTED) {
                                connectLocal()
                            } else {
                                permissionRequest.launch(requiredPermissions)
                            }
                        },
                    ) { Text("连接") }
                },
                dismissButton = { TextButton(onClick = { password = ""; showLocalWifi = false }) { Text("取消") } },
            )
        }
        Card {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(HondaProfile.TITLE, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(state.learned.ifBlank { "尺寸自动跟随仪表" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Pill(
                        when {
                            state.connected -> "已连接"
                            state.connecting -> "连接中"
                            else -> "未连接"
                        },
                        if (state.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(state.connection, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.connected || state.connecting) {
                    OutlinedButton(onClick = service::disconnect,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp)) { Text("断开仪表") }
                } else {
                    if (Build.VERSION.SDK_INT >= 29) {
                        val savedHotspot = state.savedHotspot
                        if (savedHotspot != null) {
                            Button(onClick = {
                                if (checkSelfPermission(requiredPermissions.first()) == PackageManager.PERMISSION_GRANTED) {
                                    service.connectSavedWifi()
                                } else {
                                    reconnectAfterPermission = true
                                    permissionRequest.launch(requiredPermissions)
                                }
                            }, modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp)) {
                                Text("连接 $savedHotspot", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedButton(onClick = {
                            ssid = savedHotspot.orEmpty()
                            showLocalWifi = true
                        }, modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(14.dp)) {
                            Text(if (savedHotspot == null) "连接仪表热点（仅本地）" else "更换热点或密码")
                        }
                    }
                    OutlinedButton(onClick = service::connectWifi,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp)) { Text("连接当前 Wi-Fi 上的仪表") }
                }
            }
        }

        Card {
            Item(
                "车机分辨率",
                "${state.dashWidth}×${state.dashHeight}",
                enabled = !state.outputRunning,
            ) {
                val text = "${state.dashWidth}×${state.dashHeight}"
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("分辨率", text))
                android.widget.Toast.makeText(
                    this@MainActivity,
                        "已复制仪表分辨率 $text",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                service.record("已复制仪表分辨率 $text")
            }
            Separator()
            Text(
                "先用动态测试图确认仪表出画。三星车联会尝试使用已记录的仪表分辨率。",
                Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Separator()
            Item("投送 CarLife", if (state.outputRunning && !state.testPattern) "进行中" else null,
                enabled = state.connected && state.carLifeRunning && !state.outputRunning) { service.startOutput(false) }
            Separator()
            Item("动态测试图", if (state.outputRunning && state.testPattern) "进行中" else null,
                enabled = state.connected && !state.outputRunning) { service.startOutput(true) }
            Separator()
            Item("校准测试图", "圆应为正圆", enabled = state.connected && !state.outputRunning) {
                service.startCalibration()
            }
            if (state.outputRunning) {
                Separator()
                Item("停止投屏", null) { service.pauseOutput() }
            }
            if (state.output != "投屏未开始") {
                Separator()
                Text(
                    state.output,
                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Text(
            "打开仪表的手机互联页面。保存热点后，从首页启动投屏即可自动连接。",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // ------------------------------------------------------------------ 设置

    @Composable
    private fun Settings(
        state: ProjectionState,
        idle: Boolean,
        service: ProjectionService?,
        onLogs: () -> Unit,
        onAbout: () -> Unit,
        ports: String,
        probing: Boolean,
        onProbePorts: () -> Unit,
        onShow: (String, String, String?) -> Unit,
    ) {
        val samsungDisconnectAvailable by CarLinkNotificationListener.connected.collectAsState()
        var showNotificationAccess by remember { mutableStateOf(false) }
        Section("连接")
        Card {
            Item("打开 App 自动投屏", enabled = service != null, trailing = {
                Switch(
                    checked = state.autoStartProjection,
                    onCheckedChange = null,
                    enabled = service != null,
                )
            }) { service?.setAutoStartProjection(!state.autoStartProjection) }
            Separator()
            Item("先断开三星车联", if (samsungDisconnectAvailable) "已授权" else "未授权") {
                showNotificationAccess = true
            }
        }
        if (showNotificationAccess) {
            AlertDialog(
                onDismissRequest = { showNotificationAccess = false },
                title = { Text("先断开三星车联") },
                text = { Text("开启通知访问后，停止投屏时会先触发三星车联通知中的「断开连接」。Android 会授予通知读取权限，本应用只查找三星车联的投屏通知，不保存通知内容。") },
                confirmButton = {
                    TextButton(onClick = {
                        showNotificationAccess = false
                        runCatching { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                            .onFailure {
                                android.widget.Toast.makeText(this@MainActivity, "请在系统设置中搜索「通知访问」",
                                    android.widget.Toast.LENGTH_LONG).show()
                            }
                    }) { Text("打开系统设置") }
                },
                dismissButton = { TextButton(onClick = { showNotificationAccess = false }) { Text("取消") } },
            )
        }

        Section("画面")
        Card {
            var expanded by remember { mutableStateOf(false) }
            Box {
                Item("帧率", "${state.fps} FPS", enabled = idle) { expanded = true }
                DropdownMenu(expanded, { expanded = false }) {
                    listOf(20, 25, 30).forEach { fps ->
                        DropdownMenuItem(text = { Text("$fps FPS") }, onClick = {
                            service?.selectFps(fps)
                            expanded = false
                        })
                    }
                }
            }
            Separator()
            var scaleMenu by remember { mutableStateOf(false) }
            Box {
                Item(
                    "画面适配",
                    when (state.scale) {
                        StreamProfile.Scale.FIT -> "适应"
                        StreamProfile.Scale.CROP -> "铺满"
                        StreamProfile.Scale.STRETCH -> "拉伸"
                    },
                    enabled = !state.outputRunning,
                ) { scaleMenu = true }
                DropdownMenu(scaleMenu, { scaleMenu = false }) {
                    listOf(
                        StreamProfile.Scale.FIT to "适应（留黑边）",
                        StreamProfile.Scale.CROP to "铺满（裁边）",
                        StreamProfile.Scale.STRETCH to "拉伸（会变形）",
                    ).forEach { (scale, title) ->
                        DropdownMenuItem(text = { Text(title) }, onClick = {
                            service?.selectScale(scale)
                            scaleMenu = false
                        })
                    }
                }
            }
        }

        Section("诊断")
        Card {
            Item("导出日志", "文本文件", enabled = service != null) { service?.exportDiagnostics() }
            Separator()
            Item("查看日志", "${state.logs.size}/$VISIBLE_LOG_LIMIT 条") { onLogs() }
            Separator()
            Item("清除学习尺寸", state.learned.ifBlank { "暂无" }, enabled = service != null) { service?.clearLearned() }
            Separator()
            Item("CarLife 端口", if (probing) "探测中…" else ports, enabled = !probing) { onProbePorts() }
            Separator()
            Item("车联生态", CarLinkEcosystem.usable(this@MainActivity).joinToString("、") { it.title }.ifBlank { "未检测到" }) {
                onShow("车联生态", CarLinkEcosystem.report(this@MainActivity), null)
            }
        }

        Section("关于")
        Card {
            Item("版本", BuildConfig.VERSION_NAME) { onAbout() }
            Separator()
            Item("项目主页", "GitHub") { open(Brand.REPO) }
            Separator()
            Item("抖音", Brand.DOUYIN_NAME) { openDouyin() }
        }

        Text(
            "${Brand.NAME} · 基于 CarWithin 修改 · AGPL-3.0",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // ------------------------------------------------------------------ 日志

    @Composable
    private fun Logs(state: ProjectionState, service: ProjectionService?) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card {
                    Item("导出为文件", "分享", enabled = service != null) { service?.exportDiagnostics() }
                    Separator()
                    Item("清空日志", null, enabled = service != null) { service?.clearLogs() }
                }
            }
            if (state.logs.isEmpty()) item {
                Text("暂无日志", style = MaterialTheme.typography.bodySmall)
            }
            items(state.logs) { message ->
                Text(message, modifier = Modifier.padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    // ------------------------------------------------------------------ 关于

    @Composable
    private fun About(service: ProjectionService?, show: (String, String, String?) -> Unit) {
        Card {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Image(painterResource(R.drawable.brand_mark), null,
                        Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(Brand.NAME, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("接收三星车联的百度 CarLife+ 画面，通过 Wi-Fi 投送到本田仪表。",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Card {
            Item("抖音", Brand.DOUYIN_NAME) { openDouyin() }
            Separator()
            Item("项目主页", "GitHub") { open(Brand.REPO) }
            Separator()
            Item("版本下载", "Releases") { open(Brand.REPO + "/releases") }
            Separator()
            Item("第三方许可", null) {
                val text = runCatching {
                    assets.open("licenses/CarNine-NOTICE.txt").bufferedReader().use { it.readText() }
                }.getOrDefault("许可文件缺失")
                show("第三方许可", text, Brand.REPO + "/blob/main/THIRD_PARTY_NOTICES.md")
            }
        }
        Text("Copyright © 2026 HondaDash · AGPL-3.0", Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable
    private fun Separator() {
        HorizontalDivider(Modifier.padding(start = 20.dp, end = 20.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }

    // ------------------------------------------------------------------ 动作

    /** 先尝试唤起抖音 App 搜索该作者，没装抖音就退到网页搜索。 */
    private fun openDouyin() {
        val keyword = android.net.Uri.encode(Brand.DOUYIN_NAME)
        val app = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("snssdk1128://search?keyword=$keyword"))
        if (runCatching { startActivity(app) }.isSuccess) return
        open(Brand.DOUYIN_URL)
    }

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            .onFailure {
                android.widget.Toast.makeText(this, "找不到可打开此链接的应用", android.widget.Toast.LENGTH_SHORT).show()
            }
    }

    /**
     * 打开本机车联界面：装了什么开什么（见 [CarLifeSource]）。
     *
     * 注意：会话协议按 OPPO Car+ 逆向，换成别家组件即使能打开，端口/握手也可能对不上，
     * 这种情况需要在日志里确认（会自动记录识别到的组件）。
     */
    private fun openCarLife(service: ProjectionService): Boolean {
        val known = CarLifeSource.installed(this)
        val chosen = CarLifeSource.primary(this)
        service.record("车联组件：" + (known.joinToString("、") { it.title }.ifBlank { "未检测到" })
            + " · 本次使用：" + (chosen?.title ?: "无"))
        val opened = chosen?.let { CarLifeSource.launch(this, it) }
        if (chosen?.samsung == true) {
            if (opened?.action == CarLifeSource.SAMSUNG_WIRELESS_ACTION) {
                service.record("已直接启动三星 CarLife+ 无线连接")
                return true
            }
            val guidance = if (opened != null) "请选择「百度 CarLife+ → 无线连接」"
                else "请手动打开三星车联，选择「百度 CarLife+ → 无线连接」"
            service.record(guidance)
            android.widget.Toast.makeText(this, guidance, android.widget.Toast.LENGTH_LONG).show()
        } else if (opened == null) {
            service.record("未找到可打开的车联组件，请从手机设置打开无线连接")
            android.widget.Toast.makeText(this, "未检测到可打开的车联组件", android.widget.Toast.LENGTH_LONG).show()
        } else {
            service.record("已打开车联界面：" + opened.component?.flattenToShortString())
        }
        return false
    }
}

private class PreviewView(context: Context, private val service: ProjectionService) :
    SurfaceView(context), SurfaceHolder.Callback {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var surface: android.view.Surface? = null
    private var trackingTouch = false
    private var sentDown = false
    private var pastTouchSlop = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private val forwardHeldTouch = Runnable { forwardDown() }

    init {
        holder.addCallback(this)
        contentDescription = "CarLife 画面与触控区域"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surface = holder.surface
        service.attachPreview(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                pastTouchSlop = false
                sentDown = false
                trackingTouch = true
                parent.requestDisallowInterceptTouchEvent(true)
                // 三星车联对紧邻的 DOWN/UP 更稳定。轻点等松手再一起发，长按仍会提前发出 DOWN。
                postDelayed(forwardHeldTouch, ViewConfiguration.getTapTimeout().toLong() * 2)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!trackingTouch) return false
                val dx = event.x - downX
                val dy = event.y - downY
                if (pastTouchSlop || dx * dx + dy * dy > touchSlop * touchSlop) {
                    pastTouchSlop = true
                    if (forwardDown()) send(MotionEvent.ACTION_MOVE, event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!trackingTouch) return false
                if (forwardDown()) {
                    if (pastTouchSlop) {
                        send(MotionEvent.ACTION_UP, event.x, event.y)
                    } else {
                        service.touch(MotionEvent.ACTION_UP, lastX, lastY)
                        performClick()
                    }
                }
                finishTouch()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return trackingTouch
    }

    override fun performClick(): Boolean = super.performClick()

    private fun forwardDown(): Boolean {
        if (trackingTouch && !sentDown) {
            removeCallbacks(forwardHeldTouch)
            sentDown = send(MotionEvent.ACTION_DOWN, downX, downY)
        }
        return sentDown
    }

    private fun send(action: Int, x: Float, y: Float): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (x / width).coerceIn(0f, 1f)
        lastY = (y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (trackingTouch) {
            if (sentDown) service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            finishTouch()
        }
    }

    private fun finishTouch() {
        removeCallbacks(forwardHeldTouch)
        trackingTouch = false
        sentDown = false
        parent?.requestDisallowInterceptTouchEvent(false)
    }
}
