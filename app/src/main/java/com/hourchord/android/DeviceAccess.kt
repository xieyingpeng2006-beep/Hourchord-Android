package com.hourchord.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.time.ZoneId
import java.util.Locale

internal const val PERM_KEY_CALENDAR_WRITE = "calendar_write"
internal const val PERM_KEY_SET_ALARM = "set_alarm"
internal const val PERM_KEY_CONTACTS_READ = "contacts_read"
internal const val PERM_KEY_CONTACTS_WRITE = "contacts_write"
internal const val PERM_KEY_SMS_READ = "sms_read"
internal const val PERM_KEY_CALL_LOG_READ = "call_log_read"
internal const val PERM_KEY_PHONE_STATE_READ = "phone_state_read"
internal const val PERM_KEY_DND_POLICY = "dnd_policy"
internal const val PERM_KEY_IGNORE_BATTERY = "ignore_battery"
internal const val PERM_KEY_NOTIFICATION_LISTENER = "notification_listener"
internal const val PERM_KEY_USAGE_STATS = "usage_stats"
internal const val PERM_KEY_MANAGE_STORAGE = "manage_storage"
internal const val PERM_KEY_OVERLAY_WINDOW = "overlay_window"
internal const val PERM_KEY_INSTALL_PACKAGES = "install_packages"

internal data class DeviceContact(
    val id: Long,
    val name: String,
    val phones: List<String>,
    val emails: List<String>,
)

enum class SmsBox(val label: String) {
    INBOX("收件箱"),
    SENT("已发送"),
    ALL("全部"),
}

internal data class DeviceSms(
    val address: String,
    val body: String,
    val dateMillis: Long,
    val type: Int,
)

internal data class DeviceCall(
    val number: String,
    val cachedName: String,
    val type: Int,
    val dateMillis: Long,
    val durationSec: Long,
)

internal data class DevicePhoneStatus(
    val simStateLabel: String,
    val simOperator: String,
    val networkOperator: String,
    val phoneTypeLabel: String,
    val networkTypeLabel: String,
    val dataEnabled: Boolean?,
)

internal data class WritableCalendar(
    val id: Long,
    val displayName: String,
    val accountName: String,
)

internal fun Context.hasRuntimePermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** 0 未授权，1 可读，2 可读精确位置。供多轮请求检查系统权限是否变化。 */
internal fun Context.deviceContextGrant(scope: AgentScope): Int {
    val granted = when (scope) {
        AgentScope.LOCATION_READ -> if (hasFineLocationPermission()) return 2 else hasCoarseLocationPermission()
        AgentScope.CONTACTS_READ -> DeviceContactsAccess.grantedRead(this)
        AgentScope.SMS_READ -> DeviceSmsAccess.granted(this)
        AgentScope.CALL_LOG_READ -> DeviceCallLogAccess.granted(this)
        AgentScope.PHONE_STATE_READ -> DevicePhoneStateAccess.granted(this)
        AgentScope.SOCIAL_READ, AgentScope.NOTIFICATION_READ -> NotificationListenerAccess.granted(this)
        AgentScope.USAGE_READ -> UsageStatsAccess.granted(this)
        else -> false
    }
    return if (granted) 1 else 0
}

internal fun Context.isDevicePermissionEnabled(
    permKey: String,
    systemGranted: Boolean,
    snapshot: Snapshot? = null,
): Boolean {
    if (!systemGranted) return false
    val current = snapshot ?: runCatching { Store.get(applicationContext).state.value }.getOrNull()
    return current?.isAppPermissionLocallyDisabled(permKey) != true
}

internal fun Context.requireDevicePermission(
    permKey: String,
    permLabel: String,
    systemGranted: Boolean,
    snapshot: Snapshot? = null,
): String? {
    if (!systemGranted) {
        return "尚未授予「$permLabel」系统权限，请前往「我的 → 应用权限」开启。"
    }
    val current = snapshot ?: runCatching { Store.get(applicationContext).state.value }.getOrNull()
    if (current?.isAppPermissionLocallyDisabled(permKey) == true) {
        return "「$permLabel」已在应用内停用，请前往「我的 → 应用权限」重新开启。"
    }
    return null
}

