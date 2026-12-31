package io.github.arshia8058.novaro.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.arshia8058.novaro.R
import io.github.arshia8058.novaro.data.Format
import io.github.arshia8058.novaro.platform.AppsRepository
import io.github.arshia8058.novaro.platform.InstalledApp
import io.github.arshia8058.novaro.platform.MediaItem
import io.github.arshia8058.novaro.platform.MediaKind
import io.github.arshia8058.novaro.platform.MediaRepository
import io.github.arshia8058.novaro.platform.PickedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SendTab { APPS, IMAGES, VIDEOS, MUSIC, FILES, RECENT }

@Composable
fun SendScreen(
    selection: Map<String, PickedFile>,
    onToggle: (PickedFile) -> Unit,
    onSelectMany: (List<PickedFile>) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    var tab by remember { mutableStateOf(SendTab.APPS) }
    var query by remember { mutableStateOf("") }
    val totalSize = selection.values.sumOf { it.sizeBytes }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.home_send), onBack = onBack) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.selected_count, selection.size, Format.size(totalSize)),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onContinue, enabled = selection.isNotEmpty()) {
                        Text(stringResource(R.string.action_continue))
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SendTab.entries.forEach { entry ->
                    FilterChip(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        label = {
                            Text(
                                stringResource(
                                    when (entry) {
                                        SendTab.APPS -> R.string.tab_apps
                                        SendTab.IMAGES -> R.string.tab_images
                                        SendTab.VIDEOS -> R.string.tab_videos
                                        SendTab.MUSIC -> R.string.tab_music
                                        SendTab.FILES -> R.string.tab_files
                                        SendTab.RECENT -> R.string.tab_recent
                                    }
                                )
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
            when (tab) {
                SendTab.APPS -> AppsTab(query, selection, onToggle, onSelectMany)
                SendTab.IMAGES -> MediaTab(MediaKind.IMAGES, PermissionSets.mediaImages(), query, selection, onToggle, onSelectMany)
                SendTab.VIDEOS -> MediaTab(MediaKind.VIDEOS, PermissionSets.mediaVideo(), query, selection, onToggle, onSelectMany)
                SendTab.MUSIC -> MediaTab(MediaKind.AUDIO, PermissionSets.mediaAudio(), query, selection, onToggle, onSelectMany)
                SendTab.FILES -> FilesTab(query, selection, onToggle, onSelectMany)
                SendTab.RECENT -> MediaTab(MediaKind.RECENT, PermissionSets.mediaAll(), query, selection, onToggle, onSelectMany)
            }
        }
    }
}

@Composable
private fun AppsTab(
    query: String,
    selection: Map<String, PickedFile>,
    onToggle: (PickedFile) -> Unit,
    onSelectMany: (List<PickedFile>) -> Unit,
) {
    val context = LocalContext.current
    var gamesOnly by remember { mutableStateOf(false) }
    var showSystem by remember { mutableStateOf(false) }
    val appsState by produceState<List<InstalledApp>?>(initialValue = null, showSystem) {
        value = withContext(Dispatchers.IO) {
            runCatching { AppsRepository.listInstalledApps(context, showSystem) }.getOrDefault(emptyList())
        }
    }
    val apps = appsState
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.games_only), Modifier.weight(1f))
            Switch(
                checked = gamesOnly,
                onCheckedChange = { gamesOnly = it },
                colors = SwitchDefaults.colors(checkedThumbColor = MaterialTheme.colorScheme.onPrimary, checkedTrackColor = MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.size(16.dp))
            Text(stringResource(R.string.show_system_apps))
            Switch(
                checked = showSystem,
                onCheckedChange = { showSystem = it },
                colors = SwitchDefaults.colors(checkedThumbColor = MaterialTheme.colorScheme.onPrimary, checkedTrackColor = MaterialTheme.colorScheme.primary),
            )
        }
        if (apps == null) {
            LoadingBox()
            return@Column
        }
        val filtered = apps.filter {
            (!gamesOnly || it.isGame) &&
                (query.isBlank() || it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            TextButton(onClick = { onSelectMany(filtered.map { it.toPicked() }) }) {
                Text(stringResource(R.string.select_all))
            }
        }
        if (filtered.isEmpty()) {
            EmptyBox(stringResource(R.string.empty_list))
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    val picked = app.toPicked()
                    SelectableRow(
                        title = app.label,
                        subtitle = buildString {
                            append(Format.size(app.sizeBytes))
                            if (app.versionName.isNotBlank()) append(" · v${app.versionName}")
                            if (app.splitCount > 0) {
                                append(" · ")
                                append(stringResource(R.string.app_splits, app.splitCount))
                            }
                        },
                        selected = selection.containsKey(picked.key),
                        onToggle = { onToggle(picked) },
                    ) {
                        val icon = rememberBitmap(app.packageName) {
                            AppsRepository.loadIcon(context, app.packageName)
                        }
                        FileThumb(icon, app.label, "application/vnd.android.package-archive")
                    }
                }
                item { Spacer(Modifier.size(16.dp)) }
            }
        }
    }
}

private fun InstalledApp.toPicked(): PickedFile = PickedFile(
    name = label,
    sizeBytes = sizeBytes,
    mimeType = "application/octet-stream",
    appPackage = packageName,
)

