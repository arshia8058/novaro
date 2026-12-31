package io.github.arshia8058.novaro.platform

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.documentfile.provider.DocumentFile
import io.github.arshia8058.novaro.core.Hashing
import io.github.arshia8058.novaro.core.IncomingSink
import io.github.arshia8058.novaro.core.ManifestFile
import io.github.arshia8058.novaro.data.DuplicatePolicy
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

data class ReceivedItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val modifiedMillis: Long,
    val locationLabel: String,
)

data class ExistingDestination(
    val uri: Uri?,
    val file: File?,
    val sizeBytes: Long,
)

/**
 * Receiver-side storage.
 *
 * Incoming data is staged in an app-private `.part` file (so resume works
 * regardless of destination). Only after SHA-256 verification does [commit]
 * copy it to the final destination:
 *  - a user-chosen SAF folder, if set in settings, or
 *  - Downloads/Novaro via MediaStore (API 29+), or
 *  - public Downloads/Novaro file path (API 26-28).
 */
class ReceivedSink(
    private val context: Context,
    private val duplicatePolicy: DuplicatePolicy,
    private val saveTreeUri: String?,
) : IncomingSink {

    private val stagingDir: File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "staging").apply { mkdirs() }

    private fun partFile(file: ManifestFile): File {
        val safeName = file.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(80)
        // Include the relative path so the same file sent from two folders
        // does not collide in staging; stable across sessions for resume.
        val pathKey = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${file.relativePath}/${file.name}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(12)
        return File(stagingDir, "${file.sha256.take(16)}-$pathKey-$safeName.part")
    }

    override fun existingPartSize(file: ManifestFile): Long =
        partFile(file).let { if (it.exists()) it.length() else 0L }

    override fun openPartAppend(file: ManifestFile, offset: Long): OutputStream =
        FileOutputStream(partFile(file), offset > 0)

    override fun openPartRead(file: ManifestFile): InputStream? =
        partFile(file).let { if (it.exists()) FileInputStream(it) else null }

    override fun discardPart(file: ManifestFile) {
        runCatching { partFile(file).delete() }
    }

    override fun commit(file: ManifestFile): String {
        val part = partFile(file)
        if (!part.exists()) throw IllegalStateException("Staged file missing for ${file.name}")
        val destination = when {
            saveTreeUri != null -> commitToTree(file, part)
            Build.VERSION.SDK_INT >= 29 -> commitToMediaStore(file, part)
            else -> commitToLegacyDownloads(file, part)
        }
        runCatching { part.delete() }
        return destination
    }

    // -- duplicate detection -------------------------------------------------

    /** Existing final file with the same name in the destination, if any. */
    fun findExisting(file: ManifestFile): ExistingDestination? {
        return when {
            saveTreeUri != null -> {
                val dir = navigateTree(file.relativePath, create = false) ?: return null
                val existing = dir.findFile(file.name) ?: return null
                ExistingDestination(existing.uri, null, existing.length())
            }
            Build.VERSION.SDK_INT >= 29 -> {
                val relativePath = mediaStoreRelativePath(file.relativePath)
                var found: ExistingDestination? = null
                runCatching {
                    context.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.SIZE),
                        "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?",
                        arrayOf(relativePath, file.name),
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val id = cursor.getLong(0)
                            found = ExistingDestination(
                                ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                                null,
                                cursor.getLong(1),
                            )
                        }
                    }
                }
                found
            }
            else -> {
                val target = legacyTargetFile(file)
                if (target.exists()) ExistingDestination(null, target, target.length()) else null
            }
        }
    }

    /**
     * True if an identical file (same name, size and SHA-256) is already in
     * the destination. Hashing the existing file is streaming and only done
     * when name+size already match.
     */
    fun isIdenticalDuplicate(file: ManifestFile): Boolean {
        val existing = findExisting(file) ?: return false
        if (existing.sizeBytes != file.size) return false
        val stream = when {
            existing.uri != null -> runCatching {
                context.contentResolver.openInputStream(existing.uri)
            }.getOrNull()
            existing.file != null -> runCatching { FileInputStream(existing.file) }.getOrNull()
            else -> null
        } ?: return false
        return stream.use { Hashing.sha256Hex(it) == file.sha256 }
    }

    // -- destinations ---------------------------------------------------------

    private fun mediaStoreRelativePath(relativeDir: String): String =
        if (relativeDir.isEmpty()) "Download/Novaro/" else "Download/Novaro/$relativeDir/"

    @RequiresApi(29)
    private fun commitToMediaStore(file: ManifestFile, part: File): String {
        val resolver = context.contentResolver
        val existing = findExisting(file)
        var displayName = file.name
        if (existing != null) {
            when (duplicatePolicy) {
                DuplicatePolicy.OVERWRITE -> existing.uri?.let {
                    runCatching { resolver.delete(it, null, null) }
                }
                DuplicatePolicy.RENAME -> displayName = uniqueName(file.name) { candidate ->
                    findExisting(file.copy(name = candidate)) != null
                }
                DuplicatePolicy.SKIP -> throw IllegalStateException("File already exists: ${file.name}")
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, file.mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, mediaStoreRelativePath(file.relativePath))
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create file in Downloads")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                FileInputStream(part).use { input -> input.copyTo(output, 128 * 1024) }
            } ?: throw IllegalStateException("Could not open Downloads file for writing")
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return "Downloads/Novaro/${if (file.relativePath.isEmpty()) "" else file.relativePath + "/"}$displayName"
    }

    private fun legacyTargetFile(file: ManifestFile): File {
        @Suppress("DEPRECATION")
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val base = if (downloads != null && (downloads.exists() || downloads.mkdirs())) {
            File(downloads, "Novaro")
        } else {
            File(context.getExternalFilesDir(null) ?: context.filesDir, "Novaro")
        }
        val dir = if (file.relativePath.isEmpty()) base else File(base, file.relativePath)
        return File(dir, file.name)
    }

    private fun commitToLegacyDownloads(file: ManifestFile, part: File): String {
        var target = legacyTargetFile(file)
        target.parentFile?.mkdirs()
        if (target.exists()) {
            when (duplicatePolicy) {
                DuplicatePolicy.OVERWRITE -> target.delete()
                DuplicatePolicy.RENAME -> {
                    val unique = uniqueName(file.name) { candidate ->
                        File(target.parentFile, candidate).exists()
                    }
                    target = File(target.parentFile, unique)
                }
                DuplicatePolicy.SKIP -> throw IllegalStateException("File already exists: ${file.name}")
            }
        }
        FileInputStream(part).use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output, 128 * 1024) }
        }
        return target.absolutePath
    }

    private fun navigateTree(relativeDir: String, create: Boolean): DocumentFile? {
        val treeUri = saveTreeUri?.let { Uri.parse(it) } ?: return null
        var dir = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (relativeDir.isNotEmpty()) {
            for (segment in relativeDir.split('/').filter { it.isNotBlank() }) {
                val next = dir.findFile(segment)?.takeIf { it.isDirectory }
                    ?: if (create) dir.createDirectory(segment) else null
                dir = next ?: return null
            }
        }
        return dir
    }

    private fun commitToTree(file: ManifestFile, part: File): String {
        val dir = navigateTree(file.relativePath, create = true)
            ?: throw IllegalStateException("Save folder is not accessible")
        var displayName = file.name
        val existing = dir.findFile(file.name)
        if (existing != null) {
            when (duplicatePolicy) {
                DuplicatePolicy.OVERWRITE -> runCatching { existing.delete() }
                DuplicatePolicy.RENAME -> displayName = uniqueName(file.name) { dir.findFile(it) != null }
                DuplicatePolicy.SKIP -> throw IllegalStateException("File already exists: ${file.name}")
            }
        }
        val created = dir.createFile(file.mimeType, displayName)
            ?: throw IllegalStateException("Could not create file in save folder")
        context.contentResolver.openOutputStream(created.uri, "w")?.use { output ->
            FileInputStream(part).use { input -> input.copyTo(output, 128 * 1024) }
        } ?: throw IllegalStateException("Could not open save-folder file for writing")
        return created.uri.toString()
    }

    private fun uniqueName(name: String, exists: (String) -> Boolean): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = "$base ($index)$ext"
            if (!exists(candidate)) return candidate
            index++
        }
    }
}

