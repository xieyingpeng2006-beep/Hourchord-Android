package com.hourchord.android

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController

internal sealed interface BackupRestoreState {
    data object Idle : BackupRestoreState
    data object Reading : BackupRestoreState
    data object Writing : BackupRestoreState
    data class Preview(val review: BackupReview, val notice: String? = null) : BackupRestoreState
    data class Done(val count: Int) : BackupRestoreState
    data class Failed(val message: String) : BackupRestoreState

    val busy: Boolean get() = this == Reading || this == Writing
}

@Composable
internal fun BackupRestoreScreen(model: WorkbenchModel, nav: NavController) {
    val state by model.backupRestore.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.previewBackup(uri)
    }
    val select = {
        runCatching {
            picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }.onFailure { model.notify("无法打开系统文件选择器。") }
        Unit
    }
    BackHandler(enabled = state.busy) {}
    Page("从 JSON 恢复", back = { if (!state.busy) nav.popBackStack() }) {
        when (val visible = state) {
            BackupRestoreState.Idle -> Panel {
                Text("选择时弦 Android 的 JSON 备份")
                Muted("预览在本机完成。恢复只添加缺失记录，同标识有差异时保留本机版本。")
                PrimaryButton(onClick = select) { Text("选择备份文件") }
            }
            BackupRestoreState.Reading, BackupRestoreState.Writing -> Panel {
                Text(if (visible == BackupRestoreState.Reading) "正在读取备份…" else "正在恢复记录…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            is BackupRestoreState.Failed -> Panel {
                Text(visible.message, color = MaterialTheme.colorScheme.error)
                PrimaryButton(onClick = select) { Text("重新选择文件") }
            }
            is BackupRestoreState.Done -> Panel {
                SectionTitle("恢复完成")
                Muted("已添加并核对 ${visible.count} 条本机记录。")
                PrimaryButton(onClick = { nav.popBackStack() }) { Text("返回数据与隐私") }
            }
            is BackupRestoreState.Preview -> BackupPreview(visible, select, model::confirmBackupRestore)
        }
    }
}

@Composable
private fun BackupPreview(state: BackupRestoreState.Preview, select: () -> Unit, confirm: () -> Unit) {
    val review = state.review
    val counts = remember(review) { review.rows.groupingBy(RestoreRow::status).eachCount() }
    val additions = counts[RestoreStatus.ADD] ?: 0
    val kinds = remember(review) { review.additions.groupingBy(Entry::kind).eachCount() }
    val conflicts = remember(review) { review.rows.filter { it.status == RestoreStatus.CONFLICT }.take(6) }
    Panel {
        SectionTitle("备份预览 · ${review.rows.size} 条")
        state.notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        RestoreStatus.entries.forEach { status ->
            val count = counts[status] ?: 0
            if (count > 0 || status == RestoreStatus.ADD) Text("${status.label}  $count 条")
        }
        if (kinds.isNotEmpty()) Muted(kinds.entries.joinToString(" · ") { "${it.key.title} ${it.value}" })
        if (review.rows.isEmpty()) Muted("这份备份里没有记录。")
    }
    if (conflicts.isNotEmpty()) Panel {
        SectionTitle("冲突记录")
        Muted("本机已有不同内容、同名启用账户或同步删除记录时，会跳过备份中的对应记录。")
        conflicts.forEach { Muted("${it.entry.kind.title} · ${it.entry.title.take(80).ifBlank { "无标题" }}") }
        val remainder = (counts[RestoreStatus.CONFLICT] ?: 0) - conflicts.size
        if (remainder > 0) Muted("另有 $remainder 条冲突。")
    }
    Panel {
        Muted("备份不含外部文件、图片和录音本体。音乐、聊天媒体、待确认操作和账单导入批次不会恢复。记忆缺少可验证的来源时将解除关联。")
        Muted("恢复的提醒、定时任务和记忆共享保持关闭。已授权的待办、本机日程、任务、私人记忆与财务会加入待同步队列。")
        if (additions > 0) PrimaryButton(onClick = confirm) { Text("确认恢复 $additions 条") }
        OutlineButton(onClick = select) { Text("选择其他备份") }
    }
}
