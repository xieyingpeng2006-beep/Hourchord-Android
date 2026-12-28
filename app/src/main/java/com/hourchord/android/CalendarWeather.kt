package com.hourchord.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal const val CALENDAR_WEATHER_ENABLED_OPTION = "calendar.weather.enabled"
internal const val CALENDAR_WEATHER_PROVIDER_OPTION = "calendar.weather.provider"
internal const val CALENDAR_WEATHER_CITY_OPTION = "calendar.weather.city"
internal const val CALENDAR_WEATHER_QWEATHER_HOST_OPTION = "calendar.weather.qweather_host"
internal const val CALENDAR_WEATHER_QWEATHER_KEY_ENC_OPTION = "calendar.weather.qweather_key_enc"
internal const val CALENDAR_WEATHER_CACHE_OPTION = "calendar.weather.cache"
internal const val DEVICE_LOCATION_PRECISION_OPTION = "device.location.precision"
internal const val DEVICE_LOCATION_LAST_OPTION = "device.location.last"

internal const val CALENDAR_WEATHER_CACHE_TTL_MS = 3L * 60L * 60L * 1000L
internal const val DEFAULT_QWEATHER_HOST = "devapi.qweather.com"
private const val WEATHER_MAX_BODY_BYTES = 512 * 1024L

internal enum class LocationPrecisionMode(
    val code: String,
    val label: String,
    val summary: String,
) {
    OFF("off", "关闭", "不读取设备定位，仅使用手动设置的城市"),
    COARSE("coarse", "大致", "城市级定位，满足日程天气预报"),
    PRECISE("precise", "精确", "区县/街道级定位，提供更精准天气与位置信息");

    companion object {
        fun fromCode(raw: String?): LocationPrecisionMode =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: COARSE
    }
}

internal enum class WeatherProvider(
    val code: String,
    val label: String,
    val summary: String,
) {
    OPEN_METEO("open_meteo", "Open-Meteo", "默认免费免 Key · 16 天预报"),
    QWEATHER("qweather", "和风天气", "自配 API Key · 国内数据源更准");

    companion object {
        fun fromCode(raw: String?): WeatherProvider =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: OPEN_METEO
    }
}

internal enum class CalendarWeatherKind(val label: String) {
    SUNNY("晴"),
    PARTLY_CLOUDY("多云"),
    CLOUDY("阴"),
    DRIZZLE("小雨"),
    RAIN("雨"),
    THUNDER("雷雨"),
    SNOW("雪"),
    FOG("雾");

    fun icon(): ImageVector = when (this) {
        SUNNY -> AppIcons.LightMode
        PARTLY_CLOUDY -> AppIcons.CloudSun
        CLOUDY -> AppIcons.Cloud
        DRIZZLE -> AppIcons.CloudDrizzle
        RAIN -> AppIcons.CloudRain
        THUNDER -> AppIcons.CloudLightning
        SNOW -> AppIcons.CloudSnow
        FOG -> AppIcons.CloudFog
    }

    fun tint(dark: Boolean): Color = when (this) {
        SUNNY -> if (dark) Color(0xFFFBBF24) else Color(0xFFE58E00)
        PARTLY_CLOUDY -> if (dark) Color(0xFFF5C451) else Color(0xFFD99116)
        CLOUDY -> if (dark) Color(0xFFA5B0C0) else Color(0xFF7E8A9A)
        DRIZZLE -> if (dark) Color(0xFF7CC0FA) else Color(0xFF3B92DC)
        RAIN -> if (dark) Color(0xFF60A5FA) else Color(0xFF2563EB)
        THUNDER -> if (dark) Color(0xFFF59E0B) else Color(0xFFB45309)
        SNOW -> if (dark) Color(0xFF7DD3FC) else Color(0xFF0284C7)
        FOG -> if (dark) Color(0xFFCBD5E1) else Color(0xFF64748B)
    }

    companion object {
        fun fromNameOrDefault(raw: String?): CalendarWeatherKind =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: CLOUDY
    }
}

internal data class WeatherCity(
    val name: String,
    val admin: String = "",
    val lat: Double,
    val lon: Double,
    val locationId: String = "",
    val detailAddress: String = "",
    val isPrecise: Boolean = false,
    val updatedAt: Long = 0L,
) {
    fun displayLabel(): String {
        val cleanName = name.trim()
        val cleanAdmin = admin.trim()
        return if (cleanAdmin.isNotEmpty() && !cleanAdmin.contains(cleanName) && !cleanName.contains(cleanAdmin)) {
            "$cleanName · $cleanAdmin"
        } else {
            cleanName
        }
    }

    fun fullLocationSummary(): String {
        val base = displayLabel()
        val detail = detailAddress.trim()
        return if (detail.isNotEmpty() && !detail.equals(base, ignoreCase = true) && !base.contains(detail)) {
            "$base · $detail"
        } else {
            base
        }
    }

    fun encode(): String {
        val map = linkedMapOf<String, Any?>(
            "name" to name.trim().take(48),
            "admin" to admin.trim().take(48),
            "lat" to lat,
            "lon" to lon,
            "id" to locationId.trim().take(32),
        )
        val cleanDetail = detailAddress.trim().take(80)
        if (cleanDetail.isNotEmpty()) map["addr"] = cleanDetail
        if (isPrecise) map["precise"] = true
        if (updatedAt > 0L) map["ts"] = updatedAt
        return MiniJson.encodeObject(map)
    }

    companion object {
        fun decode(raw: String): WeatherCity? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = MiniJson.parseObject(trimmed)
                val name = (obj["name"] as? String).orEmpty().trim().take(48)
                val lat = (obj["lat"] as? Number)?.toDouble() ?: return null
                val lon = (obj["lon"] as? Number)?.toDouble() ?: return null
                if (name.isEmpty() || !lat.isFinite() || !lon.isFinite()) return null
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                WeatherCity(
                    name = name,
                    admin = (obj["admin"] as? String).orEmpty().trim().take(48),
                    lat = lat,
                    lon = lon,
                    locationId = (obj["id"] as? String).orEmpty().trim().take(32),
                    detailAddress = (obj["addr"] as? String).orEmpty().trim().take(80),
                    isPrecise = obj["precise"] == true,
                    updatedAt = (obj["ts"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                )
            }.getOrNull()
        }
    }
}

