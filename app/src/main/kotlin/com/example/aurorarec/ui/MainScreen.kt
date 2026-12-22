package com.planetsc.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import com.planetsc.app.i18n.Lang
import com.planetsc.app.media.CapturableApp
import com.planetsc.app.media.SavedVideo
import com.planetsc.app.model.AspectRatioMode
import com.planetsc.app.model.RecordingConfig
import com.planetsc.app.model.VideoPlanner
import com.planetsc.app.root.ShizukuBridge
import com.planetsc.app.service.RecordPhase
import com.planetsc.app.service.RecordUiState
import com.planetsc.app.ui.theme.AuroraColors
import com.planetsc.app.ui.theme.AuroraTheme
import com.planetsc.app.util.AppLog
import kotlinx.coroutines.delay

/** 设备能力，供界面显示与引导。 */
data class Caps(
    val rootAvailable: Boolean = false,
    val privilegedAudio: Boolean = false,
    val shizuku: ShizukuBridge.Status = ShizukuBridge.Status.NOT_INSTALLED,
    /** 根实现名称，例如 KernelSU / Magisk / APatch；无 root 时为空。 */
    val rootType: String = "",
    /** root 探测失败原因，例如未授权、被隐藏。 */
    val rootHint: String = "",
    /** 本机 ROM 是否带 r_submix 音频 HAL。缺失则 REMOTE_SUBMIX 内录永远不可用。 */
    val remoteSubmixHal: Boolean = false,
)