internal fun smsTypeLabel(type: Int): String = when (type) {
    Telephony.Sms.MESSAGE_TYPE_INBOX -> "收件"
    Telephony.Sms.MESSAGE_TYPE_SENT -> "已发送"
    Telephony.Sms.MESSAGE_TYPE_DRAFT -> "草稿"
    Telephony.Sms.MESSAGE_TYPE_OUTBOX -> "发件箱"
    Telephony.Sms.MESSAGE_TYPE_FAILED -> "发送失败"
    Telephony.Sms.MESSAGE_TYPE_QUEUED -> "待发送"
    else -> "其他"
}

internal fun callTypeLabel(type: Int): String = when (type) {
    CallLog.Calls.INCOMING_TYPE -> "来电"
    CallLog.Calls.OUTGOING_TYPE -> "去电"
    CallLog.Calls.MISSED_TYPE -> "未接"
    CallLog.Calls.VOICEMAIL_TYPE -> "语音信箱"
    CallLog.Calls.REJECTED_TYPE -> "已拒接"
    CallLog.Calls.BLOCKED_TYPE -> "已拦截"
    CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "其他设备接听"
    else -> "通话"
}

internal fun formatCallDuration(sec: Long): String {
    val safe = sec.coerceAtLeast(0L)
    if (safe == 0L) return "0 秒"
    val hours = safe / 3600L
    val minutes = (safe % 3600L) / 60L
    val seconds = safe % 60L
    return buildString {
        if (hours > 0) append("${hours} 小时 ")
        if (minutes > 0) append("${minutes} 分 ")
        if (seconds > 0 || (hours == 0L && minutes == 0L)) append("${seconds} 秒")
    }.trim()
}

private val verificationCodeRegex = Regex("(?<!\\d)\\d{4,8}(?!\\d)")

internal fun maskVerificationCodes(text: String): String =
    verificationCodeRegex.replace(text) { match -> "*".repeat(match.value.length) }

internal fun snippet(text: String, max: Int = 80): String {
    val clean = text.replace('\n', ' ').replace('\r', ' ').replace(Regex("\\s+"), " ").trim()
    if (clean.length <= max || max <= 1) return clean
    return clean.take(max - 1) + "…"
}

internal fun simStateLabel(state: Int): String = when (state) {
    TelephonyManager.SIM_STATE_ABSENT -> "无 SIM 卡"
    TelephonyManager.SIM_STATE_READY -> "已就绪"
    TelephonyManager.SIM_STATE_PIN_REQUIRED -> "需要 PIN"
    TelephonyManager.SIM_STATE_PUK_REQUIRED -> "需要 PUK"
    TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "网络锁定"
    TelephonyManager.SIM_STATE_NOT_READY -> "未就绪"
    TelephonyManager.SIM_STATE_PERM_DISABLED -> "已永久停用"
    TelephonyManager.SIM_STATE_CARD_IO_ERROR -> "读卡异常"
    TelephonyManager.SIM_STATE_CARD_RESTRICTED -> "受限"
    else -> "未知"
}

internal fun phoneTypeLabel(type: Int): String = when (type) {
    TelephonyManager.PHONE_TYPE_GSM -> "GSM"
    TelephonyManager.PHONE_TYPE_CDMA -> "CDMA"
    TelephonyManager.PHONE_TYPE_SIP -> "SIP"
    TelephonyManager.PHONE_TYPE_NONE -> "无蜂窝制式"
    else -> "未知"
}

