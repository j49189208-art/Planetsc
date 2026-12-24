package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.media.CapturableApp
import com.lbc.liblcat.planetsc.app.media.SavedVideo
import com.lbc.liblcat.planetsc.app.model.AspectRatioMode
import com.lbc.liblcat.planetsc.app.model.RecordingConfig
import com.lbc.liblcat.planetsc.app.model.VideoPlanner
import com.lbc.liblcat.planetsc.app.root.ShizukuBridge
import com.lbc.liblcat.planetsc.app.service.RecordPhase
import com.lbc.liblcat.planetsc.app.service.RecordUiState
import com.lbc.liblcat.planetsc.app.ui.theme.AuroraColors
import com.lbc.liblcat.planetsc.app.ui.theme.AuroraTheme
import com.lbc.liblcat.planetsc.app.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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

/**
 * 处于「可撤销」状态的删除。
 *
 * 点删除时只是把录像挂起：真正删掉 MediaStore 条目发生在 [UNDO_WINDOW_MS] 之后，
 * 由 Activity 侧的计时器执行，UI 只负责显示倒计时横幅。
 */
data class PendingUndo(
    /** 横幅文字，例如「已删除 2026-12-23 17:29:13」。 */
    val message: String,
    /** 每次删除递增，用来重启横幅的倒计时动画。 */
    val token: Int,
    val videos: List<SavedVideo> = emptyList(),
)