@Composable
fun MainScreen(
    state: RecordUiState,
    config: RecordingConfig,
    caps: Caps,
    videos: List<SavedVideo>,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTogglePause: () -> Unit,
    onChangeConfig: ((RecordingConfig) -> RecordingConfig) -> Unit,
    onRefreshVideos: () -> Unit,
    onExportModule: () -> Unit,
    onRequestShizuku: () -> Unit,
    onDeleteVideo: (SavedVideo) -> Unit,
    onShareVideo: (SavedVideo) -> Unit,
    onDismissMessage: () -> Unit,
    /** 点录像条目/「已保存到相册」横幅时调用，参数是视频的 content uri。 */
    onOpenVideoUri: (String) -> Unit = {},
    onOpenAppPicker: () -> Unit = {},
    /** 是否需要「显示在其他应用上层」权限才会显示悬浮控制条。 */
    overlayAllowed: Boolean = false,
    onRequestOverlay: () -> Unit = {},
    /** 已限定的应用，用于显示图标在录制键下方。为空表示录全部。 */
    selectedApps: List<CapturableApp> = emptyList(),
) {
    val busy = state.phase == RecordPhase.PREPARING || state.phase == RecordPhase.STOPPING
    val screen = rememberScreenInfo()
    // 码率滑块上的「推荐」刻度 = 选「自动」时按画质公式实际会用的码率。
    // 它随分辨率/帧率/编码格式变化，所以每次重组都按当前配置重算。
    val recommendedBitRateMbps = remember(config, screen) {
        val size = VideoPlanner.planSize(screen.width, screen.height, config)
        val fps = VideoPlanner.planFrameRate(screen.refreshRate, config)
        (VideoPlanner.planBitRate(size, fps, config.copy(bitRateMbps = 0f)) / 1_000_000)
            .coerceIn(1, VideoPlanner.MAX_BITRATE_MBPS)
    }

    // 底部三栏导航：首页（录制 + 录制参数）/ 视频（录像列表）/ 设置（授权与增强）。
    var tab by remember { mutableStateOf(MainTab.HOME) }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            Header()
            state.message?.let {
                // 刚保存完的「已保存到相册」横幅也能点：直接跳到相册看这一段。
                val savedUri = state.outputUri
                MessageBanner(
                    message = it,
                    isError = state.isError,
                    onDismiss = onDismissMessage,
                    onOpen = if (!state.isError && savedUri != null) {
                        { onOpenVideoUri(savedUri) }
                    } else {
                        null
                    },
                )
            }
            when (tab) {
                MainTab.HOME -> {
                    RecordCard(
                        state = state,
                        config = config,
                        screen = screen,
                        selectedApps = selectedApps,
                        busy = busy,
                        onStart = onStart,
                        onStop = onStop,
                        onTogglePause = onTogglePause,
                    )
                    SettingsSection(
                        config = config,
                        rootAvailable = caps.rootAvailable,
                        remoteSubmixHal = caps.remoteSubmixHal,
                        editable = !busy && state.phase != RecordPhase.RECORDING &&
                            state.phase != RecordPhase.PAUSED,
                        onPickApps = onOpenAppPicker,
                        onChange = onChangeConfig,
                        recommendedBitRateMbps = recommendedBitRateMbps,
                    )
                }

                MainTab.VIDEOS -> VideosCard(
                    videos = videos,
                    onRefresh = onRefreshVideos,
                    onDelete = onDeleteVideo,
                    onShare = onShareVideo,
                    onOpen = { video -> onOpenVideoUri(video.uri.toString()) },
                )

                MainTab.SETTINGS -> {
                    CapabilityCard(
                        caps = caps,
                        onExportModule = onExportModule,
                        onRequestShizuku = onRequestShizuku,
                        overlayAllowed = overlayAllowed,
                        onRequestOverlay = onRequestOverlay,
                    )
                    LanguageCard()
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        MainNavBar(current = tab, onSelect = { tab = it })
    }
}

/** 底部导航的三栏。 */
private enum class MainTab(val label: String, val icon: AuroraIconKind) {
    HOME("首页", AuroraIconKind.RECORD),
    VIDEOS("视频", AuroraIconKind.VIDEO),
    SETTINGS("设置", AuroraIconKind.SETTINGS),
}

/**
 * 语言选择。
 *
 * 选项不是写死在代码里的：每次组合时直接读取 [Lang.packs]，也就是从 APK
 * `assets/i18n/packs.json` 加载出来的语言包名单。往 APK 里加入新语言包并登记
 * 到名单后，这里会自动出现对应选项；切换后界面立刻重组生效，无需重启。
 */
@Composable
private fun LanguageCard() {
    val context = LocalContext.current
    val packs = Lang.packs
    val options = listOf(Lang.systemLabel()) + packs.map { it.name }
    val selectedIndex = if (Lang.selectedId == Lang.SYSTEM_ID) {
        0
    } else {
        val index = packs.indexOfFirst { it.id == Lang.selectedId }
        if (index >= 0) index + 1 else 0
    }
    SectionCard(title = Lang.s("语言")) {
        OptionWrapRow(
            label = Lang.s("语言"),
            options = options,
            selectedIndex = selectedIndex,
            // 语言名有长有短，每行两个避免窄屏/大字体时挤出卡片。
            perRow = 2,
            onSelect = { index ->
                val id = if (index == 0) {
                    Lang.SYSTEM_ID
                } else {
                    packs.getOrNull(index - 1)?.id ?: Lang.SYSTEM_ID
                }
                Lang.setSelection(context, id)
            },
        )
        if (packs.isEmpty()) {
            Text(
                text = Lang.s("未在 APK 中找到语言包"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * 底部导航栏。
 *
 * 项目没引入 material-icons，图标用自绘的 [AuroraIcon]；不传 tint，
 * 让它用 [LocalContentColor]，NavigationBarItem 会按选中状态给出对应颜色。
 */
@Composable
private fun MainNavBar(current: MainTab, onSelect: (MainTab) -> Unit) {
    NavigationBar {
        MainTab.entries.forEach { item ->
            NavigationBarItem(
                selected = item == current,
                onClick = { onSelect(item) },
                icon = { AuroraIcon(item.icon, Modifier.size(22.dp)) },
                label = {
                    Text(
                        Lang.s(item.label),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
        }
    }
}

/**
 * 写剪贴板。
 *
 * 用系统 [ClipboardManager] 而不是 Compose 的 `LocalClipboardManager`——后者已弃用。
 * 注意必须显式调 `setPrimaryClip`：Kotlin 只能把 `getPrimaryClip()` 映射成只读属性，
 * 没有对应的 setter，写成属性赋值会报 `'val' cannot be reassigned`。
 */
fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        @Suppress("UsePropertyAccessSyntax")
        manager.setPrimaryClip(ClipData.newPlainText("aurora", text))
    }
}

@Composable
private fun Header() {
    Column {
        Text(
            text = "Planetsc",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = Lang.s("Android 15 · 1080p 高帧率"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MessageBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    /** 非空时整条横幅可点（例如跳去相册看刚保存的录像）。 */
    onOpen: (() -> Unit)? = null,
) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(container)
            .clickable(enabled = onOpen != null) { onOpen?.invoke() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = content,
            modifier = Modifier.weight(1f),
        )
        if (onOpen != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = Lang.s("查看"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.clip(CircleShape).clickable(onClick = onDismiss).padding(4.dp),
        ) {
            AuroraIcon(AuroraIconKind.CLOSE, Modifier.size(16.dp), content)
        }
    }
}

@Composable
private fun RecordCard(
    state: RecordUiState,
    config: RecordingConfig,
    screen: ScreenInfo,
    selectedApps: List<CapturableApp>,
    busy: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTogglePause: () -> Unit,
) {
    val recording = state.phase == RecordPhase.RECORDING
    val paused = state.phase == RecordPhase.PAUSED

    // 计时器：只在录制中每秒刷新；暂停时显示累计时长。
    var elapsed by remember { mutableLongStateOf(state.elapsedMs()) }
    LaunchedEffect(state.phase, state.startedAt, state.accumulatedMs) {
        while (true) {
            elapsed = state.elapsedMs()
            if (state.phase != RecordPhase.RECORDING) break
            delay(250)
        }
    }

    SectionCard(title = Lang.s("录制")) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RecordDial(
                phase = state.phase,
                onClick = {
                    when {
                        busy -> Unit
                        recording || paused -> onStop()
                        else -> onStart()
                    }
                },
            )
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = Lang.s(
                        when (state.phase) {
                            RecordPhase.IDLE -> "待机"
                            RecordPhase.PREPARING -> "正在准备编码器"
                            RecordPhase.RECORDING -> "录制中"
                            RecordPhase.PAUSED -> "已暂停"
                            RecordPhase.STOPPING -> "正在保存"
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (recording) AuroraColors.Record
                    else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (state.phase == RecordPhase.IDLE) "--:--" else formatElapsed(elapsed),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = planSummary(config, screen.width, screen.height, screen.refreshRate),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.audioRoute?.let { route ->
                    val context = LocalContext.current
                    // 优先复制完整诊断日志；界面上只显示简短摘要。
                    val copyText = state.audioDetail ?: Lang.f("音频：%s", route)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = Lang.f("音频：%s", route),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        // 报错信息常常很长，手动选中复制很麻烦，给一个一键复制。
                        Spacer(Modifier.width(6.dp))
                        CopyButton(text = copyText) { copyToClipboard(context, it) }
                    }
                }
                state.rotationDebug?.let { debug ->
                    // 旋转诊断直接显示在卡片上：用户不方便去翻 logcat，
                    // 而"为什么没转"只能靠这几个数字判断。
                    val context = LocalContext.current
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = debug,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        CopyButton(text = debug) { copyToClipboard(context, it) }
                    }
                }
            }
        }
        if (config.usesInternalAudio) {
            Spacer(Modifier.height(10.dp))
            // 把已限定的应用摆在录制键正下方：这是最容易忘记的一项设置，
            // 录完才发现漏选了某个应用就白录了。
            SelectedAppsRow(selectedApps)
        }

        if (state.phase == RecordPhase.STOPPING) {
            Spacer(Modifier.height(12.dp))
            // 长录制合并需要时间，必须给明确的进度反馈，
            // 否则用户面对一个静止的「正在保存」会以为卡死。
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = state.savingStage ?: Lang.s("正在保存"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (recording || paused) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onTogglePause) {
                    AuroraIcon(
                        if (paused) AuroraIconKind.RECORD else AuroraIconKind.PAUSE,
                        Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(Lang.s(if (paused) "继续" else "暂停"))
                }
                OutlinedButton(onClick = onStop) {
                    AuroraIcon(AuroraIconKind.STOP, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(Lang.s("停止"))
                }
            }
        }
    }
}

/** 圆形录制键，环上的弧随状态变化。 */
/**
 * 录制键下方的「本次只录这些应用」提示行。
 *
 * 内录时忘记改应用筛选是很容易犯的错，录完才发现某个应用的声音没进去。
 * 因此把当前限定直接摆在录制键旁边。
 *
 * 显示应用图标而不是名字：图标更紧凑，一行能放更多，且无需截断长名字。
 */
@Composable
private fun SelectedAppsRow(apps: List<CapturableApp>) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AuroraIcon(
            AuroraIconKind.VIDEO,
            Modifier.size(14.dp),
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        if (apps.isEmpty()) {
            Text(
                text = Lang.s("声音范围：全部应用"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                apps.forEach { app ->
                    AppIcon(app, size = 24.dp)
                }
            }
        }
    }
}

/** 应用图标，画不出时退化为名字首字，避免出现空白方块。 */
@Composable
fun AppIcon(app: CapturableApp, size: Dp) {
    val icon = app.icon
    val bitmap = remember(icon) {
        icon?.let {
            runCatching { it.toBitmap(96, 96).asImageBitmap() }.getOrNull()
        }
    }
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = app.label.take(1),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecordDial(phase: RecordPhase, onClick: () -> Unit) {
    val active = phase == RecordPhase.RECORDING || phase == RecordPhase.PAUSED
    val accent = if (active) AuroraColors.Record else MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant

    Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = size.minDimension * 0.06f
            drawCircle(track, radius = (size.minDimension - stroke) / 2, style = Stroke(stroke))
            if (active) {
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        Surface(
            shape = CircleShape,
            color = if (active) AuroraColors.RecordDim else MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
                .size(74.dp)
                .clickable(onClick = onClick),
        ) {
            Box(contentAlignment = Alignment.Center) {
                AuroraIcon(
                    kind = if (active) AuroraIconKind.STOP else AuroraIconKind.RECORD,
                    modifier = Modifier.size(30.dp),
                    tint = if (active) AuroraColors.Record
                    else MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
private fun CapabilityCard(
    caps: Caps,
    onExportModule: () -> Unit,
    onRequestShizuku: () -> Unit,
    overlayAllowed: Boolean,
    onRequestOverlay: () -> Unit,
) {
    // 点开某个能力标签时显示详细说明与下一步该做什么。
    // 之前这三个标签只是纯展示，用户看得见却点不动，无法知道为什么某项是灰的。
    var detail by remember { mutableStateOf<CapDetail?>(null) }
    var showLog by remember { mutableStateOf(false) }

    SectionCard(title = Lang.s("授权与增强")) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusPill(
                AuroraIconKind.SHIELD,
                if (caps.rootAvailable && caps.rootType.isNotEmpty()) {
                    caps.rootType
                } else {
                    "Root"
                },
                caps.rootAvailable,
                modifier = Modifier.clickable {
                    detail = if (caps.rootAvailable) {
                        CapDetail(
                            Lang.s("Root 已就绪"),
                            listOf(
                                Lang.f("已通过 %s 取得 root 权限。", caps.rootType),
                                Lang.s("内录时可回退到 root 助手；不影响录屏。"),
                            ).joinToString("\n\n"),
                        )
                    } else {
                        CapDetail(
                            Lang.s("未取得 Root"),
                            buildList {
                                add(Lang.s("探测 root 失败。"))
                                if (caps.rootHint.isNotEmpty()) {
                                    add(Lang.f("原因：%s", caps.rootHint))
                                }
                                add(
                                    Lang.s(
                                        "如已安装 KernelSU/Magisk，请在管理器中为本应用放行；" +
                                            "隐藏 root 时需加入例外。",
                                    ),
                                )
                            }.joinToString("\n\n"),
                        )
                    }
                },
            )
            StatusPill(
                AuroraIconKind.SHIELD,
                Lang.s("特权内录"),
                caps.privilegedAudio,
                modifier = Modifier.clickable {
                    detail = if (caps.privilegedAudio) {
                        CapDetail(
                            Lang.s("特权内录已生效"),
                            Lang.s("已授予 CAPTURE_AUDIO_OUTPUT，可直接采集系统输出混音。"),
                        )
                    } else {
                        CapDetail(
                            Lang.s("特权内录未生效"),
                            listOf(
                                Lang.s("需要 CAPTURE_AUDIO_OUTPUT（系统签名级权限）。"),
                                Lang.s("刷入特权模块并重启后生效；未生效时自动回退到 root 助手或系统录屏授权。"),
                            ).joinToString("\n\n"),
                        )
                    }
                },
            )
            StatusPill(
                AuroraIconKind.CHECK,
                when (caps.shizuku) {
                    ShizukuBridge.Status.GRANTED -> Lang.s("Shizuku 已授权")
                    ShizukuBridge.Status.NO_PERMISSION -> Lang.s("Shizuku 待授权")
                    ShizukuBridge.Status.NOT_RUNNING -> Lang.s("Shizuku 未运行")
                    ShizukuBridge.Status.NOT_INSTALLED -> Lang.s("无 Shizuku")
                },
                caps.shizuku == ShizukuBridge.Status.GRANTED,
                modifier = Modifier.clickable {
                    detail = CapDetail(
                        Lang.s("Shizuku 状态"),
                        when (caps.shizuku) {
                            ShizukuBridge.Status.GRANTED ->
                                Lang.s("已授权，可用 shell 身份执行特权命令。")

                            ShizukuBridge.Status.NO_PERMISSION ->
                                Lang.s("Shizuku 正在运行，尚未授权本应用。点下方「授权 Shizuku」。")

                            ShizukuBridge.Status.NOT_RUNNING ->
                                Lang.s("Shizuku 服务未启动，请在 Shizuku App 中启动。")

                            ShizukuBridge.Status.NOT_INSTALLED ->
                                Lang.s("未安装 Shizuku。")
                        } + "\n\n" + Lang.s("Shizuku 仅提供 shell 权限，不支持内录。"),
                    )
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (caps.rootAvailable) {
                Lang.s("内录会按可用能力自动回退；点上方标签查看状态。")
            } else {
                Lang.s("未取得 root，内录仅支持系统录屏授权，受应用策略限制。") +
                    if (caps.rootHint.isNotEmpty()) {
                        "\n" + Lang.f("原因：%s", caps.rootHint)
                    } else {
                        ""
                    }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = Lang.s("录屏始终需要系统授权；root 与模块仅影响内录。"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onExportModule) {
                Text(Lang.s("导出特权模块"))
            }
            if (caps.shizuku == ShizukuBridge.Status.NO_PERMISSION) {
                OutlinedButton(onClick = onRequestShizuku) { Text(Lang.s("授权 Shizuku")) }
            }
        }
        Spacer(Modifier.height(8.dp))
        // 悬浮控制条：录制中不必切回本应用即可暂停/停止。
        // 没有权限时给入口去系统设置，而不是默默让功能失效。
        OutlinedButton(onClick = onRequestOverlay) {
            AuroraIcon(
                if (overlayAllowed) AuroraIconKind.CHECK else AuroraIconKind.SETTINGS,
                Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(Lang.s(if (overlayAllowed) "悬浮控制条已开启" else "授权悬浮控制条"))
        }
        Text(
            text = if (overlayAllowed) {
                Lang.s("录制时显示可拖动的控制条。")
            } else {
                Lang.s("需要「显示在其他应用上层」权限。")
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        // 日志入口：CodeAssist 没有 logcat 面板，排障只能靠应用内这份记录。
        LogEntryButton(onClick = { showLog = true })
    }

    if (showLog) {
        LogDialog(
            onDismiss = { showLog = false },
            onClear = {
                AppLog.clear()
                showLog = false
            },
        )
    }

    detail?.let { info ->
        AlertDialog(
            onDismissRequest = { detail = null },
            confirmButton = {
                TextButton(onClick = { detail = null }) { Text(Lang.s("知道了")) }
            },
            title = { Text(info.title) },
            text = {
                Text(info.body, style = MaterialTheme.typography.bodySmall)
            },
        )
    }
}

/** 能力标签点开后的说明内容。 */
private data class CapDetail(val title: String, val body: String)

@Composable
private fun VideosCard(
    videos: List<SavedVideo>,
    onRefresh: () -> Unit,
    onDelete: (SavedVideo) -> Unit,
    onShare: (SavedVideo) -> Unit,
    /** 点某一条 → 跳到系统相册/播放器观看。 */
    onOpen: (SavedVideo) -> Unit = {},
) {
    SectionCard(
        title = Lang.s("最近录像"),
        trailing = {
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onRefresh)
                    .padding(4.dp),
            ) {
                AuroraIcon(
                    AuroraIconKind.CHEVRON,
                    Modifier.size(18.dp),
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        if (videos.isEmpty()) {
            Text(
                text = Lang.s("暂无录像，点上方按钮开始录制。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            videos.forEach { video ->
                VideoRow(
                    video,
                    onDelete = { onDelete(video) },
                    onShare = { onShare(video) },
                    onOpen = { onOpen(video) },
                )
            }
        }
    }
}

@Composable
private fun VideoRow(
    video: SavedVideo,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    onOpen: () -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onOpen)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AuroraIcon(
            AuroraIconKind.VIDEO,
            Modifier.size(22.dp),
            MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = video.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            val meta = buildString {
                append(formatElapsed(video.durationMs))
                if (video.width > 0) append(" · ${video.width}x${video.height}")
                append(" · ${formatBytes(video.sizeBytes)}")
                // 实测平均码率 = 体积 × 8 ÷ 时长。码率滑块改了直接看这个数字，
                // 不用再靠"两个文件大小差多少"猜，也能解释"短的反倒更大"——
                // 那是码率更高，不是时长越小文件越大。
                val mbps = if (video.durationMs > 0 && video.sizeBytes > 0) {
                    video.sizeBytes * 8.0 / (video.durationMs / 1000.0) / 1_000_000.0
                } else {
                    0.0
                }
                if (mbps > 0.0) append(" · ≈${"%.1f".format(mbps)}Mbps")
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.clip(CircleShape).clickable(onClick = onShare).padding(6.dp)) {
            AuroraIcon(
                AuroraIconKind.SHARE,
                Modifier.size(18.dp),
                MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.clip(CircleShape).clickable(onClick = onDelete).padding(6.dp)) {
            AuroraIcon(
                AuroraIconKind.DELETE,
                Modifier.size(18.dp),
                MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** 一键复制按钮，复制后短暂显示「已复制」。报错信息很长时手动选中很麻烦。 */
@Composable
fun CopyButton(text: String, onCopy: (String) -> Unit) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                onCopy(text)
                copied = true
            }
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = Lang.s(if (copied) "已复制" else "复制"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** 把当前配置预估成「720x1608 · 25 帧 · 24Mbps」这样的一行摘要。
 *
 * 必须传入**真实屏幕尺寸与刷新率**：之前这里写死了 1080x2400 / 60f，
 * 导致摘要永远显示 1080x2400@60，与实际录出的 720x1608 不符，属于 UI 谎报。
 */
fun planSummary(config: RecordingConfig, screenWidth: Int, screenHeight: Int, refreshRate: Float): String {
    val size = VideoPlanner.planSize(screenWidth, screenHeight, config)
    val fps = VideoPlanner.planFrameRate(refreshRate, config)
    val bitRate = VideoPlanner.planBitRate(size, fps, config)
    val codec = when (config.codec.name) {
        "HEVC" -> "H.265"
        "AVC" -> "H.264"
        else -> Lang.s("自动编码")
    }
    // 画布被画面比例裁切时把「裁前 → 裁后」都显示出来。
    // 之前只显示裁切后的尺寸：原生画质 720x1608 被上次选过的 3:2 裁成 720x1080，
    // 界面上只看到 720x1080，看起来就像"没选 3:2 却被裁了"，其实是被设置记住了。
    val cropNote = run {
        if (VideoPlanner.aspectValue(config) == null) return@run ""
        val plain = VideoPlanner.planSize(
            screenWidth,
            screenHeight,
            config.copy(aspectRatio = AspectRatioMode.AUTO),
        )
        if (plain == size) "" else Lang.f("%s → %s（%s 已裁切）", plain, size, aspectLabel(config))
    }
    val sizeText = cropNote.ifEmpty { size.toString() }
    return Lang.f("%s · %s 帧 · %sMbps · %s", sizeText, fps, bitRate / 1_000_000, codec)
}

/** 画面比例名称，用于摘要里说明「被什么比例裁了」。 */
private fun aspectLabel(config: RecordingConfig): String = when (config.aspectRatio) {
    AspectRatioMode.AUTO -> Lang.s("跟随屏幕")
    AspectRatioMode.R16_9 -> "16:9"
    AspectRatioMode.R4_3 -> "4:3"
    AspectRatioMode.R3_2 -> "3:2"
    AspectRatioMode.R1_1 -> "1:1"
    AspectRatioMode.R21_9 -> "21:9"
    AspectRatioMode.CUSTOM ->
        "${trimNumber(config.customAspectW)}:${trimNumber(config.customAspectH)}"
}

/** 16.0 → "16"，2.35 → "2.35"，摘要里不出现多余的 ".0"。 */
private fun trimNumber(value: Float): String {
    if (value == value.toInt().toFloat()) return value.toInt().toString()
    return "%.2f".format(value).trimEnd('0').trimEnd('.')
}

/** 读取当前屏幕的真实尺寸与刷新率；预览等无窗口环境下回退到常见值。 */
@Composable
fun rememberScreenInfo(): ScreenInfo {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.currentWindowMetrics.bounds
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val refresh = dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f
            ScreenInfo(bounds.width(), bounds.height(), refresh)
        }.getOrElse { ScreenInfo(1080, 1920, 60f) }
    }
}

data class ScreenInfo(
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

// ---------------------------------------------------------------- 预览

@Composable
private fun PreviewFrame(state: RecordUiState, caps: Caps, videos: List<SavedVideo>) {
    AuroraTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            MainScreen(
                state = state,
                config = RecordingConfig(),
                caps = caps,
                videos = videos,
                onStart = {},
                onStop = {},
                onTogglePause = {},
                onChangeConfig = {},
                onRefreshVideos = {},
                onExportModule = {},
                onRequestShizuku = {},
                onDeleteVideo = {},
                onShareVideo = {},
                onDismissMessage = {},
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 880)
@Composable
private fun IdlePreview() {
    PreviewFrame(state = RecordUiState(), caps = Caps(), videos = emptyList())
}

@Preview(showBackground = true, widthDp = 400, heightDp = 880)
@Composable
private fun RecordingPreview() {
    PreviewFrame(
        state = RecordUiState(
            phase = RecordPhase.RECORDING,
            startedAt = System.currentTimeMillis(),
            accumulatedMs = 83_000L,
        ),
        caps = Caps(
            rootAvailable = true,
            privilegedAudio = true,
            shizuku = ShizukuBridge.Status.GRANTED,
        ),
        videos = emptyList(),
    )
}
