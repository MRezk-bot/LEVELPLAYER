package com.levelplayer.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.produceState
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import com.levelplayer.app.data.LibraryData
import com.levelplayer.app.data.EpgProgram
import com.levelplayer.app.data.LoginKind
import com.levelplayer.app.data.MediaCategory
import com.levelplayer.app.data.MediaItem
import com.levelplayer.app.data.MediaKind
import com.levelplayer.app.data.PlaylistRepository
import com.levelplayer.app.data.PlaylistSession
import com.levelplayer.app.data.TransferRecord
import com.levelplayer.app.data.TransferStatus
import com.levelplayer.app.data.TransferStore
import com.levelplayer.app.data.WatchStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.launch
import java.util.UUID

private val AppBackground = Color(0xFF090909)
private val CardSurface = Color(0xFF191919)
private val AccentRed = Color(0xFFE32636)
private val MutedText = Color(0xFFAAAAAA)

private enum class AppScreen { HOME, LIVE, MOVIES, SERIES, SEARCH, FAVORITES, CONTINUE, EPG, TRANSFERS, SETTINGS }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LevelPlayerApp() }
    }
}

@Composable
fun LevelPlayerApp() {
    val context = LocalContext.current
    val repository = remember { PlaylistRepository(context) }
    val watchStore = remember { WatchStore(context.applicationContext) }
    val transferStore = remember { TransferStore(context.applicationContext) }
    var session by remember { mutableStateOf<PlaylistSession?>(null) }
    var library by remember { mutableStateOf<LibraryData?>(null) }
    var activeScreen by remember { mutableStateOf(AppScreen.HOME) }
    var activePlayer by remember { mutableStateOf<MediaItem?>(null) }
    var selectedSeries by remember { mutableStateOf<MediaItem?>(null) }
    var episodes by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var epgChannel by remember { mutableStateOf<MediaItem?>(null) }
    var epgPrograms by remember { mutableStateOf<List<EpgProgram>>(emptyList()) }
    var epgLoading by remember { mutableStateOf(false) }
    var transferRecords by remember { mutableStateOf(transferStore.recoverInterrupted()) }
    var knownItems by remember { mutableStateOf<Map<String, MediaItem>>(emptyMap()) }
    var favorites by remember { mutableStateOf(emptySet<String>()) }
    var searchText by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf("") }
    var contentError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadingMessage by remember { mutableStateOf("") }
    var catalogLoading by remember { mutableStateOf(false) }
    var baseCatalogReady by remember { mutableStateOf(false) }
    var moviesLoaded by remember { mutableStateOf(false) }
    var seriesLoaded by remember { mutableStateOf(false) }
    var english by remember { mutableStateOf(watchStore.isEnglish()) }
    var playerStartPosition by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()

    BackHandler(enabled = session != null && activePlayer == null && activeScreen != AppScreen.HOME) {
        if (selectedSeries != null) {
            selectedSeries = null
        } else {
            activeScreen = AppScreen.HOME
        }
    }

    fun toggleFavorite(item: MediaItem) {
        favorites = watchStore.toggleFavorite(item.key)
    }

    fun playItem(item: MediaItem) {
        watchStore.markWatched(item.key)
        if (item.kind == MediaKind.EPISODE && item.parentId != null) {
            watchStore.markWatched("${MediaKind.SERIES.name}:${item.parentId}")
        }
        playerStartPosition = if (item.kind == MediaKind.LIVE) 0L else watchStore.position(item.key)
        activePlayer = item
    }

    fun openMedia(item: MediaItem) {
        openItem(
            item = item,
            session = session,
            repository = repository,
            scope = scope,
            onEpisodesLoading = {
                loading = it
                loadingMessage = if (it) {
                    if (english) "Loading episodes..." else "جارٍ تحميل الحلقات..."
                } else {
                    ""
                }
            },
            onEpisodesLoaded = { series, loaded ->
                selectedSeries = series
                episodes = loaded
                knownItems = knownItems + loaded.associateBy { episode -> episode.key }
                activeScreen = AppScreen.SERIES
            },
            onPlay = { playItem(it) },
            onError = { contentError = it }
        )
    }

    fun showGuide(channel: MediaItem) {
        val activeSession = session
        val guideId = when (activeSession?.kind) {
            LoginKind.XTREAM -> channel.id
            LoginKind.M3U -> channel.parentId
            null -> null
        }
        if (
            activeSession == null ||
            guideId.isNullOrBlank() ||
            (activeSession.kind == LoginKind.M3U && activeSession.epgUrl.isNullOrBlank())
        ) {
            contentError = if (english) {
                "This playlist does not provide a program guide."
            } else {
                "القناة أو قائمة M3U لا تحتوي على بيانات دليل البرامج."
            }
            return
        }
        val requestedGuideId = guideId ?: return
        epgChannel = channel
        epgPrograms = emptyList()
        epgLoading = true
        scope.launch {
            try {
                epgPrograms = withContext(Dispatchers.IO) {
                    repository.loadEpg(activeSession, requestedGuideId)
                }
            } catch (error: Exception) {
                contentError = if (english) "Unable to load the program guide." else {
                    error.message ?: "تعذر تحميل دليل البرامج"
                }
            } finally {
                epgLoading = false
            }
        }
    }

    fun startTransfer(item: MediaItem, recording: Boolean) {
        val validKind = if (recording) item.kind == MediaKind.LIVE
        else item.kind == MediaKind.MOVIE || item.kind == MediaKind.EPISODE
        if (!validKind) {
            contentError = if (english) "This item cannot be transferred." else "هذا العنصر لا يدعم التنزيل أو التسجيل."
            return
        }
        val extension = item.streamUrl.substringBefore('?').substringAfterLast('.', "")
        if (extension.equals("m3u8", ignoreCase = true)) {
            contentError = if (english) {
                "Offline transfer of HLS streams is not supported."
            } else {
                "تنزيل أو تسجيل بث HLS بصيغة m3u8 غير مدعوم حالياً."
            }
            return
        }
        if (transferRecords.any { it.status == TransferStatus.RUNNING || it.status == TransferStatus.QUEUED }) {
            contentError = if (english) "Only one transfer can run at a time." else "يمكن تشغيل تنزيل أو تسجيل واحد في كل مرة."
            return
        }

        val id = UUID.randomUUID().toString()
        val fileName = MediaTransferService.fileName(
            item.title,
            if (recording) "ts" else extension.ifBlank { "mp4" },
            id
        )
        val record = TransferRecord(
            id = id,
            title = item.title,
            fileName = fileName,
            kind = item.kind,
            recording = recording,
            status = TransferStatus.QUEUED
        )
        transferStore.add(record)
        transferRecords = transferStore.records()
        try {
            MediaTransferService.start(context, record, item.streamUrl)
            activeScreen = AppScreen.TRANSFERS
        } catch (error: Exception) {
            transferStore.update(id, TransferStatus.FAILED, 0L, -1L)
            transferRecords = transferStore.records()
            contentError = error.message ?: if (english) "Unable to start transfer." else "تعذر بدء العملية."
        }
    }

    fun refreshTransfers() {
        transferRecords = transferStore.records()
    }

    fun stopTransfer(record: TransferRecord) {
        MediaTransferService.stop(context, record.id)
        refreshTransfers()
    }

    fun removeTransfer(record: TransferRecord) {
        transferStore.remove(record.id)
        refreshTransfers()
    }

    fun playTransfer(record: TransferRecord) {
        val file = transferStore.file(record)
        if (!file.isFile || file.length() == 0L) {
            contentError = if (english) "The transferred file is not available." else "الملف غير متاح."
            return
        }
        playItem(
            MediaItem(
                id = "local-${record.id}",
                title = record.title,
                streamUrl = file.toURI().toString(),
                group = if (record.recording) "Recording" else "Downloads",
                kind = record.kind
            )
        )
    }

    LaunchedEffect(activeScreen) {
        if (activeScreen == AppScreen.TRANSFERS) {
            while (isActive) {
                refreshTransfers()
                delay(1_000)
            }
        }
    }

    LaunchedEffect(session, activeScreen, selectedSeries, baseCatalogReady) {
        val activeSession = session ?: return@LaunchedEffect
        if (!baseCatalogReady || activeSession.kind != LoginKind.XTREAM || selectedSeries != null) {
            return@LaunchedEffect
        }
        val sectionKind = when (activeScreen) {
            AppScreen.MOVIES -> MediaKind.MOVIE
            AppScreen.SERIES -> MediaKind.SERIES
            else -> return@LaunchedEffect
        }
        if (sectionKind == MediaKind.MOVIE && moviesLoaded) return@LaunchedEffect
        if (sectionKind == MediaKind.SERIES && seriesLoaded) return@LaunchedEffect

        catalogLoading = true
        try {
            val section = withContext(Dispatchers.IO) {
                if (sectionKind == MediaKind.MOVIE) repository.loadMovies(activeSession)
                else repository.loadSeries(activeSession)
            }
            if (session === activeSession) {
                val current = library ?: LibraryData(emptyList(), emptyList(), emptyList(), emptyList())
                library = if (sectionKind == MediaKind.MOVIE) {
                    current.copy(
                        categories = (current.categories.filterNot { it.kind == MediaKind.MOVIE } + section.categories),
                        movies = section.items
                    )
                } else {
                    current.copy(
                        categories = (current.categories.filterNot { it.kind == MediaKind.SERIES } + section.categories),
                        series = section.items
                    )
                }
                knownItems = knownItems + section.items.associateBy { it.key }
                if (sectionKind == MediaKind.MOVIE) moviesLoaded = true else seriesLoaded = true
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (session === activeSession) {
                contentError = if (english) {
                    "Could not load ${if (sectionKind == MediaKind.MOVIE) "movies" else "series"}: ${error.message ?: "Unknown error"}"
                } else {
                    "تعذر تحميل ${if (sectionKind == MediaKind.MOVIE) "الأفلام" else "المسلسلات"}: ${error.message ?: "خطأ غير معروف"}"
                }
            }
        } finally {
            if (session === activeSession) catalogLoading = false
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = AccentRed,
            secondary = AccentRed,
            background = AppBackground,
            surface = CardSurface
        )
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (english) LayoutDirection.Ltr else LayoutDirection.Rtl
        ) {
            Surface(Modifier.fillMaxSize(), color = AppBackground) {
                if (activePlayer != null) {
                    val playing = activePlayer!!
                    PlayerScreen(
                        item = playing,
                        startPositionMs = playerStartPosition,
                        onPosition = { watchStore.savePosition(playing.key, it) },
                        onClose = { activePlayer = null }
                    )
                } else if (session == null) {
                    LoginScreen(
                        errorMessage = errorMessage,
                        loading = loading,
                        loadingMessage = loadingMessage,
                        english = english,
                        onLanguageChange = {
                            english = it
                            watchStore.setEnglish(it)
                        },
                        onLogin = { url, username, password ->
                            scope.launch {
                                loading = true
                                errorMessage = ""
                                loadingMessage = if (english) "Checking account..." else "جارٍ التحقق من الحساب..."
                                val authenticated = try {
                                    withContext(Dispatchers.IO) {
                                        repository.login(url, username, password)
                                    }
                                } catch (error: Exception) {
                                    errorMessage = error.message ?: if (english) {
                                        "Unable to connect. Check the server URL and account details."
                                    } else {
                                        "تعذر الاتصال. تحقق من رابط السيرفر وبيانات الدخول."
                                    }
                                    loading = false
                                    loadingMessage = ""
                                    return@launch
                                }

                                watchStore.useAccount(authenticated)
                                session = authenticated
                                library = LibraryData(emptyList(), emptyList(), emptyList(), emptyList())
                                knownItems = emptyMap()
                                favorites = watchStore.favorites()
                                activeScreen = AppScreen.HOME
                                baseCatalogReady = false
                                moviesLoaded = authenticated.kind == LoginKind.M3U
                                seriesLoaded = authenticated.kind == LoginKind.M3U
                                loading = false
                                loadingMessage = ""
                                catalogLoading = true
                                try {
                                    val loadedLibrary = withContext(Dispatchers.IO) {
                                        repository.loadLibrary(authenticated)
                                    }
                                    if (session === authenticated) {
                                        library = loadedLibrary
                                        knownItems = loadedLibrary.allItems.associateBy { it.key }
                                        if (authenticated.kind == LoginKind.M3U) {
                                            moviesLoaded = true
                                            seriesLoaded = true
                                        } else if (loadedLibrary.live.isEmpty()) {
                                            contentError = if (english) {
                                                "Account connected, but the server returned no live channels. Open Movies or Series to load those sections."
                                            } else {
                                                "تم الاتصال، لكن السيرفر لم يُرجع قنوات لايف. افتح الأفلام أو المسلسلات لتحميل هذه الأقسام."
                                            }
                                        }
                                    }
                                } catch (error: Exception) {
                                    if (session === authenticated) {
                                        contentError = if (english) {
                                            "Connected, but the content list could not be loaded: ${error.message ?: "Unknown error"}"
                                        } else {
                                            "تم الاتصال، لكن تعذر تحميل المحتوى: ${error.message ?: "خطأ غير معروف"}"
                                        }
                                    }
                                } finally {
                                    if (session === authenticated) {
                                        catalogLoading = false
                                        baseCatalogReady = true
                                    }
                                }
                            }
                        }
                    )
                } else {
                    val strings = AppStrings(english)
                    val currentLibrary = library ?: LibraryData(emptyList(), emptyList(), emptyList(), emptyList())
                    val currentItemKeys = currentLibrary.allItems.mapTo(mutableSetOf()) { it.key }
                    val visibleItems = currentLibrary.allItems + knownItems.values.filter { item ->
                        item.key !in currentItemKeys
                    }
                    val itemsByKey = visibleItems.associateBy { it.key }

                    Column(Modifier.fillMaxSize()) {
                        if (catalogLoading) {
                            Row(
                                Modifier.fillMaxWidth().background(CardSurface).padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = AccentRed,
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    if (english) "Loading channels and library..." else "جارٍ تحميل القنوات والمحتوى...",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(start = 10.dp)
                                )
                            }
                        }
                        AppHeader(
                            title = screenTitle(activeScreen, strings),
                            searchLabel = strings.search,
                            onSearch = { activeScreen = AppScreen.SEARCH },
                            onHome = { activeScreen = AppScreen.HOME }
                        )

                        when (activeScreen) {
                            AppScreen.HOME -> HomeScreen(
                                strings = strings,
                                library = currentLibrary,
                                history = watchStore.history().mapNotNull { itemsByKey[it] },
                                favorites = visibleItems.filter { it.key in favorites },
                                moviesLoaded = moviesLoaded,
                                seriesLoaded = seriesLoaded,
                                onChooseScreen = { activeScreen = it },
                                onOpenItem = { openMedia(it) }
                            )
                            AppScreen.LIVE -> CatalogScreen(
                                title = strings.live,
                                categories = currentLibrary.categories.filter { it.kind == MediaKind.LIVE },
                                items = currentLibrary.live,
                                favoriteKeys = favorites,
                                searchText = "",
                                strings = strings,
                                onFavorite = { toggleFavorite(it) },
                                onOpenItem = { playItem(it) },
                                onTransfer = { item, recording -> startTransfer(item, recording) }
                            )
                            AppScreen.MOVIES -> CatalogScreen(
                                title = strings.movies,
                                categories = currentLibrary.categories.filter { it.kind == MediaKind.MOVIE },
                                items = currentLibrary.movies,
                                loading = catalogLoading,
                                favoriteKeys = favorites,
                                searchText = "",
                                strings = strings,
                                onFavorite = { toggleFavorite(it) },
                                onOpenItem = { playItem(it) },
                                onTransfer = { item, recording -> startTransfer(item, recording) }
                            )
                            AppScreen.SERIES -> {
                                val currentSeries = selectedSeries
                                if (currentSeries == null) {
                                    CatalogScreen(
                                        title = strings.series,
                                        categories = currentLibrary.categories.filter { it.kind == MediaKind.SERIES },
                                        items = currentLibrary.series,
                                        loading = catalogLoading,
                                        favoriteKeys = favorites,
                                        searchText = "",
                                        strings = strings,
                                        onFavorite = { toggleFavorite(it) },
                                        onOpenItem = { openMedia(it) },
                                        onTransfer = { item, recording -> startTransfer(item, recording) }
                                    )
                                } else {
                                    SeriesScreen(
                                        series = currentSeries,
                                        episodes = episodes,
                                        loading = loading,
                                        strings = strings,
                                        onBack = { selectedSeries = null },
                                        onPlay = { playItem(it) },
                                        onFavorite = { toggleFavorite(currentSeries) },
                                        onDownload = { startTransfer(it, false) }
                                    )
                                }
                            }
                            AppScreen.SEARCH -> SearchScreen(
                                items = visibleItems,
                                query = searchText,
                                onQueryChange = { searchText = it },
                                favorites = favorites,
                                strings = strings,
                                onFavorite = { toggleFavorite(it) },
                                onOpenItem = { openMedia(it) },
                                onTransfer = { item, recording -> startTransfer(item, recording) }
                            )
                            AppScreen.FAVORITES -> CatalogScreen(
                                title = strings.favorites,
                                categories = emptyList(),
                                items = visibleItems.filter { it.key in favorites },
                                favoriteKeys = favorites,
                                searchText = "",
                                strings = strings,
                                onFavorite = { toggleFavorite(it) },
                                onOpenItem = { openMedia(it) },
                                onTransfer = { item, recording -> startTransfer(item, recording) }
                            )
                            AppScreen.CONTINUE -> CatalogScreen(
                                title = strings.continueWatching,
                                categories = emptyList(),
                                items = watchStore.history().mapNotNull { itemsByKey[it] },
                                favoriteKeys = favorites,
                                searchText = "",
                                strings = strings,
                                onFavorite = { toggleFavorite(it) },
                                onOpenItem = { playItem(it) },
                                onTransfer = { item, recording -> startTransfer(item, recording) }
                            )
                            AppScreen.EPG -> GuideScreen(
                                channels = currentLibrary.live,
                                selectedChannel = epgChannel,
                                programs = epgPrograms,
                                loading = epgLoading,
                                strings = strings,
                                onSelectChannel = { showGuide(it) }
                            )
                            AppScreen.TRANSFERS -> TransferScreen(
                                records = transferRecords,
                                strings = strings,
                                onRefresh = { refreshTransfers() },
                                onStop = { stopTransfer(it) },
                                onPlay = { playTransfer(it) },
                                onDelete = { removeTransfer(it) }
                            )
                            AppScreen.SETTINGS -> SettingsScreen(
                                english = english,
                                strings = strings,
                                onLanguageChange = {
                                    english = it
                                    watchStore.setEnglish(it)
                                },
                                onFavorites = { activeScreen = AppScreen.FAVORITES },
                                onContinue = { activeScreen = AppScreen.CONTINUE },
                                onGuide = { activeScreen = AppScreen.EPG },
                                onTransfers = {
                                    refreshTransfers()
                                    activeScreen = AppScreen.TRANSFERS
                                },
                                onLogout = {
                                    session = null
                                    library = null
                                    knownItems = emptyMap()
                                    favorites = emptySet()
                                    searchText = ""
                                    selectedSeries = null
                                    moviesLoaded = false
                                    seriesLoaded = false
                                    baseCatalogReady = false
                                }
                            )
                        }

                        if (activeScreen != AppScreen.SETTINGS) {
                            MainNavigation(
                                activeScreen = activeScreen,
                                strings = strings,
                                onNavigate = {
                                    activeScreen = it
                                    if (it != AppScreen.SERIES) selectedSeries = null
                                }
                            )
                        }
                    }
                    if (loading && loadingMessage.isNotBlank()) {
                        LoadingOverlay(loadingMessage)
                    }
                    if (contentError != null) {
                        AlertDialog(
                            onDismissRequest = { contentError = null },
                            title = { Text(strings.errorTitle) },
                            text = { Text(contentError.orEmpty()) },
                            confirmButton = {
                                TextButton(onClick = { contentError = null }) { Text(strings.close) }
                            },
                            containerColor = CardSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LoginScreen(
    errorMessage: String,
    loading: Boolean,
    loadingMessage: String,
    english: Boolean,
    onLanguageChange: (Boolean) -> Unit,
    onLogin: (String, String, String) -> Unit
) {
    var url by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { onLanguageChange(!english) }) {
                Text(if (english) "العربية" else "English", color = MutedText)
            }
        }
        Text("LEVEL", color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
        Text("PLAYER", color = AccentRed, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 7.sp)
        Spacer(Modifier.height(10.dp))
        Text(if (english) "Welcome" else "مرحباً بك", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            if (english) "Sign in to enjoy your content" else "سجل الدخول للاستمتاع بالمحتوى",
            color = MutedText,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(28.dp))
        LoginField(if (english) "Server URL" else "رابط السيرفر URL", url, { url = it }, KeyboardType.Uri)
        Spacer(Modifier.height(12.dp))
        LoginField(if (english) "Username" else "اسم المستخدم Username", username, { username = it }, KeyboardType.Text)
        Spacer(Modifier.height(12.dp))
        LoginField(if (english) "Password" else "كلمة المرور Password", password, { password = it }, KeyboardType.Password, secret = true)
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { onLogin(url.trim(), username.trim(), password) },
            enabled = !loading,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
        ) {
            Text(
                if (loading) loadingMessage.ifBlank { if (english) "Connecting..." else "جارٍ الاتصال..." }
                else if (english) "Sign in" else "تسجيل الدخول",
                fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        if (errorMessage.isNotBlank()) {
            Text(errorMessage, color = Color(0xFFFF7777), modifier = Modifier.padding(top = 14.dp))
        }
        Spacer(Modifier.height(22.dp))
        Text("LEVEL PLAYER · PREMIUM ENTERTAINMENT", color = Color.Gray, fontSize = 11.sp)
    }
}

@Composable
private fun LoginField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    secret: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AccentRed,
            unfocusedBorderColor = Color(0xFF444444),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            cursorColor = AccentRed,
            focusedContainerColor = CardSurface,
            unfocusedContainerColor = CardSurface
        ),
        shape = RoundedCornerShape(12.dp)
    )
}

@Composable
private fun AppHeader(title: String, searchLabel: String, onSearch: () -> Unit, onHome: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF111111)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("LEVEL PLAYER", color = AccentRed, fontWeight = FontWeight.Black, modifier = Modifier.clickable(onClick = onHome))
        Spacer(Modifier.width(18.dp))
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        TextButton(onClick = onSearch) { Text(searchLabel, color = Color.White) }
    }
}