internal data class CalendarDayWeather(
    val date: String,
    val kind: CalendarWeatherKind,
    val text: String,
    val maxTempC: Int,
    val minTempC: Int,
    val precipProb: Int? = null,
)

internal data class CalendarWeatherCache(
    val provider: WeatherProvider,
    val cityName: String,
    val lat: Double,
    val lon: Double,
    val fetchedAt: Long,
    val days: List<CalendarDayWeather>,
) {
    fun isFresh(now: Long): Boolean = fetchedAt > 0L && (now - fetchedAt) in 0L until CALENDAR_WEATHER_CACHE_TTL_MS

    fun encode(): String = MiniJson.encodeObject(
        linkedMapOf(
            "provider" to provider.code,
            "city" to cityName.trim().take(48),
            "lat" to lat,
            "lon" to lon,
            "fetchedAt" to fetchedAt,
            "days" to days.map { day ->
                linkedMapOf<String, Any?>(
                    "d" to day.date,
                    "k" to day.kind.name,
                    "t" to day.text,
                    "hi" to day.maxTempC,
                    "lo" to day.minTempC,
                    "pop" to day.precipProb,
                )
            },
        ),
    )

    companion object {
        fun decode(raw: String): CalendarWeatherCache? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = MiniJson.parseObject(trimmed)
                val provider = WeatherProvider.fromCode(obj["provider"] as? String)
                val city = (obj["city"] as? String).orEmpty().trim().take(48)
                val lat = (obj["lat"] as? Number)?.toDouble() ?: 0.0
                val lon = (obj["lon"] as? Number)?.toDouble() ?: 0.0
                val fetchedAt = (obj["fetchedAt"] as? Number)?.toLong() ?: 0L
                val rawDays = obj["days"] as? List<*> ?: return null
                val days = rawDays.mapNotNull { item ->
                    val map = item as? Map<*, *> ?: return@mapNotNull null
                    val date = (map["d"] as? String).orEmpty().trim()
                    if (runCatching { LocalDate.parse(date) }.isFailure) return@mapNotNull null
                    CalendarDayWeather(
                        date = date,
                        kind = CalendarWeatherKind.fromNameOrDefault(map["k"] as? String),
                        text = (map["t"] as? String).orEmpty().trim().ifEmpty { "阴" },
                        maxTempC = (map["hi"] as? Number)?.toInt() ?: return@mapNotNull null,
                        minTempC = (map["lo"] as? Number)?.toInt() ?: return@mapNotNull null,
                        precipProb = (map["pop"] as? Number)?.toInt()?.coerceIn(0, 100),
                    )
                }
                if (days.isEmpty()) return null
                CalendarWeatherCache(
                    provider = provider,
                    cityName = city,
                    lat = lat,
                    lon = lon,
                    fetchedAt = fetchedAt,
                    days = days,
                )
            }.getOrNull()
        }
    }
}

internal data class CalendarWeatherUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

internal val PRESET_WEATHER_CITIES = listOf(
    WeatherCity("北京", "北京市", 39.9042, 116.4074),
    WeatherCity("上海", "上海市", 31.2304, 121.4737),
    WeatherCity("广州", "广东省", 23.1291, 113.2644),
    WeatherCity("深圳", "广东省", 22.5431, 114.0579),
    WeatherCity("杭州", "浙江省", 30.2741, 120.1551),
    WeatherCity("成都", "四川省", 30.5728, 104.0668),
    WeatherCity("武汉", "湖北省", 30.5928, 114.3055),
    WeatherCity("南京", "江苏省", 32.0603, 118.7969),
    WeatherCity("西安", "陕西省", 34.3416, 108.9398),
    WeatherCity("重庆", "重庆市", 29.5630, 106.5516),
    WeatherCity("苏州", "江苏省", 31.2990, 120.5853),
    WeatherCity("天津", "天津市", 39.0842, 117.2009),
)