@Composable
private fun MediaTab(
    kind: MediaKind,
    permissions: List<String>,
    query: String,
    selection: Map<String, PickedFile>,
    onToggle: (PickedFile) -> Unit,
    onSelectMany: (List<PickedFile>) -> Unit,
) {
    val context = LocalContext.current
    PermissionGate(
        permissions = permissions,
        explanation = stringResource(R.string.permission_media_explain),
        // RECENT asks for images+video+audio; any one of them is enough.
        anyOf = permissions.size > 1,
    ) {
        val itemsState by produceState<List<MediaItem>?>(initialValue = null, kind) {
            value = withContext(Dispatchers.IO) {
                runCatching { MediaRepository.query(context, kind) }.getOrDefault(emptyList())
            }
        }
        val items = itemsState
        if (items == null) {
            LoadingBox()
            return@PermissionGate
        }
        val filtered = items.filter {
            query.isBlank() || it.name.contains(query, ignoreCase = true)
        }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                TextButton(onClick = { onSelectMany(filtered.map { it.toPicked() }) }) {
                    Text(stringResource(R.string.select_all))
                }
            }
            if (filtered.isEmpty()) {
                EmptyBox(stringResource(R.string.empty_list))
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.uri.toString() }) { item ->
                        val picked = item.toPicked()
                        SelectableRow(
                            title = item.name,
                            subtitle = Format.size(item.sizeBytes) +
                                if (item.durationMs > 0) " · ${Format.eta(item.durationMs / 1000)}" else "",
                            selected = selection.containsKey(picked.key),
                            onToggle = { onToggle(picked) },
                        ) {
                            val thumb = if (kind == MediaKind.IMAGES || kind == MediaKind.VIDEOS) {
                                rememberBitmap(item.uri.toString()) {
                                    MediaRepository.loadThumbnail(context, item.uri)
                                }
                            } else null
                            FileThumb(thumb, item.name, item.mimeType)
                        }
                    }
                    item { Spacer(Modifier.size(16.dp)) }
                }
            }
        }
    }
}

private fun MediaItem.toPicked(relativeDir: String = ""): PickedFile = PickedFile(
    name = name,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    relativeDir = relativeDir,
    uri = uri,
)

@Composable
private fun FilesTab(
    query: String,
    selection: Map<String, PickedFile>,
    onToggle: (PickedFile) -> Unit,
    onSelectMany: (List<PickedFile>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pickedDocuments by remember { mutableStateOf<List<PickedFile>>(emptyList()) }
    var walking by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        scope.launch {
            val described = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    runCatching { MediaRepository.describeUri(context, uri) }
                        .getOrNull()?.toPicked()
                }
            }
            pickedDocuments = (pickedDocuments + described).distinctBy { it.key }
            onSelectMany(described)
        }
    }
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            walking = true
            scope.launch {
                val entries = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    runCatching { MediaRepository.walkFolder(context, treeUri) }
                        .getOrDefault(emptyList())
                }
                val picked = entries.map { it.item.toPicked(it.relativeDir) }
                pickedDocuments = (pickedDocuments + picked).distinctBy { it.key }
                onSelectMany(picked)
                walking = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(onClick = { filePicker.launch(arrayOf("*/*")) }, Modifier.weight(1f)) {
                Icon(Icons.Filled.UploadFile, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.pick_files))
            }
            SecondaryButton(
                text = stringResource(R.string.pick_folder),
                onClick = { folderPicker.launch(null) },
                modifier = Modifier.weight(1f),
            )
        }
        if (walking) LoadingBox()

        // Manually picked files always work without media permission and
        // stay visible/deselectable even if it is denied.
        if (pickedDocuments.isNotEmpty()) {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 240.dp).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(pickedDocuments, key = { it.key }) { picked ->
                    SelectableRow(
                        title = picked.name,
                        subtitle = Format.size(picked.sizeBytes) +
                            if (picked.relativeDir.isNotEmpty()) " · ${picked.relativeDir}" else "",
                        selected = selection.containsKey(picked.key),
                        onToggle = { onToggle(picked) },
                    ) {
                        FileThumb(null, picked.name, picked.mimeType)
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
        }

        // Documents from MediaStore (PDF/ZIP/APK/office) need media permission.
        PermissionGate(
            permissions = PermissionSets.mediaAll(),
            explanation = stringResource(R.string.permission_media_explain),
            anyOf = true,
        ) {
            val docsState by produceState<List<MediaItem>?>(initialValue = null) {
                value = withContext(Dispatchers.IO) {
                    runCatching { MediaRepository.query(context, MediaKind.DOCUMENTS) }
                        .getOrDefault(emptyList())
                }
            }
            val docs = docsState
            val pickedKeys = pickedDocuments.map { it.key }.toSet()
            val all = (docs?.map { it.toPicked() } ?: emptyList())
                .filter { it.key !in pickedKeys }
                .distinctBy { it.key }
                .filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    TextButton(onClick = { onSelectMany(all) }) {
                        Text(stringResource(R.string.select_all))
                    }
                }
                if (docs == null) {
                    LoadingBox()
                } else if (all.isEmpty()) {
                    EmptyBox(stringResource(R.string.empty_list))
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(all, key = { it.key }) { picked ->
                            SelectableRow(
                                title = picked.name,
                                subtitle = Format.size(picked.sizeBytes) +
                                    if (picked.relativeDir.isNotEmpty()) " · ${picked.relativeDir}" else "",
                                selected = selection.containsKey(picked.key),
                                onToggle = { onToggle(picked) },
                            ) {
                                FileThumb(null, picked.name, picked.mimeType)
                            }
                        }
                        item { Spacer(Modifier.size(16.dp)) }
                    }
                }
            }
        }
    }
}
