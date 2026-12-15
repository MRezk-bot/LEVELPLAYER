package com.levelplayer.app.data

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import java.security.MessageDigest

class WatchStore(context: Context) {
    private val preferences = context.getSharedPreferences("level_player_state", Context.MODE_PRIVATE)
    private var accountKey = "guest"

    fun useAccount(session: PlaylistSession) {
        val host = session.baseUrl.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }
            ?: session.baseUrl.substringBefore('?')
        val source = if (session.kind == LoginKind.M3U) session.baseUrl else host
        accountKey = digest("$source|${session.username}|${session.kind.name}")
    }

    fun favorites(): Set<String> = preferences.getStringSet(key("favorites"), emptySet()).orEmpty()

    fun toggleFavorite(itemKey: String): Set<String> {
        val updated = favorites().toMutableSet()
        if (!updated.add(itemKey)) updated.remove(itemKey)
        preferences.edit().putStringSet(key("favorites"), updated).apply()
        return updated
    }

    fun history(): List<String> {
        val raw = preferences.getString(key("history"), null) ?: return emptyList()
        return runCatching { JSONArray(raw) }
            .getOrNull()
            ?.let { array -> (0 until array.length()).map { array.optString(it) }.filter(String::isNotBlank) }
            .orEmpty()
    }

    fun markWatched(itemKey: String) {
        val updated = (listOf(itemKey) + history().filterNot { it == itemKey }).take(100)
        val json = JSONArray().apply { updated.forEach { put(it) } }
        preferences.edit().putString(key("history"), json.toString()).apply()
    }

    fun position(itemKey: String): Long = preferences.getLong(key("position:$itemKey"), 0L)

    fun savePosition(itemKey: String, positionMs: Long) {
        if (positionMs >= 0L) {
            preferences.edit().putLong(key("position:$itemKey"), positionMs).apply()
        }
    }

    fun isEnglish(): Boolean = preferences.getBoolean("language_english", false)

    fun setEnglish(enabled: Boolean) {
        preferences.edit().putBoolean("language_english", enabled).apply()
    }

    private fun key(value: String) = "$accountKey:$value"

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