@Composable
private fun MainNavigation(
    activeScreen: AppScreen,
    strings: AppStrings,
    onNavigate: (AppScreen) -> Unit
) {
    NavigationBar(containerColor = Color(0xFF111111)) {
        listOf(
            AppScreen.HOME to strings.home,
            AppScreen.LIVE to strings.live,
            AppScreen.MOVIES to strings.movies,
            AppScreen.SERIES to strings.series,
            AppScreen.SETTINGS to strings.more
        ).forEach { (screen, label) ->
            NavigationBarItem(
                selected = activeScreen == screen,
                onClick = { onNavigate(screen) },
                icon = {},
                label = { Text(label, maxLines = 1, fontSize = 10.sp) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AccentRed,
                    selectedTextColor = AccentRed,
                    indicatorColor = Color(0xFF302023),
                    unselectedTextColor = MutedText
                )
            )
        }
    }
}

@Composable
private fun HomeScreen(
    strings: AppStrings,
    library: LibraryData,
    history: List<MediaItem>,
    favorites: List<MediaItem>,
    moviesLoaded: Boolean,
    seriesLoaded: Boolean,
    onChooseScreen: (AppScreen) -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(16.dp)
                    .background(
                        brush = androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(Color(0xFF3B1118), Color(0xFF151515))
                        ),
                        shape = RoundedCornerShape(18.dp)
                    )
                    .padding(22.dp)
            ) {
                Text(strings.welcome, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(strings.homeSubtitle, color = MutedText)
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickButton(strings.live, library.live.size.toString()) { onChooseScreen(AppScreen.LIVE) }
                    QuickButton(strings.movies, if (moviesLoaded) library.movies.size.toString() else "—") {
                        onChooseScreen(AppScreen.MOVIES)
                    }
                    QuickButton(strings.series, if (seriesLoaded) library.series.size.toString() else "—") {
                        onChooseScreen(AppScreen.SERIES)
                    }
                }
            }
        }
        if (history.isNotEmpty()) {
            item {
                Shelf(strings.continueWatching, history, strings, onSeeAll = { onChooseScreen(AppScreen.CONTINUE) }, onOpenItem = onOpenItem)
            }
        }
        if (favorites.isNotEmpty()) {
            item {
                Shelf(strings.favorites, favorites, strings, onSeeAll = { onChooseScreen(AppScreen.FAVORITES) }, onOpenItem = onOpenItem)
            }
        }
        if (library.live.isNotEmpty()) {
            item {
                Shelf(strings.live, library.live.take(12), strings, onSeeAll = { onChooseScreen(AppScreen.LIVE) }, onOpenItem = onOpenItem)
            }
        }
        if (library.movies.isNotEmpty()) {
            item {
                Shelf(strings.movies, library.movies.take(12), strings, onSeeAll = { onChooseScreen(AppScreen.MOVIES) }, onOpenItem = onOpenItem)
            }
        }
        if (library.series.isNotEmpty()) {
            item {
                Shelf(strings.series, library.series.take(12), strings, onSeeAll = { onChooseScreen(AppScreen.SERIES) }, onOpenItem = onOpenItem)
            }
        }
    }
}