@Suppress("DEPRECATION")
internal fun networkTypeLabel(type: Int): String = when (type) {
    TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
    TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
    TelephonyManager.NETWORK_TYPE_IWLAN -> "Wi-Fi 通话"
    TelephonyManager.NETWORK_TYPE_HSPAP,
    TelephonyManager.NETWORK_TYPE_HSPA,
    TelephonyManager.NETWORK_TYPE_HSDPA,
    TelephonyManager.NETWORK_TYPE_HSUPA,
    TelephonyManager.NETWORK_TYPE_UMTS,
    TelephonyManager.NETWORK_TYPE_EVDO_0,
    TelephonyManager.NETWORK_TYPE_EVDO_A,
    TelephonyManager.NETWORK_TYPE_EVDO_B,
    TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
    TelephonyManager.NETWORK_TYPE_GPRS,
    TelephonyManager.NETWORK_TYPE_EDGE,
    TelephonyManager.NETWORK_TYPE_CDMA,
    TelephonyManager.NETWORK_TYPE_1xRTT -> "2G"
    TelephonyManager.NETWORK_TYPE_UNKNOWN -> "未知"
    else -> "蜂窝网络"
}

internal object DeviceContactsAccess {
    fun grantedRead(context: Context): Boolean = context.hasRuntimePermission(Manifest.permission.READ_CONTACTS)

    fun grantedWrite(context: Context): Boolean = context.hasRuntimePermission(Manifest.permission.WRITE_CONTACTS)

    fun search(
        context: Context,
        query: String = "",
        limit: Int = 30,
        snapshot: Snapshot? = null,
    ): Result<List<DeviceContact>> {
        context.requireDevicePermission(PERM_KEY_CONTACTS_READ, "读取联系人", grantedRead(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val resolver = context.contentResolver
            val cleanQuery = query.trim()
            val selection = if (cleanQuery.isEmpty()) null else "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?"
            val args = if (cleanQuery.isEmpty()) null else arrayOf("%$cleanQuery%")
            val baseList = ArrayList<Pair<Long, String>>()
            resolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.Contacts._ID,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ),
                selection,
                args,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                while (cursor.moveToNext() && baseList.size < limit.coerceAtLeast(1)) {
                    if (idIdx < 0) continue
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    if (name.isNotEmpty() || cleanQuery.isEmpty()) {
                        baseList += id to name.ifBlank { "未命名联系人" }
                    }
                }
            }
            if (baseList.isEmpty()) return@runCatching emptyList()

            val ids = baseList.map { it.first }
            val phonesByContact = HashMap<Long, LinkedHashSet<String>>()
            val emailsByContact = HashMap<Long, LinkedHashSet<String>>()

            ids.chunked(80).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                val chunkArgs = chunk.map { it.toString() }.toTypedArray()

                resolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ),
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} IN ($placeholders)",
                    chunkArgs,
                    null,
                )?.use { cursor ->
                    val cidIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    while (cursor.moveToNext()) {
                        if (cidIdx < 0 || numIdx < 0) continue
                        val cid = cursor.getLong(cidIdx)
                        val number = cursor.getString(numIdx).orEmpty().trim()
                        if (number.isNotEmpty()) {
                            phonesByContact.getOrPut(cid) { LinkedHashSet() }.add(number)
                        }
                    }
                }

                resolver.query(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Email.ADDRESS,
                    ),
                    "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} IN ($placeholders)",
                    chunkArgs,
                    null,
                )?.use { cursor ->
                    val cidIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                    val addrIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    while (cursor.moveToNext()) {
                        if (cidIdx < 0 || addrIdx < 0) continue
                        val cid = cursor.getLong(cidIdx)
                        val email = cursor.getString(addrIdx).orEmpty().trim()
                        if (email.isNotEmpty()) {
                            emailsByContact.getOrPut(cid) { LinkedHashSet() }.add(email)
                        }
                    }
                }
            }

            baseList.map { (id, name) ->
                DeviceContact(
                    id = id,
                    name = name,
                    phones = phonesByContact[id]?.toList().orEmpty(),
                    emails = emailsByContact[id]?.toList().orEmpty(),
                )
            }
        }
    }

    fun insert(
        context: Context,
        name: String,
        phone: String = "",
        email: String = "",
        snapshot: Snapshot? = null,
    ): Result<Long> {
        context.requireDevicePermission(PERM_KEY_CONTACTS_WRITE, "写入联系人", grantedWrite(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("联系人姓名不能为空"))
        val cleanPhone = phone.trim()
        val cleanEmail = email.trim()
        return runCatching {
            val ops = ArrayList<ContentProviderOperation>()
            ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build()
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, cleanName)
                .build()
            if (cleanPhone.isNotEmpty()) {
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, cleanPhone)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build()
            }
            if (cleanEmail.isNotEmpty()) {
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, cleanEmail)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                    .build()
            }
            val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            val rawUri = results.firstOrNull()?.uri
            val rawId = rawUri?.let { runCatching { ContentUris.parseId(it) }.getOrNull() } ?: -1L
            rawId
        }
    }

    fun addPhone(
        context: Context,
        contactId: Long,
        phone: String,
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        context.requireDevicePermission(PERM_KEY_CONTACTS_WRITE, "写入联系人", grantedWrite(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        context.requireDevicePermission(PERM_KEY_CONTACTS_READ, "读取联系人", grantedRead(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val cleanPhone = phone.trim()
        if (cleanPhone.isEmpty()) return Result.failure(IllegalArgumentException("电话号码不能为空"))
        return runCatching {
            val resolver = context.contentResolver
            var rawContactId: Long? = null
            resolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId.toString()),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    rawContactId = cursor.getLong(0)
                }
            }
            val targetRawId = rawContactId ?: error("找不到可更新的联系人记录")
            val ops = arrayListOf(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, targetRawId)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, cleanPhone)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build(),
            )
            resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            Unit
        }
    }
}

