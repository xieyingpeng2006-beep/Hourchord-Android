package com.hourchord.android

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

private const val SYNC_MAX_RESPONSE_BYTES = 2L * 1024L * 1024L
private val syncJsonMediaType = "application/json; charset=utf-8".toMediaType()

data class SyncEndpoint(val baseUrl: HttpUrl) {
    val normalizedUrl: String get() = baseUrl.toString().trimEnd('/')

    fun path(segment: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val cleanBase = baseUrl.encodedPath.trimEnd('/')
        val cleanSegment = segment.trimStart('/')
        return baseUrl.newBuilder()
            .encodedPath("$cleanBase/$cleanSegment")
            .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
    }

    companion object {
        private val blockedHosts = setOf("169.254.169.254", "metadata.google.internal")

        fun parse(raw: String): SyncEndpoint? {
            val url = raw.trim().toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
                return null
            }
            val host = url.host.lowercase()
            if (host in blockedHosts) return null
            val allowedScheme = url.isHttps || (url.scheme == "http" && host in setOf("127.0.0.1", "localhost"))
            if (!allowedScheme) return null
            val trimmedPath = url.encodedPath.trimEnd('/').ifEmpty { "/" }
            val normalized = url.newBuilder().encodedPath(trimmedPath).build()
            return SyncEndpoint(normalized)
        }
    }
}

sealed interface SyncCallResult<out T> {
    data class Ok<T>(val data: T) : SyncCallResult<T>
    data class Unauthorized(val reason: String) : SyncCallResult<Nothing>
    data class Failure(val reason: String) : SyncCallResult<Nothing>
}

data class PairClaimResponse(
    val peerDeviceId: String,
    val peerDeviceName: String,
    val token: String,
    val grantedScopes: Set<SyncScope>,
)

data class PushOpAck(
    val opId: String,
    val entryId: String,
    val status: String, // "applied" | "duplicate" | "conflict"
    val version: Long,
    val serverRecord: RemoteSyncRecord? = null,
)

data class PullSyncResponse(
    val nextCursor: String,
    val records: List<RemoteSyncRecord>,
)