@Composable
private fun RowScope.QuickButton(title: String, count: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.weight(1f).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(count, color = AccentRed, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(title, color = Color.White, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun Shelf(
    title: String,
    items: List<MediaItem>,
    strings: AppStrings,
    onSeeAll: () -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    Column(Modifier.padding(top = 10.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onSeeAll) { Text(strings.seeAll, color = AccentRed) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.key }) { item ->
                CompactMediaCard(item, Modifier.width(150.dp), onClick = { onOpenItem(item) })
            }
        }
    }
}

@Composable
private fun CatalogScreen(
    title: String,
    categories: List<MediaCategory>,
    items: List<MediaItem>,
    loading: Boolean = false,
    favoriteKeys: Set<String>,
    searchText: String,
    strings: AppStrings,
    onFavorite: (MediaItem) -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onTransfer: (MediaItem, Boolean) -> Unit
) {
    var selectedCategory by remember(title) { mutableStateOf<String?>(null) }
    val filteredItems = items.filter { item ->
        (selectedCategory == null || item.categoryId == selectedCategory || item.group == selectedCategory) &&
            (searchText.isBlank() || item.title.contains(searchText, ignoreCase = true))
    }
    Column(Modifier.fillMaxSize()) {
        if (categories.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text(strings.all) }
                    )
                }
                items(categories, key = { "${it.kind}:${it.id}" }) { category ->
                    FilterChip(
                        selected = selectedCategory == category.id,
                        onClick = { selectedCategory = category.id },
                        label = { Text(category.name, maxLines = 1) }
                    )
                }
            }
        }
        if (filteredItems.isEmpty()) {
            if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AccentRed)
                }
            } else {
                EmptyState(strings.emptyContent)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 140.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredItems, key = { it.key }) { item ->
                    MediaCard(item, item.key in favoriteKeys, strings, onFavorite, onOpenItem, onTransfer)
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    items: List<MediaItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    favorites: Set<String>,
    strings: AppStrings,
    onFavorite: (MediaItem) -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onTransfer: (MediaItem, Boolean) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            label = { Text(strings.searchHint) },
            singleLine = true
        )
        val results = if (query.isBlank()) emptyList() else items.filter {
            it.title.contains(query, ignoreCase = true) || it.group.contains(query, ignoreCase = true)
        }
        if (results.isEmpty()) {
            EmptyState(if (query.isBlank()) strings.searchPrompt else strings.emptyContent)
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 140.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(results, key = { it.key }) { item ->
                    MediaCard(item, item.key in favorites, strings, onFavorite, onOpenItem, onTransfer)
                }
            }
        }
    }
}

