package com.hourchord.android

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.Result as QrResult
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

const val MUSIC_QR_TRANSFER_PREFIX = "hc-music://v1/"
const val MUSIC_QR_TRANSFER_TTL_MS = 5L * 60 * 1000L
const val MUSIC_QR_FUTURE_SKEW_MS = 60L * 1000L
internal const val MUSIC_TRANSFER_URI_LIMIT = 128 * 1024
private const val MUSIC_QR_PBKDF2_ITERATIONS = 100_000
private const val MUSIC_QR_SALT_BYTES = 12
private const val MUSIC_QR_IV_BYTES = 12

/**
 * 离线一次性加密二维码转移载荷（第 7.7.1 节通道 3）：
 * 支持单平台或三平台打包连带迁移 kg_mid / 刷新字段，无服务器中转、免局域网明文传输。
 */
data class MusicTransferBundle(
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val accounts: Map<MusicPlatform, String>,
    val kugouMid: String = "",
    val qqGuid: String = "",
)

object MusicQrTransfer {
    private val pinPattern = Regex("^\\d{6}$")

    fun isValidTransferUri(raw: String): Boolean {
        val uri = raw.trim()
        return uri.length in (MUSIC_QR_TRANSFER_PREFIX.length + 54)..MUSIC_TRANSFER_URI_LIMIT &&
            uri.startsWith(MUSIC_QR_TRANSFER_PREFIX)
    }

    fun isValidPin(pin: String): Boolean = pinPattern.matches(pin.trim())

