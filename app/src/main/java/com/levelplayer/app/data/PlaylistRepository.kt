package com.levelplayer.app.data

import android.content.Context
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import java.security.MessageDigest
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Network access for Xtream-compatible services and user-provided M3U playlists. */
class PlaylistRepository(context: Context) {
    private companion object {
        const val XMLTV_CACHE_MILLIS = 6 * 60 * 60 * 1000L
        const val XMLTV_MAX_BYTES = 256L * 1024L * 1024L
        const val MAX_HTTP_RESPONSE_BYTES = 128L * 1024L * 1024L
        const val MAX_CATALOG_ITEMS = 30_000
    }

    private class SizeLimitedInputStream(
        input: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(input) {
        private var bytesRead = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) recordBytes(1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val remaining = maxBytes - bytesRead
            val allowedReadSize = minOf(length.toLong(), remaining + 1L).toInt()
            val count = super.read(buffer, offset, allowedReadSize)
            if (count > 0) recordBytes(count.toLong())
            return count
        }

        private fun recordBytes(count: Long) {
            bytesRead += count
            if (bytesRead > maxBytes) throw IOException("تجاوزت الاستجابة الحد الأقصى البالغ 128 MB")
        }
    }

    private data class CachedEpg(
        val loadedAt: Long,
        val programs: List<EpgProgram>
    )

    private val appContext = context.applicationContext
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    private val catalogClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()
    private val xmltvCache = ConcurrentHashMap<String, CachedEpg>()

    fun detectKind(url: String): LoginKind {
        val normalized = url.lowercase()
        return if (
            normalized.contains(".m3u") ||
            normalized.contains("get.php") ||
            normalized.contains("output=m3u") ||
            normalized.contains("type=m3u")
        ) {
            LoginKind.M3U
        } else {
            LoginKind.XTREAM
        }
    }

    fun login(url: String, username: String, password: String): PlaylistSession {
        return when (detectKind(url)) {
            LoginKind.XTREAM -> loginXtream(parseHttpUrl(url), username, password)
            LoginKind.M3U -> loginM3u(url, username, password)
        }
    }

    suspend fun loadLibrary(session: PlaylistSession): LibraryData {
        if (session.kind == LoginKind.M3U) {
            val items = session.m3uItems
            val categories = items
                .map { MediaCategory(it.categoryId ?: it.group, it.group, it.kind) }
                .distinctBy { "${it.kind}:${it.id}" }
            return LibraryData(
                categories = categories,
                live = items.filter { it.kind == MediaKind.LIVE },
                movies = items.filter { it.kind == MediaKind.MOVIE },
                series = items.filter { it.kind == MediaKind.SERIES }
            )
        }

        val liveCategories = withContext(Dispatchers.IO) {
            try {
                categories(session, "get_live_categories", MediaKind.LIVE)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                emptyList()
            }
        }
        val liveItems = withContext(Dispatchers.IO) {
            liveStreams(session, liveCategories, jsonArray(session, "get_live_streams"))
        }
        return LibraryData(liveCategories, liveItems, emptyList(), emptyList())
    }

    suspend fun loadMovies(session: PlaylistSession): CatalogSection {
        require(session.kind == LoginKind.XTREAM) { "مصدر الأفلام غير متاح لهذا النوع من القوائم" }
        val categories = withContext(Dispatchers.IO) {
            categories(session, "get_vod_categories", MediaKind.MOVIE)
        }
        val items = withContext(Dispatchers.IO) {
            movieStreams(session, categories, jsonArray(session, "get_vod_streams"))
        }
        return CatalogSection(categories, items)
    }

    suspend fun loadSeries(session: PlaylistSession): CatalogSection {
        require(session.kind == LoginKind.XTREAM) { "مصدر المسلسلات غير متاح لهذا النوع من القوائم" }
        val categories = withContext(Dispatchers.IO) {
            categories(session, "get_series_categories", MediaKind.SERIES)
        }
        val items = withContext(Dispatchers.IO) {
            series(session, categories, jsonArray(session, "get_series"))
        }
        return CatalogSection(categories, items)
    }