@Composable
private fun MediaCard(
    item: MediaItem,
    favorite: Boolean,
    strings: AppStrings,
    onFavorite: (MediaItem) -> Unit,
    onClick: (MediaItem) -> Unit,
    onTransfer: (MediaItem, Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick(item) },
        colors = CardDefaults.cardColors(containerColor = CardSurface),
        shape = RoundedCornerShape(12.dp)
    ) {
        Box {
            Column {
                RemoteImage(item.logoUrl, item.title, Modifier.fillMaxWidth().height(165.dp))
                Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2)
                    Text(item.group, color = MutedText, fontSize = 11.sp, maxLines = 1)
                    if (item.rating != null || item.year != null) {
                        Text(
                            listOfNotNull(item.year, item.rating?.let { "★ $it" }).joinToString("  "),
                            color = MutedText,
                            fontSize = 11.sp
                        )
                    }
                    if (item.kind == MediaKind.LIVE || item.kind == MediaKind.MOVIE || item.kind == MediaKind.EPISODE) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(
                                onClick = {
                                    onTransfer(item, item.kind == MediaKind.LIVE)
                                }
                            ) {
                                Text(
                                    if (item.kind == MediaKind.LIVE) strings.record else strings.download,
                                    color = AccentRed,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
            TextButton(
                onClick = { onFavorite(item) },
                modifier = Modifier.align(Alignment.TopEnd),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(if (favorite) "★" else "☆", color = if (favorite) AccentRed else Color.White, fontSize = 24.sp)
            }
            if (item.kind == MediaKind.LIVE) {
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                    color = AccentRed,
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(strings.live, color = Color.White, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
                }
            }
        }
    }
}

@Composable
private fun CompactMediaCard(
    item: MediaItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = CardSurface),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column {
            RemoteImage(item.logoUrl, item.title, Modifier.fillMaxWidth().height(105.dp))
            Text(item.title, color = Color.White, maxLines = 2, modifier = Modifier.padding(8.dp), fontSize = 12.sp)
        }
    }
}

