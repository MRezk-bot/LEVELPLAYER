package com.levelplayer.app.data

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class TransferStatus { QUEUED, RUNNING, COMPLETED, STOPPED, FAILED }

data class TransferRecord(
    val id: String,
    val title: String,
    val fileName: String,
    val kind: MediaKind,
    val recording: Boolean,
    val status: TransferStatus,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L
)

class TransferStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("level_player_transfers", Context.MODE_PRIVATE)
    private val recordsKey = "records"

    fun records(): List<TransferRecord> {
        val source = preferences.getString(recordsKey, null) ?: return emptyList()
        return runCatching { JSONArray(source) }
            .getOrNull()
            ?.let { array -> (0 until array.length()).mapNotNull { readRecord(array.optJSONObject(it)) } }
            .orEmpty()
    }

    fun recoverInterrupted(): List<TransferRecord> {
        val existing = records()
        val recovered = existing.map { record ->
            if (record.status != TransferStatus.RUNNING && record.status != TransferStatus.QUEUED) {
                return@map record
            }

            val partialFile = safeFile("${record.fileName}.part")
            val destination = safeFile(record.fileName)
            when {
                destination.isFile && destination.length() > 0L ->
                    record.copy(status = TransferStatus.COMPLETED, bytesDownloaded = destination.length())
                record.recording && partialFile.isFile && partialFile.length() > 0L &&
                    partialFile.renameTo(destination) ->
                    record.copy(status = TransferStatus.STOPPED, bytesDownloaded = destination.length())
                else -> {
                    partialFile.delete()
                    record.copy(status = TransferStatus.FAILED)
                }
            }
        }
        if (recovered != existing) write(recovered)
        return recovered
    }

    fun add(record: TransferRecord) {
        write(records().filterNot { it.id == record.id } + record)
    }

    fun update(
        id: String,
        status: TransferStatus,
        bytesDownloaded: Long,
        totalBytes: Long
    ) {
        write(records().map { record ->
            if (record.id == id) {
                record.copy(status = status, bytesDownloaded = bytesDownloaded, totalBytes = totalBytes)
            } else {
                record
            }
        })
    }

    fun remove(id: String) {
        val record = records().firstOrNull { it.id == id } ?: return
        safeFile(record.fileName).delete()
        safeFile("${record.fileName}.part").delete()
        write(records().filterNot { it.id == id })
    }

    fun file(record: TransferRecord): File = safeFile(record.fileName)

    fun downloadDirectory(): File =
        appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir

    private fun safeFile(fileName: String): File {
        val directory = downloadDirectory().canonicalFile
        val file = File(directory, fileName).canonicalFile
        require(file.parentFile == directory) { "Invalid transfer file path" }
        return file
    }

    private fun write(records: List<TransferRecord>) {
        val json = JSONArray()
        records.forEach { record ->
            json.put(
                JSONObject()
                    .put("id", record.id)
                    .put("title", record.title)
                    .put("fileName", record.fileName)
                    .put("kind", record.kind.name)
                    .put("recording", record.recording)
                    .put("status", record.status.name)
                    .put("bytesDownloaded", record.bytesDownloaded)
                    .put("totalBytes", record.totalBytes)
            )
        }
        preferences.edit().putString(recordsKey, json.toString()).apply()
    }

    private fun readRecord(json: JSONObject?): TransferRecord? {
        json ?: return null
        return runCatching {
            TransferRecord(
                id = json.getString("id"),
                title = json.getString("title"),
                fileName = json.getString("fileName"),
                kind = MediaKind.valueOf(json.getString("kind")),
                recording = json.getBoolean("recording"),
                status = TransferStatus.valueOf(json.getString("status")),
                bytesDownloaded = json.optLong("bytesDownloaded", 0L),
                totalBytes = json.optLong("totalBytes", -1L)
            )
        }.getOrNull()
    }
}