    fun loadEpisodes(session: PlaylistSession, seriesId: String): List<MediaItem> {
        require(session.kind == LoginKind.XTREAM) { "قوائم M3U لا توفر مواسم وحلقات موحدة" }
        val info = apiJson(session, "get_series_info", "series_id" to seriesId)
        val episodes = info.optJSONObject("episodes") ?: return emptyList()
        val result = mutableListOf<MediaItem>()
        val seasons = episodes.keys().asSequence().toList()
            .sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
        seasons.forEach { season ->
            val seasonEpisodes = episodes.optJSONArray(season) ?: return@forEach
            for (index in 0 until seasonEpisodes.length()) {
                val episode = seasonEpisodes.optJSONObject(index) ?: continue
                val id = episode.optString("id")
                if (id.isBlank()) continue
                val extension = safeExtension(episode.optString("container_extension", "mp4"))
                val number = episode.optString("episode_num").takeIf(String::isNotBlank)
                val title = episode.optString("title").ifBlank {
                    if (number == null) "الحلقة $id" else "الحلقة $number"
                }
                result += MediaItem(
                    id = id,
                    title = title,
                    streamUrl = streamUrl(session, "series", id, extension),
                    logoUrl = episode.optString("movie_image").takeIf(String::isNotBlank),
                    group = "الموسم $season",
                    kind = MediaKind.EPISODE,
                    description = episode.optString("plot").takeIf(String::isNotBlank),
                    parentId = seriesId
                )
            }
        }
        return result
    }

    fun loadEpg(session: PlaylistSession, channelId: String): List<EpgProgram> {
        if (session.kind == LoginKind.M3U) {
            val epgUrl = session.epgUrl ?: error("قائمة M3U لا تحتوي على رابط دليل برامج")
            return xmltvPrograms(epgUrl, channelId)
        }
        val response = get(apiUrl(session, "get_short_epg", "stream_id" to channelId, "limit" to "8"))
        val listings = parseEpgArray(response)
        return (0 until listings.length()).mapNotNull { index ->
            val item = listings.optJSONObject(index) ?: return@mapNotNull null
            val title = decodeEpgText(item.optString("title")).ifBlank { "برنامج" }
            EpgProgram(
                title = title,
                start = epgTime(item.optString("start_timestamp"), item.optString("start")),
                end = epgTime(item.optString("stop_timestamp"), item.optString("end")),
                description = decodeEpgText(item.optString("description"))
            )
        }
    }

    private fun parseEpgArray(response: String): JSONArray =
        try {
            JSONArray(response)
        } catch (_: org.json.JSONException) {
            try {
                JSONObject(response).optJSONArray("epg_listings") ?: JSONArray()
            } catch (_: org.json.JSONException) {
                throw IllegalStateException("استجابة دليل البرامج غير صالحة")
            }
        }

    private fun xmltvPrograms(epgUrl: String, channelId: String): List<EpgProgram> {
        require(channelId.isNotBlank()) { "القناة لا تحتوي على tvg-id لدليل البرامج" }
        val key = "${stableId(epgUrl)}:$channelId"
        val now = System.currentTimeMillis()
        xmltvCache[key]?.takeIf { now - it.loadedAt < XMLTV_CACHE_MILLIS }?.let { return it.programs }
        return synchronized(xmltvCache) {
            val cached = xmltvCache[key]
            if (cached != null && System.currentTimeMillis() - cached.loadedAt < XMLTV_CACHE_MILLIS) {
                cached.programs
            } else {
                parseXmltv(cachedXmltvFile(epgUrl), channelId).also {
                    xmltvCache[key] = CachedEpg(System.currentTimeMillis(), it)
                }
            }
        }
    }

    private fun cachedXmltvFile(epgUrl: String): File {
        val url = parseHttpUrl(epgUrl)
        val file = File(appContext.cacheDir, "xmltv-${stableId(url.toString())}.xml")
        val cacheIsFresh = file.isFile && System.currentTimeMillis() - file.lastModified() < XMLTV_CACHE_MILLIS
        if (cacheIsFresh) return file

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "LEVEL-PLAYER/1.0")
            .header("Accept-Encoding", "identity")
            .build()
        val temporaryFile = File(file.parentFile, "${file.name}.part")
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("فشل تحميل دليل البرامج: HTTP ${response.code}")
                val body = response.body ?: error("مصدر دليل البرامج أعاد استجابة فارغة")
                body.byteStream().use { input ->
                    val isGzip = response.header("Content-Encoding").equals("gzip", ignoreCase = true) ||
                        url.encodedPath.endsWith(".gz", ignoreCase = true)
                    val xmlInput = if (isGzip) GZIPInputStream(input) else input
                    xmlInput.use { decodedInput ->
                        FileOutputStream(temporaryFile).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var totalBytes = 0L
                            while (true) {
                                val count = decodedInput.read(buffer)
                                if (count < 0) break
                                totalBytes += count
                                if (totalBytes > XMLTV_MAX_BYTES) {
                                    throw IOException("ملف دليل البرامج أكبر من الحجم المسموح")
                                }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
            }
            if (file.exists() && !file.delete()) error("تعذر تحديث ملف دليل البرامج")
            if (!temporaryFile.renameTo(file)) error("تعذر حفظ دليل البرامج")
            return file
        } catch (error: IOException) {
            throw IOException("تعذر تحميل مصدر دليل البرامج.", error)
        } finally {
            if (temporaryFile.exists()) temporaryFile.delete()
        }
    }