@Composable
private fun SeriesScreen(
    series: MediaItem,
    episodes: List<MediaItem>,
    loading: Boolean,
    strings: AppStrings,
    onBack: () -> Unit,
    onPlay: (MediaItem) -> Unit,
    onFavorite: () -> Unit,
    onDownload: (MediaItem) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(strings.back, color = AccentRed) }
            Text(series.title, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onFavorite) { Text(strings.favorite, color = AccentRed) }
        }
        series.description?.let { Text(it, color = MutedText, modifier = Modifier.padding(horizontal = 16.dp)) }
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentRed)
            }
            episodes.isEmpty() -> EmptyState(strings.noEpisodes)
            else -> LazyColumn(contentPadding = PaddingValues(12.dp)) {
                items(episodes, key = { it.key }) { episode ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp).clickable { onPlay(episode) },
                        colors = CardDefaults.cardColors(containerColor = CardSurface)
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            RemoteImage(episode.logoUrl, episode.title, Modifier.size(100.dp, 64.dp))
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(episode.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text(episode.group, color = MutedText, fontSize = 12.sp)
                            }
                            TextButton(onClick = { onDownload(episode) }) {
                                Text(strings.download, color = AccentRed, fontSize = 11.sp)
                            }
                            Text("▶", color = AccentRed)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideScreen(
    channels: List<MediaItem>,
    selectedChannel: MediaItem?,
    programs: List<EpgProgram>,
    loading: Boolean,
    strings: AppStrings,
    onSelectChannel: (MediaItem) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Text(strings.selectChannel, color = MutedText, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(channels, key = { it.key }) { channel ->
                CompactMediaCard(
                    channel,
                    Modifier.width(145.dp),
                    onClick = { onSelectChannel(channel) }
                )
            }
        }
        if (selectedChannel == null) {
            EmptyState(strings.selectChannel)
        } else {
            Text(
                selectedChannel.title,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AccentRed)
                }
                programs.isEmpty() -> EmptyState(strings.noPrograms)
                else -> LazyColumn(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(programs) { program ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = CardSurface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    listOf(program.start, program.end).filter(String::isNotBlank).joinToString(" – "),
                                    color = AccentRed,
                                    fontSize = 12.sp
                                )
                                Text(program.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                if (program.description.isNotBlank()) {
                                    Text(program.description, color = MutedText, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferScreen(
    records: List<TransferRecord>,
    strings: AppStrings,
    onRefresh: () -> Unit,
    onStop: (TransferRecord) -> Unit,
    onPlay: (TransferRecord) -> Unit,
    onDelete: (TransferRecord) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onRefresh) { Text(strings.refresh, color = AccentRed) }
        }
        if (records.isEmpty()) {
            EmptyState(strings.noTransfers)
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(records, key = { it.id }) { record ->
                    val running = record.status == TransferStatus.RUNNING || record.status == TransferStatus.QUEUED
                    val canPlay = record.status == TransferStatus.COMPLETED ||
                        (record.recording && record.status == TransferStatus.STOPPED)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = CardSurface)
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(record.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${if (record.recording) strings.recording else strings.download} · ${transferStatus(record.status, strings)}",
                                color = MutedText,
                                fontSize = 12.sp
                            )
                            if (running) {
                                if (record.totalBytes > 0) {
                                    val progress = (record.bytesDownloaded.toFloat() / record.totalBytes).coerceIn(0f, 1f)
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                        color = AccentRed
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                        color = AccentRed
                                    )
                                }
                            }
                            if (record.bytesDownloaded > 0L) {
                                Text(
                                    "${formatBytes(record.bytesDownloaded)}${if (record.totalBytes > 0L) " / ${formatBytes(record.totalBytes)}" else ""}",
                                    color = MutedText,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                if (running) {
                                    TextButton(onClick = { onStop(record) }) {
                                        Text(strings.stop, color = AccentRed)
                                    }
                                }
                                if (canPlay) {
                                    TextButton(onClick = { onPlay(record) }) {
                                        Text(strings.playFile, color = AccentRed)
                                    }
                                }
                                if (!running) {
                                    TextButton(onClick = { onDelete(record) }) {
                                        Text(strings.delete, color = MutedText)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    english: Boolean,
    strings: AppStrings,
    onLanguageChange: (Boolean) -> Unit,
    onFavorites: () -> Unit,
    onContinue: () -> Unit,
    onGuide: () -> Unit,
    onTransfers: () -> Unit,
    onLogout: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SettingRow(strings.language, if (english) "English" else "العربية") {
            onLanguageChange(!english)
        }
        SettingRow(strings.favorites, strings.open) { onFavorites() }
        SettingRow(strings.continueWatching, strings.open) { onContinue() }
        SettingRow(strings.tvGuide, strings.open) { onGuide() }
        SettingRow(strings.transfers, strings.open) { onTransfers() }
        SettingRow(strings.logout, "") { onLogout() }
        Text(
            strings.httpWarning,
            color = Color(0xFFFFB74D),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = CardSurface)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, color = Color.White, modifier = Modifier.weight(1f))
            Text(value, color = AccentRed)
        }
    }
}

@Composable
private fun EmptyState(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MutedText)
    }
}

@Composable
private fun LoadingOverlay(message: String) {
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = AccentRed)
            Spacer(Modifier.height(12.dp))
            Text(message, color = Color.White)
        }
    }
}