/** Listing/management of already-received files. */
object ReceivedManager {

    fun list(context: Context, saveTreeUri: String?): List<ReceivedItem> {
        return when {
            saveTreeUri != null -> listTree(context, Uri.parse(saveTreeUri))
            Build.VERSION.SDK_INT >= 29 -> listMediaStore(context)
            else -> listLegacy(context)
        }.sortedByDescending { it.modifiedMillis }
    }

    @RequiresApi(29)
    private fun listMediaStore(context: Context): List<ReceivedItem> {
        val items = mutableListOf<ReceivedItem>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.MIME_TYPE,
                    MediaStore.Downloads.DATE_MODIFIED,
                    MediaStore.Downloads.RELATIVE_PATH,
                ),
                "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf("Download/Novaro%"),
                "${MediaStore.Downloads.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    items.add(
                        ReceivedItem(
                            uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                            name = cursor.getString(1) ?: continue,
                            sizeBytes = cursor.getLong(2),
                            mimeType = cursor.getString(3) ?: "application/octet-stream",
                            modifiedMillis = cursor.getLong(4) * 1000,
                            locationLabel = cursor.getString(5) ?: "Download/Novaro/",
                        )
                    )
                }
            }
        }
        return items
    }

    private fun listTree(context: Context, treeUri: Uri): List<ReceivedItem> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val items = mutableListOf<ReceivedItem>()
        val stack = ArrayDeque<Pair<DocumentFile, String>>()
        stack.add(root to (root.name ?: "Save folder"))
        while (stack.isNotEmpty() && items.size < 1000) {
            val (dir, label) = stack.removeLast()
            runCatching { dir.listFiles() }.getOrDefault(emptyArray()).forEach { child ->
                runCatching {
                    if (child.isDirectory) {
                        stack.add(child to "$label/${child.name}")
                    } else if (child.isFile) {
                        items.add(
                            ReceivedItem(
                                uri = child.uri,
                                name = child.name ?: return@runCatching,
                                sizeBytes = child.length(),
                                mimeType = child.type ?: "application/octet-stream",
                                modifiedMillis = child.lastModified(),
                                locationLabel = label,
                            )
                        )
                    }
                }
            }
        }
        return items
    }

    private fun listLegacy(context: Context): List<ReceivedItem> {
        @Suppress("DEPRECATION")
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val base = File(downloads, "Novaro")
        if (!base.exists()) return emptyList()
        return base.walkTopDown().filter { it.isFile }.take(1000).map { file ->
            ReceivedItem(
                uri = Uri.fromFile(file),
                name = file.name,
                sizeBytes = file.length(),
                mimeType = MediaRepository.mimeFromName(file.name),
                modifiedMillis = file.lastModified(),
                locationLabel = file.parentFile?.absolutePath ?: base.absolutePath,
            )
        }.toList()
    }

    fun delete(context: Context, item: ReceivedItem): Boolean = runCatching {
        when {
            item.uri.scheme == "file" -> File(item.uri.path ?: return false).delete()
            else -> context.contentResolver.delete(item.uri, null, null) > 0
        }
    }.getOrDefault(false)

    fun incompleteParts(context: Context): List<Pair<String, Long>> {
        val staging = File(context.getExternalFilesDir(null) ?: context.filesDir, "staging")
        if (!staging.exists()) return emptyList()
        return staging.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".part") }
            ?.map { it.name to it.length() }
            ?.sortedByDescending { it.second }
            ?: emptyList()
    }

    fun freeSpaceBytes(context: Context): Long = runCatching {
        val path = context.getExternalFilesDir(null) ?: context.filesDir
        StatFs(path.absolutePath).availableBytes
    }.getOrDefault(-1L)
}
