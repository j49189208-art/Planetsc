package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.model.AspectRatioMode
import com.lbc.liblcat.planetsc.app.model.AudioSourceMode
import com.lbc.liblcat.planetsc.app.model.FrameRateMode
import com.lbc.liblcat.planetsc.app.model.OrientationMode
import com.lbc.liblcat.planetsc.app.model.RecordingConfig
import com.lbc.liblcat.planetsc.app.model.ResolutionMode
import com.lbc.liblcat.planetsc.app.model.VideoCodecChoice
import com.lbc.liblcat.planetsc.app.model.VideoPlanner
import com.lbc.liblcat.planetsc.app.root.RootShell
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val resolutionLabels = listOf(
    "360p", "480p", "720p", "1080p", "1440p", "原生画质", "自定义",
)
private val codecLabels = listOf("自动", "H.264", "H.265")
private val audioLabels = listOf("静音", "仅麦克风", "仅系统内录", "麦克风 + 内录")
private val aspectLabels = listOf(
    "跟随屏幕", "16:9", "4:3", "3:2", "1:1", "21:9", "自定义",
)
private val orientationLabels = listOf("自动", "竖屏", "横屏")

/** 帧率滑块的步长：只允许 10 的倍数。 */
private const val FPS_STEP = 10

/** 帧率滑块下限：贴着 VideoPlanner.MIN_FPS(15) 向上取整到 10 的倍数，即 20。 */
private const val FPS_SLIDER_MIN = 20

/** 把滑块拖出来的任意值吸附到最近的 10 的倍数，并钳在合法范围内。 */
private fun snapFps(raw: Float): Int {
    val snapped = ((raw + FPS_STEP / 2f) / FPS_STEP).toInt() * FPS_STEP
    return snapped.coerceIn(FPS_SLIDER_MIN, VideoPlanner.MAX_FPS)
}

/** 把值吸附到 [step] 的整数倍（码率拖动按 0.5 Mbps 吸附）。 */
private fun snapStep(raw: Float, step: Float): Float =
    if (step <= 0f) raw else Math.round(raw / step) * step

/**
 * 录制参数面板。
 *
 * [editable] 为 false 时（录制进行中）所有开关与选项都不响应：
 * 中途改分辨率/码率会让正在运行的编码器状态与实际参数不一致，
 * 停止后保存出来的文件规格也会和界面对不上。
 *
 * 所有 `onChange` 的 lambda 参数都写了显式类型 [RecordingConfig]：
 * Compose 预览解释器推断不出隐式 `it` 的类型，显式标注后预览才能渲染。
 */
@Composable
fun SettingsSection(
    config: RecordingConfig,
    rootAvailable: Boolean,
    remoteSubmixHal: Boolean,
    editable: Boolean,
    onPickApps: () -> Unit,
    onChange: ((RecordingConfig) -> RecordingConfig) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 自动码率（按当前画布/帧率算出的推荐值，单位 Mbps），标在码率滑块的推荐刻度上。
     * 0 表示不标。由调用方算好传入，因为这里拿不到真实屏幕尺寸。
     */
    recommendedBitRateMbps: Int = 0,
) {
    // 录制中锁定参数：包一层 alpha 提示不可操作。
    Box(
        modifier = modifier.alpha(if (editable) 1f else 0.5f),
    ) {
        SettingsSectionContent(
            config = config,
            rootAvailable = rootAvailable,
            remoteSubmixHal = remoteSubmixHal,
            editable = editable,
            onPickApps = onPickApps,
            onChange = onChange,
            recommendedBitRateMbps = recommendedBitRateMbps,
        )
    }
}