@Composable
private fun RemoteImage(url: String?, title: String, modifier: Modifier = Modifier) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = url) {
        value = if (url.isNullOrBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                connection.instanceFollowRedirects = true
                try {
                    val bytes = connection.inputStream.use { input ->
                        ByteArrayOutputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > MAX_IMAGE_BYTES) error("Image exceeds size limit")
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val sampleSize = maxOf(
                        1,
                        Integer.highestOneBit(maxOf(bounds.outWidth / MAX_IMAGE_DIMENSION, bounds.outHeight / MAX_IMAGE_DIMENSION))
                    )
                    BitmapFactory.decodeByteArray(
                        bytes,
                        0,
                        bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sampleSize }
                    )
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }
    }
    Box(modifier.background(Color(0xFF292929)), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap!!.asImageBitmap(),
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop
            )
        } else {
            Text(
                title.take(2).uppercase(),
                color = AccentRed,
                fontSize = 30.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

private const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
private const val MAX_IMAGE_DIMENSION = 512

private fun openItem(
    item: MediaItem,
    session: PlaylistSession?,
    repository: PlaylistRepository,
    scope: kotlinx.coroutines.CoroutineScope,
    onEpisodesLoading: (Boolean) -> Unit,
    onEpisodesLoaded: (MediaItem, List<MediaItem>) -> Unit,
    onPlay: (MediaItem) -> Unit,
    onError: (String) -> Unit
) {
    if (item.kind == MediaKind.SERIES && session?.kind == LoginKind.XTREAM) {
        onEpisodesLoading(true)
        scope.launch {
            try {
                val episodes = withContext(Dispatchers.IO) {
                    repository.loadEpisodes(session, item.id)
                }
                onEpisodesLoaded(item, episodes)
            } catch (error: Exception) {
                onError(error.message ?: "تعذر تحميل حلقات المسلسل")
            } finally {
                onEpisodesLoading(false)
            }
        }
    } else {
        onPlay(item)
    }
}

private fun screenTitle(screen: AppScreen, strings: AppStrings): String = when (screen) {
    AppScreen.HOME -> strings.home
    AppScreen.LIVE -> strings.live
    AppScreen.MOVIES -> strings.movies
    AppScreen.SERIES -> strings.series
    AppScreen.SEARCH -> strings.search
    AppScreen.FAVORITES -> strings.favorites
    AppScreen.CONTINUE -> strings.continueWatching
    AppScreen.EPG -> strings.tvGuide
    AppScreen.TRANSFERS -> strings.transfers
    AppScreen.SETTINGS -> strings.settings
}

private fun transferStatus(status: TransferStatus, strings: AppStrings): String = when (status) {
    TransferStatus.QUEUED -> strings.queued
    TransferStatus.RUNNING -> strings.running
    TransferStatus.COMPLETED -> strings.completed
    TransferStatus.STOPPED -> strings.stopped
    TransferStatus.FAILED -> strings.failed
}

private fun formatBytes(bytes: Long): String {
    val megabytes = bytes / (1024.0 * 1024.0)
    return if (megabytes < 1024) "%.1f MB".format(megabytes) else "%.2f GB".format(megabytes / 1024)
}

private class AppStrings(private val english: Boolean) {
    private fun text(arabic: String, englishText: String) = if (english) englishText else arabic
    val home = text("الرئيسية", "Home")
    val live = text("لايف", "Live")
    val movies = text("أفلام", "Movies")
    val series = text("مسلسلات", "Series")
    val search = text("بحث", "Search")
    val favorites = text("المفضلة", "Favorites")
    val continueWatching = text("متابعة المشاهدة", "Continue watching")
    val tvGuide = text("دليل البرامج", "TV guide")
    val transfers = text("التنزيلات والتسجيلات", "Downloads & recordings")
    val download = text("تنزيل", "Download")
    val record = text("تسجيل", "Record")
    val recording = text("تسجيل", "Recording")
    val refresh = text("تحديث", "Refresh")
    val noTransfers = text("لا توجد تنزيلات أو تسجيلات", "No downloads or recordings")
    val queued = text("في قائمة الانتظار", "Queued")
    val running = text("جارٍ التنفيذ", "In progress")
    val completed = text("مكتمل", "Completed")
    val stopped = text("متوقف", "Stopped")
    val failed = text("فشل", "Failed")
    val stop = text("إيقاف", "Stop")
    val playFile = text("تشغيل", "Play")
    val delete = text("حذف", "Delete")
    val settings = text("الإعدادات", "Settings")
    val more = text("المزيد", "More")
    val welcome = text("مرحباً بك في LEVEL PLAYER", "Welcome to LEVEL PLAYER")
    val homeSubtitle = text("كل ما تحب مشاهدته في مكان واحد", "Your entertainment, all in one place")
    val seeAll = text("عرض الكل", "See all")
    val all = text("الكل", "All")
    val emptyContent = text("لا يوجد محتوى لعرضه", "No content to display")
    val searchHint = text("ابحث عن قناة أو فيلم أو مسلسل", "Search channels, movies, and series")
    val searchPrompt = text("ابدأ بكتابة اسم المحتوى", "Type a title to search")
    val language = text("لغة الواجهة", "App language")
    val open = text("فتح", "Open")
    val logout = text("تسجيل الخروج", "Sign out")
    val httpWarning = text(
        "تنبيه: اتصالات HTTP غير مشفرة. استخدم HTTPS متى كان متاحاً.",
        "Warning: HTTP traffic is unencrypted. Use HTTPS whenever available."
    )
    val back = text("رجوع", "Back")
    val favorite = text("المفضلة", "Favorite")
    val noEpisodes = text("لا توجد حلقات لهذا المسلسل", "No episodes found for this series")
    val selectChannel = text("اختر قناة لعرض جدول البرامج", "Select a channel to see its schedule")
    val noPrograms = text("لا يوجد دليل برامج لهذه القناة", "No guide data available for this channel")
    val errorTitle = text("تعذر تنفيذ الطلب", "Something went wrong")
    val close = text("إغلاق", "Close")
}
