package com.lbc.liblcat.planetsc.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.media.CapturableApp
import com.lbc.liblcat.planetsc.app.media.CapturableAppsResult

/**
 * 选择「只录哪些应用的声音」。
 *
 * 列表来自 [CapturableApps.list]，以 UID 为选择单位（系统按 UID 过滤音频）。
 * 不选任何应用表示录全部——这比「必须选至少一个」更符合直觉，
 * 也保留了原来「整机内录」的行为。
 *
 * 装了上百个应用时靠滚动找很痛苦，因此顶部提供搜索框，
 * 同时匹配应用名和包名（包名对开发者更常用）。
 */
@Composable
fun AppPickerDialog(
    apps: List<CapturableApp>,
    selected: Set<Int>,
    scanInfo: CapturableAppsResult?,
    onConfirm: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by remember { mutableStateOf(selected) }
    var query by remember { mutableStateOf("") }
    // 系统应用数量多、很少需要录，默认隐藏。
    // 但某些系统播放器确实会出声，所以给一个开关让用户自己决定。
    var showSystem by remember { mutableStateOf(false) }

    // 先按系统应用过滤，再按搜索词过滤。
    val baseList = remember(apps, showSystem) {
        if (showSystem) apps else apps.filter { !it.isSystem }
    }
    val filtered = remember(baseList, query) {
        val q = query.trim()
        if (q.isEmpty()) {
            baseList
        } else {
            baseList.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onConfirm(picked) }) { Text(Lang.s("确定")) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { picked = emptySet() }) { Text(Lang.s("清空")) }
                TextButton(onClick = onDismiss) { Text(Lang.s("取消")) }
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Lang.s("选择要录音的应用"), modifier = Modifier.weight(1f))
                if (picked.isNotEmpty()) {
                    Text(
                        text = Lang.f("已选 %d", picked.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(Lang.s("搜索应用名或包名")) },
                    singleLine = true,
                    leadingIcon = {
                        AuroraIcon(
                            AuroraIconKind.SEARCH,
                            Modifier.size(18.dp),
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            Box(
                                Modifier
                                    .clickable { query = "" }
                                    .padding(4.dp),
                            ) {
                                AuroraIcon(
                                    AuroraIconKind.CLOSE,
                                    Modifier.size(16.dp),
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                )
                Spacer(Modifier.height(8.dp))
                // 系统应用默认隐藏：数量多、极少需要录，混在用户应用里很难找。
                // 放在搜索框下方而不是对话框底部，避免被长列表挤到看不见。
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = Lang.s("显示系统应用"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        scanInfo?.let { info ->
                            Text(
                                text = Lang.f(
                                    "共 %d 个，其中用户应用 %d 个",
                                    info.uniqueUidCount,
                                    info.userAppCount,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Switch(checked = showSystem, onCheckedChange = { showSystem = it })
                }
                // 扫描量诊断：列表看起来偏少时，这行能区分「系统限制了查询」
                // 和「应用本来就不够多」。
                val queryBlocked = scanInfo?.canQueryAllPackages == false
                if (queryBlocked) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = Lang.s("系统限制了应用查询，列表可能不全"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                when {
                    apps.isEmpty() -> Text(
                        text = Lang.s("没有可选的应用。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )

                    filtered.isEmpty() -> Text(
                        text = if (query.isBlank()) {
                            Lang.s("没有可显示的应用，试试打开上方开关。")
                        } else {
                            Lang.f("没有匹配「%s」的应用。", query)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    else -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(filtered, key = { it.uid }) { app ->
                            AppRow(
                                app = app,
                                checked = app.uid in picked,
                                onToggle = { isChecked ->
                                    picked = if (isChecked) {
                                        picked + app.uid
                                    } else {
                                        picked - app.uid
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun AppRow(
    app: CapturableApp,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onToggle)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            val icon = app.icon
            if (icon != null) {
                val bitmap = remember(icon) {
                    runCatching { icon.toBitmap(64, 64).asImageBitmap() }.getOrNull()
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Checkbox(checked = checked, onCheckedChange = onToggle)
    }
}

/**
 * 设置面板里触发应用选择的一行。
 * 显示已选数量或「全部应用」，点击打开选择器。
 *
 * [enabled] 为 false 时（声音来源是麦克风）保留可见但不可点，
 * 并说明需要先切到内录——隐藏整行会让用户以为功能不存在。
 */
@Composable
fun AppFilterRow(
    selectedCount: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val titleColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = Lang.s("限定录制哪些应用"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = when {
                    !enabled -> Lang.s("需先启用系统内录")
                    selectedCount == 0 -> Lang.s("全部应用")
                    else -> Lang.f("已选 %d 个应用", selectedCount)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = titleColor,
            )
        }
        AuroraIcon(
            AuroraIconKind.CHEVRON,
            Modifier.size(18.dp),
            if (enabled) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        )
    }
}
