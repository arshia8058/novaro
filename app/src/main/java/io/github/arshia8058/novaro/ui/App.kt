package io.github.arshia8058.novaro.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.arshia8058.novaro.R
import io.github.arshia8058.novaro.data.AppSettings
import io.github.arshia8058.novaro.data.DuplicatePolicy
import io.github.arshia8058.novaro.data.Format
import io.github.arshia8058.novaro.data.HistoryStore
import io.github.arshia8058.novaro.data.SettingsStore
import io.github.arshia8058.novaro.platform.AppInstaller
import io.github.arshia8058.novaro.platform.InstallEvents
import io.github.arshia8058.novaro.platform.PickedFile
import io.github.arshia8058.novaro.platform.ReceivedItem
import io.github.arshia8058.novaro.platform.ReceivedManager
import io.github.arshia8058.novaro.platform.TransferManager
import io.github.arshia8058.novaro.platform.TransferPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

enum class Screen { HOME, SEND, DEVICES, RECEIVE, TRANSFER, HISTORY, RECEIVED, SETTINGS, ABOUT }

/** Files arriving from the Android share sheet. */
object ShareIntake {
    var pending: List<PickedFile>? = null
}

@Composable
fun NovaroApp() {
    val context = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    val selection = remember { mutableStateMapOf<String, PickedFile>() }
    val transferState by TransferManager.state.collectAsState()
    val installEvent by InstallEvents.last.collectAsState()
    val settingsStore = remember { SettingsStore(context) }
    var settings by remember { mutableStateOf(settingsStore.load()) }

    // Ask for notification permission once; denial never blocks transfers,
    // it only hides the progress notification.
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            !hasPermissions(context, PermissionSets.notifications())
        ) {
            notificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Share-sheet intake.
    LaunchedEffect(Unit) {
        ShareIntake.pending?.let { shared ->
            ShareIntake.pending = null
            shared.forEach { selection[it.key] = it }
            if (shared.isNotEmpty()) screen = Screen.SEND
        }
    }

    // Keep screen on during transfer when enabled.
    LaunchedEffect(transferState.isActive, settings.keepScreenOn) {
        val activity = context as? Activity
        if (activity != null) {
            if (transferState.isActive && settings.keepScreenOn) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    // Install results as a toast (system UI handles confirmation itself).
    LaunchedEffect(installEvent) {
        installEvent?.let { event ->
            Toast.makeText(context, event.message, Toast.LENGTH_LONG).show()
            InstallEvents.clear()
        }
    }

    BackHandler(enabled = screen != Screen.HOME) {
        screen = when (screen) {
            Screen.DEVICES -> Screen.SEND
            Screen.TRANSFER -> if (transferState.isActive) Screen.TRANSFER else Screen.HOME
            else -> Screen.HOME
        }
    }

    NovaroTheme {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    settings = settings,
                    onSend = { screen = Screen.SEND },
                    onReceive = { screen = Screen.RECEIVE },
                    onNavigate = { screen = it },
                )
                Screen.SEND -> SendScreen(
                    selection = selection,
                    onToggle = { picked ->
                        if (selection.containsKey(picked.key)) selection.remove(picked.key)
                        else selection[picked.key] = picked
                    },
                    onSelectMany = { list -> list.forEach { selection[it.key] = it } },
                    onBack = { screen = Screen.HOME },
                    onContinue = { screen = Screen.DEVICES },
                )
                Screen.DEVICES -> DevicesScreen(
                    onBack = { screen = Screen.SEND },
                    onConnect = { info ->
                        TransferManager.startSend(selection.values.toList(), info)
                        screen = Screen.TRANSFER
                    },
                )
                Screen.RECEIVE -> ReceiveScreen(
                    state = transferState,
                    onBack = {
                        if (transferState.phase == TransferPhase.LISTENING) {
                            TransferManager.stopReceiving()
                        }
                        screen = Screen.HOME
                    },
                    onTransferStarted = { screen = Screen.TRANSFER },
                )
                Screen.TRANSFER -> TransferScreen(
                    state = transferState,
                    onDone = {
                        TransferManager.reset()
                        selection.clear()
                        screen = Screen.HOME
                    },
                    onOpenReceived = {
                        TransferManager.reset()
                        screen = Screen.RECEIVED
                    },
                )
                Screen.HISTORY -> HistoryScreen(onBack = { screen = Screen.HOME })
                Screen.RECEIVED -> ReceivedScreen(
                    settings = settings,
                    onBack = { screen = Screen.HOME },
                )
                Screen.SETTINGS -> SettingsScreen(
                    settings = settings,
                    onSettingsChange = { updated ->
                        settings = updated
                        settingsStore.save(updated)
                    },
                    onBack = { screen = Screen.HOME },
                )
                Screen.ABOUT -> AboutScreen(onBack = { screen = Screen.HOME })
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

@Composable
private fun HomeScreen(
    settings: AppSettings,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onNavigate: (Screen) -> Unit,
) {
    val context = LocalContext.current
    val history by produceState<List<io.github.arshia8058.novaro.data.HistoryEntry>>(initialValue = emptyList()) {
        value = withContext(Dispatchers.IO) {
            runCatching { HistoryStore(context).load().take(4) }.getOrDefault(emptyList())
        }
    }
    Scaffold(
        topBar = { NovaroTopBar("Novaro") },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = true,
                    onClick = { },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_home)) },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { onNavigate(Screen.HISTORY) },
                    icon = { Icon(Icons.Filled.History, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_history)) },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { onNavigate(Screen.RECEIVED) },
                    icon = { Icon(Icons.Filled.Download, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_received)) },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { onNavigate(Screen.SETTINGS) },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_settings)) },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { onNavigate(Screen.ABOUT) },
                    icon = { Icon(Icons.Filled.Info, contentDescription = null) },
                    label = { Text(stringResource(R.string.nav_about)) },
                )
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.size(24.dp))
            Text(
                settings.deviceName,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.size(28.dp))

            // The two main actions, side by side like other transfer apps.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onSend,
                    modifier = Modifier.weight(1f).height(112.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            stringResource(R.string.home_send),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                OutlinedButton(
                    onClick = onReceive,
                    modifier = Modifier.weight(1f).height(112.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            stringResource(R.string.home_receive),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(R.string.home_send_sub) + " · " + stringResource(R.string.home_receive_sub),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )

            if (history.isNotEmpty()) {
                Spacer(Modifier.size(36.dp))
                Text(
                    stringResource(R.string.history_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(4.dp))
                history.forEach { entry ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (entry.direction == "send") Icons.Filled.ArrowUpward
                            else Icons.Filled.ArrowDownward,
                            contentDescription = null,
                            tint = if (entry.ok) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.fileName, maxLines = 1)
                            Text(
                                "${entry.peerName} · ${Format.size(entry.sizeBytes)}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
            Spacer(Modifier.size(24.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// History
// ---------------------------------------------------------------------------

@Composable
private fun HistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    val history by produceState<List<io.github.arshia8058.novaro.data.HistoryEntry>>(initialValue = emptyList(), refresh) {
        value = withContext(Dispatchers.IO) {
            runCatching { HistoryStore(context).load() }.getOrDefault(emptyList())
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NovaroTopBar(stringResource(R.string.history_title), onBack = onBack) {
                if (history.isNotEmpty()) {
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { HistoryStore(context).clear() }
                            refresh++
                        }
                    }) {
                        Text(stringResource(R.string.action_clear))
                    }
                }
            }
        },
    ) { padding ->
        if (history.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding)) {
                EmptyBox(stringResource(R.string.history_empty))
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Spacer(Modifier.size(8.dp)) }
                items(history, key = { it.id }) { entry ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (entry.direction == "send") Icons.Filled.ArrowUpward
                                else Icons.Filled.ArrowDownward,
                                contentDescription = null,
                                tint = if (entry.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(entry.fileName, maxLines = 1)
                                Text(
                                    buildString {
                                        append(
                                            if (entry.direction == "send") stringResource(R.string.history_sent)
                                            else stringResource(R.string.history_received)
                                        )
                                        append(" · ${entry.peerName} · ${Format.size(entry.sizeBytes)}")
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                        .format(Date(entry.timestampMillis)),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (!entry.ok && entry.detail.isNotBlank()) {
                                    Text(
                                        entry.detail,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                    )
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.size(16.dp)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Received files
// ---------------------------------------------------------------------------

@Composable
private fun ReceivedScreen(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val installAllowUnknown = stringResource(R.string.install_allow_unknown)
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var installTarget by remember { mutableStateOf<ReceivedItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ReceivedItem?>(null) }

    val data by produceState<Triple<List<ReceivedItem>, List<Pair<String, Long>>, Long>?>(
        initialValue = null, refresh, settings.saveTreeUri
    ) {
        value = withContext(Dispatchers.IO) {
            Triple(
                runCatching { ReceivedManager.list(context, settings.saveTreeUri) }.getOrDefault(emptyList()),
                runCatching { ReceivedManager.incompleteParts(context) }.getOrDefault(emptyList()),
                ReceivedManager.freeSpaceBytes(context),
            )
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.received_title), onBack = onBack) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            if (data == null) {
                LoadingBox()
                return@Column
            }
            val (items, incomplete, free) = data!!
            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(
                    R.string.received_total,
                    items.size,
                    Format.size(items.sumOf { it.sizeBytes }),
                    if (free >= 0) Format.size(free) else "?",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(12.dp))
            if (items.isEmpty() && incomplete.isEmpty()) {
                EmptyBox(stringResource(R.string.received_empty))
            }
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items, key = { it.uri.toString() }) { item ->
                    val isApp = item.name.endsWith(".apk", true) || item.name.endsWith(".apks", true)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FileThumb(null, item.name, item.mimeType)
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1)
                                Text(
                                    "${Format.size(item.sizeBytes)} · ${item.locationLabel}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                )
                            }
                            if (isApp) {
                                IconButton(onClick = { installTarget = item }) {
                                    Icon(
                                        Icons.Filled.InstallMobile,
                                        contentDescription = stringResource(R.string.action_install),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            IconButton(onClick = { openReceived(context, item) }) {
                                Icon(
                                    Icons.Filled.OpenInNew,
                                    contentDescription = stringResource(R.string.action_open),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { shareReceived(context, item) }) {
                                Icon(
                                    Icons.Filled.Share,
                                    contentDescription = stringResource(R.string.action_share),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { deleteTarget = item }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.action_delete),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (incomplete.isNotEmpty()) {
                    item {
                        Spacer(Modifier.size(12.dp))
                        Text(
                            stringResource(R.string.received_incomplete),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    items(incomplete, key = { it.first }) { (name, size) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            Text(Format.size(size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                item { Spacer(Modifier.size(16.dp)) }
            }
        }
    }

    installTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { installTarget = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text(stringResource(R.string.install_warning_title)) },
            text = { Text("${item.name}\n\n${stringResource(R.string.install_warning_body)}") },
            confirmButton = {
                Button(onClick = {
                    installTarget = null
                    scope.launch {
                        val message = withContext(Dispatchers.IO) {
                            runCatching {
                                if (!AppInstaller.canRequestInstalls(context)) {
                                    throw IllegalStateException(installAllowUnknown)
                                }
                                if (item.name.endsWith(".apks", true)) {
                                    val bundle = AppInstaller.extractBundle(context, item.uri)
                                    try {
                                        AppInstaller.installApkFiles(context, bundle.apkFiles)
                                    } finally {
                                        // PackageInstaller copied the bytes already.
                                        bundle.apkFiles.firstOrNull()?.parentFile
                                            ?.let { runCatching { it.deleteRecursively() } }
                                    }
                                } else {
                                    AppInstaller.installSingleApk(context, item.uri, item.name)
                                }
                                null
                            }.exceptionOrNull()?.message
                        }
                        if (message != null) {
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            if (!AppInstaller.canRequestInstalls(context)) {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            Uri.parse("package:${context.packageName}"),
                                        )
                                    )
                                }
                            }
                        }
                    }
                }) {
                    Text(stringResource(R.string.action_install))
                }
            },
            dismissButton = {
                TextButton(onClick = { installTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    deleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text(item.name) },
            confirmButton = {
                Button(onClick = {
                    deleteTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { ReceivedManager.delete(context, item) }
                        refresh++
                    }
                }) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun shareableUri(context: android.content.Context, item: ReceivedItem): Uri {
    return if (item.uri.scheme == "file") {
        runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(item.uri.path ?: ""),
            )
        }.getOrDefault(item.uri)
    } else {
        item.uri
    }
}

private fun openReceived(context: android.content.Context, item: ReceivedItem) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(shareableUri(context, item), item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(context, it.message ?: "No app can open this file", Toast.LENGTH_SHORT).show()
    }
}

private fun shareReceived(context: android.content.Context, item: ReceivedItem) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, shareableUri(context, item))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, item.name))
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@Composable
private fun SettingsScreen(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var deviceName by remember(settings.deviceName) { mutableStateOf(settings.deviceName) }
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            onSettingsChange(settings.copy(saveTreeUri = uri.toString()))
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.settings_title), onBack = onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.size(12.dp))
            OutlinedTextField(
                value = deviceName,
                onValueChange = { deviceName = it },
                label = { Text(stringResource(R.string.settings_device_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                    focusedLabelColor = MaterialTheme.colorScheme.primary,
                    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
            if (deviceName != settings.deviceName && deviceName.isNotBlank()) {
                Spacer(Modifier.size(8.dp))
                Button(onClick = { onSettingsChange(settings.copy(deviceName = deviceName.trim())) }) {
                    Text(stringResource(R.string.action_done))
                }
            }

            Spacer(Modifier.size(26.dp))
            Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "system" to stringResource(R.string.settings_language_system),
                    "fa" to "فارسی",
                    "en" to "English",
                ).forEach { (code, label) ->
                    FilterChip(
                        selected = settings.language == code,
                        onClick = {
                            onSettingsChange(settings.copy(language = code))
                            (context as? Activity)?.recreate()
                        },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }

            Spacer(Modifier.size(26.dp))
            Text(stringResource(R.string.settings_duplicate), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    DuplicatePolicy.RENAME to R.string.settings_duplicate_rename,
                    DuplicatePolicy.SKIP to R.string.settings_duplicate_skip,
                    DuplicatePolicy.OVERWRITE to R.string.settings_duplicate_overwrite,
                ).forEach { (policy, labelRes) ->
                    FilterChip(
                        selected = settings.duplicatePolicy == policy,
                        onClick = { onSettingsChange(settings.copy(duplicatePolicy = policy)) },
                        label = { Text(stringResource(labelRes)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }

            Spacer(Modifier.size(26.dp))
            Text(
                stringResource(R.string.settings_parallel, settings.parallelStreams),
                style = MaterialTheme.typography.titleMedium,
            )
            Slider(
                value = settings.parallelStreams.toFloat(),
                onValueChange = { onSettingsChange(settings.copy(parallelStreams = it.toInt().coerceIn(1, 5))) },
                valueRange = 1f..5f,
                steps = 3,
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            )

            Spacer(Modifier.size(14.dp))
            SettingSwitch(
                label = stringResource(R.string.settings_keep_screen),
                checked = settings.keepScreenOn,
                onCheckedChange = { onSettingsChange(settings.copy(keepScreenOn = it)) },
            )
            SettingSwitch(
                label = stringResource(R.string.settings_wake_lock),
                checked = settings.wakeLockDuringTransfer,
                onCheckedChange = { onSettingsChange(settings.copy(wakeLockDuringTransfer = it)) },
            )

            Spacer(Modifier.size(26.dp))
            Text(stringResource(R.string.settings_save_folder), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(6.dp))
            Text(
                settings.saveTreeUri ?: stringResource(R.string.settings_save_default),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
            )
            Spacer(Modifier.size(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(
                    text = stringResource(R.string.settings_save_pick),
                    onClick = { folderPicker.launch(null) },
                )
                if (settings.saveTreeUri != null) {
                    SecondaryButton(
                        text = stringResource(R.string.settings_save_reset),
                        onClick = { onSettingsChange(settings.copy(saveTreeUri = null)) },
                    )
                }
            }
            Spacer(Modifier.size(32.dp))
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
            ),
        )
    }
}

// ---------------------------------------------------------------------------
// About
// ---------------------------------------------------------------------------

@Composable
private fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "0.1.1"
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.about_title), onBack = onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.size(24.dp))
            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = androidx.compose.foundation.shape.CircleShape,
            ) {
                Icon(
                    Icons.Filled.SwapVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(18.dp).size(36.dp),
                )
            }
            Spacer(Modifier.size(16.dp))
            Text("Novaro", style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.slogan), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(R.string.about_version, version),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.size(26.dp))
            Text(stringResource(R.string.about_privacy), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.size(14.dp))
            Text(stringResource(R.string.about_limits), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.size(14.dp))
            Text(
                stringResource(R.string.about_license),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.size(20.dp))
            SecondaryButton(
                text = "GitHub",
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/arshia8058/novaro"),
                            )
                        )
                    }
                },
            )
            Spacer(Modifier.size(32.dp))
        }
    }
}
