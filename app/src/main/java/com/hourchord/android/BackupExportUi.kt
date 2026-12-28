package com.hourchord.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BackupExportDialog(snapshot: Snapshot, dismiss: () -> Unit, choose: (PreparedBackup) -> Unit) {
    val counts = remember(snapshot.entries) { snapshot.entries.groupingBy(BackupGroup::of).eachCount() }
    var selected by remember { mutableStateOf(counts.keys.toSet()) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val total = selected.sumOf { counts[it] ?: 0 }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("导出本机记录") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text("JSON 文件含昵称和所选原文，未加密。聊天、建议和执行记录中也可能含有私人信息，请妥善保管。")
                    Spacer(Modifier.height(8.dp))
                    BackupGroup.entries.forEach { group ->
                        val count = counts[group] ?: return@forEach
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${group.label} · $count", Modifier.weight(1f))
                            HcSwitch(group in selected, { checked ->
                                selected = if (checked) selected + group else selected - group
                                error = null
                            }, enabled = !checking)
                        }
                    }
                    Muted("每份最多 20,000 条、16 MiB。文件不含密钥设置和媒体本体。音乐、聊天媒体和未完成的审批不会恢复。记忆与会话分开恢复可能丢失来源关联。", small = true)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (total == 0) Text("没有选中可导出的记录。")
            }
        },
        confirmButton = {
            LinkButton(enabled = total > 0 && !checking, onClick = {
                checking = true
                error = null
                scope.launch {
                    try {
                        val groups = selected
                        choose(withContext(Dispatchers.Default) { snapshot.prepareBackup(groups) })
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        error = (e as? BackupFormatException)?.message ?: "无法核对备份，请重试。"
                    } finally {
                        checking = false
                    }
                }
            }) { Text(if (checking) "核对中…" else "选择位置 · $total 条") }
        },
        dismissButton = { LinkButton(onClick = dismiss) { Text("取消") } },
    )
}