class SyncClient(
    private val transport: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build(),
) {
    suspend fun claimPairing(
        endpoint: SyncEndpoint,
        pairingCode: String,
        localDeviceId: String,
        localDeviceName: String,
        requestedScopes: Set<SyncScope>,
    ): SyncCallResult<PairClaimResponse> {
        val body = MiniJson.encodeObject(
            linkedMapOf(
                "pairingCode" to pairingCode.trim(),
                "deviceId" to localDeviceId,
                "deviceName" to localDeviceName,
                "platform" to "android",
                "scopes" to requestedScopes.map { it.code },
            ),
        )
        val request = Request.Builder()
            .url(endpoint.path("v1/pair/claim"))
            .post(body.toRequestBody(syncJsonMediaType))
            .build()
        return executeJson(request) { json ->
            val peerId = (json["peerDeviceId"] as? String)?.trim().orEmpty()
            val peerName = (json["peerDeviceName"] as? String)?.trim().orEmpty().ifBlank { "已配对节点" }
            val token = (json["token"] as? String)?.trim().orEmpty()
            if (peerId.isEmpty() || peerId.length > 256 || peerId.any(Char::isISOControl) ||
                token.isEmpty() || token.length > 4096 || token.any { it !in '!'..'~' }
            ) error("配对响应的设备身份或凭据无效")
            val rawScopes = (json["scopes"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.mapNotNull { code -> SyncScope.entries.firstOrNull { it.code == code.trim().uppercase() } }
                ?.toSet()
                .orEmpty()
            val granted = rawScopes.intersect(requestedScopes)
            if (granted.isEmpty()) error("对端未授予请求的数据范围")
            PairClaimResponse(peerId, peerName.take(60), token, granted)
        }
    }

    suspend fun revokePairing(
        endpoint: SyncEndpoint,
        token: String,
        localDeviceId: String,
    ): SyncCallResult<Unit> {
        val body = MiniJson.encodeObject(linkedMapOf("deviceId" to localDeviceId))
        val request = Request.Builder()
            .url(endpoint.path("v1/pair/revoke"))
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody(syncJsonMediaType))
            .build()
        return executeJson(request) { Unit }
    }

    suspend fun pushOps(
        endpoint: SyncEndpoint,
        token: String,
        localDeviceId: String,
        ops: List<SyncOutboxOp>,
        scope: SyncScope = SyncScope.TODO,
    ): SyncCallResult<List<PushOpAck>> {
        require(ops.all { it.kind == scope.kind })
        val sent = ops.associateBy { it.opId }
        val encodedOps = ops.map { op ->
            val payloadMap = if (op.opType == SYNC_OP_UPSERT && op.payloadJson.isNotBlank()) {
                runCatching { MiniJson.parseObject(op.payloadJson) }.getOrNull()
            } else null
            linkedMapOf<String, Any?>(
                "opId" to op.opId,
                "entryId" to op.entryId,
                "kind" to op.kind.name,
                "opType" to op.opType,
                "baseVersion" to op.baseVersion,
                "updatedAt" to op.updatedAt,
                "payload" to payloadMap,
            )
        }
        val body = MiniJson.encodeObject(
            linkedMapOf(
                "deviceId" to localDeviceId,
                "scope" to scope.code,
                "operations" to encodedOps,
            ),
        )
        val request = Request.Builder()
            .url(endpoint.path("v1/sync/push"))
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody(syncJsonMediaType))
            .build()
        return executeJson(request) { json ->
            val results = json["results"] as? List<*> ?: error("推送响应缺少结果列表")
            require(results.size == sent.size) { "推送回执数量不匹配" }
            val seen = mutableSetOf<String>()
            results.map { item ->
                @Suppress("UNCHECKED_CAST")
                val map = item as? Map<String, Any?> ?: error("推送回执格式异常")
                val opId = (map["opId"] as? String).orEmpty()
                val entryId = (map["entryId"] as? String).orEmpty()
                val status = (map["status"] as? String).orEmpty().lowercase()
                val version = syncVersion(map)
                val sentOp = sent[opId]
                if (!seen.add(opId) || sentOp == null || sentOp.entryId != entryId ||
                    status !in setOf("applied", "duplicate", "conflict")
                ) {
                    error("推送回执字段不完整")
                }
                @Suppress("UNCHECKED_CAST")
                val serverObj = map["serverRecord"] as? Map<String, Any?>
                if (map["serverRecord"] != null && serverObj == null) error("远端记录格式异常")
                val serverRecord = serverObj?.let { parseRemoteRecord(it, scope) }
                if (serverRecord != null && (serverRecord.entryId != entryId || serverRecord.version != version)) {
                    error("推送回执与发送记录不匹配")
                }
                if (status == "conflict" && serverRecord == null) error("冲突回执缺少远端记录")
                if ((status != "conflict" || scope == SyncScope.MEMORY) && version <= sentOp.baseVersion) {
                    error("推送回执版本没有推进")
                }
                // 成功回执会清除发件箱。记忆回显必须与实际发送的操作一致，不能用本机较新的编辑代替。
                if (scope == SyncScope.MEMORY && status != "conflict" && serverRecord != null) {
                    val deleted = sentOp.opType == SYNC_OP_DELETE
                    if (serverRecord.deleted != deleted || !deleted &&
                        serverRecord.payload != SyncPayload.fromJson(sentOp.payloadJson, Kind.MEMORY)
                    ) error("记忆回执与发送内容冲突")
                }
                PushOpAck(opId, entryId, status, version, serverRecord)
            }
        }
    }

    suspend fun pullRecords(
        endpoint: SyncEndpoint,
        token: String,
        localDeviceId: String,
        cursor: String,
        scope: SyncScope = SyncScope.TODO,
    ): SyncCallResult<PullSyncResponse> {
        val query = linkedMapOf("scope" to scope.code, "deviceId" to localDeviceId)
        if (cursor.isNotBlank()) query["cursor"] = cursor
        val request = Request.Builder()
            .url(endpoint.path("v1/sync/pull", query))
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return executeJson(request) { json ->
            val nextCursor = json["nextCursor"] as? String ?: error("拉取响应缺少有效游标")
            val rawRecords = json["records"] as? List<*> ?: error("拉取响应缺少记录列表")
            val records = rawRecords.map { item ->
                @Suppress("UNCHECKED_CAST")
                val map = item as? Map<String, Any?> ?: error("拉取记录格式异常")
                parseRemoteRecord(map, scope)
            }
            PullSyncResponse(nextCursor = nextCursor.ifBlank { cursor }, records = records)
        }
    }

    private fun parseRemoteRecord(map: Map<String, Any?>, scope: SyncScope): RemoteSyncRecord {
        if (map.containsKey("kind") && map["kind"] != scope.code) error("同步记录超出授权范围")
        // 备份允许标识带首尾空格。标识必须原样匹配，去空格可能删除同名的另一条记录。
        val entryId = (map["entryId"] as? String).orEmpty()
        if (entryId.isBlank() || entryId.length > 256 || entryId.any(Char::isISOControl)) error("同步记录标识无效")
        val version = syncVersion(map)
        val deleted = if ("deleted" in map) map["deleted"] as? Boolean ?: error("删除标记无效") else false
        val updatedAt = (map["updatedAt"] as? Number)?.toLong() ?: System.currentTimeMillis()
        val origin = (map["originDeviceId"] as? String).orEmpty()
        @Suppress("UNCHECKED_CAST")
        val payloadMap = map["payload"] as? Map<String, Any?>
        if (scope == SyncScope.MEMORY && deleted && map["payload"] != null) error("删除标记与记忆内容冲突")
        if (scope == SyncScope.MEMORY && !deleted && payloadMap != null) {
            // 对现有正文做全量替换前验证类型和长度，防止缺字段被转换成清空或静默截断。
            val title = payloadMap["title"] as? String ?: error("记忆标题无效")
            val body = payloadMap["body"] as? String ?: error("记忆正文无效")
            if (title.length > 120 || body.length > CHAT_TEXT_MAX_CHARS) error("记忆内容超长")
        }
        val payload = if (deleted) null else payloadMap?.let { SyncPayload.fromMap(it, scope.kind) }
        if (!deleted && payload == null) error("非删除记录缺少有效 payload")
        return RemoteSyncRecord(
            entryId = entryId,
            version = version,
            deleted = deleted,
            payload = payload,
            updatedAt = updatedAt,
            originDeviceId = origin,
            kind = scope.kind,
        )
    }

    private fun syncVersion(map: Map<String, Any?>): Long =
        (map["version"] as? Long)?.takeIf { it > 0 } ?: error("同步版本无效")

    private suspend fun <T> executeJson(
        request: Request,
        parser: (Map<String, Any?>) -> T,
    ): SyncCallResult<T> = suspendCancellableCoroutine { continuation ->
        val safeRequest = request.newBuilder().header("Connection", "close").build()
        val call = transport.newCall(safeRequest)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resume(SyncCallResult.Failure("无法连接同步节点，请检查网络与服务地址。"))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val result = response.use { res ->
                    if (res.code == 401 || res.code == 403) {
                        return@use SyncCallResult.Unauthorized("设备授权已撤销或凭据无效（HTTP ${res.code}）。")
                    }
                    if (!res.isSuccessful) {
                        return@use SyncCallResult.Failure("同步请求失败（HTTP ${res.code}）。")
                    }
                    runCatching {
                        val source = res.body?.source() ?: error("空响应体")
                        if (source.request(SYNC_MAX_RESPONSE_BYTES + 1)) error("同步响应超过大小上限")
                        val raw = source.readUtf8()
                        val map = if (raw.isBlank()) emptyMap() else MiniJson.parseObject(raw, rejectDuplicateKeys = true)
                        SyncCallResult.Ok(parser(map))
                    }.getOrElse {
                        SyncCallResult.Failure("同步节点返回了无法解析的响应。")
                    }
                }
                if (continuation.isActive) continuation.resume(result)
            }
        })
    }

}