/** 「撤销删除」的倒计时窗口，毫秒。UI 动画与 Activity 的计时器共用这一个值。 */
internal const val UNDO_WINDOW_MS = 5000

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
    /** 删除（单条与批量共用）：只有倒计时结束后才真正落盘。 */
    onDeleteVideos: (List<SavedVideo>) -> Unit,
    /** 分享（单条与批量共用）。 */
    onShareVideos: (List<SavedVideo>) -> Unit,
    onDismissMessage: () -> Unit,
    /** 点录像条目/「已保存到相册」横幅时调用，参数是视频的 content uri。 */
    onOpenVideoUri: (String) -> Unit = {},
    onOpenAppPicker: () -> Unit = {},
    /** 是否需要「显示在其他应用上层」权限才会显示悬浮控制条。 */
    overlayAllowed: Boolean = false,
    onRequestOverlay: () -> Unit = {},
    /** 已限定的应用，用于显示图标在录制键下方。为空表示录全部。 */
    selectedApps: List<CapturableApp> = emptyList(),
    /** 非空时显示带倒计时的「撤销」横幅。 */
    pendingUndo: PendingUndo? = null,
    onUndoDelete: () -> Unit = {},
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
    //
    // 用 HorizontalPager 而不是 `when(tab)` 切换内容：这样左右滑动换页、
    // 点击底栏有系统级的跟手动画（页面跟手指走、还能看到相邻页的边），
    // 而 `when` 只能做淡入淡出，永远"啪"地一下。
    val pagerState = rememberPagerState(initialPage = MainTab.HOME.ordinal) {
        MainTab.entries.size
    }
    val scope = rememberCoroutineScope()
    val tab = MainTab.entries[pagerState.currentPage.coerceIn(0, MainTab.entries.lastIndex)]

    // 顶栏与底栏的高斯模糊：滚动内容整体作为模糊源（hazeSource），
    // 上下两条栏各自声明 hazeEffect，就能把"从它下面经过的内容"模糊掉。
    val hazeState = rememberHazeState()

    // 当前该显示的横幅：撤销优先于普通提示（删除时再给「查看」入口没有意义）。
    val activeBanner: BannerPayload? = when {
        pendingUndo != null -> BannerPayload(undo = pendingUndo)
        state.message != null -> BannerPayload(
            message = state.message,
            isError = state.isError,
            openUri = if (!state.isError) state.outputUri else null,
        )

        else -> null
    }
    // 退场动画期间 activeBanner 已经是 null，用最后一份非空内容撑着画面，
    // 否则会看到横幅在淡出过程中先"变空"再消失。
    var lastBanner by remember { mutableStateOf<BannerPayload?>(null) }
    LaunchedEffect(activeBanner) {
        if (activeBanner != null) lastBanner = activeBanner
    }

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState),
        ) { page ->
            val pageTab = MainTab.entries[page]
            // 每页一份滚动状态；到尽头的阻尼用系统自带的 overscrollEffect
            // （Android 12+ 是 stretch 拉伸，本身就有阻尼且跟手）。
            // 自己写过一版阻尼（onPreScroll/onPostScroll + graphicsLayer 位移），
            // 反复出现抖动、乱弹、极限处久留等问题，不如交给平台实现。
            val scrollState = rememberScrollState()
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 顶栏浮在内容之上，这里留出它的高度，内容从它下面滑过。
                Spacer(Modifier.height(TOP_BAR_HEIGHT))
                when (pageTab) {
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
                        onDelete = onDeleteVideos,
                        onShare = onShareVideos,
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
                // 底栏与横幅都浮在内容之上，这里留出它们的空间，最后一张卡片不会被压住。
                Spacer(Modifier.height(BOTTOM_BAR_HEIGHT + BANNER_RESERVE))
            }
        }
        TopBar(screen, hazeState, Modifier.align(Alignment.TopCenter))
        // 横幅只有一个位置，谁先谁占；而且浮在底栏上方盖住内容，不再把卡片往下挤。
        AnimatedVisibility(
            visible = activeBanner != null,
            enter = fadeIn(tween(220)) +
                slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 },
            exit = fadeOut(tween(180)) +
                slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp)
                .padding(bottom = BOTTOM_BAR_HEIGHT + 12.dp),
        ) {
            val shown = activeBanner ?: lastBanner
            if (shown != null) {
                val undo = shown.undo
                if (undo != null) {
                    UndoDeleteBanner(pending = undo, onUndo = onUndoDelete)
                } else {
                    MessageBanner(
                        message = shown.message.orEmpty(),
                        isError = shown.isError,
                        onDismiss = onDismissMessage,
                        onOpen = shown.openUri?.let { uri ->
                            { onOpenVideoUri(uri) }
                        },
                    )
                }
            }
        }
        MainNavBar(
            current = tab,
            onSelect = { target ->
                // 点底栏用动画滑过去，而不是直接跳页。
                scope.launch { pagerState.animateScrollToPage(target.ordinal) }
            },
            hazeState = hazeState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** 悬浮横幅的内容：撤销删除，或一条普通提示。两者互斥。 */
private data class BannerPayload(
    val undo: PendingUndo? = null,
    val message: String? = null,
    val isError: Boolean = false,
    val openUri: String? = null,
)



/**
 * 页头胶囊：滚动时固定在顶部，内容从它下面经过。
 *
 * 真正的高斯模糊由 haze 提供（`hazeSource` 在内容列上、`hazeBlur` 在这里），
 * Compose 自带的 `Modifier.blur` 做不到——它只模糊节点自己的内容，
 * 拿不到下面滚动内容的像素。再叠一层均匀的半透明底色当磨砂色调。
 *
 * 底色**必须是均匀的**：上一版用了竖向渐变（顶部 alpha 0.96 → 底部 0），
 * 结果是我的遮罩越往上越不透明，把模糊盖掉了，看着就像"模糊往上淡出"。
 * 均匀半透明才能让整条栏的模糊强度一致。
 */
@Composable
private fun TopBar(
    screen: ScreenInfo,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val bg = MaterialTheme.colorScheme.background
    Box(
        modifier
            .fillMaxWidth()
            .height(TOP_BAR_HEIGHT)
            // 用 Backdrop（而不是 Sources）：文档说「大多数情况用 Backdrop」，
            // 它在 Android 上走窗口级原生 backdrop 渲染，不依赖把源内容抓成位图。
            // 底色放进 style 的 backgroundColor，不再另外叠一层 background——
            // 否则容易像上一版那样变成"只有半透明底、看不出模糊"。
            .hazeBlur(
                input = HazeInput.Backdrop(hazeState),
                style = HazeBlurStyle {
                    blurRadius(24.dp)
                    backgroundColor(bg.copy(alpha = 0.55f))
                },
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Header(screen)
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
            // 卡片标题已经写了「语言」，这里不再重复第二遍。
            label = "",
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
 *
 * 和顶栏一样，底栏也用 haze 把经过它下面的内容模糊掉（磨砂效果），
 * 底色同样是均匀半透明（理由见 [TopBar] 的注释：渐变会把模糊盖掉）。
 */
@Composable
private fun MainNavBar(
    current: MainTab,
    onSelect: (MainTab) -> Unit,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val bg = MaterialTheme.colorScheme.background
    Column(
        modifier
            .fillMaxWidth()
            .hazeBlur(
                input = HazeInput.Backdrop(hazeState),
                style = HazeBlurStyle {
                    blurRadius(24.dp)
                    backgroundColor(bg.copy(alpha = 0.72f))
                },
            ),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                // 分隔线压得很淡：上缘已经是渐隐的，再画一条实线会重新出现硬缝。
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        )
        NavigationBar(
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
        ) {
            MainTab.entries.forEach { item ->
                val selected = item == current
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelect(item) },
                    icon = {
                        AuroraIcon(
                            kind = item.icon,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = {
                        Text(
                            text = Lang.s(item.label),
                            style = MaterialTheme.typography.labelSmall,
                            // 选中项字重加到 SemiBold：只靠颜色时在深色底上
                            // 很容易看不出当前在哪一页。
                            fontWeight = if (selected) FontWeight.SemiBold else null,
                        )
                    },
                    // 选中态要一眼看出来：
                    // - 图标和文字都上主色（亮蓝），不再是"灰白 → 稍亮灰白"；
                    // - 胶囊指示器用主色 22% 的浅底，比 MD3 默认的
                    //   secondaryContainer（近黑蓝 #1D2B38）在深色背景上明显得多；
                    // - 未选中用 onSurfaceVariant，和选中拉开对比。
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}

/** 页头（标题 + 副标题）高度，内容区按它留上边距。 */
private val TOP_BAR_HEIGHT = 68.dp

/** 底栏高度：1dp 分隔线 + MD3 NavigationBar 的 80dp。 */
private val BOTTOM_BAR_HEIGHT = 81.dp

/** 悬浮横幅占的高度：内容区在底部多留出这么多，滚到底时横幅不会盖住最后一张卡片。 */
private val BANNER_RESERVE = 76.dp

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

/**
 * 页头。
 *
 * 副标题之前是写死的「Android 15 · 1080p 高帧率」——所有 tab 都显示同一句，
 * 而且和本机实际情况无关，是误导性文案。改成读当前屏幕的分辨率与刷新率，
 * 至少它说的是这台设备真实的样子。
 */
@Composable
private fun Header(screen: ScreenInfo) {
    Column {
        Text(
            text = "Planetsc",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "${screen.width} × ${screen.height} · ${screen.refreshRate.roundToInt()} Hz",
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

/**
 * 删除后的可撤销横幅。
 *
 * 三件事和普通 [MessageBanner] 不同：
 * - 右侧是**黄色的「撤销」按钮**（不是蓝色文字）；
 * - 整块四周有一圈倒计时描边，长度随时间缩短；
 * - 倒计时归零后不是消失动画，而是由 Activity 侧的计时器落盘删除并清掉状态，
 *   横幅跟着一起没了。这里只负责画进度，**不负责触发删除**，
 *   否则动画和真实删除会各跑一遍、删两次。
 */
@Composable
private fun UndoDeleteBanner(
    pending: PendingUndo,
    onUndo: () -> Unit,
) {
    // 1f → 0f：描边从完整一圈缩到没。
    val progress = remember { Animatable(1f) }
    LaunchedEffect(pending.token) {
        progress.snapTo(1f)
        progress.animateTo(0f, tween(UNDO_WINDOW_MS, easing = LinearEasing))
    }
    val yellow = Color(0xFFFFC94D)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        // 倒计时圈：沿圆角矩形描边画一段随时间缩短的弧。
        Canvas(Modifier.matchParentSize()) {
            val stroke = 2.dp.toPx()
            val inset = stroke / 2f
            val perimeter = Path().apply {
                addRoundRect(
                    RoundRect(
                        left = inset,
                        top = inset,
                        right = size.width - inset,
                        bottom = size.height - inset,
                        cornerRadius = CornerRadius(14.dp.toPx()),
                    ),
                )
            }
            val measure = PathMeasure()
            measure.setPath(perimeter, false)
            val dest = Path()
            measure.getSegment(0f, measure.length * progress.value.coerceIn(0f, 1f), dest, true)
            drawPath(dest, yellow, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = pending.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(yellow)
                    .clickable(onClick = onUndo)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = Lang.s("撤销"),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF2A1F00),
                )
            }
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
            // 待机也用珊瑚红：之前主录制键是蓝灰、悬浮球却是红，同一个「录制」
            // 语义在界面里出现了两种颜色。现在两边统一成同一个强调色。
            color = if (active) AuroraColors.RecordDim else AuroraColors.Record,
            modifier = Modifier
                .size(74.dp)
                .clickable(onClick = onClick),
        ) {
            Box(contentAlignment = Alignment.Center) {
                AuroraIcon(
                    kind = if (active) AuroraIconKind.STOP else AuroraIconKind.RECORD,
                    modifier = Modifier.size(30.dp),
                    tint = if (active) AuroraColors.Record else Color.White,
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
        // FlowRow 而不是 Row：三个标签在窄屏/长译文（"Shizuku not running"）下
        // 会自动折行，不会像之前那样硬挤成一列四行的竖条。
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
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
                // 之前这里写死 CHECK：状态是「未运行」时还挂个对勾，语义完全反了。
                if (caps.shizuku == ShizukuBridge.Status.GRANTED) {
                    AuroraIconKind.CHECK
                } else {
                    AuroraIconKind.SETTINGS
                },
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
        Spacer(Modifier.height(10.dp))
        // 一句状态说明就够了：root 探测的原始报错（su: ... error=2）挪进标签详情，
        // 铺在卡片上只是噪音；「录屏始终需要系统授权」那句也并进来了。
        Text(
            text = if (caps.rootAvailable) {
                Lang.s("内录会按可用能力自动回退；点上方标签查看状态。")
            } else {
                Lang.s("未取得 root，内录仅支持系统录屏授权，受应用策略限制。")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onExportModule) {
                Text(Lang.s("导出特权模块"))
            }
            if (caps.shizuku == ShizukuBridge.Status.NO_PERMISSION) {
                OutlinedButton(onClick = onRequestShizuku) { Text(Lang.s("授权 Shizuku")) }
            }
        }
        Spacer(Modifier.height(10.dp))
        // 悬浮控制条：录制中不必切回本应用即可暂停/停止。
        // 做成开关而不是「按钮 + 下方说明」，省掉两行文字，状态一眼可见。
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (overlayAllowed) {
                        Lang.s("悬浮控制条已开启")
                    } else {
                        Lang.s("授权悬浮控制条")
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (overlayAllowed) {
                        Lang.s("录制时显示可拖动的控制条。")
                    } else {
                        Lang.s("需要「显示在其他应用上层」权限。")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = overlayAllowed,
                // 关掉时不做任何事：权限没法在这个对话框里撤回，点了只负责去申请。
                onCheckedChange = { want -> if (want) onRequestOverlay() },
            )
        }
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
    onDelete: (List<SavedVideo>) -> Unit,
    onShare: (List<SavedVideo>) -> Unit,
    /** 点某一条 → 跳到系统相册/播放器观看。 */
    onOpen: (SavedVideo) -> Unit = {},
) {
    // 批量处理：进入选择模式后点条目是勾选，底部出现分享/删除。
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }

    // 列表变化后（删掉了、新录了）清掉已经不存在的勾选，避免带着幽灵 id 去删。
    LaunchedEffect(videos) {
        val alive = videos.map { it.uri.toString() }.toSet()
        picked = picked.filter { it in alive }.toSet()
        if (videos.isEmpty()) selecting = false
    }
    val pickedVideos = videos.filter { it.uri.toString() in picked }

    SectionCard(
        title = Lang.s("最近录像"),
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (videos.isNotEmpty()) {
                    Text(
                        text = Lang.s(if (selecting) "取消" else "选择"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                selecting = !selecting
                                picked = emptySet()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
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
            }
        },
    ) {
        if (videos.isEmpty()) {
            Text(
                text = Lang.s("还没有录像，去首页开始录制。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (selecting) {
                BatchActionRow(
                    pickedCount = pickedVideos.size,
                    allPicked = pickedVideos.size == videos.size,
                    onToggleAll = {
                        picked = if (pickedVideos.size == videos.size) {
                            emptySet()
                        } else {
                            videos.map { it.uri.toString() }.toSet()
                        }
                    },
                    onShare = { onShare(pickedVideos) },
                    onDelete = {
                        onDelete(pickedVideos)
                        selecting = false
                        picked = emptySet()
                    },
                )
            }
            videos.forEach { video ->
                val id = video.uri.toString()
                VideoRow(
                    video = video,
                    selecting = selecting,
                    picked = id in picked,
                    onDelete = { onDelete(listOf(video)) },
                    onShare = { onShare(listOf(video)) },
                    onOpen = {
                        if (selecting) {
                            picked = if (id in picked) picked - id else picked + id
                        } else {
                            onOpen(video)
                        }
                    },
                )
            }
        }
    }
}

/** 批量操作条：全选、已选数量、分享与删除。 */
@Composable
private fun BatchActionRow(
    pickedCount: Int,
    allPicked: Boolean,
    onToggleAll: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = Lang.s(if (allPicked) "取消全选" else "全选"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleAll)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        )
        Spacer(Modifier.weight(1f))
        if (pickedCount > 0) {
            Text(
                text = Lang.f("已选 %d", pickedCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = Lang.s("分享"),
            style = MaterialTheme.typography.labelMedium,
            color = if (pickedCount > 0) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            },
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = pickedCount > 0, onClick = onShare)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Text(
            text = Lang.s("删除"),
            style = MaterialTheme.typography.labelMedium,
            color = if (pickedCount > 0) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            },
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = pickedCount > 0, onClick = onDelete)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun VideoRow(
    video: SavedVideo,
    /** 批量选择模式：此时行左侧显示勾选框，右侧的分享/删除图标隐藏。 */
    selecting: Boolean = false,
    picked: Boolean = false,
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
        if (selecting) {
            Checkbox(
                checked = picked,
                onCheckedChange = { onOpen() },
            )
            Spacer(Modifier.width(4.dp))
        }
        VideoThumb(video.uri)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = prettyVideoName(video.displayName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            // 分成两行固定结构：之前所有信息挤在一行，右边还有两个图标，
            // 「≈2.3Mbps」会被挤到第二行，看着像排版坏了。
            Text(
                text = buildString {
                    append(formatElapsed(video.durationMs))
                    if (video.width > 0) append(" · ${video.width}×${video.height}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(formatBytes(video.sizeBytes))
                    // 实测平均码率 = 体积 × 8 ÷ 时长。码率滑块改了直接看这个数字，
                    // 不用再靠"两个文件大小差多少"猜，也能解释"短的反倒更大"——
                    // 那是码率更高，不是时长越小文件越大。
                    val mbps = if (video.durationMs > 0 && video.sizeBytes > 0) {
                        video.sizeBytes * 8.0 / (video.durationMs / 1000.0) / 1_000_000.0
                    } else {
                        0.0
                    }
                    if (mbps > 0.0) append(" · ${"%.1f".format(mbps)} Mbps")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 选择模式下这两个图标让位给勾选框，避免一行里三处可点、互相抢点击。
        if (!selecting) {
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
}

/**
 * 录像缩略图。
 *
 * 用 `ContentResolver.loadThumbnail`（API 29+，本项目 minSdk 30）从 MediaStore 取帧，
 * 在 IO 线程解码：128x128 只够填满 40–56dp 的方块，比整段解码省得多。
 * 加载中/失败时退回到一块带播放图标的中性底，不会让这一行突然变空白。
 */
@Composable
private fun VideoThumb(uri: Uri, size: Dp = 56.dp) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver
                    .loadThumbnail(uri, android.util.Size(128, 128), null)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            AuroraIcon(
                AuroraIconKind.VIDEO,
                Modifier.size(22.dp),
                MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 把文件名里的机器格式换成给人看的格式：
 * `Planetsc_20261223_161449.mp4` → `2026-12-23 16:14:49`。
 *
 * 之前直接显示原名，被截断成 `Planetsc_20261223_161449.m`（连接扩展名都截了），
 * 既看不出是哪天的，也看不出是什么。
 */
private val VIDEO_STAMP = Regex("""(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})""")

internal fun prettyVideoName(raw: String): String {
    val body = raw.substringBeforeLast('.', raw).removePrefix("Planetsc_")
    val m = VIDEO_STAMP.matchEntire(body) ?: return body
    val g = m.groupValues
    return "${g[1]}-${g[2]}-${g[3]} ${g[4]}:${g[5]}:${g[6]}"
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
                onDeleteVideos = {},
                onShareVideos = {},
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