internal fun Snapshot.calendarWeatherEnabled(): Boolean = option(CALENDAR_WEATHER_ENABLED_OPTION) != "off"
internal fun Snapshot.weatherProvider(): WeatherProvider = WeatherProvider.fromCode(option(CALENDAR_WEATHER_PROVIDER_OPTION))
internal fun Snapshot.weatherCity(): WeatherCity? = WeatherCity.decode(option(CALENDAR_WEATHER_CITY_OPTION))
internal fun Snapshot.qweatherHost(): String =
    normalizeQweatherHost(option(CALENDAR_WEATHER_QWEATHER_HOST_OPTION)) ?: DEFAULT_QWEATHER_HOST
internal fun Snapshot.hasQweatherApiKey(): Boolean = option(CALENDAR_WEATHER_QWEATHER_KEY_ENC_OPTION).isNotBlank()
internal fun Snapshot.weatherCache(): CalendarWeatherCache? = CalendarWeatherCache.decode(option(CALENDAR_WEATHER_CACHE_OPTION))
internal fun Snapshot.locationPrecisionMode(): LocationPrecisionMode =
    LocationPrecisionMode.fromCode(option(DEVICE_LOCATION_PRECISION_OPTION))
internal fun Snapshot.lastKnownLocationRecord(fineGranted: Boolean): WeatherCity? {
    val mode = locationPrecisionMode()
    if (mode == LocationPrecisionMode.OFF) return null
    val city = WeatherCity.decode(option(DEVICE_LOCATION_LAST_OPTION)) ?: return null
    return if (mode == LocationPrecisionMode.PRECISE && fineGranted) city
    else city.copy(detailAddress = "", isPrecise = false)
}

/** 严格白名单校验和风天气 Host（仅允许合法 HTTPS 域名，阻止端口/路径/IP/任意外域）。 */
internal fun normalizeQweatherHost(raw: String): String? {
    var clean = raw.trim().lowercase(Locale.ROOT)
    if (clean.isEmpty()) return null
    if (clean.startsWith("http://")) return null
    if (clean.startsWith("https://")) clean = clean.removePrefix("https://")
    clean = clean.trimEnd('/')
    if (clean.isEmpty() || clean.length > 128) return null
    if (clean.any { it.isWhitespace() || it in setOf('/', '?', '#', '@', ':') || it.code > 127 }) return null
    if (clean.startsWith('.') || clean.endsWith('.') || clean.contains("..")) return null
    val labels = clean.split('.')
    if (labels.size < 2) return null
    if (labels.all { label -> label.all { it.isDigit() } }) return null
    val labelValid = labels.all { label ->
        label.isNotEmpty() && !label.startsWith('-') && !label.endsWith('-') &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
    }
    if (!labelValid) return null
    val allowed = clean == "qweather.com" || clean.endsWith(".qweather.com") || clean.endsWith(".qweatherapi.com")
    return clean.takeIf { allowed }
}

internal fun mapWmoWeatherCode(code: Int): Pair<CalendarWeatherKind, String> = when (code) {
    0 -> CalendarWeatherKind.SUNNY to "晴"
    1 -> CalendarWeatherKind.PARTLY_CLOUDY to "晴间多云"
    2 -> CalendarWeatherKind.PARTLY_CLOUDY to "多云"
    3 -> CalendarWeatherKind.CLOUDY to "阴"
    45, 48 -> CalendarWeatherKind.FOG to "雾"
    51, 53, 55, 56, 57 -> CalendarWeatherKind.DRIZZLE to "毛毛雨"
    61, 63, 66, 80 -> CalendarWeatherKind.DRIZZLE to "小雨"
    65, 67, 81, 82 -> CalendarWeatherKind.RAIN to "大雨"
    71, 73, 75, 77, 85, 86 -> CalendarWeatherKind.SNOW to "雪"
    95, 96, 99 -> CalendarWeatherKind.THUNDER to "雷阵雨"
    else -> CalendarWeatherKind.CLOUDY to "阴"
}

internal fun mapQweatherIconCode(iconCode: String, text: String = ""): CalendarWeatherKind {
    val num = iconCode.trim().toIntOrNull()
    if (num != null) {
        when (num) {
            100, 150 -> return CalendarWeatherKind.SUNNY
            101, 102, 103, 151, 152, 153 -> return CalendarWeatherKind.PARTLY_CLOUDY
            104, 154 -> return CalendarWeatherKind.CLOUDY
            302, 303, 304 -> return CalendarWeatherKind.THUNDER
            300, 301, 305, 309, 314, 350, 399 -> return CalendarWeatherKind.DRIZZLE
            in 306..318, 351 -> return CalendarWeatherKind.RAIN
            in 400..499 -> return CalendarWeatherKind.SNOW
            in 500..515 -> return CalendarWeatherKind.FOG
        }
    }
    val t = text.trim()
    return when {
        "雷" in t -> CalendarWeatherKind.THUNDER
        "雪" in t || "雹" in t -> CalendarWeatherKind.SNOW
        "暴雨" in t || "大雨" in t || "中雨" in t -> CalendarWeatherKind.RAIN
        "雨" in t -> CalendarWeatherKind.DRIZZLE
        "雾" in t || "霾" in t || "沙" in t || "尘" in t -> CalendarWeatherKind.FOG
        "多云" in t -> CalendarWeatherKind.PARTLY_CLOUDY
        "晴" in t -> CalendarWeatherKind.SUNNY
        else -> CalendarWeatherKind.CLOUDY
    }
}

