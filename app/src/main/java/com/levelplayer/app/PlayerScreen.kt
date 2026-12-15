package com.levelplayer.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.levelplayer.app.data.MediaItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun PlayerScreen(
    item: MediaItem,
    startPositionMs: Long,
    onPosition: (Long) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(item.streamUrl) {
        ExoPlayer.Builder(context).build().apply {
            val isHls = item.streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
                item.streamUrl.contains("output=hls", ignoreCase = true)
            val mediaItem = ExoMediaItem.Builder()
                .setUri(item.streamUrl)
                .apply {
                    if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8)
                }
                .build()
            setMediaItem(mediaItem)
            if (startPositionMs > 0L) seekTo(startPositionMs)
            prepare()
            playWhenReady = true
        }
    }

    BackHandler(onBack = onClose)
    DisposableEffect(player) {
        onDispose {
            onPosition(player.currentPosition)
            player.release()
        }
    }
    LaunchedEffect(player) {
        while (isActive) {
            onPosition(player.currentPosition)
            delay(5_000)
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF151515)).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose) { Text("‹ رجوع", color = Color.White) }
            Text(item.title, color = Color.White, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp))
        }
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = true
                    keepScreenOn = true
                    this.player = player
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
    }
}