    private fun parseXmltv(file: File, channelId: String): List<EpgProgram> {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        val timedPrograms = mutableListOf<Triple<Long, Long, EpgProgram>>()
        file.inputStream().use { input ->
            parser.setInput(input, null)
            var currentChannel: String? = null
            var startTime: Long? = null
            var endTime: Long? = null
            var title = StringBuilder()
            var description = StringBuilder()
            var currentField: String? = null

            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "programme" -> {
                            currentChannel = parser.getAttributeValue(null, "channel")
                            startTime = parseXmltvTimestamp(parser.getAttributeValue(null, "start"))
                            endTime = parseXmltvTimestamp(parser.getAttributeValue(null, "stop"))
                            title = StringBuilder()
                            description = StringBuilder()
                        }
                        "title" -> if (currentChannel == channelId && title.isEmpty()) currentField = "title"
                        "desc" -> if (currentChannel == channelId) currentField = "desc"
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> when (currentField) {
                        "title" -> title.append(parser.text)
                        "desc" -> description.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "title", "desc" -> currentField = null
                        "programme" -> {
                            val start = startTime
                            val end = endTime
                            if (
                                currentChannel == channelId &&
                                start != null &&
                                end != null &&
                                end >= System.currentTimeMillis() &&
                                title.isNotBlank()
                            ) {
                                timedPrograms += Triple(
                                    start,
                                    end,
                                    EpgProgram(
                                        title = title.toString().trim(),
                                        start = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(start)),
                                        end = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(end)),
                                        description = description.toString().trim()
                                    )
                                )
                            }
                            currentChannel = null
                            currentField = null
                        }
                    }
                }
                parser.next()
            }
        }
        return timedPrograms.sortedBy { it.first }.take(8).map { it.third }
    }

    private fun parseXmltvTimestamp(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val formats = listOf("yyyyMMddHHmmss Z", "yyyyMMddHHmmss")
        return formats.firstNotNullOfOrNull { pattern ->
            runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    if (pattern == "yyyyMMddHHmmss") timeZone = java.util.TimeZone.getTimeZone("UTC")
                }.parse(value.trim())?.time
            }.getOrNull()
        }
    }

    private fun loginXtream(url: HttpUrl, username: String, password: String): PlaylistSession {
        require(username.isNotBlank() && password.isNotBlank()) { "أدخل اسم المستخدم وكلمة المرور" }
        val base = serverBase(url)
        val session = PlaylistSession(LoginKind.XTREAM, base, username, password, username)
        val response = apiJson(session)
        val userInfo = response.optJSONObject("user_info") ?: error("استجابة Xtream غير صالحة")
        if (userInfo.optInt("auth", 0) != 1) error("السيرفر لم يقبل بيانات الدخول")
        val status = userInfo.optString("status")
        if (status.equals("Disabled", ignoreCase = true) || status.equals("Expired", ignoreCase = true)) {
            error("هذا الحساب موقوف أو منتهي الصلاحية")
        }
        return session.copy(displayName = userInfo.optString("username", username))
    }

    private fun loginM3u(url: String, username: String, password: String): PlaylistSession {
        var playlist = url.trim()
        if (playlist.contains("{username}", true) || playlist.contains("{password}", true)) {
            playlist = playlist.replace("{username}", encodeQueryValue(username), true)
                .replace("{password}", encodeQueryValue(password), true)
        }
        val parsedUrl = parseHttpUrl(playlist)
        if (parsedUrl.encodedPath.contains("get.php", true)) {
            val builder = parsedUrl.newBuilder()
            if (parsedUrl.queryParameter("username").isNullOrBlank() && username.isNotBlank()) {
                builder.addQueryParameter("username", username)
            }
            if (parsedUrl.queryParameter("password").isNullOrBlank() && password.isNotBlank()) {
                builder.addQueryParameter("password", password)
            }
            playlist = builder.build().toString()
        }

        val text = get(playlist)
        if (!text.trimStart().startsWith("#EXTM3U", ignoreCase = true)) {
            error("الرابط لا يعيد قائمة M3U صالحة")
        }
        val playlistData = parseM3u(text)
        if (playlistData.items.isEmpty()) error("لم يتم العثور على عناصر داخل قائمة M3U")
        return PlaylistSession(
            kind = LoginKind.M3U,
            baseUrl = playlist,
            username = username,
            password = password,
            displayName = "قائمة M3U",
            m3uItems = playlistData.items,
            epgUrl = playlistData.epgUrl
        )
    }

    private fun categories(
        session: PlaylistSession,
        action: String,
        mediaKind: MediaKind
    ): List<MediaCategory> = categories(jsonArray(session, action), mediaKind)

    private fun categories(
        items: List<JSONObject>,
        mediaKind: MediaKind
    ): List<MediaCategory> =
        items.mapNotNull { item ->
            val id = item.optString("category_id")
            val name = item.optString("category_name")
            if (id.isBlank() || name.isBlank()) null else MediaCategory(id, name, mediaKind)
        }

    private fun liveStreams(
        session: PlaylistSession,
        categories: List<MediaCategory>,
        items: List<JSONObject> = jsonArray(session, "get_live_streams")
    ): List<MediaItem> {
        val names = categories.associate { it.id to it.name }
        return items.mapNotNull { item ->
            val id = item.optString("stream_id")
            if (id.isBlank()) return@mapNotNull null
            val categoryId = item.optString("category_id", "0")
            MediaItem(
                id = id,
                title = item.optString("name").ifBlank { "قناة $id" },
                streamUrl = streamUrl(session, "live", id, "m3u8"),
                logoUrl = item.optString("stream_icon").takeIf(String::isNotBlank),
                group = names[categoryId] ?: "غير مصنف",
                categoryId = categoryId,
                kind = MediaKind.LIVE
            )
        }
    }

    private fun movieStreams(
        session: PlaylistSession,
        categories: List<MediaCategory>,
        items: List<JSONObject> = jsonArray(session, "get_vod_streams")
    ): List<MediaItem> {
        val names = categories.associate { it.id to it.name }
        return items.mapNotNull { item ->
            val id = item.optString("stream_id")
            if (id.isBlank()) return@mapNotNull null
            val categoryId = item.optString("category_id", "0")
            val info = item.optJSONObject("stream_info")
            val extension = safeExtension(item.optString("container_extension", "mp4"))
            MediaItem(
                id = id,
                title = item.optString("name").ifBlank { "فيلم $id" },
                streamUrl = streamUrl(session, "movie", id, extension),
                logoUrl = item.optString("stream_icon").takeIf(String::isNotBlank),
                group = names[categoryId] ?: "غير مصنف",
                categoryId = categoryId,
                kind = MediaKind.MOVIE,
                description = info?.optString("plot")?.takeIf(String::isNotBlank),
                rating = info?.optString("rating")?.takeIf(String::isNotBlank),
                year = info?.optString("releasedate")?.takeIf(String::isNotBlank)
                    ?: info?.optString("year")?.takeIf(String::isNotBlank)
            )
        }
    }

    private fun series(
        session: PlaylistSession,
        categories: List<MediaCategory>,
        items: List<JSONObject> = jsonArray(session, "get_series")
    ): List<MediaItem> {
        val names = categories.associate { it.id to it.name }
        return items.mapNotNull { item ->
            val id = item.optString("series_id")
            if (id.isBlank()) return@mapNotNull null
            val categoryId = item.optString("category_id", "0")
            MediaItem(
                id = id,
                title = item.optString("name").ifBlank { "مسلسل $id" },
                streamUrl = "",
                logoUrl = item.optString("cover").takeIf(String::isNotBlank),
                group = names[categoryId] ?: "غير مصنف",
                categoryId = categoryId,
                kind = MediaKind.SERIES,
                description = item.optString("plot").takeIf(String::isNotBlank),
                rating = item.optString("rating").takeIf(String::isNotBlank),
                year = item.optString("releaseDate").takeIf(String::isNotBlank)
            )
        }
    }

    private fun apiJson(
        session: PlaylistSession,
        action: String? = null,
        vararg parameters: Pair<String, String>
    ): JSONObject {
        val url = apiUrl(session, action, *parameters)
        return try {
            JSONObject(get(url))
        } catch (_: org.json.JSONException) {
            throw IllegalStateException("استجابة Xtream غير صالحة")
        }
    }

    private fun jsonArray(session: PlaylistSession, action: String): List<JSONObject> {
        val url = apiUrl(session, action)
        val request = try {
            Request.Builder().url(url).header("User-Agent", "LEVEL-PLAYER/1.0").build()
        } catch (_: IllegalArgumentException) {
            throw IOException("رابط السيرفر غير صالح")
        }
        return try {
            catalogClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("فشل تحميل $action: HTTP ${response.code}")
                val body = response.body ?: error("السيرفر أعاد استجابة فارغة عند تحميل $action")
                if (body.contentLength() > MAX_HTTP_RESPONSE_BYTES) {
                    throw IOException("استجابة $action أكبر من الحد المسموح (128 MB)")
                }
                val input = SizeLimitedInputStream(body.byteStream(), MAX_HTTP_RESPONSE_BYTES)
                JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw IOException("استجابة Xtream غير صالحة عند تحميل $action")
                    }
                    reader.beginArray()
                    val items = ArrayList<JSONObject>(minOf(MAX_CATALOG_ITEMS, 512))
                    while (reader.hasNext()) {
                        if (items.size < MAX_CATALOG_ITEMS && reader.peek() == JsonToken.BEGIN_OBJECT) {
                            items += readJsonObject(reader)
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endArray()
                    items
                }
            }
        } catch (error: IOException) {
            throw IOException("تعذر تحميل $action: ${error.message ?: "تحقق من اتصال السيرفر"}", error)
        } catch (error: org.json.JSONException) {
            throw IOException("استجابة $action غير صالحة: ${error.message ?: "JSON غير صالح"}", error)
        }
    }

    private fun readJsonObject(reader: JsonReader): JSONObject {
        val result = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            result.put(name, readJsonValue(reader))
        }
        reader.endObject()
        return result
    }

    private fun readJsonArray(reader: JsonReader): JSONArray {
        val result = JSONArray()
        reader.beginArray()
        while (reader.hasNext()) result.put(readJsonValue(reader))
        reader.endArray()
        return result
    }

    private fun readJsonValue(reader: JsonReader): Any? = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> readJsonObject(reader)
        JsonToken.BEGIN_ARRAY -> readJsonArray(reader)
        JsonToken.STRING -> reader.nextString()
        JsonToken.NUMBER -> reader.nextString().let { number ->
            number.toLongOrNull() ?: number.toDoubleOrNull() ?: number
        }
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NULL -> {
            reader.nextNull()
            JSONObject.NULL
        }
        else -> throw IOException("قيمة JSON غير متوقعة")
    }

    private fun apiUrl(
        session: PlaylistSession,
        action: String?,
        vararg parameters: Pair<String, String>
    ): String {
        val builder = parseHttpUrl(session.baseUrl)
            .newBuilder()
            .addPathSegment("player_api.php")
            .addQueryParameter("username", session.username)
            .addQueryParameter("password", session.password)
        if (action != null) builder.addQueryParameter("action", action)
        parameters.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        return builder.build().toString()
    }

    private fun streamUrl(session: PlaylistSession, type: String, id: String, extension: String): String {
        val username = encodePathSegment(session.username)
        val password = encodePathSegment(session.password)
        val streamId = encodePathSegment(id)
        val base = session.baseUrl.trimEnd('/')
        return "$base/$type/$username/$password/$streamId.$extension"
    }

    private fun serverBase(url: HttpUrl): String {
        val path = url.encodedPath
            .removeSuffix("/")
            .removeSuffix("/player_api.php")
            .removeSuffix("/")
        return url.newBuilder()
            .encodedPath(if (path.isEmpty()) "/" else "$path/")
            .query(null)
            .fragment(null)
            .username("")
            .password("")
            .build()
            .toString()
            .trimEnd('/')
    }

    private fun parseHttpUrl(value: String): HttpUrl {
        val url = value.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("أدخل رابطاً صحيحاً يبدأ بـ http:// أو https://")
        if (url.scheme != "http" && url.scheme != "https") {
            throw IllegalArgumentException("الرابط يجب أن يبدأ بـ http:// أو https://")
        }
        return url
    }

    private fun get(url: String): String {
        val request = try {
            Request.Builder().url(url).header("User-Agent", "LEVEL-PLAYER/1.0").build()
        } catch (_: IllegalArgumentException) {
            throw IOException("رابط السيرفر غير صالح")
        }
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("فشل الاتصال: HTTP ${response.code}")
                val body = response.body ?: error("السيرفر أعاد استجابة فارغة")
                if (body.contentLength() > MAX_HTTP_RESPONSE_BYTES) {
                    throw IOException("استجابة السيرفر كبيرة جداً للقائمة")
                }
                body.byteStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_HTTP_RESPONSE_BYTES) {
                            throw IOException("استجابة السيرفر تجاوزت الحد المسموح")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
            }
        } catch (error: IOException) {
            throw IOException(
                "تعذر الاتصال بالسيرفر (${error.message ?: "انتهت مهلة الاتصال"}). تحقق من الرابط أو جرّب HTTPS.",
                error
            )
        }
    }

    private fun encodePathSegment(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun encodeQueryValue(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun safeExtension(value: String): String =
        value.lowercase().filter(Char::isLetterOrDigit).ifBlank { "mp4" }

    private fun epgTime(timestamp: String, fallback: String): String {
        val seconds = timestamp.toLongOrNull() ?: return fallback
        if (seconds <= 0L) return fallback
        val milliseconds = if (seconds > 10_000_000_000L) seconds else seconds * 1000L
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(milliseconds))
    }

    private fun decodeEpgText(value: String): String {
        val decoded = runCatching {
            String(Base64.decode(value, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return value
        val hasInvalidText = decoded.any { it == '\uFFFD' || it.isISOControl() }
        return if (!hasInvalidText && decoded.any(Char::isLetter)) decoded else value
    }

    private data class ParsedM3u(
        val items: List<MediaItem>,
        val epgUrl: String?
    )

    private fun parseM3u(content: String): ParsedM3u {
        val result = mutableListOf<MediaItem>()
        var title = ""
        var logo: String? = null
        var group = "غير مصنف"
        var tvgId: String? = null
        var epgUrl: String? = null
        content.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("#EXTM3U", true)) {
                epgUrl = attribute(line, "url-tvg") ?: attribute(line, "x-tvg-url")
            } else if (line.startsWith("#EXTINF", true)) {
                title = line.substringAfter(',', "قناة بدون اسم").trim()
                logo = attribute(line, "tvg-logo")
                group = attribute(line, "group-title") ?: "غير مصنف"
                tvgId = attribute(line, "tvg-id")
            } else if (
                result.size < MAX_CATALOG_ITEMS &&
                line.isNotEmpty() &&
                !line.startsWith("#") &&
                title.isNotEmpty()
            ) {
                val kind = inferM3uKind(group, line)
                val category = group.ifBlank { "غير مصنف" }
                result += MediaItem(
                    id = stableId(line),
                    title = title,
                    streamUrl = line,
                    logoUrl = logo,
                    group = category,
                    categoryId = category,
                    kind = kind,
                    parentId = tvgId
                )
                title = ""
                logo = null
                group = "غير مصنف"
                tvgId = null
            }
        }
        return ParsedM3u(result, epgUrl)
    }

    private fun attribute(line: String, name: String): String? =
        Regex("${Regex.escape(name)}=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
            .find(line)
            ?.groupValues
            ?.getOrNull(1)

    private fun inferM3uKind(group: String, streamUrl: String): MediaKind {
        val label = group.lowercase()
        return when {
            listOf("series", "show", "مسلسل").any { label.contains(it) } -> MediaKind.SERIES
            listOf("movie", "movies", "film", "vod", "أفلام").any { label.contains(it) } -> MediaKind.MOVIE
            streamUrl.substringBefore('?').substringAfterLast('.', "").lowercase() in
                setOf("mp4", "mkv", "avi", "mov", "webm") -> MediaKind.MOVIE
            else -> MediaKind.LIVE
        }
    }

    private fun stableId(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