internal fun parseOpenMeteoForecast(
    rawJson: String,
    cityName: String,
    lat: Double,
    lon: Double,
    fetchedAt: Long,
): CalendarWeatherCache {
    val root = JSONObject(rawJson)
    val daily = root.optJSONObject("daily") ?: error("天气服务未返回逐日预报")
    val dates = daily.optJSONArray("time") ?: error("天气服务未返回日期")
    val codes = daily.optJSONArray("weather_code") ?: error("天气服务未返回天气码")
    val maxTemps = daily.optJSONArray("temperature_2m_max") ?: error("天气服务未返回最高温")
    val minTemps = daily.optJSONArray("temperature_2m_min") ?: error("天气服务未返回最低温")
    val pops = daily.optJSONArray("precipitation_probability_max")

    val count = minOf(dates.length(), codes.length(), maxTemps.length(), minTemps.length(), 16)
    val days = buildList {
        for (i in 0 until count) {
            val dateStr = dates.optString(i, "").trim()
            if (runCatching { LocalDate.parse(dateStr) }.isFailure) continue
            val maxD = maxTemps.optDouble(i, Double.NaN)
            val minD = minTemps.optDouble(i, Double.NaN)
            if (!maxD.isFinite() || !minD.isFinite()) continue
            val wmo = codes.optInt(i, 3)
            val (kind, text) = mapWmoWeatherCode(wmo)
            val popVal = pops?.takeIf { i < it.length() && !it.isNull(i) }?.optDouble(i, Double.NaN)
                ?.takeIf { it.isFinite() }?.roundToInt()?.coerceIn(0, 100)
            add(
                CalendarDayWeather(
                    date = dateStr,
                    kind = kind,
                    text = text,
                    maxTempC = maxD.roundToInt(),
                    minTempC = minD.roundToInt(),
                    precipProb = popVal,
                ),
            )
        }
    }
    check(days.isNotEmpty()) { "未解析到有效的天气预报" }
    return CalendarWeatherCache(
        provider = WeatherProvider.OPEN_METEO,
        cityName = cityName,
        lat = lat,
        lon = lon,
        fetchedAt = fetchedAt,
        days = days,
    )
}

internal fun parseOpenMeteoCities(rawJson: String): List<WeatherCity> {
    val root = JSONObject(rawJson)
    val arr = root.optJSONArray("results") ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val name = row.optString("name", "").trim()
            val lat = row.optDouble("latitude", Double.NaN)
            val lon = row.optDouble("longitude", Double.NaN)
            if (name.isEmpty() || !lat.isFinite() || !lon.isFinite()) continue
            val admin = row.optString("admin1", "").trim().ifEmpty { row.optString("country", "").trim() }
            add(WeatherCity(name = name, admin = admin, lat = lat, lon = lon))
        }
    }
}

internal fun parseQweatherForecast(
    rawJson: String,
    cityName: String,
    lat: Double,
    lon: Double,
    fetchedAt: Long,
): Pair<String, CalendarWeatherCache?> {
    val root = JSONObject(rawJson)
    val code = root.optString("code", "").trim()
    if (code != "200") return code to null
    val arr = root.optJSONArray("daily") ?: return code to null
    val days = buildList {
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val dateStr = row.optString("fxDate", "").trim()
            if (runCatching { LocalDate.parse(dateStr) }.isFailure) continue
            val maxC = row.optString("tempMax", "").toDoubleOrNull()?.roundToInt() ?: continue
            val minC = row.optString("tempMin", "").toDoubleOrNull()?.roundToInt() ?: continue
            val text = row.optString("textDay", "").trim().ifEmpty { "阴" }
            val icon = row.optString("iconDay", "")
            val kind = mapQweatherIconCode(icon, text)
            add(
                CalendarDayWeather(
                    date = dateStr,
                    kind = kind,
                    text = text,
                    maxTempC = maxC,
                    minTempC = minC,
                    precipProb = null,
                ),
            )
        }
    }
    if (days.isEmpty()) return code to null
    return code to CalendarWeatherCache(
        provider = WeatherProvider.QWEATHER,
        cityName = cityName,
        lat = lat,
        lon = lon,
        fetchedAt = fetchedAt,
        days = days,
    )
}

internal fun parseQweatherCities(rawJson: String): List<WeatherCity> {
    val root = JSONObject(rawJson)
    if (root.optString("code", "").trim() != "200") return emptyList()
    val arr = root.optJSONArray("location") ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val name = row.optString("name", "").trim()
            val lat = row.optString("lat", "").toDoubleOrNull() ?: continue
            val lon = row.optString("lon", "").toDoubleOrNull() ?: continue
            if (name.isEmpty()) continue
            val adm2 = row.optString("adm2", "").trim()
            val adm1 = row.optString("adm1", "").trim()
            val admin = listOf(adm1, adm2).filter { it.isNotEmpty() && it != name }.distinct().joinToString(" ")
            val id = row.optString("id", "").trim()
            add(WeatherCity(name = name, admin = admin, lat = lat, lon = lon, locationId = id))
        }
    }
}

