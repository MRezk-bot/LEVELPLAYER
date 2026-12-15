package com.levelplayer.app.data

data class MediaItem(
    val title: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val group: String = "غير مصنف",
    val kind: MediaKind = MediaKind.LIVE
)

enum class MediaKind { LIVE, MOVIE, SERIES }

enum class LoginKind { XTREAM, M3U }

data class LoginResult(
    val kind: LoginKind,
    val displayName: String,
    val items: List<MediaItem> = emptyList()
)
