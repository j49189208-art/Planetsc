package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import com.lbc.liblcat.planetsc.app.i18n.Lang
import java.util.Locale

/**
 * 统一的卡片容器。
 *
 * 底色用 `surfaceContainer`（深色是带蓝的深色、浅色是纯白）而不是在背景上
 * 叠一层半透明 `surfaceVariant`——后者不论深浅色都会糊成一片中性灰，
 * 就是"整个界面发灰"的根源。描边只用一点点，起收边作用，不做成灰边框。
 */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val container = MaterialTheme.colorScheme.surfaceContainer
    val starHaze = LocalStarHaze.current
    // 有星空图层时，卡片变成半透明磨砂玻璃：把卡片后面的星点高斯模糊后透出来。
    val cardModifier = modifier.fillMaxWidth().let { base ->
        if (starHaze != null) {
            base.clip(shape).hazeBlur(
                input = HazeInput.Backdrop(starHaze),
                style = HazeBlurStyle {
                    blurRadius(12.dp)
                    backgroundColor(container.copy(alpha = 0.74f))
                },
            )
        } else {
            base
        }
    }
    Card(
        modifier = cardModifier,
        colors = CardDefaults.cardColors(
            containerColor = if (starHaze != null) Color.Transparent else container,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ),
        shape = shape,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                trailing?.invoke()
            }
            Spacer(Modifier.size(12.dp))
            content()
        }
    }
}

/** 一行参数：左侧标签，右侧横向可滚动的选项。[enabled] 为 false 时不可点。 */
@Composable
fun OptionRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    enabled: Boolean = true,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = Lang.s(label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEachIndexed { index, option ->
                FilterChip(
                    selected = index == selectedIndex,
                    onClick = { if (enabled) onSelect(index) },
                    enabled = enabled,
                    label = {
                        Text(
                            Lang.s(option),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                )
            }
        }
    }
}

/**
 * 与 [OptionRow] 相同的选项组，但**不横向滚动，而是折行全部摊开**。
 *
 * 为什么要有它：短选项（分辨率、方向）横向滚动无所谓，但画面比例这种
 * 选项多的行，超出屏幕的最后一个「自定义」被藏在滚动区外，用户根本看不到、
 * 点不到——「我改不了画面比例」就是这么来的。折行把它全部摆出来。
 */
@Composable
fun OptionWrapRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    enabled: Boolean = true,
    perRow: Int = 4,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        // 空标签表示"这组选项的名字已经在卡片标题里了"，不再多画一行。
        if (label.isNotEmpty()) {
            Text(
                text = Lang.s(label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(6.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.chunked(perRow).forEachIndexed { rowIndex, rowOptions ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowOptions.forEachIndexed { colIndex, option ->
                        val index = rowIndex * perRow + colIndex
                        FilterChip(
                            selected = index == selectedIndex,
                            onClick = { if (enabled) onSelect(index) },
                            enabled = enabled,
                            label = {
                                Text(
                                    Lang.s(option),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor =
                                    MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor =
                                    MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 能力状态小标签，例如「root 已就绪」。
 *
 * 文字强制单行 + 省略号：标签被挤压时宁可截断，也不要像之前那样
 * 把「Shizuku not running」折成四行把整张卡片撑歪。
 */
@Composable
fun StatusPill(
    icon: AuroraIconKind,
    text: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val container = if (active) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val content = if (active) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(container)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AuroraIcon(icon, Modifier.size(14.dp), content)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 毫秒 → `mm:ss` 或 `h:mm:ss`。 */
fun formatElapsed(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/** 字节 → 人类可读。 */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
