package io.github.arshia8058.novaro.data

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class DuplicatePolicy { RENAME, SKIP, OVERWRITE }

data class AppSettings(
    val deviceName: String,
    val duplicatePolicy: DuplicatePolicy = DuplicatePolicy.RENAME,
    val parallelStreams: Int = 3,
    val language: String = "system", // system | fa | en
    val keepScreenOn: Boolean = true,
    val wakeLockDuringTransfer: Boolean = false,
    val saveTreeUri: String? = null,
)

/**
 * Settings in SharedPreferences and history in a small JSON file.
 * Deliberately no Room: the data is tiny, and fewer moving parts means fewer
 * crash/migration paths on low-end phones.
 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("novaro_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val defaultName = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .joinToString(" ")
            .replaceFirstChar { it.uppercase() }
            .ifBlank { "Android" }
        return AppSettings(
            deviceName = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultName,
            duplicatePolicy = runCatching {
                DuplicatePolicy.valueOf(prefs.getString(KEY_DUPLICATE, null) ?: "")
            }.getOrDefault(DuplicatePolicy.RENAME),
            parallelStreams = prefs.getInt(KEY_PARALLEL, 3).coerceIn(1, 5),
            language = prefs.getString(KEY_LANGUAGE, "system") ?: "system",
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN, true),
            wakeLockDuringTransfer = prefs.getBoolean(KEY_WAKE_LOCK, false),
            saveTreeUri = prefs.getString(KEY_SAVE_TREE, null),
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_DEVICE_NAME, settings.deviceName)
            .putString(KEY_DUPLICATE, settings.duplicatePolicy.name)
            .putInt(KEY_PARALLEL, settings.parallelStreams.coerceIn(1, 5))
            .putString(KEY_LANGUAGE, settings.language)
            .putBoolean(KEY_KEEP_SCREEN, settings.keepScreenOn)
            .putBoolean(KEY_WAKE_LOCK, settings.wakeLockDuringTransfer)
            .putString(KEY_SAVE_TREE, settings.saveTreeUri)
            .apply()
    }

    companion object {
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_DUPLICATE = "duplicate_policy"
        private const val KEY_PARALLEL = "parallel_streams"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_KEEP_SCREEN = "keep_screen_on"
        private const val KEY_WAKE_LOCK = "wake_lock"
        private const val KEY_SAVE_TREE = "save_tree_uri"
    }
}

data class HistoryEntry(
    val id: String,
    val timestampMillis: Long,
    val direction: String, // "send" | "receive"
    val peerName: String,
    val fileName: String,
    val sizeBytes: Long,
    val ok: Boolean,
    val detail: String,
)

class HistoryStore(context: Context) {
    private val file = File(context.filesDir, "history.json")

    companion object {
        // Shared across instances: transfer thread and UI both write history.
        private val lock = Any()
    }

    fun load(): List<HistoryEntry> = synchronized(lock) {
        runCatching {
            if (!file.exists()) return emptyList()
            val array = JSONArray(file.readText())
            (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                HistoryEntry(
                    id = obj.optString("id"),
                    timestampMillis = obj.optLong("time"),
                    direction = obj.optString("direction"),
                    peerName = obj.optString("peer"),
                    fileName = obj.optString("file"),
                    sizeBytes = obj.optLong("size"),
                    ok = obj.optBoolean("ok"),
                    detail = obj.optString("detail"),
                )
            }.sortedByDescending { it.timestampMillis }
        }.getOrDefault(emptyList())
    }

    fun addAll(entries: List<HistoryEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val merged = (entries + loadLocked()).take(MAX_ENTRIES)
            val array = JSONArray()
            merged.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("time", entry.timestampMillis)
                        .put("direction", entry.direction)
                        .put("peer", entry.peerName)
                        .put("file", entry.fileName)
                        .put("size", entry.sizeBytes)
                        .put("ok", entry.ok)
                        .put("detail", entry.detail)
                )
            }
            runCatching {
                val temp = File(file.parentFile, "history.json.tmp")
                temp.writeText(array.toString())
                if (!temp.renameTo(file)) {
                    file.writeText(array.toString())
                    temp.delete()
                }
            }
        }
    }

    private fun loadLocked(): List<HistoryEntry> {
        // Caller already holds the lock; reuse the parsing path without re-locking issues.
        return runCatching {
            if (!file.exists()) return emptyList()
            val array = JSONArray(file.readText())
            (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                HistoryEntry(
                    id = obj.optString("id"),
                    timestampMillis = obj.optLong("time"),
                    direction = obj.optString("direction"),
                    peerName = obj.optString("peer"),
                    fileName = obj.optString("file"),
                    sizeBytes = obj.optLong("size"),
                    ok = obj.optBoolean("ok"),
                    detail = obj.optString("detail"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun clear() = synchronized(lock) { runCatching { file.delete() } }

    companion object {
        private const val MAX_ENTRIES = 500
    }
}

object Format {
    fun size(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return if (value >= 100) "%.0f %s".format(value, units[unit])
        else "%.1f %s".format(value, units[unit])
    }

    fun speed(bytesPerSecond: Long): String =
        if (bytesPerSecond <= 0) "—" else size(bytesPerSecond) + "/s"

    fun eta(seconds: Long): String {
        if (seconds < 0) return "—"
        if (seconds < 60) return "${seconds}s"
        if (seconds < 3600) return "${seconds / 60}m ${seconds % 60}s"
        return "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    }
}
