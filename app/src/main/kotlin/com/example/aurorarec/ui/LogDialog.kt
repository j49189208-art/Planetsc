package com.planetsc.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.planetsc.app.i18n.Lang
import com.planetsc.app.util.AppLog

/**
 * 应用内日志查看器。
 *
 * 存在的理由：CodeAssist 没有独立的 logcat 面板，而 `Toast` 从后台 Service
 * 弹出在 Android 11+ 会被系统丢弃，导致排障时"什么都看不到"。
 * 这个对话框直接读 [AppLog] 的内存缓冲，可一键复制全部内容。
 */
@Composable
fun LogDialog(
    onDismiss: () -> Unit,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    val lines by AppLog.lines.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(Lang.s("关闭")) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { copyToClipboard(context, AppLog.dump()) }) {
                    Text(Lang.s("复制全部"))
                }
                TextButton(onClick = onClear) { Text(Lang.s("清空")) }
            }
        },
        title = {
            Text(
                text = Lang.f("运行日志（%d 行）", lines.size),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column {
                if (lines.isEmpty()) {
                    Text(
                        text = Lang.s("暂无日志。录制后会记录关键步骤。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    ) {
                        LazyColumn(
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(lines) { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = when {
                                        line.contains(" E/") -> MaterialTheme.colorScheme.error
                                        line.contains(" W/") ->
                                            MaterialTheme.colorScheme.tertiary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

/** 触发重组的入口按钮，放在「授权与增强」卡片里。 */
@Composable
fun LogEntryButton(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AuroraIcon(
            AuroraIconKind.LOG,
            Modifier.size(18.dp),
            MaterialTheme.colorScheme.primary,
        )
        Text(
            text = Lang.s("查看运行日志"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onClick) { Text(Lang.s("打开")) }
    }
}
