package com.hourchord.android

import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object SocialMessageStore {
    private val lock = Any()
    private val mutableConversations = MutableStateFlow<List<SocialConversation>>(emptyList())
    val conversations: StateFlow<List<SocialConversation>> = mutableConversations.asStateFlow()

    fun upsert(item: SocialConversation) {
        synchronized(lock) {
            if (!NotificationStore.collecting) return
            val next = (mutableConversations.value.filterNot { it.notificationKey == item.notificationKey } + item)
                .sortedByDescending { it.postTime }
                .take(40)
            mutableConversations.value = next
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            mutableConversations.value = mutableConversations.value.filterNot { it.notificationKey == key }
        }
    }

    fun replaceAll(items: List<SocialConversation>) {
        synchronized(lock) {
            mutableConversations.value = if (NotificationStore.collecting) {
                items.sortedByDescending { it.postTime }.take(40)
            } else emptyList()
        }
    }

    fun clear() {
        synchronized(lock) { mutableConversations.value = emptyList() }
    }
}

internal object SocialNotificationParser {

    fun fromSbn(sbn: StatusBarNotification, appLabel: String): SocialConversation? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null
        val rawMessages = mutableListOf<SocialMessage>()
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty()
        // 跨进程通知的 MessagingStyle 消息以 Bundle 数组形式放在 EXTRA_MESSAGES；
        // 不依赖高版本才有的 extractMessagingStyleFromNotification，兼容 minSdk 28。
        val parcels = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        parcels?.forEach { parcel ->
            if (parcel !is Bundle) return@forEach
            val sender = parcel.getCharSequence("sender")?.toString()
                ?: androidx.core.os.BundleCompat.getParcelable(parcel, "sender_person", android.app.Person::class.java)
                    ?.name?.toString()
                ?: ""
            rawMessages += SocialMessage(
                sender = sender,
                text = parcel.getCharSequence("text")?.toString().orEmpty(),
                time = parcel.getLong("time", sbn.postTime),
            )
        }
        val title = conversationTitle.ifBlank {
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        }.ifBlank { appLabel }
        if (rawMessages.isEmpty()) {
            val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (text.isBlank() || !SocialApps.isKnown(sbn.packageName)) return null
            rawMessages += SocialMessage("", text, sbn.postTime)
        }
        var replyResultKey = ""
        var replyActionIndex = -1
        notification.actions?.forEachIndexed { index, action ->
            val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return@forEachIndexed
            if (replyResultKey.isEmpty()) {
                replyResultKey = input.resultKey
                replyActionIndex = index
            }
        }
        return SocialConversation(
            notificationKey = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            title = maskVerificationCodes(title).take(120),
            messages = normalizeSocialMessages(rawMessages),
            postTime = sbn.postTime,
            replyResultKey = replyResultKey,
            replyActionIndex = replyActionIndex,
        )
    }
}

internal class SocialReplyExpired : IllegalStateException("会话通知已变化，请重新查看消息并确认回复。")

internal object SocialActions {

    fun reply(context: Context, args: Map<String, String>): Result<String> = runCatching {
        val listener = HourchordNotificationListener.instance
            ?: error("通知监听未连接，请先在系统设置开启时弦的通知监听。")
        val key = args["key"].orEmpty()
        val sbn = listener.activeNotifications.firstOrNull { it.key == key }
            ?: throw SocialReplyExpired()
        val current = SocialNotificationParser.fromSbn(sbn, args["app"].orEmpty())
        if (!NotificationStore.collecting || current?.matchesReply(args) != true) throw SocialReplyExpired()
        val index = args["actionIndex"]?.toIntOrNull() ?: -1
        val resultKey = args["resultKey"].orEmpty()
        val action = sbn.notification.actions?.getOrNull(index) ?: error("通知没有可用的回复动作。")
        val remoteInput = action.remoteInputs?.firstOrNull { it.allowFreeFormInput && it.resultKey == resultKey }
            ?: error("通知回复入口已变化，请重新查看消息。")
        val text = args["text"].orEmpty()
        check(text.isNotBlank()) { "回复内容为空。" }
        val results = Bundle().apply { putCharSequence(remoteInput.resultKey, text) }
        val fillIn = Intent().apply { android.app.RemoteInput.addResultsToIntent(arrayOf(remoteInput), this, results) }
        action.actionIntent.send(context, 0, fillIn)
        "已通过官方回复入口发送：$text"
    }

    fun share(context: Context, args: Map<String, String>): Result<String> = runCatching {
        val text = args["text"].orEmpty()
        check(text.isNotBlank()) { "分享文案为空。" }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("时弦分享文案", text))
        val app = args["app"].orEmpty()
        val targetPackage = SocialApps.LABELS.entries.firstOrNull { (pkg, label) ->
            app.isNotEmpty() && (app.equals(label, true) || app.contains(label) || label.contains(app)) &&
                context.packageManager.getLaunchIntentForPackage(pkg) != null
        }?.key
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = targetPackage?.let { pkg ->
            send.setPackage(pkg)
            if (send.resolveActivity(context.packageManager) != null) send else null
        }
        val intent = resolved ?: Intent.createChooser(send.setPackage(null), "选择要分享到的应用").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        if (resolved != null) "正文已复制并调起「${SocialApps.label(targetPackage!!, app)}」，请在应用内完成发送。"
        else "正文已复制，请在选择器中挑选应用并完成发送。"
    }
}