internal object CalendarWeatherClient {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private fun readTextBody(request: Request): Pair<Int, String> {
        httpClient.newCall(request).execute().use { resp ->
            val body = resp.body ?: error("天气服务未返回内容")
            val bytes = body.source().use { source ->
                source.request(WEATHER_MAX_BODY_BYTES + 1)
                val count = minOf(source.buffer.size, WEATHER_MAX_BODY_BYTES)
                source.buffer.readByteArray(count)
            }
            return resp.code to bytes.toString(Charsets.UTF_8)
        }
    }

    suspend fun fetchForecast(
        provider: WeatherProvider,
        city: WeatherCity,
        qweatherHost: String,
        qweatherApiKey: String,
    ): Pair<CalendarWeatherCache, String?> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        when (provider) {
            WeatherProvider.OPEN_METEO -> {
                val url = String.format(
                    Locale.ROOT,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=16&timezone=auto",
                    city.lat,
                    city.lon,
                )
                val req = Request.Builder().url(url).get().build()
                val (httpCode, body) = readTextBody(req)
                if (httpCode !in 200..299) error("天气服务请求失败（HTTP $httpCode）")
                parseOpenMeteoForecast(body, city.name, city.lat, city.lon, now) to null
            }

            WeatherProvider.QWEATHER -> {
                val host = normalizeQweatherHost(qweatherHost) ?: error("和风天气 Host 格式无效，请填写官方 API Host")
                val cleanKey = qweatherApiKey.trim()
                if (cleanKey.isEmpty()) error("未配置和风天气 API Key")
                val locParam = city.locationId.takeIf { it.isNotBlank() }
                    ?: String.format(Locale.ROOT, "%.2f,%.2f", city.lon, city.lat)
                val encodedLoc = URLEncoder.encode(locParam, "UTF-8")

                fun queryEndpoint(daysPath: String): Pair<String, CalendarWeatherCache?> {
                    val url = "https://$host/v7/weather/$daysPath?location=$encodedLoc&lang=zh"
                    val req = Request.Builder()
                        .url(url)
                        .header("X-QW-Api-Key", cleanKey)
                        .get()
                        .build()
                    val (httpCode, body) = readTextBody(req)
                    if (httpCode == 401 || httpCode == 403) error("和风天气鉴权失败，请检查 API Key 与 Host")
                    if (httpCode !in 200..299) error("和风天气请求失败（HTTP $httpCode）")
                    return parseQweatherForecast(body, city.name, city.lat, city.lon, now)
                }

                val (code15, cache15) = queryEndpoint("15d")
                if (cache15 != null) return@withContext cache15 to null
                if (code15 == "402" || code15 == "403") {
                    val (code7, cache7) = queryEndpoint("7d")
                    if (cache7 != null) {
                        return@withContext cache7 to "当前和风 Key 套餐仅支持 7 天预报，已自动回退显示 7 天"
                    }
                    error("和风天气接口权限受限（错误码 $code7）")
                }
                if (code15 == "401") error("和风天气 API Key 无效或未绑定当前 Host")
                error("和风天气服务返回异常（错误码 ${code15.ifEmpty { "未知" }}）")
            }
        }
    }

    suspend fun searchCities(
        query: String,
        provider: WeatherProvider,
        qweatherHost: String,
        qweatherApiKey: String,
    ): List<WeatherCity> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        if (provider == WeatherProvider.QWEATHER && qweatherApiKey.isNotBlank()) {
            val host = normalizeQweatherHost(qweatherHost) ?: DEFAULT_QWEATHER_HOST
            val hostsToTry = listOf(host, "geoapi.qweather.com").distinct()
            for (targetHost in hostsToTry) {
                val url = "https://$targetHost/geo/v2/city/lookup?location=$encoded&range=cn&lang=zh"
                val req = Request.Builder()
                    .url(url)
                    .header("X-QW-Api-Key", qweatherApiKey.trim())
                    .get()
                    .build()
                val res = runCatching { readTextBody(req) }.getOrNull() ?: continue
                if (res.first in 200..299) {
                    val parsed = parseQweatherCities(res.second)
                    if (parsed.isNotEmpty()) return@withContext parsed
                }
            }
        }
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=8&language=zh&format=json"
        val req = Request.Builder().url(url).get().build()
        val (httpCode, body) = readTextBody(req)
        if (httpCode !in 200..299) error("城市搜索失败（HTTP $httpCode）")
        parseOpenMeteoCities(body)
    }
}

internal fun Context.hasFineLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun Context.hasCoarseLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        hasFineLocationPermission()

internal fun Context.currentLocationGrantLabel(): String = when {
    hasFineLocationPermission() -> "精确位置"
    hasCoarseLocationPermission() -> "大致位置"
    else -> "未授权"
}

private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}

internal fun Context.shouldShowWeatherLocationRationale(precise: Boolean = false): Boolean {
    val act = findActivityOrNull() ?: return false
    val perm = if (precise) Manifest.permission.ACCESS_FINE_LOCATION else Manifest.permission.ACCESS_COARSE_LOCATION
    return ActivityCompat.shouldShowRequestPermissionRationale(act, perm)
}

internal suspend fun resolveCoarseLocationCity(context: Context): Result<WeatherCity> =
    resolveDeviceLocationCity(context, preferPrecise = false)

