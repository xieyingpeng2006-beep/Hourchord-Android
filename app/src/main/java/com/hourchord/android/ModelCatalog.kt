package com.hourchord.android

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val catalogByteLimit = 4L * 1024 * 1024
private const val catalogPageLimit = 6
private val validModelId = Regex("[A-Za-z0-9][A-Za-z0-9._/:@-]{0,149}")
private val glmDocumentId = Regex("(?i)\\bglm-[0-9]+(?:\\.[0-9]+)?(?:v)?(?:-[a-z0-9]+)*\\b")
private val qwenDocumentId = Regex("(?i)\\bqwen[0-9]*(?:\\.[0-9]+)?(?:-[a-z0-9]+)+\\b")
private val openAiOModel = Regex("o[0-9]+(?:-[a-z0-9]+)*")
private val nonChatModelParts = setOf("image", "embedding", "embeddings", "rerank", "moderation", "ocr", "tts", "asr",
    "audio", "voice", "speech", "live", "realtime", "transcribe", "imagine", "video", "omni", "3d", "music", "hailuo")

internal class ModelCatalogException(message: String) : IllegalStateException(message)

internal fun publicModelCatalog(address: String): HttpUrl? {
    val match = ModelChannel.match(address) ?: return null
    val url = when (match.channel) {
        ModelChannel.GLM -> if (match.routeIndex == 0) "https://docs.bigmodel.cn/cn/guide/start/model-overview.md"
            else "https://docs.z.ai/guides/overview/overview.md"
        ModelChannel.QWEN -> if (ModelEndpoint.url(address)?.host == "maas.qianwenaiapi.com") {
            "https://platform.qianwenai.com/docs/api-reference/chat/openai-chat.md"
        } else return null
        else -> return null
    }
    return url.toHttpUrl()
}

internal fun authenticatedModelCatalog(address: String): HttpUrl? {
    val match = ModelChannel.match(address) ?: return null
    if (publicModelCatalog(address) != null) return null
    val endpoint = ModelEndpoint.url(address) ?: return null
    val path = if (match.channel == ModelChannel.QWEN) "/api/v1/models"
        else endpoint.encodedPath.removeSuffix("/chat/completions") + "/models"
    return endpoint.newBuilder().encodedPath(path).build()
}

internal data class ModelCatalogPage(val ids: List<String>, val total: Int)

internal fun decodeModelCatalogPage(text: String, isBailian: Boolean): ModelCatalogPage {
    val json = MiniJson.parseObject(text)
    val output = if (isBailian) json["output"] as? Map<*, *> ?: error("模型目录格式无效") else json
    val rows = output[if (isBailian) "models" else "data"] as? List<*> ?: error("模型目录格式无效")
    val nameField = if (isBailian) "model" else "id"
    val total = if (isBailian) (output["total"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
        ?: error("模型目录缺少总数") else rows.size
    return ModelCatalogPage(rows.mapNotNull { (it as? Map<*, *>)?.get(nameField) as? String }, total)
}

internal fun chatCatalogIds(channel: ModelChannel, models: List<String>): List<String> = models.asSequence()
    .map { if (channel == ModelChannel.GEMINI) it.removePrefix("models/") else it }
    .filter(validModelId::matches)
    .filter {
        val id = it.substringAfterLast('/').lowercase()
        val matchesFamily = when (channel) {
            ModelChannel.DEEPSEEK -> id.startsWith("deepseek-")
            ModelChannel.MINIMAX -> id.startsWith("minimax-m")
            ModelChannel.KIMI -> id.startsWith("kimi-")
            ModelChannel.GLM -> id.startsWith("glm-")
            ModelChannel.QWEN -> id.startsWith("qwen")
            ModelChannel.HUNYUAN -> id.startsWith("hy") || id.startsWith("hunyuan-")
            ModelChannel.OPENAI -> id.startsWith("gpt-") || openAiOModel.matches(id)
            ModelChannel.XAI -> id.startsWith("grok-")
            ModelChannel.GEMINI -> id.startsWith("gemini-")
        }
        matchesFamily &&
            id.split('-', '.', '_').none { it in nonChatModelParts }
    }.distinct().take(512).toList()

internal fun isValidModelId(value: String): Boolean = validModelId.matches(value.trim())

internal fun isModelApiKey(value: String): Boolean = value.isNotEmpty() && value.all { it in '!'..'~' }

internal class ModelCatalog(
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build(),
) {
    suspend fun fetch(address: String, key: String): List<String> = withTimeoutOrNull(30_000L) {
        val channel = requireNotNull(ModelChannel.match(address)).channel
        val publicUrl = publicModelCatalog(address)
        val ids = if (publicUrl != null) {
            val text = download(publicUrl)
            val pattern = if (channel == ModelChannel.GLM) glmDocumentId else qwenDocumentId
            pattern.findAll(text).map { it.value.lowercase() }.distinct().take(512).toList()
        } else {
            if (!isModelApiKey(key)) throw ModelCatalogException("请填写当前接入地址的 API Key。")
            val url = requireNotNull(authenticatedModelCatalog(address))
            if (channel == ModelChannel.QWEN) bailianModels(url, key)
            else decodeModelCatalogPage(download(url, key), isBailian = false).ids
        }
        chatCatalogIds(channel, ids).takeIf { it.isNotEmpty() } ?: throw ModelCatalogException("目录未返回可选的对话模型。")
    } ?: throw ModelCatalogException("模型目录读取超时。")

    private suspend fun bailianModels(url: HttpUrl, key: String): List<String> {
        val models = mutableListOf<String>()
        for (page in 1..catalogPageLimit) {
            val pageUrl = url.newBuilder().addQueryParameter("capabilities", "TG")
                .addQueryParameter("page_no", page.toString()).addQueryParameter("page_size", "100").build()
            val result = decodeModelCatalogPage(download(pageUrl, key), isBailian = true)
            models += result.ids
            if (models.size >= result.total) return models
            if (result.ids.isEmpty()) break
        }
        return models
    }

    private suspend fun download(url: HttpUrl, key: String = ""): String = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).apply {
            if (key.isNotEmpty()) header("Authorization", "Bearer $key")
        }.build()
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(ModelCatalogException("无法连接供应商模型目录。"))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw ModelCatalogException("供应商目录返回 HTTP ${it.code}。")
                        val source = it.body?.source() ?: error("模型目录为空。")
                        if (source.request(catalogByteLimit + 1)) error("模型目录超出读取上限。")
                        source.readUtf8()
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }
}
