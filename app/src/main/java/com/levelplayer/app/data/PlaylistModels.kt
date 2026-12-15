package com.levelplayer.app.data

enum class MediaKind { LIVE, MOVIE, SERIES, EPISODE }

enum class LoginKind { XTREAM, M3U }

data class MediaCategory(
    val id: String,
    val name: String,
    val kind: MediaKind
)

data class MediaItem(
    val id: String,
    val title: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val group: String = "غير مصنف",
    val categoryId: String? = null,
    val kind: MediaKind = MediaKind.LIVE,
    val description: String? = null,
    val rating: String? = null,
    val year: String? = null,
    val parentId: String? = null
) {
    val key: String get() = "${kind.name}:$id"
}

data class PlaylistSession(
    val kind: LoginKind,
    val baseUrl: String,
    val username: String,
    val password: String,
    val displayName: String,
    val m3uItems: List<MediaItem> = emptyList(),
    val epgUrl: String? = null
)

data class LibraryData(
    val categories: List<MediaCategory>,
    val live: List<MediaItem>,
    val movies: List<MediaItem>,
    val series: List<MediaItem>
) {
    val allItems: List<MediaItem> get() = live + movies + series
}

data class CatalogSection(
    val categories: List<MediaCategory>,
    val items: List<MediaItem>
)

data class EpgProgram(
    val title: String,
    val start: String,
    val end: String,
    val description: String
)