@Composable
private fun SettingsSectionContent(
    config: RecordingConfig,
    rootAvailable: Boolean,
    remoteSubmixHal: Boolean,
    editable: Boolean,
    onPickApps: () -> Unit,
    onChange: ((RecordingConfig) -> RecordingConfig) -> Unit,
    recommendedBitRateMbps: Int = 0,
) {
    SectionCard(title = Lang.s("录制参数")) {
        SilentCaptureRow(
            enabled = config.silentCapture,
            rootAvailable = rootAvailable,
            remoteSubmixHal = remoteSubmixHal,
            editable = editable,
            onToggle = { want ->
                onChange { current: RecordingConfig -> current.copy(silentCapture = want) }
            },
        )
        // 档位多，用折行摊开（横向滚动会把最后几个档位藏到屏幕外）。
        OptionWrapRow(
            label = "分辨率",
            enabled = editable,
            options = resolutionLabels,
            selectedIndex = config.resolution.ordinal,
            onSelect = { index ->
                onChange { current: RecordingConfig ->
                    current.copy(resolution = ResolutionMode.entries[index])
                }
            },
        )
        // 自定义宽高紧跟在分辨率后面（之前错放在帧率滑块下面，看着像是帧率的子项）。
        if (config.resolution == ResolutionMode.CUSTOM) {
            NumberInputRow(
                label = Lang.s("宽度"),
                value = config.customWidth.toFloat(),
                suffix = "px",
                enabled = editable,
                min = 16f,
                max = VideoPlanner.MAX_EDGE.toFloat(),
                onCommit = { v: Float ->
                    onChange { current: RecordingConfig ->
                        current.copy(customWidth = v.roundToInt())
                    }
                },
            )
            NumberInputRow(
                label = Lang.s("高度"),
                value = config.customHeight.toFloat(),
                suffix = "px",
                enabled = editable,
                min = 16f,
                max = VideoPlanner.MAX_EDGE.toFloat(),
                onCommit = { v: Float ->
                    onChange { current: RecordingConfig ->
                        current.copy(customHeight = v.roundToInt())
                    }
                },
            )
        }
        SliderRow(
            label = Lang.s("帧率"),
            value = config.customFps,
            range = FPS_SLIDER_MIN.toFloat()..VideoPlanner.MAX_FPS.toFloat(),
            // 连续滑块 + 手动吸附到 10 的倍数，避免在轨道上画一百多个刻度点。
            steps = 0,
            enabled = editable,
            suffix = Lang.s("帧"),
            // 允许小数：键入 59.5 也接受，实际编码时取整。
            decimals = true,
            onValueChange = { v: Float ->
                onChange { current: RecordingConfig ->
                    current.copy(
                        frameRate = FrameRateMode.CUSTOM,
                        customFps = snapFps(v).toFloat(),
                    )
                }
            },
            onCommit = { v: Float ->
                onChange { current: RecordingConfig ->
                    current.copy(
                        frameRate = FrameRateMode.CUSTOM,
                        customFps = v.coerceIn(
                            FPS_SLIDER_MIN.toFloat(),
                            VideoPlanner.MAX_FPS.toFloat(),
                        ),
                    )
                }
            },
            // 推荐档位：30 帧省电，60 帧是绝大多数设备都能稳定跑满的均衡值。
            marks = listOf(
                SliderMark(30f, "30"),
                SliderMark(60f, Lang.f("推荐 %s", "60"), recommended = true),
            ),
        )

        OptionRow(
            label = "录制方向",
            enabled = editable,
            options = orientationLabels,
            selectedIndex = config.orientation.ordinal,
            onSelect = { index ->
                onChange { current: RecordingConfig ->
                    current.copy(orientation = OrientationMode.entries[index])
                }
            },
        )
        // 用折行而非横向滚动：之前选项超出屏幕时「自定义」被藏在滚动区外，
        // 用户看不到也点不到，才会觉得"改不了画面比例"。
        OptionWrapRow(
            label = "画面比例",
            enabled = editable,
            options = aspectLabels,
            selectedIndex = config.aspectRatio.ordinal,
            onSelect = { index ->
                onChange { current: RecordingConfig ->
                    current.copy(aspectRatio = AspectRatioMode.entries[index])
                }
            },
        )
        if (config.aspectRatio == AspectRatioMode.CUSTOM) {
            // 自定义比例：两个可直接输入的框，允许小数（2.35 : 1 这类）。
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = Lang.s("自定义比例"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                NumberField(
                    value = config.customAspectW,
                    enabled = editable,
                    decimals = true,
                    min = 0.01f,
                    max = 100f,
                    onCommit = { v: Float ->
                        onChange { current: RecordingConfig ->
                            current.copy(customAspectW = v)
                        }
                    },
                )
                Text(
                    text = ":",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                NumberField(
                    value = config.customAspectH,
                    enabled = editable,
                    decimals = true,
                    min = 0.01f,
                    max = 100f,
                    onCommit = { v: Float ->
                        onChange { current: RecordingConfig ->
                            current.copy(customAspectH = v)
                        }
                    },
                )
            }
        }
        OptionRow(
            label = "编码格式",
            enabled = editable,
            options = codecLabels,
            selectedIndex = config.codec.ordinal,
            onSelect = { index ->
                onChange { current: RecordingConfig ->
                    current.copy(codec = VideoCodecChoice.entries[index])
                }
            },
        )
        SliderRow(
            label = Lang.s("码率"),
            value = config.bitRateMbps,
            range = 0f..VideoPlanner.MAX_BITRATE_MBPS.toFloat(),
            // steps = 0 才是连续滑块；之前传 MAX_BITRATE_MBPS - 1 会在整条轨道上
            // 画出 59 个刻度圆点，看起来像一排芝麻。
            steps = 0,
            enabled = editable,
            suffix = "Mbps",
            decimals = true,
            // 0 表示自动：直接在数值框旁写明，免得用户以为设成 0 就没码率。
            caption = if (config.bitRateMbps == 0f) Lang.s("自动") else "",
            onValueChange = { v: Float ->
                onChange { current: RecordingConfig ->
                    // 拖动时按 0.5 Mbps 吸附；要更精确可以直接点数值框键入。
                    current.copy(bitRateMbps = snapStep(v, 0.5f))
                }
            },
            onCommit = { v: Float ->
                onChange { current: RecordingConfig ->
                    current.copy(
                        bitRateMbps = v.coerceIn(
                            0f,
                            VideoPlanner.MAX_BITRATE_MBPS.toFloat(),
                        ),
                    )
                }
            },
            // 推荐值就是「自动」按档位公式算出的那个数，随分辨率/帧率/编码变化。
            marks = if (recommendedBitRateMbps > 0) {
                listOf(
                    SliderMark(
                        recommendedBitRateMbps.toFloat(),
                        Lang.f("推荐 %s", recommendedBitRateMbps),
                        recommended = true,
                    ),
                )
            } else {
                emptyList()
            },
        )
        OptionRow(
            label = "声音来源",
            enabled = editable,
            options = audioLabels,
            selectedIndex = config.audio.ordinal,
            onSelect = { index ->
                onChange { current: RecordingConfig ->
                    current.copy(audio = AudioSourceMode.entries[index])
                }
            },
        )
        // 始终渲染这一行。之前用 if (usesInternalAudio) 包住，
        // 默认「仅麦克风」时整行消失，用户根本找不到入口。
        AppFilterRow(
            selectedCount = config.targetUids.size,
            enabled = config.usesInternalAudio && editable,
            onClick = onPickApps,
        )
        // 免弹窗模式没有 MediaProjection，内录只能靠 REMOTE_SUBMIX；
        // 而它依赖 r_submix HAL，缺失时这条路彻底走不通。
        if (config.silentCapture && config.usesInternalAudio && !remoteSubmixHal) {
            AudioConflictNotice(
                onSwitchToProjection = {
                    // 一键切到系统授权模式：保留用户选的声音来源，只关掉免弹窗。
                    onChange { current: RecordingConfig ->
                        current.copy(silentCapture = false)
                    }
                },
                onFallbackToMic = {
                    onChange { current: RecordingConfig ->
                        current.copy(audio = AudioSourceMode.MIC)
                    }
                },
            )
        }
    }
}
/**
 * 免弹窗与系统内录在本机互斥时的提示。
 *
 * 不用「仅提示」而给按钮，是因为这个冲突无法自动解决：
 * 免弹窗依赖 root screenrecord（无音频能力），内录依赖 MediaProjection（必然弹窗）。
 * 让用户一键选边，比让他自己去翻设置更快。
 */
@Composable
private fun AudioConflictNotice(
    onSwitchToProjection: () -> Unit,
    onFallbackToMic: () -> Unit,
) {
    val container = MaterialTheme.colorScheme.errorContainer
    val content = MaterialTheme.colorScheme.onErrorContainer
    val scope = rememberCoroutineScope()
    var diagnosis by remember { mutableStateOf<String?>(null) }
    var diagnosing by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = Lang.s("免弹窗与内录不可同时使用"),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = content,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = Lang.s("本机缺少 r_submix，免弹窗模式下仅支持麦克风。"),
            style = MaterialTheme.typography.labelSmall,
            color = content,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onSwitchToProjection) {
                Text(Lang.s("改用系统授权"), style = MaterialTheme.typography.labelMedium)
            }
            TextButton(onClick = onFallbackToMic) {
                Text(
                    Lang.s("仅使用麦克风"),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        TextButton(
            onClick = {
                if (diagnosing) return@TextButton
                diagnosing = true
                scope.launch {
                    diagnosis = withContext(Dispatchers.IO) {
                        RootShell.diagnoseRemoteSubmix().summary()
                    }
                    diagnosing = false
                }
            },
            enabled = !diagnosing,
        ) {
            Text(
                text = Lang.s(if (diagnosing) "正在诊断…" else "诊断内录能力"),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }

    diagnosis?.let { text ->
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { diagnosis = null },
            confirmButton = {
                TextButton(onClick = { diagnosis = null }) { Text(Lang.s("关闭")) }
            },
            dismissButton = {
                TextButton(onClick = { copyToClipboard(context, text) }) {
                    Text(Lang.s("复制"))
                }
            },
            title = { Text(Lang.s("内录能力诊断")) },
            text = {
                Text(text, style = MaterialTheme.typography.labelSmall)
            },
        )
    }
}

@Composable
private fun SilentCaptureRow(
    enabled: Boolean,
    rootAvailable: Boolean,
    remoteSubmixHal: Boolean,
    editable: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val canToggle = rootAvailable && editable
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = Lang.s("免弹窗录制"),
                style = MaterialTheme.typography.labelLarge,
                color = if (rootAvailable) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            // 只留一行代价说明：之前把「怎么做到」和「有什么限制」拼成两段长文，
            // 还要按语言判断句点后补不补空格，读起来累。
            Text(
                text = if (!remoteSubmixHal) {
                    Lang.s("开启后仅支持麦克风，无法内录。")
                } else {
                    Lang.s("无法选择编码器与精确帧率。")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled && canToggle,
            onCheckedChange = { if (canToggle) onToggle(it) },
            enabled = canToggle,
        )
    }
}

/**
 * 滑块上的一个标记（推荐值/档位）。
 * [recommended] 为 true 用主题主色高亮，例如「推荐 60」；
 * 其余用次要色，例如普通档位「30」。
 */
private data class SliderMark(
    val value: Float,
    val label: String,
    val recommended: Boolean = false,
)

/** `Slider` 的 `track` 参数是实验 API，所以必须显式 opt-in。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    enabled: Boolean = true,
    /** 数值框的单位，例如「帧」「Mbps」。 */
    suffix: String = "",
    /** 数值框是否接受小数。 */
    decimals: Boolean = false,
    /** 数值左侧的小注，例如码率为 0 时标「自动」。 */
    caption: String = "",
    marks: List<SliderMark> = emptyList(),
    /** 数值框提交（点进去直接键入）时回调；与拖动时的吸附规则可以不同。 */
    onCommit: (Float) -> Unit = onValueChange,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (caption.isNotEmpty()) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
            }
            // 右侧数字不再是只读文本：点进去就能直接键入（允许小数），
            // 改 59.5 或 12.5 Mbps 这种值不必靠拖。
            NumberField(
                value = value,
                onCommit = onCommit,
                enabled = enabled,
                suffix = suffix,
                decimals = decimals,
                min = range.start,
                max = range.endInclusive,
                fieldWidth = 108.dp,
            )
        }
        Slider(
            // 键入的值可能暂时落在范围外（例如 15 帧 < 滑块下限 20），
            // Slider 自身不钳制，这里先夹一下。
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            // Material3 1.4 的滑轨末端默认画一个"停止指示点"（drawStopIndicator）。
            // 在深色界面上它就是轨道右端一个来路不明的小圆点，纯粹是噪音，
            // 自己画一条不带指示点的轨道把它去掉。
            track = { sliderState ->
                SliderDefaults.Track(
                    sliderState = sliderState,
                    enabled = enabled,
                    drawStopIndicator = {},
                )
            },
        )
        if (marks.isNotEmpty()) SliderMarks(marks, range)
    }
}

