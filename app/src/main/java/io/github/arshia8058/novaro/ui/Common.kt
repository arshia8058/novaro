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
            containerColor = NovaroColors.Background,
            titleContentColor = NovaroColors.TextPrimary,
            navigationIconContentColor = NovaroColors.TextPrimary,
            actionIconContentColor = NovaroColors.TextPrimary,
        ),
    )
}

@Composable
fun LoadingBox() {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = NovaroColors.Neon)
    }
}

@Composable
fun EmptyBox(text: String) {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(text, color = NovaroColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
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
                .background(NovaroColors.SurfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                fileIconFor(name, mimeType),
                contentDescription = null,
                tint = NovaroColors.Neon,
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
        color = if (selected) NovaroColors.SurfaceVariant else NovaroColors.Surface,
        shape = RoundedCornerShape(16.dp),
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
                    color = NovaroColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = NovaroColors.Neon,
                    checkmarkColor = NovaroColors.OnNeon,
                    uncheckedColor = NovaroColors.TextSecondary,
                ),
            )
        }
    }
}

/** Loads a bitmap off the main thread, keyed by [key]. Null while loading/failed. */
@Composable
fun rememberBitmap(key: Any?, loader: suspend () -> Bitmap?): Bitmap? {
    val bitmap by produceState<Bitmap?>(initialValue = null, key) {
        value = withContext(Dispatchers.IO) { runCatching { loader() }.getOrNull() }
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
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember(permissions) { mutableStateOf(hasPermissions(context, permissions)) }
    var asked by remember(permissions) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        granted = result.values.all { it } || hasPermissions(context, permissions)
        asked = true
    }
    LaunchedEffect(permissions) {
        granted = hasPermissions(context, permissions)
    }
    if (granted || permissions.isEmpty()) {
        content()
    } else {
        Surface(
            color = NovaroColors.Surface,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    stringResource(R.string.permission_needed),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.size(8.dp))
                Text(explanation, color = NovaroColors.TextSecondary)
                if (asked) {
                    Spacer(Modifier.size(8.dp))
                    Text(
                        stringResource(R.string.permission_denied_note),
                        color = NovaroColors.Warning,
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

    fun notifications(): List<String> =
        if (Build.VERSION.SDK_INT >= 33) listOf(android.Manifest.permission.POST_NOTIFICATIONS)
        else emptyList()
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, modifier = modifier) { Text(text) }
}
