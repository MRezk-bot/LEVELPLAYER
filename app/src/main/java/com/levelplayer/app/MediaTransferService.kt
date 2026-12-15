package com.levelplayer.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Environment
import androidx.core.app.NotificationCompat
import com.levelplayer.app.data.TransferRecord
import com.levelplayer.app.data.TransferStatus
import com.levelplayer.app.data.TransferStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class MediaTransferService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var transferStore: TransferStore
    @Volatile private var activeCall: okhttp3.Call? = null
    @Volatile private var activeTransferId: String? = null
    private var byteCount = 0L

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        transferStore = TransferStore(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val id = intent.getStringExtra(EXTRA_ID)
            if (id == activeTransferId) activeCall?.cancel()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val id = intent.getStringExtra(EXTRA_ID)
        val url = intent.getStringExtra(EXTRA_URL)
        val record = id?.let { recordId -> transferStore.records().firstOrNull { it.id == recordId } }
        if (id.isNullOrBlank() || url.isNullOrBlank() || record == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (activeCall != null) {
            transferStore.update(id, TransferStatus.FAILED, 0L, -1L)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        activeTransferId = id
        byteCount = 0L
        transferStore.update(id, TransferStatus.RUNNING, 0L, -1L)
        val notification = buildNotification(record)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val request = try {
            Request.Builder().url(url).header("User-Agent", "LEVEL-PLAYER/1.0").build()
        } catch (_: IllegalArgumentException) {
            transferStore.update(id, TransferStatus.FAILED, 0L, -1L)
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        val call = client.newCall(request)
        activeCall = call
        serviceScope.launch { transfer(record, call) }
        return START_NOT_STICKY
    }

    private fun transfer(record: TransferRecord, call: okhttp3.Call) {
        val directory = transferStore.downloadDirectory()
        if (!directory.isDirectory && !directory.mkdirs()) {
            transferStore.update(record.id, TransferStatus.FAILED, 0L, -1L)
            activeCall = null
            activeTransferId = null
            stopForegroundAndSelf()
            return
        }
        val partFile = File(directory, "${record.fileName}.part")
        val destination = transferStore.file(record)
        var totalBytes = -1L
        try {
            val response = call.execute()
            response.use { result ->
                if (!result.isSuccessful) throw IOException("HTTP ${result.code}")
                val body = result.body ?: throw IOException("السيرفر أعاد استجابة فارغة")
                totalBytes = body.contentLength()
                BufferedInputStream(body.byteStream()).use { input ->
                    BufferedOutputStream(FileOutputStream(partFile)).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            byteCount += count
                            if (byteCount % PROGRESS_INTERVAL < count) {
                                transferStore.update(
                                    record.id,
                                    TransferStatus.RUNNING,
                                    byteCount,
                                    totalBytes
                                )
                            }
                        }
                    }
                }
            }

            if (call.isCanceled()) {
                finishCancelled(record, partFile, destination, totalBytes)
            } else if (partFile.length() > 0L && partFile.renameTo(destination)) {
                transferStore.update(record.id, TransferStatus.COMPLETED, byteCount, totalBytes)
            } else {
                throw IOException("تعذر حفظ الملف")
            }
        } catch (error: IOException) {
            if (call.isCanceled()) {
                finishCancelled(record, partFile, destination, totalBytes)
            } else {
                partFile.delete()
                transferStore.update(record.id, TransferStatus.FAILED, byteCount, totalBytes)
            }
        } finally {
            activeCall = null
            activeTransferId = null
            stopForegroundAndSelf()
        }
    }

    private fun finishCancelled(
        record: TransferRecord,
        partFile: File,
        destination: File,
        totalBytes: Long
    ) {
        if (record.recording && partFile.length() > 0L && partFile.renameTo(destination)) {
            transferStore.update(record.id, TransferStatus.STOPPED, byteCount, totalBytes)
        } else {
            partFile.delete()
            transferStore.update(record.id, TransferStatus.STOPPED, byteCount, totalBytes)
        }
    }

    private fun buildNotification(record: TransferRecord): Notification {
        val stopIntent = Intent(this, MediaTransferService::class.java)
            .setAction(ACTION_STOP)
            .putExtra(EXTRA_ID, record.id)
        val stopPendingIntent = PendingIntent.getService(
            this,
            record.id.hashCode(),
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (record.recording) "LEVEL PLAYER · Recording" else "LEVEL PLAYER · Download")
            .setContentText(record.title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Transfers",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun stopForegroundAndSelf() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        activeCall?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        activeCall?.cancel()
        activeTransferId?.let { id ->
            transferStore.update(id, TransferStatus.STOPPED, byteCount, -1L)
        }
        stopForegroundAndSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.levelplayer.app.action.START_TRANSFER"
        const val ACTION_STOP = "com.levelplayer.app.action.STOP_TRANSFER"
        const val EXTRA_ID = "transfer_id"
        const val EXTRA_URL = "transfer_url"
        const val NOTIFICATION_ID = 2701
        private const val CHANNEL_ID = "level_player_transfers"
        private const val PROGRESS_INTERVAL = 1024L * 1024L

        fun start(context: android.content.Context, record: TransferRecord, streamUrl: String) {
            val intent = Intent(context, MediaTransferService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ID, record.id)
                .putExtra(EXTRA_URL, streamUrl)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: android.content.Context, id: String) {
            val intent = Intent(context, MediaTransferService::class.java)
                .setAction(ACTION_STOP)
                .putExtra(EXTRA_ID, id)
            context.startService(intent)
        }

        fun fileName(title: String, extension: String, id: String): String {
            val safeTitle = title
                .replace(Regex("""[\\/:*?"<>|]"""), "_")
                .trim()
                .take(64)
                .ifBlank { "LEVEL_PLAYER" }
            val safeExtension = extension.lowercase().filter(Char::isLetterOrDigit).ifBlank { "bin" }
            return "$safeTitle-${id.take(8)}.$safeExtension"
        }
    }
}
