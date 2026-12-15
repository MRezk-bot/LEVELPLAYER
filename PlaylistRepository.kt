package com.levelplayer.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Network layer for user-authorized Xtream-compatible and M3U sources. */
class PlaylistRepository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun detectKind(url: String): LoginKind {
        val normalized = url.lowercase()
        return if (normalized.contains(".m3u") || normalized.contains("get.php") || normalized.contains("output=m3u")) {
            LoginKind.M3U
        } else LoginKind.XTREAM
    }

    fun login(url: String, username: String, password: String): LoginResult {
        require(url.startsWith("https://", true) || url.startsWith("http://", true)) { "اكتب رابطاً صحيحاً يبدأ بـ http أو https" }
        return when (detectKind(url)) {
            LoginKind.XTREAM -> loginXtream(url, username, password)
            LoginKind.M3U -> loginM3u(url, username, password)
        }
    }

    private fun loginXtream(baseUrl: String, username: String, password: String): LoginResult {
        val base = baseUrl.trimEnd('/')
        val endpoint = "$base/player_api.php?username=${enc(username)}&password=${enc(password)}"
        val body = get(endpoint)
        val json = JSONObject(body)
        val auth = json.optJSONObject("user_info")?.optInt("auth", 0) ?: 0
        if (auth != 1) error("السيرفر لم يقبل بيانات الدخول")
        val name = json.optJSONObject("user_info")?.optString("username", username) ?: username
        return LoginResult(LoginKind.XTREAM, name)
    }

    private fun loginM3u(url: String, username: String, password: String): LoginResult {
        var playlistUrl = url.trim()
        if (playlistUrl.contains("{username}") || playlistUrl.contains("{password}")) {
            playlistUrl = playlistUrl.replace("{username}", enc(username)).replace("{password}", enc(password))
        }
        val text = get(playlistUrl)
        if (!text.trimStart().startsWith("#EXTM3U", ignoreCase = true)) error("الرابط لا يعيد قائمة M3U صالحة")
        val items = parseM3u(text)
        if (items.isEmpty()) error("لم يتم العثور على عناصر داخل قائمة M3U")
        return LoginResult(LoginKind.M3U, "قائمة M3U", items)
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "LEVEL-PLAYER/1.0").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("فشل الاتصال: HTTP ${response.code}")
            return response.body?.string() ?: error("السيرفر أعاد استجابة فارغة")
        }
    }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun parseM3u(content: String): List<MediaItem> {
        val result = mutableListOf<MediaItem>()
        var title = ""
        var logo: String? = null
        var group = "غير مصنف"
        content.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                title = line.substringAfterLast(',', "قناة بدون اسم").trim()
                logo = Regex("tvg-logo=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
                group = Regex("group-title=\"([^\"]*)\"").find(line)?.groupValues?.get(1) ?: "غير مصنف"
            } else if (line.isNotEmpty() && !line.startsWith("#") && title.isNotEmpty()) {
                result += MediaItem(title, line, logo, group)
                title = ""
                logo = null
                group = "غير مصنف"
            }
        }
        return result
    }
}
