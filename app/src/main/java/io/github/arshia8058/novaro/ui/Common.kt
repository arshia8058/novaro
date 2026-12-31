package io.github.arshia8058.novaro.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.arshia8058.novaro.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovaroTopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            }
        },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
            actionIconContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    )
}

@Composable
fun LoadingBox() {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun EmptyBox(text: String) {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

fun fileIconFor(name: String, mimeType: String): ImageVector {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".apk") || lower.endsWith(".apks") -> Icons.Filled.Android
        mimeType.startsWith("image/") -> Icons.Filled.Image
        mimeType.startsWith("video/") -> Icons.Filled.Movie
        mimeType.startsWith("audio/") -> Icons.Filled.AudioFile
        lower.endsWith(".pdf") -> Icons.Filled.PictureAsPdf
        lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") -> Icons.Filled.FolderZip
        mimeType.startsWith("text/") || lower.endsWith(".doc") || lower.endsWith(".docx") ->
            Icons.Filled.Description
        else -> Icons.Filled.InsertDriveFile
    }
}

@Composable
fun FileThumb(bitmap: Bitmap?, name: String, mimeType: String, size: Int = 48) {
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            Modifier.size(size.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                fileIconFor(name, mimeType),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size((size * 0.55).dp),
            )
        }
    }
}

/** One selectable file/app row. */
@Composable
fun SelectableRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onToggle: () -> Unit,
    thumb: @Composable () -> Unit,
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().clickable { onToggle() },
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            thumb()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary,
                    checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                    uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

private val bitmapCache = android.util.LruCache<String, Bitmap>(64)

/** Loads a bitmap off the main thread, keyed by [key], with a small cache so
 *  scrolling rows back into view does not re-decode icons/thumbnails. */
@Composable
fun rememberBitmap(key: Any?, loader: suspend () -> Bitmap?): Bitmap? {
    val cacheKey = key?.toString()
    val bitmap by produceState<Bitmap?>(
        initialValue = cacheKey?.let { bitmapCache.get(it) }, key
    ) {
        if (value == null) {
            value = withContext(Dispatchers.IO) { runCatching { loader() }.getOrNull() }
            val loaded = value
            if (cacheKey != null && loaded != null) bitmapCache.put(cacheKey, loaded)
        }
    }
    return bitmap
}

fun hasPermissions(context: Context, permissions: List<String>): Boolean =
    permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

/**
 * Permission gate with an explanation. Never crashes on denial; shows the
 * explanation + grant button, and [deniedContent] fallback when provided.
 */
@Composable
fun PermissionGate(
    permissions: List<String>,
    explanation: String,
    anyOf: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    fun check(): Boolean =
        if (anyOf) permissions.any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        } else hasPermissions(context, permissions)
    var granted by remember(permissions, anyOf) { mutableStateOf(check()) }
    var asked by remember(permissions) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        granted = check()
        asked = true
    }
    // Re-check when returning from system Settings where the user may have
    // granted the permission manually.
    val lifecycleOwner = context as? androidx.lifecycle.LifecycleOwner
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, permissions, anyOf) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) granted = check()
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }
    if (granted || permissions.isEmpty()) {
        content()
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    stringResource(R.string.permission_needed),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.size(8.dp))
                Text(explanation, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (asked) {
                    Spacer(Modifier.size(8.dp))
                    Text(
                        stringResource(R.string.permission_denied_note),
                        color = MaterialTheme.colorScheme.tertiary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.size(14.dp))
                Button(onClick = { launcher.launch(permissions.toTypedArray()) }) {
                    Text(stringResource(R.string.permission_grant))
                }
            }
        }
    }
}

object PermissionSets {
    fun mediaImages(): List<String> = when {
        Build.VERSION.SDK_INT >= 33 -> listOf(android.Manifest.permission.READ_MEDIA_IMAGES)
        else -> listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun mediaVideo(): List<String> = when {
        Build.VERSION.SDK_INT >= 33 -> listOf(android.Manifest.permission.READ_MEDIA_VIDEO)
        else -> listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun mediaAudio(): List<String> = when {
        Build.VERSION.SDK_INT >= 33 -> listOf(android.Manifest.permission.READ_MEDIA_AUDIO)
        else -> listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun mediaAll(): List<String> = when {
        Build.VERSION.SDK_INT >= 33 -> listOf(
            android.Manifest.permission.READ_MEDIA_IMAGES,
            android.Manifest.permission.READ_MEDIA_VIDEO,
            android.Manifest.permission.READ_MEDIA_AUDIO,
        )
        else -> listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun nearbyWifi(): List<String> = when {
        Build.VERSION.SDK_INT >= 33 -> listOf(android.Manifest.permission.NEARBY_WIFI_DEVICES)
        else -> listOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /** Saving to public Downloads on API 26-28 needs write access. */
    fun legacyStorage(): List<String> =
        if (Build.VERSION.SDK_INT <= 28) listOf(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) else emptyList()

    fun notifications(): List<String> =
        if (Build.VERSION.SDK_INT >= 33) listOf(android.Manifest.permission.POST_NOTIFICATIONS)
        else emptyList()
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, modifier = modifier) { Text(text) }
}