/**
 * 在滑块下方画推荐值刻度。
 *
 * Material3 的 Slider 没有内置"推荐值标记"：给它传 steps 会变成一长排圆点
 * （之前就被吐槽成"一排芝麻"），所以这里自己画——一小根竖线加下面的文字，
 * 横向位置按滑块行程换算。
 *
 * 行程要扣掉两端各一个拇指半径（Material3 默认 10dp），否则刻度会和滑块
 * 实际能到达的位置对不上。
 */
@Composable
private fun SliderMarks(marks: List<SliderMark>, range: ClosedFloatingPointRange<Float>) {
    val span = range.endInclusive - range.start
    if (span <= 0f) return
    val measurer = rememberTextMeasurer()
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(22.dp)) {
        val inset = 10.dp.toPx()
        val usable = size.width - inset * 2
        if (usable <= 0f) return@Canvas
        val textStyle = TextStyle(fontSize = 10.sp)
        marks.forEach { mark ->
            val fraction = ((mark.value - range.start) / span).coerceIn(0f, 1f)
            val x = inset + fraction * usable
            drawLine(
                color = if (mark.recommended) primary else muted.copy(alpha = 0.5f),
                start = Offset(x, 0f),
                end = Offset(x, 6.dp.toPx()),
                strokeWidth = if (mark.recommended) 2.dp.toPx() else 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
            val layout = measurer.measure(mark.label, textStyle)
            // 靠近两端时把文字往里推，避免被裁掉一半。
            val maxX = (size.width - layout.size.width).coerceAtLeast(0f)
            val textX = (x - layout.size.width / 2f).coerceIn(0f, maxX)
            drawText(
                textLayoutResult = layout,
                color = if (mark.recommended) primary else muted,
                topLeft = Offset(textX, 7.dp.toPx()),
            )
        }
    }
}