internal object DeviceSmsAccess {
    fun granted(context: Context): Boolean = context.hasRuntimePermission(Manifest.permission.READ_SMS)

    fun read(
        context: Context,
        box: SmsBox = SmsBox.ALL,
        keyword: String = "",
        limit: Int = 30,
        snapshot: Snapshot? = null,
    ): Result<List<DeviceSms>> {
        context.requireDevicePermission(PERM_KEY_SMS_READ, "只读短信", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val uri = when (box) {
                SmsBox.INBOX -> Telephony.Sms.Inbox.CONTENT_URI
                SmsBox.SENT -> Telephony.Sms.Sent.CONTENT_URI
                SmsBox.ALL -> Telephony.Sms.CONTENT_URI
            }
            val cleanKeyword = keyword.trim()
            val selection = if (cleanKeyword.isEmpty()) null else "(${Telephony.Sms.ADDRESS} LIKE ? OR ${Telephony.Sms.BODY} LIKE ?)"
            val args = if (cleanKeyword.isEmpty()) null else arrayOf("%$cleanKeyword%", "%$cleanKeyword%")
            val list = ArrayList<DeviceSms>()
            context.contentResolver.query(
                uri,
                arrayOf(
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                ),
                selection,
                args,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                while (cursor.moveToNext() && list.size < limit.coerceAtLeast(1)) {
                    list += DeviceSms(
                        address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty().ifBlank { "未知号码" } else "未知号码",
                        body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else "",
                        dateMillis = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L,
                        type = if (typeIdx >= 0) cursor.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_ALL,
                    )
                }
            }
            list
        }
    }
}

internal object DeviceCallLogAccess {
    fun granted(context: Context): Boolean = context.hasRuntimePermission(Manifest.permission.READ_CALL_LOG)

    @SuppressLint("MissingPermission")
    fun read(
        context: Context,
        missedOnly: Boolean = false,
        limit: Int = 30,
        snapshot: Snapshot? = null,
    ): Result<List<DeviceCall>> {
        context.requireDevicePermission(PERM_KEY_CALL_LOG_READ, "读取通话记录", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val selection = if (missedOnly) "${CallLog.Calls.TYPE} = ?" else null
            val args = if (missedOnly) arrayOf(CallLog.Calls.MISSED_TYPE.toString()) else null
            val list = ArrayList<DeviceCall>()
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                ),
                selection,
                args,
                "${CallLog.Calls.DATE} DESC",
            )?.use { cursor ->
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
                while (cursor.moveToNext() && list.size < limit.coerceAtLeast(1)) {
                    list += DeviceCall(
                        number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().ifBlank { "未知号码" } else "未知号码",
                        cachedName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else "",
                        type = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE,
                        dateMillis = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L,
                        durationSec = if (durIdx >= 0) cursor.getLong(durIdx) else 0L,
                    )
                }
            }
            list
        }
    }
}