    /**
     * 加密生成 `hc-music://v1/<base64url(salt12 + iv12 + aes256gcm_ciphertext)>`
     * （供单测与工具生成标准转移二维码载荷）。
     */
    fun encryptBundle(
        bundle: MusicTransferBundle,
        pin6: String,
        random: SecureRandom = SecureRandom(),
    ): Result<String> = runCatching {
        val cleanPin = pin6.trim()
        require(isValidPin(cleanPin)) { "确认码必须是 6 位数字" }
        require(bundle.accounts.isNotEmpty()) { "至少包含一个音乐平台账号" }

        val accMap = linkedMapOf<String, Any?>()
        bundle.accounts.forEach { (platform, cookie) ->
            val normalized = MusicAccountPolicy.normalizeCookie(platform, cookie).getOrThrow()
            accMap[platform.code] = normalized
        }
        val payloadObj = linkedMapOf<String, Any?>(
            "v" to 1,
            "iat" to bundle.createdAtMs,
            "exp" to bundle.expiresAtMs,
            "accounts" to accMap,
        )
        if (bundle.kugouMid.isNotBlank()) payloadObj["kg_mid"] = bundle.kugouMid.trim()
        if (bundle.qqGuid.isNotBlank()) payloadObj["qq_guid"] = bundle.qqGuid.trim()

        val plainBytes = MiniJson.encodeObject(payloadObj).toByteArray(Charsets.UTF_8)
        val salt = ByteArray(MUSIC_QR_SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(MUSIC_QR_IV_BYTES).also(random::nextBytes)
        val key = deriveAes256Key(cleanPin, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(plainBytes)

        val packed = ByteArray(salt.size + iv.size + cipherBytes.size)
        System.arraycopy(salt, 0, packed, 0, salt.size)
        System.arraycopy(iv, 0, packed, salt.size, iv.size)
        System.arraycopy(cipherBytes, 0, packed, salt.size + iv.size, cipherBytes.size)

        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(packed)
        "$MUSIC_QR_TRANSFER_PREFIX$encoded"
    }

    /**
     * 使用 6 位确认码在本地离线解密 `hc-music://v1/...`，并强制校验 5 分钟 TTL 与平台 Cookie 合法性。
     */
    fun decryptBundle(
        rawUri: String,
        pin6: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<MusicTransferBundle> = runCatching {
        val trimmed = rawUri.trim()
        require(isValidTransferUri(trimmed)) { "不是有效的时弦音乐账号转移码（需以 hc-music://v1/ 开头）" }
        val cleanPin = pin6.trim()
        require(isValidPin(cleanPin)) { "请输入桌面端显示的 6 位数字确认码" }

        val b64 = trimmed.removePrefix(MUSIC_QR_TRANSFER_PREFIX)
        val packed = runCatching { Base64.getUrlDecoder().decode(b64) }
            .getOrElse { error("转移码数据格式已损坏") }
        if (packed.size <= MUSIC_QR_SALT_BYTES + MUSIC_QR_IV_BYTES + 16) {
            error("转移码内容不完整")
        }

        val salt = packed.copyOfRange(0, MUSIC_QR_SALT_BYTES)
        val iv = packed.copyOfRange(MUSIC_QR_SALT_BYTES, MUSIC_QR_SALT_BYTES + MUSIC_QR_IV_BYTES)
        val cipherBytes = packed.copyOfRange(MUSIC_QR_SALT_BYTES + MUSIC_QR_IV_BYTES, packed.size)

        val key = deriveAes256Key(cleanPin, salt)
        val plainBytes = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(cipherBytes)
        }.getOrElse {
            error("6 位确认码错误或转移码已损坏，请核对后重试")
        }

        val obj = runCatching { MiniJson.parseObject(String(plainBytes, Charsets.UTF_8)) }
            .getOrElse { error("解密后的账号载荷格式无效") }
        val version = (obj["v"] as? Number)?.toInt() ?: 0
        require(version == 1) { "不支持的转移码协议版本（v$version）" }

        val createdAt = (obj["iat"] as? Number)?.toLong() ?: 0L
        val expiresAt = (obj["exp"] as? Number)?.toLong() ?: 0L
        require(createdAt > 0L && expiresAt > createdAt) { "转移码时间戳无效" }
        if (expiresAt - createdAt > MUSIC_QR_TRANSFER_TTL_MS) {
            error("转移码有效期超出 5 分钟安全上限，已拒绝导入")
        }
        if (nowMs >= expiresAt) {
            error("该转移码已超过 5 分钟有效期，请在桌面端重新生成")
        }
        if (createdAt > nowMs + MUSIC_QR_FUTURE_SKEW_MS) {
            error("设备时间与桌面端偏差较大，请校准系统时间后重试")
        }

        val rawAccounts = obj["accounts"] as? Map<*, *> ?: error("转移码中不包含账号信息")
        val accounts = LinkedHashMap<MusicPlatform, String>()
        rawAccounts.forEach { (k, v) ->
            val platform = MusicPlatform.fromCode((k as? String).orEmpty()) ?: return@forEach
            val cookieStr = (v as? String).orEmpty().trim()
            if (cookieStr.isNotEmpty()) {
                val normalized = MusicAccountPolicy.normalizeCookie(platform, cookieStr).getOrThrow()
                accounts[platform] = normalized
            }
        }
        require(accounts.isNotEmpty()) { "转移码中未包含可识别的音乐账号凭证" }

        val kgMid = (obj["kg_mid"] as? String).orEmpty().trim().take(64)
        val qqGuid = (obj["qq_guid"] as? String).orEmpty().trim().take(20)
        MusicTransferBundle(
            createdAtMs = createdAt,
            expiresAtMs = expiresAt,
            accounts = accounts,
            kugouMid = kgMid,
            qqGuid = qqGuid,
        )
    }

    private fun deriveAes256Key(pin: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(pin.toCharArray(), salt, MUSIC_QR_PBKDF2_ITERATIONS, 256)
        val keyBytes = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(keyBytes, "AES")
    }
}

/** 基于 ZXing Core 的轻量二维码生成与图片解码工具（纯离线、无 GMS 依赖）。 */
internal object MusicQrCodec {
    fun encodeQrBitmap(content: String, sizePx: Int = 512): Bitmap? = runCatching {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }.getOrNull()

    private val decodeHints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.TRY_HARDER to true,
    )

    private fun luminance(bitmap: Bitmap): RGBLuminanceSource {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return RGBLuminanceSource(w, h, pixels)
    }

    fun decodeQrFromBitmap(bitmap: Bitmap): String? = runCatching {
        decodeSingle(luminance(bitmap))?.text
    }.getOrNull()

    fun decodePageQrs(bitmap: Bitmap): List<String> = decodePageQrs(luminance(bitmap))

    internal fun decodePageQrs(source: RGBLuminanceSource): List<String> {
        val found = mutableListOf<Pair<Float, String>>()
        fun add(result: QrResult, top: Int) {
            val y = result.resultPoints.minOfOrNull { it.y } ?: 0f
            found.add((top + y) to result.text)
        }
        val binary = BinaryBitmap(HybridBinarizer(source))
        try {
            QRCodeMultiReader().decodeMultiple(binary, decodeHints).forEach { add(it, 0) }
        } catch (_: ReaderException) {
            // Keep trying the visible page regions below.
        }
        if (found.size < 2) {
            // Overlap the halves so a QR sitting across the midpoint remains intact.
            val bandHeight = source.height * 2 / 3
            if (bandHeight > 0) {
                for (top in listOf(0, source.height - bandHeight)) {
                    decodeSingle(source.crop(0, top, source.width, bandHeight))?.let { add(it, top) }
                }
            }
            if (found.isEmpty()) decodeSingle(source)?.let { add(it, 0) }
        }
        return found.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun decodeSingle(source: com.google.zxing.LuminanceSource): QrResult? = try {
        MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), decodeHints)
    } catch (_: ReaderException) {
        null
    }
}
