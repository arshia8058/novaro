package io.github.arshia8058.novaro.platform

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.documentfile.provider.DocumentFile

enum class MediaKind { IMAGES, VIDEOS, AUDIO, DOCUMENTS, RECENT }

data class MediaItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val dateAddedSeconds: Long,
    val durationMs: Long = 0,
)

object MediaRepository {

    fun query(context: Context, kind: MediaKind, limit: Int = 500): List<MediaItem> {
        val (collection, projection, selection, selectionArgs) = when (kind) {
            MediaKind.IMAGES -> QuerySpec(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                baseProjection(extra = null),
                null, null,
            )
            MediaKind.VIDEOS -> QuerySpec(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                baseProjection(extra = MediaStore.Video.Media.DURATION),
                null, null,
            )
            MediaKind.AUDIO -> QuerySpec(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                baseProjection(extra = MediaStore.Audio.Media.DURATION),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.DURATION} > 0",
                null,
            )
            MediaKind.DOCUMENTS -> QuerySpec(
                MediaStore.Files.getContentUri("external"),
                baseProjection(extra = null),
                documentSelection(),
                documentArgs(),
            )
            MediaKind.RECENT -> QuerySpec(
                MediaStore.Files.getContentUri("external"),
                baseProjection(extra = null),
                "${MediaStore.Files.FileColumns.SIZE} > 0",
                null,
            )
        }

        val items = mutableListOf<MediaItem>()
        runCatching {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val durationCol = cursor.getColumnIndex("duration")
                while (cursor.moveToNext() && items.size < limit) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0 && kind != MediaKind.IMAGES) continue
                    items.add(
                        MediaItem(
                            uri = ContentUris.withAppendedId(collection, id),
                            name = name,
                            sizeBytes = size,
                            mimeType = cursor.getString(mimeCol) ?: "application/octet-stream",
                            dateAddedSeconds = cursor.getLong(dateCol),
                            durationMs = if (durationCol >= 0) cursor.getLong(durationCol) else 0,
                        )
                    )
                }
            }
        }
        return items
    }

    private data class QuerySpec(
        val collection: Uri,
        val projection: Array<String>,
        val selection: String?,
        val args: Array<String>?,
    )

    private fun baseProjection(extra: String?): Array<String> {
        val columns = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_ADDED,
        )
        if (extra != null) columns.add(extra)
        return columns.toTypedArray()
    }

    private fun documentSelection(): String {
        val mimeColumn = MediaStore.Files.FileColumns.MIME_TYPE
        return DOCUMENT_MIMES.joinToString(" OR ") { "$mimeColumn = ?" }
    }

    private fun documentArgs(): Array<String> = DOCUMENT_MIMES.toTypedArray()

    private val DOCUMENT_MIMES = listOf(
        "application/pdf",
        "application/zip",
        "application/x-rar-compressed",
        "application/vnd.rar",
        "application/x-7z-compressed",
        "application/vnd.android.package-archive",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "text/plain",
    )

    /** Thumbnail via the official API 29+ loader; null on older versions/failure. */
    fun loadThumbnail(context: Context, uri: Uri, sizePx: Int = 128): Bitmap? {
        if (Build.VERSION.SDK_INT < 29) return null
        return runCatching {
            context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
        }.getOrNull()
    }

    /** Display name/size/mime for an arbitrary content URI (SAF, share sheet). */
    fun describeUri(context: Context, uri: Uri): MediaItem? {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameCol >= 0) name = cursor.getString(nameCol)
                    if (sizeCol >= 0 && !cursor.isNull(sizeCol)) size = cursor.getLong(sizeCol)
                }
            }
        }
        val resolvedName = name
            ?: runCatching { DocumentFile.fromSingleUri(context, uri)?.name }.getOrNull()
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: return null
        if (size < 0) {
            size = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull()?.takeIf { it >= 0 } ?: 0L
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ?: mimeFromName(resolvedName)
        return MediaItem(uri, resolvedName, size, mime, System.currentTimeMillis() / 1000)
    }

    data class FolderEntry(val item: MediaItem, val relativeDir: String)

    /** Recursive SAF folder walk preserving relative paths. Bounded and defensive. */
    fun walkFolder(context: Context, treeUri: Uri, maxFiles: Int = 10_000): List<FolderEntry> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val rootName = root.name ?: "Folder"
        val result = mutableListOf<FolderEntry>()
        val stack = ArrayDeque<Pair<DocumentFile, String>>()
        stack.add(root to rootName)
        while (stack.isNotEmpty() && result.size < maxFiles) {
            val (dir, relativeDir) = stack.removeLast()
            val children = runCatching { dir.listFiles() }.getOrDefault(emptyArray())
            for (child in children) {
                if (result.size >= maxFiles) break
                runCatching {
                    if (child.isDirectory) {
                        stack.add(child to "$relativeDir/${child.name ?: "folder"}")
                    } else if (child.isFile) {
                        val name = child.name ?: return@runCatching
                        result.add(
                            FolderEntry(
                                item = MediaItem(
                                    uri = child.uri,
                                    name = name,
                                    sizeBytes = child.length(),
                                    mimeType = child.type ?: mimeFromName(name),
                                    dateAddedSeconds = child.lastModified() / 1000,
                                ),
                                relativeDir = relativeDir,
                            )
                        )
                    }
                }
            }
        }
        return result.sortedBy { it.relativeDir + "/" + it.item.name }
    }

    fun mimeFromName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "apk" -> "application/vnd.android.package-archive"
                "apks" -> "application/octet-stream"
                "rar" -> "application/vnd.rar"
                else -> "application/octet-stream"
            }
    }
}