internal object DevicePhoneStateAccess {
    fun granted(context: Context): Boolean = context.hasRuntimePermission(Manifest.permission.READ_PHONE_STATE)

    @SuppressLint("MissingPermission")
    fun read(
        context: Context,
        snapshot: Snapshot? = null,
    ): Result<DevicePhoneStatus> {
        context.requireDevicePermission(PERM_KEY_PHONE_STATE_READ, "设备与 SIM 状态", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                ?: error("当前设备不支持电话状态查询")
            // 隐私边界：只读取 SIM、运营商、网络类型和数据开关状态，绝不调用 getImei/getDeviceId/getSubscriberId/getLine1Number
            val simState = simStateLabel(tm.simState)
            val simOp = tm.simOperatorName.orEmpty().trim().ifBlank { "无 / 未知" }
            val netOp = tm.networkOperatorName.orEmpty().trim().ifBlank { "无 / 未知" }
            val phoneType = phoneTypeLabel(tm.phoneType)
            val dataNetType = runCatching { tm.dataNetworkType }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
            val dataEnabled = runCatching { tm.isDataEnabled }.getOrNull()
            DevicePhoneStatus(
                simStateLabel = simState,
                simOperator = simOp,
                networkOperator = netOp,
                phoneTypeLabel = phoneType,
                networkTypeLabel = networkTypeLabel(dataNetType),
                dataEnabled = dataEnabled,
            )
        }
    }
}

internal object SystemCalendarWriter {
    fun granted(context: Context): Boolean =
        context.hasRuntimePermission(Manifest.permission.WRITE_CALENDAR)

    fun writableCalendars(
        context: Context,
        snapshot: Snapshot? = null,
    ): Result<List<WritableCalendar>> {
        context.requireDevicePermission(PERM_KEY_CALENDAR_WRITE, "写入系统日历", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val list = ArrayList<WritableCalendar>()
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                    CalendarContract.Calendars.VISIBLE,
                ),
                "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${CalendarContract.Calendars.VISIBLE} = 1",
                arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
                "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val accIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                while (cursor.moveToNext()) {
                    if (idIdx < 0) continue
                    val id = cursor.getLong(idIdx)
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().ifBlank { "系统日历 #$id" } else "系统日历 #$id"
                    val accountName = if (accIdx >= 0) cursor.getString(accIdx).orEmpty() else ""
                    list += WritableCalendar(id = id, displayName = displayName, accountName = accountName)
                }
            }
            list
        }
    }

    fun insertEvent(
        context: Context,
        calendarId: Long,
        title: String,
        description: String,
        location: String,
        startMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        reminderMinutes: Int? = null,
        snapshot: Snapshot? = null,
    ): Result<Long> {
        context.requireDevicePermission(PERM_KEY_CALENDAR_WRITE, "写入系统日历", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return Result.failure(IllegalArgumentException("日程标题不能为空"))
        return runCatching {
            val safeEnd = endMillis.coerceAtLeast(if (allDay) startMillis + 86_400_000L else startMillis + 1_800_000L)
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, cleanTitle)
                if (description.isNotBlank()) put(CalendarContract.Events.DESCRIPTION, description.trim())
                if (location.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, location.trim())
                put(CalendarContract.Events.DTSTART, startMillis)
                put(CalendarContract.Events.DTEND, safeEnd)
                put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
                put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else ZoneId.systemDefault().id)
                if (reminderMinutes != null && reminderMinutes >= 0) {
                    put(CalendarContract.Events.HAS_ALARM, 1)
                }
            }
            val inserted = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?: error("写入系统日历失败")
            val eventId = ContentUris.parseId(inserted)
            if (reminderMinutes != null && reminderMinutes >= 0) {
                val remValues = ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, eventId)
                    put(CalendarContract.Reminders.MINUTES, reminderMinutes)
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                }
                runCatching { context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, remValues) }
            }
            eventId
        }
    }

    fun deleteEvent(
        context: Context,
        eventId: Long,
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        context.requireDevicePermission(PERM_KEY_CALENDAR_WRITE, "写入系统日历", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val rows = context.contentResolver.delete(uri, null, null)
            if (rows <= 0) error("未删除任何系统日历条目（可能已被删除或只读）")
            Unit
        }
    }
}