@SuppressLint("MissingPermission")
internal suspend fun resolveDeviceLocationCity(context: Context, preferPrecise: Boolean): Result<WeatherCity> {
    if (!context.hasCoarseLocationPermission()) {
        return Result.failure(IllegalStateException("尚未授予位置权限"))
    }
    val usePrecise = preferPrecise && context.hasFineLocationPermission()
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ?: return Result.failure(IllegalStateException("系统定位服务不可用"))

    val location: Location? = withContext(Dispatchers.Main) {
        val providerOrder = buildList {
            if (usePrecise) {
                add(LocationManager.GPS_PROVIDER)
                if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
            } else {
                add(LocationManager.NETWORK_PROVIDER)
                if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
            }
        }
        val candidates = providerOrder.distinct().mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
        }
        val now = System.currentTimeMillis()
        val cached = if (usePrecise) {
            val cutoff = now - 15L * 60L * 1000L
            candidates.filter { it.time >= cutoff && (!it.hasAccuracy() || it.accuracy <= 150f) }
                .maxByOrNull { it.time }
        } else {
            val cutoff = now - 12L * 60L * 60L * 1000L
            candidates.filter { it.time >= cutoff }.maxByOrNull { it.time }
        }
        if (cached != null) return@withContext cached

        if (Build.VERSION.SDK_INT >= 30) {
            val activeProvider = providerOrder
                .filterNot { it == LocationManager.PASSIVE_PROVIDER }
                .firstOrNull { p -> runCatching { manager.isProviderEnabled(p) }.getOrDefault(false) }
            if (activeProvider != null) {
                val timeoutMs = if (usePrecise) 8_000L else 6_000L
                val current = withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        val signal = CancellationSignal()
                        cont.invokeOnCancellation { signal.cancel() }
                        runCatching {
                            manager.getCurrentLocation(activeProvider, signal, context.mainExecutor) { loc ->
                                if (cont.isActive) cont.resume(loc)
                            }
                        }.onFailure {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
                if (current != null) return@withContext current
            }
        }
        candidates.maxByOrNull { it.time }
    }

    if (location == null) {
        return Result.failure(IllegalStateException("暂未获取到当前位置，可开启定位服务或直接选择城市"))
    }

    val (cityName, adminName, detailAddr) = withContext(Dispatchers.IO) {
        reverseGeocodeCity(context, location.latitude, location.longitude, includeDetail = usePrecise)
    }
    return Result.success(
        WeatherCity(
            name = cityName,
            admin = adminName,
            lat = location.latitude,
            lon = location.longitude,
            detailAddress = detailAddr,
            isPrecise = usePrecise,
            updatedAt = System.currentTimeMillis(),
        ),
    )
}

