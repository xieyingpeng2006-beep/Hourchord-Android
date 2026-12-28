package com.hourchord.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ChatSearchKind(val label: String) { MESSAGE("消息"), FILE("文件"), LINK("链接"), IMAGE("图片") }

data class ChatSearchHit(val message: Entry, val title: String, val detail: String)

private val webLink = Regex("https?://[^\\s<>\"，。；！？、（）]+", RegexOption.IGNORE_CASE)

fun Snapshot.searchChat(category: ChatSearchKind, text: String): List<ChatSearchHit> {
    val query = text.trim()
    if (category == ChatSearchKind.MESSAGE && query.isEmpty()) return emptyList()
    return get(Kind.MESSAGE).mapNotNull { message ->
        if (find(message.parent)?.kind != Kind.SESSION) return@mapNotNull null
        val title = when (category) {
            ChatSearchKind.MESSAGE -> message.body.takeIf { message.tag !in CHAT_MEDIA_MESSAGE_TAGS && query.isNotEmpty() }
            ChatSearchKind.FILE -> when {
                message.tag == "file" -> message.title.ifEmpty { "会话文件" }
                message.tag !in CHAT_MEDIA_MESSAGE_TAGS -> message.day.takeIf(String::isNotBlank)
                else -> null
            }
            ChatSearchKind.LINK -> if (message.tag in CHAT_MEDIA_MESSAGE_TAGS) null else webLink.findAll(message.body).map {
                it.value.trimEnd('.', ',', ')', ']', ';')
            }.firstOrNull { it.contains(query, ignoreCase = true) }
            ChatSearchKind.IMAGE -> when {
                message.tag == "image" -> message.title.ifEmpty { "会话图片" }
                message.tag == "video" -> "[视频] ${message.title.ifEmpty { "会话视频" }}"
                message.flag && message.tag in setOf("user", "user_remote") -> "吃白饭贴图"
                else -> null
            }
        } ?: return@mapNotNull null
        if (!title.contains(query, ignoreCase = true) && (category != ChatSearchKind.FILE || !message.body.contains(query, ignoreCase = true)))
            return@mapNotNull null
        val start = title.indexOf(query, ignoreCase = true).coerceAtLeast(0).let { if (it > 45) it - 25 else 0 }
        ChatSearchHit(message, (if (start > 0) "…" else "") + title.drop(start).take(120),
            "${find(message.parent)?.title.orEmpty()} · ${formatTime(message.createdAt)}")
    }
}

@Composable
fun ChatSearchScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    var category by rememberSaveable { mutableStateOf(ChatSearchKind.MESSAGE) }
    var query by rememberSaveable { mutableStateOf("") }
    val visible by key(category, query) {
        produceState<List<ChatSearchHit>?>(null, snapshot) {
            value = withContext(Dispatchers.Default) { snapshot.searchChat(category, query) }
        }
    }
    val icon = when (category) {
        ChatSearchKind.MESSAGE -> AppIcons.ChatBubbleOutline
        ChatSearchKind.FILE -> AppIcons.Description
        ChatSearchKind.LINK -> AppIcons.Link
        ChatSearchKind.IMAGE -> AppIcons.Image
    }
    ListPage("搜索会话", back = { nav.popBackStack() }) {
        item {
            OutlinedTextField(query, { query = it.take(160) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("搜索${category.label}") }, leadingIcon = { Icon(AppIcons.Search, null) }, trailingIcon = {
                    if (query.isNotEmpty()) ActionIcon(onClick = { query = "" }) { Icon(AppIcons.Close, "清除搜索") }
                })
            ScrollChips(ChatSearchKind.entries.map { it.label }, category.label) { label -> category = ChatSearchKind.entries.first { it.label == label } }
        }
        val results = visible
        if (results != null && results.isEmpty()) item {
            val fresh = category == ChatSearchKind.MESSAGE && query.isBlank()
            Empty(icon, if (fresh) "输入关键词查找消息" else "暂无${category.label}",
                if (fresh) "结果可直接跳到原消息。" else "可在其他类别查找本机会话内容。")
        }
        items(results.orEmpty(), key = { it.message.id }) { hit ->
            Panel { MenuRow(icon, hit.title, hit.detail) { model.revealChatMessage(hit.message, nav::showAssistantHome) } }
        }
    }
}