internal object SystemClockActions {
    fun isAvailable(context: Context): Boolean {
        val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM)
        val timerIntent = Intent(AlarmClock.ACTION_SET_TIMER)
        val pm = context.packageManager
        return alarmIntent.resolveActivity(pm) != null || timerIntent.resolveActivity(pm) != null
    }

    fun setAlarm(
        context: Context,
        hour: Int,
        minute: Int,
        message: String = "",
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        if (!isAvailable(context)) {
            return Result.failure(IllegalStateException("未找到可用的系统时钟应用"))
        }
        context.requireDevicePermission(PERM_KEY_SET_ALARM, "系统时钟闹钟与计时器", true, snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        if (hour !in 0..23 || minute !in 0..59) {
            return Result.failure(IllegalArgumentException("闹钟时间格式无效"))
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (message.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, message.trim().take(60))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return Result.failure(IllegalStateException("未找到可用的系统时钟应用"))
        }
        return runCatching {
            context.startActivity(intent)
        }
    }

    fun setTimer(
        context: Context,
        seconds: Int,
        message: String = "",
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        if (!isAvailable(context)) {
            return Result.failure(IllegalStateException("未找到可用的系统时钟应用"))
        }
        context.requireDevicePermission(PERM_KEY_SET_ALARM, "系统时钟闹钟与计时器", true, snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        if (seconds <= 0) {
            return Result.failure(IllegalArgumentException("计时时长必须大于 0 秒"))
        }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (message.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, message.trim().take(60))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return Result.failure(IllegalStateException("未找到可用的系统时钟应用"))
        }
        return runCatching {
            context.startActivity(intent)
        }
    }
}

internal object DndAccess {
    fun granted(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return nm.isNotificationPolicyAccessGranted
    }

    fun isDndOn(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    fun currentFilterLabel(context: Context): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return "未知"
        return when (nm.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "已关闭（允许全部通知）"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "仅限重要打扰（勿扰开启）"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "完全静音"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "仅限闹钟"
            else -> "未知"
        }
    }

    fun setDnd(
        context: Context,
        on: Boolean,
        snapshot: Snapshot? = null,
    ): Result<Unit> {
        context.requireDevicePermission(PERM_KEY_DND_POLICY, "系统勿扰模式控制", granted(context), snapshot)?.let {
            return Result.failure(IllegalStateException(it))
        }
        return runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val target = if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
            nm.setInterruptionFilter(target)
        }
    }

    fun settingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
}

internal object BatteryOptAccess {
    fun ignoring(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun requestIntent(context: Context): Intent {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        return if (direct.resolveActivity(context.packageManager) != null) direct
        else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }
}

internal fun Context.exactAlarmGrantedCompat(): Boolean =
    Build.VERSION.SDK_INT < 31 ||
        (getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.canScheduleExactAlarms() == true

internal fun formatTimeRangeSummary(startMillis: Long, endMillis: Long, allDay: Boolean): String {
    val zone = ZoneId.systemDefault()
    val start = java.time.Instant.ofEpochMilli(startMillis).atZone(zone)
    return if (allDay) {
        String.format(Locale.ROOT, "%04d-%02d-%02d（全天）", start.year, start.monthValue, start.dayOfMonth)
    } else {
        val end = java.time.Instant.ofEpochMilli(endMillis).atZone(zone)
        String.format(
            Locale.ROOT,
            "%04d-%02d-%02d %02d:%02d – %02d:%02d",
            start.year, start.monthValue, start.dayOfMonth, start.hour, start.minute, end.hour, end.minute,
        )
    }
}
