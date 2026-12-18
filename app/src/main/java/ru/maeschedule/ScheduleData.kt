package ru.maeschedule

import android.app.Application
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")
internal val RUSSIAN: Locale = Locale.forLanguageTag("ru-RU")
internal val displayTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal val institutes = listOf(3, 8)
private val groupPattern = Regex("М[38][О0В]-[0-9]{3}[А-ЯЁA-Z]{1,8}-[0-9]{2}", RegexOption.IGNORE_CASE)

internal fun groupInstitute(group: String): Int? =
    group.takeIf(groupPattern::matches)?.get(1)?.digitToInt()

internal fun groupMatches(group: String, query: String): Boolean {
    if (group.contains(query.trim(), ignoreCase = true)) return true
    fun normalized(input: String): String = input.trim().uppercase(Locale.ROOT)
        .replace('M', 'М').replace('O', 'О').replace('B', 'В')
        .replace('–', '-').replace('‑', '-')
        .replace(Regex("^М([38])0"), "М\$1О")
    return normalized(group).contains(normalized(query))
}

internal data class Lesson(
    val date: LocalDate,
    val start: LocalTime,
    val end: LocalTime?,
    val name: String,
    val types: List<String>,
    val rooms: List<String>,
    val lecturers: List<String>,
)

internal data class Snapshot<T>(val data: T, val updatedAt: Instant, val cached: Boolean)

internal data class Settings(val server: String = "", val group: String? = null, val minutes: Int = 0)

internal class ScheduleApplication : Application() {
    val repository by lazy { ScheduleRepository(this) }
    val reminders by lazy { Reminders(this, repository) }
}

internal fun validateServerAddress(text: String): String? = runCatching {
    val input = text.trim()
    val uri = URI(if ("://" in input) input else "http://$input")
    val scheme = uri.scheme.lowercase(Locale.ROOT)
    val host = requireNotNull(uri.host)
    require(uri.rawUserInfo == null && uri.query == null && uri.fragment == null)
    require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
    require(uri.port == -1 || uri.port in 1..65535)
    require(scheme == "https" || scheme == "http" && isPrivateIpv4(host))
    URI(scheme, null, host, uri.port, null, null, null).toASCIIString()
}.getOrNull()

private fun isPrivateIpv4(host: String): Boolean {
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4 || parts.any { it !in 0..255 }) return false
    return parts[0] == 10 || parts[0] == 127 ||
        parts[0] == 192 && parts[1] == 168 || parts[0] == 172 && parts[1] in 16..31
}

internal class ScheduleRepository(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val cacheDirectory = File(context.filesDir, "schedule")

    fun settings(): Settings = Settings(
        prefs.getString("server", "").orEmpty(),
        prefs.getString("group", null)?.takeIf { groupInstitute(it) != null },
        prefs.getInt("minutes", 0),
    )

    fun save(settings: Settings) {
        prefs.edit().putString("server", settings.server).putString("group", settings.group)
            .putInt("minutes", settings.minutes).apply()
    }

    fun cachedGroups(server: String, institute: Int): Snapshot<List<String>>? =
        read(server, "groups-$institute") { catalog(it, institute) }
            ?: if (institute == 8) read(server, "groups") { catalog(it, institute) } else null

    fun cachedSchedule(server: String, group: String): Snapshot<List<Lesson>>? =
        read(server, group, ::lessons)

    fun groups(server: String, institute: Int): Snapshot<List<String>> =
        refresh(server, "groups-$institute", "/groups?institute=$institute") { catalog(it, institute) }

    fun schedule(server: String, group: String): Snapshot<List<Lesson>> =
        refresh(server, group, "/schedule?group=${URLEncoder.encode(group, "UTF-8")}", ::lessons)

    private fun <T> refresh(server: String, key: String, endpoint: String, parse: (JSONArray) -> T): Snapshot<T> {
        val raw: JSONObject
        val snapshot = try {
            raw = JSONObject(request(server, endpoint))
            decode(raw, parse)
        } catch (exception: Exception) {
            return read(server, key, parse)?.copy(cached = true) ?: throw exception
        }
        write(server, key, raw)
        return snapshot
    }

    private fun request(server: String, endpoint: String): String {
        val validated = validateServerAddress(server) ?: throw IOException("Укажите адрес сервера")
        val connection = URI(validated + endpoint).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 4_000
            connection.readTimeout = 24_000
            connection.instanceFollowRedirects = false
            return when (connection.responseCode) {
                200 -> connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                404 -> throw IOException("Эта группа больше не найдена на сайте МАИ")
                503 -> throw IOException("Сайт МАИ временно недоступен")
                else -> throw IOException("Сервер вернул ошибку HTTP ${connection.responseCode}")
            }
        } finally {
            connection.disconnect()
        }
    }

    @Synchronized
    private fun <T> read(server: String, key: String, parse: (JSONArray) -> T): Snapshot<T>? =
        runCatching { decode(JSONObject(cacheFile(server, key).readFully().toString(Charsets.UTF_8)), parse) }
            .getOrNull()

    @Synchronized
    private fun write(server: String, key: String, raw: JSONObject) {
        val file = cacheFile(server, key)
        try {
            val output = file.startWrite()
            try {
                output.write(raw.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (exception: IOException) {
                file.failWrite(output)
                throw exception
            }
        } catch (exception: IOException) {
            Log.w("MaeSchedule", "Не удалось сохранить копию расписания", exception)
        }
    }

    private fun cacheFile(server: String, key: String): AtomicFile {
        val namespace = java.util.UUID.nameUUIDFromBytes(server.toByteArray(Charsets.UTF_8))
        return AtomicFile(File(cacheDirectory, "$namespace/$key.json"))
    }

    private fun <T> decode(raw: JSONObject, parse: (JSONArray) -> T): Snapshot<T> =
        Snapshot(parse(raw.getJSONArray("data")), Instant.parse(raw.getString("updatedAt")), raw.optBoolean("cached"))

    private fun catalog(values: JSONArray, institute: Int): List<String> =
        List(values.length(), values::getString)
            .filter { groupInstitute(it) == institute }
            .distinct()
            .ifEmpty { throw IOException("Сервер не вернул группы института №$institute. Проверьте версию сервера.") }

    private fun lessons(values: JSONArray): List<Lesson> = List(values.length()) { index ->
        val data = values.getJSONObject(index)
        Lesson(
            LocalDate.parse(data.getString("date")),
            LocalTime.parse(data.getString("start")),
            if (data.isNull("end")) null else LocalTime.parse(data.getString("end")),
            data.getString("name"),
            data.getJSONArray("types").strings(),
            data.getJSONArray("rooms").strings(),
            data.getJSONArray("lecturers").strings(),
        )
    }

    private fun JSONArray.strings(): List<String> = List(length(), ::getString)
}