@Suppress("DEPRECATION")
private suspend fun reverseGeocodeCity(
    context: Context,
    lat: Double,
    lon: Double,
    includeDetail: Boolean,
): Triple<String, String, String> {
    if (!Geocoder.isPresent()) return Triple("当前位置", "", "")
    val geocoder = Geocoder(context, Locale.SIMPLIFIED_CHINESE)
    val address: Address? = if (Build.VERSION.SDK_INT >= 33) {
        withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { cont ->
                runCatching {
                    geocoder.getFromLocation(lat, lon, 1) { list ->
                        if (cont.isActive) cont.resume(list.firstOrNull())
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    } else {
        try {
            geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
    if (address == null) return Triple("当前位置", "", "")
    val name = listOfNotNull(address.locality, address.subAdminArea, address.adminArea)
        .firstOrNull { it.isNotBlank() }?.trim() ?: "当前位置"
    val admin = address.adminArea?.trim().orEmpty()
    val detail = if (includeDetail) {
        val parts = listOfNotNull(address.subLocality, address.thoroughfare, address.featureName)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(name, ignoreCase = true) && !it.equals(admin, ignoreCase = true) }
            .distinct()
        parts.joinToString(" ").take(80)
    } else ""
    return Triple(name, admin, detail)
}

private val weatherUpdateTimeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarWeatherSettingsDialog(
    snapshot: Snapshot,
    model: WorkbenchModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hc = hcColors
    val dark = LocalDark.current
    val weatherUi by model.calendarWeatherState.collectAsState()

    val enabled = snapshot.calendarWeatherEnabled()
    val savedProvider = snapshot.weatherProvider()
    val savedCity = snapshot.weatherCity()
    val savedHost = snapshot.qweatherHost()
    val hasKey = snapshot.hasQweatherApiKey()
    val cache = remember(snapshot.options) { snapshot.weatherCache() }
    val precisionMode = snapshot.locationPrecisionMode()

    var grantCheckTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        grantCheckTick++
        onPauseOrDispose {}
    }
    val grantLabel = remember(grantCheckTick) { context.currentLocationGrantLabel() }

    var providerCode by rememberSaveable(savedProvider.code) { mutableStateOf(savedProvider.code) }
    val selectedProvider = WeatherProvider.fromCode(providerCode)
    var qweatherHost by rememberSaveable(savedHost) { mutableStateOf(savedHost) }
    var qweatherKeyDraft by rememberSaveable { mutableStateOf("") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<WeatherCity>>(emptyList()) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var locating by remember { mutableStateOf(false) }
    var showLocationModal by remember { mutableStateOf<Pair<PermissionModalSpec, Boolean>?>(null) }
    var openAppSettingsPrecise by remember { mutableStateOf<Boolean?>(null) }
    var pendingPreciseRequest by remember { mutableStateOf(false) }

    val startLocate: (Boolean) -> Unit = { preferPrecise ->
        locating = true
        scope.launch {
            try {
                val res = resolveDeviceLocationCity(context, preferPrecise = preferPrecise)
                res.onSuccess { city ->
                    model.saveCalendarWeatherCity(city, fromDeviceLocation = true)
                }.onFailure { err ->
                    model.notify(err.message ?: "定位失败，请手动选择城市")
                }
            } finally {
                locating = false
            }
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        grantCheckTick++
        val fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true || context.hasFineLocationPermission()
        val coarseGranted = results[Manifest.permission.ACCESS_COARSE_LOCATION] == true || context.hasCoarseLocationPermission()
        val wantPrecise = pendingPreciseRequest
        when {
            wantPrecise && fineGranted -> {
                model.saveLocationPrecision(LocationPrecisionMode.PRECISE)
                startLocate(true)
            }
            coarseGranted -> {
                if (wantPrecise) {
                    model.notify("系统仅授予了大致位置，如需精确定位可在系统设置中开启")
                }
                startLocate(false)
            }
            !context.shouldShowWeatherLocationRationale(precise = wantPrecise) -> {
                openAppSettingsPrecise = wantPrecise
            }
            else -> {
                model.notify("未授予定位权限，可在下方手动选择城市")
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .widthIn(max = 440.dp),
            shape = ContinuousRoundedShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 14.dp,
            border = BorderStroke(0.5.dp, hc.separator),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(AppIcons.CloudSun, null, Modifier.size(22.dp), tint = CalendarWeatherKind.PARTLY_CLOUDY.tint(dark))
                    Text(
                        text = "日程天气预报",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = hc.label,
                        modifier = Modifier.weight(1f),
                    )
                    ActionIcon(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(AppIcons.Close, "关闭")
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ContinuousRoundedShape(16.dp))
                        .background(hc.fillSecondary)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsSwitch(
                        title = "在月历显示天气",
                        detail = "展示今天起未来 15~16 天天气图标与温度",
                        checked = enabled,
                    ) { next ->
                        model.setting(CALENDAR_WEATHER_ENABLED_OPTION, if (next) "on" else "off")
                        if (next && savedCity != null) model.refreshCalendarWeather(force = false)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ContinuousRoundedShape(16.dp))
                        .background(hc.fillSecondary)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = savedCity?.fullLocationSummary() ?: "尚未设置城市",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = hc.label,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = when {
                                weatherUi.loading -> "正在刷新天气预报…"
                                !weatherUi.error.isNullOrBlank() -> weatherUi.error.orEmpty()
                                cache != null -> {
                                    val timeStr = Instant.ofEpochMilli(cache.fetchedAt)
                                        .atZone(ZoneId.systemDefault())
                                        .format(weatherUpdateTimeFmt)
                                    "${cache.provider.label} · 更新于 $timeStr · ${cache.days.size} 天预报"
                                }
                                savedCity != null -> "点击刷新获取最新预报"
                                else -> "可自动定位或选择下方常用城市"
                            }
                            Text(
                                text = sub,
                                fontSize = 11.5.sp,
                                color = if (!weatherUi.error.isNullOrBlank()) hc.error else hc.secondaryLabel,
                            )
                            if (!weatherUi.notice.isNullOrBlank()) {
                                Text(weatherUi.notice.orEmpty(), fontSize = 11.sp, color = hc.warm)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("定位精度", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                        Text(
                            text = "系统授权：$grantLabel",
                            fontSize = 11.sp,
                            color = if (grantLabel == "精确位置") hc.success else hc.secondaryLabel,
                        )
                    }
                    HcSegmentedControl(
                        labels = LocationPrecisionMode.entries.map { it.label },
                        selected = precisionMode.label,
                        onSelect = { label ->
                            val picked = LocationPrecisionMode.entries.first { it.label == label }
                            when (picked) {
                                LocationPrecisionMode.OFF -> {
                                    model.saveLocationPrecision(LocationPrecisionMode.OFF)
                                }
                                LocationPrecisionMode.COARSE -> {
                                    model.saveLocationPrecision(LocationPrecisionMode.COARSE)
                                    if (!context.hasCoarseLocationPermission()) {
                                        showLocationModal = AppPermissionModals.weatherLocation(forSettings = false, precise = false) to false
                                    }
                                }
                                LocationPrecisionMode.PRECISE -> {
                                    if (context.hasFineLocationPermission()) {
                                        model.saveLocationPrecision(LocationPrecisionMode.PRECISE)
                                    } else {
                                        showLocationModal = AppPermissionModals.weatherLocation(forSettings = false, precise = true) to true
                                    }
                                }
                            }
                        },
                    )
                    Muted(precisionMode.summary, small = true)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlineButton(
                            onClick = {
                                val preferPrecise = precisionMode == LocationPrecisionMode.PRECISE
                                val hasNeeded = if (preferPrecise) context.hasFineLocationPermission() else context.hasCoarseLocationPermission()
                                if (hasNeeded) {
                                    startLocate(preferPrecise)
                                } else {
                                    showLocationModal = AppPermissionModals.weatherLocation(forSettings = false, precise = preferPrecise) to preferPrecise
                                }
                            },
                            enabled = !locating && precisionMode != LocationPrecisionMode.OFF,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(AppIcons.LocationOn, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (locating) "定位中…" else "自动定位", fontSize = 12.sp, maxLines = 1)
                        }
                        TonalButton(
                            onClick = { model.refreshCalendarWeather(force = true) },
                            enabled = !weatherUi.loading && savedCity != null,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(AppIcons.Refresh, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (weatherUi.loading) "更新中…" else "刷新天气", fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("城市搜索与切换", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it.take(40)
                                searchError = null
                            },
                            label = { Text("输入城市名称（如 杭州）") },
                            singleLine = true,
                            shape = HcShapes.small,
                            modifier = Modifier.weight(1f),
                        )
                        TonalButton(
                            enabled = !searching && searchQuery.isNotBlank(),
                            onClick = {
                                searching = true
                                searchError = null
                                scope.launch {
                                    val res = model.searchWeatherCities(searchQuery)
                                    res.onSuccess { list ->
                                        searchResults = list
                                        if (list.isEmpty()) searchError = "未找到匹配城市"
                                    }.onFailure { err ->
                                        searchError = err.message ?: "搜索失败，可直接点选下方城市"
                                    }
                                    searching = false
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        ) { Text(if (searching) "搜中" else "搜索", fontSize = 13.sp) }
                    }
                    if (!searchError.isNullOrBlank()) {
                        Text(searchError.orEmpty(), fontSize = 12.sp, color = hc.error)
                    }
                    if (searchResults.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ContinuousRoundedShape(12.dp))
                                .background(hc.fillSecondary),
                        ) {
                            searchResults.take(5).forEachIndexed { idx, city ->
                                if (idx > 0) HcInsetDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            model.saveCalendarWeatherCity(city)
                                            searchResults = emptyList()
                                            searchQuery = ""
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(city.displayLabel(), fontSize = 13.sp, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = hc.brand)
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PRESET_WEATHER_CITIES.forEach { city ->
                            val isCurrent = savedCity?.name == city.name
                            ChoiceChip(
                                selected = isCurrent,
                                onClick = { model.saveCalendarWeatherCity(city) },
                                label = { Text(city.name, fontSize = 12.sp) },
                            )
                        }
                    }
                }

                HcInsetDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("天气数据源", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                    HcSegmentedControl(
                        labels = WeatherProvider.entries.map { it.label },
                        selected = selectedProvider.label,
                        onSelect = { label ->
                            val picked = WeatherProvider.entries.first { it.label == label }
                            providerCode = picked.code
                            if (picked == WeatherProvider.OPEN_METEO) {
                                model.saveCalendarWeatherConfig(
                                    provider = WeatherProvider.OPEN_METEO,
                                    qweatherHost = qweatherHost,
                                    rawQweatherKey = null,
                                    clearKey = false,
                                )
                            }
                        },
                    )
                    Muted(selectedProvider.summary, small = true)

                    if (selectedProvider == WeatherProvider.QWEATHER) {
                        OutlinedTextField(
                            value = qweatherHost,
                            onValueChange = { qweatherHost = it.take(128) },
                            label = { Text("API Host（如 devapi.qweather.com 或专属域）") },
                            singleLine = true,
                            shape = HcShapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = qweatherKeyDraft,
                            onValueChange = { qweatherKeyDraft = it.take(160) },
                            label = {
                                Text(if (hasKey) "API Key（已加密保存，留空保持不变）" else "API Key")
                            },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            shape = HcShapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrimaryButton(
                                onClick = {
                                    model.saveCalendarWeatherConfig(
                                        provider = WeatherProvider.QWEATHER,
                                        qweatherHost = qweatherHost,
                                        rawQweatherKey = qweatherKeyDraft.takeIf { it.isNotBlank() },
                                        clearKey = false,
                                    )
                                    qweatherKeyDraft = ""
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("保存并刷新", fontSize = 13.sp)
                            }
                            if (hasKey) {
                                OutlineButton(
                                    onClick = {
                                        model.saveCalendarWeatherConfig(
                                            provider = WeatherProvider.OPEN_METEO,
                                            qweatherHost = qweatherHost,
                                            rawQweatherKey = null,
                                            clearKey = true,
                                        )
                                        providerCode = WeatherProvider.OPEN_METEO.code
                                        qweatherKeyDraft = ""
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                                ) {
                                    Text("清除 Key", fontSize = 12.sp, color = hc.error)
                                }
                            }
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    LinkButton(onClick = onDismiss) { Text("完成") }
                }
            }
        }
    }

    showLocationModal?.let { (spec, preciseReq) ->
        PermissionModalDialog(
            spec = spec,
            onConfirm = {
                showLocationModal = null
                pendingPreciseRequest = preciseReq
                val perms = if (preciseReq) {
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                } else {
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
                locationLauncher.launch(perms)
            },
            onDismiss = { showLocationModal = null },
        )
    }

    openAppSettingsPrecise?.let { preciseReq ->
        PermissionModalDialog(
            spec = AppPermissionModals.weatherLocation(forSettings = true, precise = preciseReq),
            onConfirm = {
                openAppSettingsPrecise = null
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                        },
                    )
                }
            },
            onDismiss = { openAppSettingsPrecise = null },
        )
    }
}