/** 一行「标签 + 可直接输入的数字框」，例如自定义宽高。 */
@Composable
private fun NumberInputRow(
    label: String,
    value: Float,
    onCommit: (Float) -> Unit,
    enabled: Boolean = true,
    suffix: String = "",
    decimals: Boolean = false,
    min: Float = 1f,
    max: Float = 99_999f,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        NumberField(
            value = value,
            onCommit = onCommit,
            enabled = enabled,
            suffix = suffix,
            decimals = decimals,
            min = min,
            max = max,
        )
    }
}

/**
 * 数字输入框。取代原来的「− 数值 +」加减按钮：
 * 改 2160px 这种值要点十八次，而且加减步长写死 120，根本对不上想要的分辨率。
 *
 * 行为：输入中途允许不完整（如「1.」），只在可解析且落在 [min, max] 内时提交；
 * 失焦时把不合法/超范围的值钳回范围并规范文本，避免留下一个界面与实际不一致的数。
 */
@Composable
private fun NumberField(
    value: Float,
    onCommit: (Float) -> Unit,
    enabled: Boolean = true,
    suffix: String = "",
    decimals: Boolean = false,
    min: Float = 1f,
    max: Float = 99_999f,
    fieldWidth: Dp = 124.dp,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(formatNumber(value)) }

    // 外部值（拖滑块、切换预设、恢复设置）变化时回写文字；
    // 但正在输入时不按 value 无脑重置：键入「12.」会被解析成 12.0 并提交，
    // 若立刻按值重置文本，小数点会被吃掉，永远打不出 12.5 这类数。
    LaunchedEffect(value, focused) {
        val parsed = text.toFloatOrNull()
        if (!focused || parsed != value) text = formatNumber(value)
    }

    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            val filtered = filterNumber(raw, decimals)
            text = filtered
            val parsed = filtered.toFloatOrNull()
            if (parsed != null && parsed >= min && parsed <= max) onCommit(parsed)
        },
        enabled = enabled,
        singleLine = true,
        suffix = if (suffix.isEmpty()) {
            null
        } else {
            { Text(suffix, style = MaterialTheme.typography.labelSmall) }
        },
        textStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimals) KeyboardType.Decimal else KeyboardType.Number,
        ),
        modifier = modifier
            .width(fieldWidth)
            .onFocusChanged { state ->
                val wasFocused = focused
                focused = state.isFocused
                // 失焦时把不合法/超范围的值钳回范围并规范文本，
                // 避免留下一个界面与实际不一致的数（例如只输入了「1.」）。
                if (wasFocused && !state.isFocused) {
                    val parsed = text.toFloatOrNull()
                    val fixed = (parsed ?: value).coerceIn(min, max)
                    text = formatNumber(fixed)
                    if (fixed != value) onCommit(fixed)
                }
            },
    )
}

/** 只保留数字（可选一个小数点），并限长 6 位。 */
private fun filterNumber(raw: String, decimals: Boolean): String {
    val out = StringBuilder()
    var dot = false
    for (ch in raw) {
        if (ch.isDigit()) {
            out.append(ch)
        } else if (decimals && ch == '.' && !dot) {
            dot = true
            out.append('.')
        }
    }
    return out.toString().take(6)
}

/** 整数不带小数点，小数最多两位并去掉多余的 0。 */
private fun formatNumber(value: Float): String {
    if (value == value.toInt().toFloat()) return value.toInt().toString()
    return "%.2f".format(value).trimEnd('0').trimEnd('.')
}
