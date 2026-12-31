package io.github.arshia8058.novaro.ui

import android.annotation.SuppressLint

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import io.github.arshia8058.novaro.R
import io.github.arshia8058.novaro.core.FileKind
import io.github.arshia8058.novaro.data.Format
import io.github.arshia8058.novaro.platform.AppsRepository
import io.github.arshia8058.novaro.platform.ConnectInfo
import io.github.arshia8058.novaro.platform.NOVARO_PORT
import io.github.arshia8058.novaro.platform.PairingCodes
import io.github.arshia8058.novaro.platform.QrCodes
import io.github.arshia8058.novaro.platform.TransferManager
import io.github.arshia8058.novaro.platform.TransferPhase
import io.github.arshia8058.novaro.platform.TransferUiState

@Composable
fun ReceiveScreen(
    state: TransferUiState,
    onBack: () -> Unit,
    onTransferStarted: () -> Unit,
) {
    // API 26-28: received files go to public Downloads, which needs the
    // storage permission before listening starts.
    PermissionGate(
        permissions = PermissionSets.legacyStorage(),
        explanation = stringResource(R.string.permission_storage_explain),
    ) {
        ReceiveScreenContent(state, onBack, onTransferStarted)
    }
}

@Composable
private fun ReceiveScreenContent(
    state: TransferUiState,
    onBack: () -> Unit,
    onTransferStarted: () -> Unit,
) {
    val context = LocalContext.current
    val hotspot by TransferManager.hotspotManager().state.collectAsState()
    val direct by TransferManager.directManager().state.collectAsState()

    LaunchedEffect(Unit) {
        if (state.phase == TransferPhase.IDLE || state.phase == TransferPhase.DONE ||
            state.phase == TransferPhase.FAILED || state.phase == TransferPhase.CANCELLED
        ) {
            TransferManager.startReceiving()
        }
    }
    LaunchedEffect(state.phase) {
        if (state.phase == TransferPhase.TRANSFERRING) onTransferStarted()
    }
    LaunchedEffect(hotspot.active, hotspot.ssid) {
        TransferManager.refreshConnectInfo(hotspot.ssid, hotspot.password)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.receive_title), onBack = onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state.phase) {
                TransferPhase.INCOMING_DECISION -> IncomingDecision(state)
                else -> {
                    Spacer(Modifier.size(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.size(10.dp))
                        Text(
                            stringResource(R.string.receive_waiting),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Spacer(Modifier.size(18.dp))
                    val payload = state.connectInfo?.toQrPayload()
                    val qrBitmap by produceState<android.graphics.Bitmap?>(null, payload) {
                        value = if (payload == null) null else
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                QrCodes.bitmap(payload)
                            }
                    }
                    val qr = qrBitmap
                    if (qr != null) {
                        Surface(color = androidx.compose.ui.graphics.Color.White, shape = RoundedCornerShape(12.dp)) {
                            Image(
                                bitmap = qr.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier.size(240.dp).padding(12.dp),
                            )
                        }
                        Spacer(Modifier.size(14.dp))
                        Text(
                            stringResource(R.string.receive_scan_hint),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                            Text(
                                stringResource(R.string.receive_no_wifi),
                                Modifier.padding(16.dp),
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                    Spacer(Modifier.size(18.dp))
                    if (state.pairingCode.isNotEmpty()) {
                        Text(
                            stringResource(R.string.receive_code_label),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            PairingCodes.display(state.pairingCode),
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (state.listenHost != null) {
                        Text(
                            "${stringResource(R.string.receive_address_label)}: ${state.listenHost}:${state.listenPort}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Spacer(Modifier.size(22.dp))

                    PermissionGate(
                        permissions = PermissionSets.nearbyWifi(),
                        explanation = stringResource(R.string.permission_nearby_explain),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OptionCard(
                                icon = { Icon(Icons.Filled.WifiTethering, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                                title = stringResource(R.string.receive_hotspot),
                                subtitle = if (hotspot.active) {
                                    "${hotspot.ssid ?: ""} · ${hotspot.password ?: ""}"
                                } else hotspot.message ?: stringResource(R.string.receive_hotspot_sub),
                                actionLabel = if (hotspot.active) stringResource(R.string.action_cancel)
                                else stringResource(R.string.receive_hotspot),
                                onAction = {
                                    if (hotspot.active) TransferManager.hotspotManager().stopHotspot()
                                    else TransferManager.hotspotManager().startHotspot()
                                },
                            )
                            OptionCard(
                                icon = { Icon(Icons.Filled.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                                title = stringResource(R.string.receive_direct),
                                subtitle = when {
                                    direct.connected && direct.isGroupOwner ->
                                        "Group owner · ${direct.groupOwnerAddress ?: ""}:$NOVARO_PORT"
                                    direct.message != null -> direct.message ?: ""
                                    else -> stringResource(R.string.receive_direct_sub)
                                },
                                actionLabel = stringResource(R.string.receive_direct),
                                onAction = { TransferManager.directManager().createGroup() },
                            )
                        }
                    }
                    Spacer(Modifier.size(20.dp))
                    SecondaryButton(
                        text = stringResource(R.string.receive_stop),
                        onClick = {
                            TransferManager.stopReceiving()
                            onBack()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.size(24.dp))
                }
            }
        }
    }
    @Suppress("UNUSED_EXPRESSION") context
}

@Composable
private fun OptionCard(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                icon()
                Spacer(Modifier.size(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.size(6.dp))
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.size(10.dp))
            SecondaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

@Composable
private fun IncomingDecision(state: TransferUiState) {
    val request = state.incomingRequest ?: return
    val selected = remember(request) {
        mutableStateMapOf<Int, Boolean>().apply {
            request.files.forEach { put(it.id, true) }
        }
    }
    val hasExecutable = request.files.any {
        it.kind == FileKind.APP_BUNDLE || it.name.endsWith(".apk", true) || it.name.endsWith(".apks", true)
    }
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.incoming_title), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.size(8.dp))
        Text(
            stringResource(
                R.string.incoming_from,
                request.peer.name,
                request.files.size,
                Format.size(request.totalSize),
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasExecutable) {
            Spacer(Modifier.size(12.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.size(10.dp))
                    Text(
                        stringResource(R.string.incoming_executable_warning),
                        color = MaterialTheme.colorScheme.tertiary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        Spacer(Modifier.size(16.dp))
        LazyColumn(
            Modifier.fillMaxWidth().height(360.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(request.files, key = { it.id }) { file ->
                val warnings = file.appMeta?.let {
                    AppsRepository.compatibilityWarnings(it, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList())
                }.orEmpty()
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FileThumb(null, file.name, file.mimeType, size = 40)
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(file.name, maxLines = 1)
                            Text(
                                Format.size(file.size) +
                                    if (warnings.isNotEmpty()) " · ⚠ ${warnings.first()}" else "",
                                color = if (warnings.isNotEmpty()) MaterialTheme.colorScheme.tertiary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Checkbox(
                            checked = selected[file.id] == true,
                            onCheckedChange = { selected[file.id] = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = MaterialTheme.colorScheme.primary,
                                checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.size(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryButton(
                text = stringResource(R.string.action_reject),
                onClick = { TransferManager.rejectIncoming() },
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    TransferManager.acceptIncoming(
                        selected.filterValues { it }.keys.toSet()
                    )
                },
                enabled = selected.values.any { it },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.action_accept))
            }
        }
        Spacer(Modifier.size(24.dp))
    }
}

// ---------------------------------------------------------------------------
// Devices / connect
// ---------------------------------------------------------------------------

@Composable
fun DevicesScreen(
    onBack: () -> Unit,
    onConnect: (ConnectInfo) -> Unit,
) {
    val discovery = remember { TransferManager.discoveryManager() }
    val peers by discovery.peers.collectAsState()
    val direct by TransferManager.directManager().state.collectAsState()
    var scanning by remember { mutableStateOf(false) }
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(NOVARO_PORT.toString()) }
    var manualCode by remember { mutableStateOf("") }
    var pendingPeer by remember { mutableStateOf<ConnectInfo?>(null) }
    var peerCode by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        discovery.startDiscovery()
        onDispose { discovery.stopDiscovery() }
    }
    LaunchedEffect(direct.connected, direct.groupOwnerAddress) {
        val owner = direct.groupOwnerAddress
        if (direct.connected && owner != null && !direct.isGroupOwner) {
            manualHost = owner
            manualPort = NOVARO_PORT.toString()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.devices_title), onBack = onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Button(onClick = { scanning = true }, Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.devices_scan_qr))
            }
            if (scanning) {
                Spacer(Modifier.size(16.dp))
                PermissionGate(
                    permissions = listOf(android.Manifest.permission.CAMERA),
                    explanation = stringResource(R.string.permission_camera_explain),
                ) {
                    QrScannerView(
                        onResult = { payload ->
                            scanning = false
                            ConnectInfo.parse(payload)?.let { onConnect(it) }
                        },
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                }
                TextButton(onClick = { scanning = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }

            Spacer(Modifier.size(22.dp))
            Text(stringResource(R.string.devices_nearby), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(8.dp))
            if (peers.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp), strokeWidth = 2.dp
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        stringResource(R.string.devices_searching),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.size(6.dp))
                Text(
                    stringResource(R.string.devices_none),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                peers.forEach { peer ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(peer.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${peer.host}:${peer.port}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            Button(onClick = {
                                pendingPeer = ConnectInfo(peer.host, peer.port, "", peer.name)
                            }) {
                                Text(stringResource(R.string.devices_connect))
                            }
                        }
                    }
                }
            }
            pendingPeer?.let { peer ->
                Spacer(Modifier.size(12.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "${peer.deviceName ?: peer.host} · ${stringResource(R.string.devices_code)}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.size(10.dp))
                        CodeField(peerCode) { peerCode = it }
                        Spacer(Modifier.size(10.dp))
                        Button(
                            onClick = { onConnect(peer.copy(code = peerCode)) },
                            enabled = peerCode.replace("-", "").length >= 4,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.devices_connect))
                        }
                    }
                }
            }

            Spacer(Modifier.size(22.dp))
            Text(stringResource(R.string.devices_direct), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(8.dp))
            PermissionGate(
                permissions = PermissionSets.nearbyWifi(),
                explanation = stringResource(R.string.permission_nearby_explain),
            ) {
                Column {
                    SecondaryButton(
                        text = stringResource(R.string.devices_direct_discover),
                        onClick = { TransferManager.directManager().discoverPeers() },
                    )
                    val directMessage = direct.message
                    if (directMessage != null) {
                        Spacer(Modifier.size(6.dp))
                        Text(directMessage, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                    }
                    if (direct.connected) {
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "Wi-Fi Direct: ${direct.groupOwnerAddress ?: ""}",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    direct.peers.forEach { peer ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.size(10.dp))
                            Text(peer.name, Modifier.weight(1f))
                            SecondaryButton(
                                text = stringResource(R.string.devices_connect),
                                onClick = { TransferManager.directManager().connect(peer.address) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.size(22.dp))
            Text(stringResource(R.string.devices_manual), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(10.dp))
            ManualField(
                value = manualHost,
                onValueChange = { manualHost = it },
                label = stringResource(R.string.devices_host),
            )
            Spacer(Modifier.size(10.dp))
            ManualField(
                value = manualPort,
                onValueChange = { manualPort = it.filter { c -> c.isDigit() } },
                label = stringResource(R.string.devices_port),
                keyboardType = KeyboardType.Number,
            )
            Spacer(Modifier.size(10.dp))
            CodeField(manualCode) { manualCode = it }
            Spacer(Modifier.size(14.dp))
            Button(
                onClick = {
                    val port = manualPort.toIntOrNull() ?: NOVARO_PORT
                    onConnect(ConnectInfo(manualHost.trim(), port, manualCode.trim()))
                },
                enabled = manualHost.isNotBlank() && manualCode.replace("-", "").length >= 4,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.devices_connect))
            }
            Spacer(Modifier.size(28.dp))
        }
    }
}

@Composable
private fun ManualField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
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
}

@Composable
private fun CodeField(value: String, onValueChange: (String) -> Unit) {
    ManualField(
        value = value,
        onValueChange = { onValueChange(it.uppercase().take(12)) },
        label = stringResource(R.string.devices_code),
    )
}

// ---------------------------------------------------------------------------
// Transfer progress
// ---------------------------------------------------------------------------

@Composable
fun TransferScreen(
    state: TransferUiState,
    onDone: () -> Unit,
    onOpenReceived: () -> Unit,
) {
    val progress = state.progress
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { NovaroTopBar(stringResource(R.string.transfer_title)) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          item {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
            Spacer(Modifier.size(16.dp))
            val (icon, tint, titleRes) = when (state.phase) {
                TransferPhase.DONE -> Triple(Icons.Filled.CheckCircle, MaterialTheme.colorScheme.primary, R.string.transfer_done)
                TransferPhase.FAILED -> Triple(Icons.Filled.Error, MaterialTheme.colorScheme.error, R.string.transfer_failed)
                TransferPhase.CANCELLED -> Triple(Icons.Filled.Error, MaterialTheme.colorScheme.tertiary, R.string.transfer_cancelled)
                TransferPhase.PREPARING -> Triple(Icons.Filled.Wifi, MaterialTheme.colorScheme.primary, R.string.transfer_preparing)
                TransferPhase.CONNECTING -> Triple(Icons.Filled.Wifi, MaterialTheme.colorScheme.primary, R.string.transfer_connecting)
                TransferPhase.WAITING_ACCEPT -> Triple(Icons.Filled.Wifi, MaterialTheme.colorScheme.primary, R.string.transfer_waiting_accept)
                else -> Triple(Icons.Filled.Wifi, MaterialTheme.colorScheme.primary, R.string.transfer_in_progress)
            }
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(56.dp))
            Spacer(Modifier.size(12.dp))
            Text(stringResource(titleRes), style = MaterialTheme.typography.headlineMedium)
            if (state.peerName.isNotBlank()) {
                Spacer(Modifier.size(4.dp))
                Text(state.peerName, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.error != null) {
                Spacer(Modifier.size(10.dp))
                Text(state.error, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.size(22.dp))

            if (progress != null && progress.totalBytes > 0) {
                Text(
                    "${(progress.fraction * 100).toInt()}%",
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.size(10.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Spacer(Modifier.size(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "${Format.size(progress.completedBytes)} / ${Format.size(progress.totalBytes)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "${stringResource(R.string.transfer_speed)}: ${Format.speed(progress.speedBytesPerSecond)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "${stringResource(R.string.transfer_eta)}: ${Format.eta(progress.etaSeconds)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (state.isActive) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }

            Spacer(Modifier.size(20.dp))
            }
          }
            val names = if (state.files.isNotEmpty()) state.files.map { it.name } else state.pickedNames
            itemsIndexed(names, key = { index, _ -> index }) { index, name ->
                val result = state.results[index]
                val fileProgress = progress?.perFileCompleted?.get(index)
                val fileSize = state.files.getOrNull(index)?.size
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            result?.ok == true ->
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            result != null ->
                                Icon(Icons.Filled.Error, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            else ->
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                        }
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, maxLines = 1)
                            val detail = when {
                                result != null -> result.message
                                fileProgress != null && fileSize != null ->
                                    "${Format.size(fileProgress)} / ${Format.size(fileSize)}"
                                else -> ""
                            }
                            if (detail.isNotBlank()) {
                                Text(
                                    detail,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }
            }

          item {
            Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.size(22.dp))
            if (state.isActive) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryButton(
                        text = if (state.paused) stringResource(R.string.action_resume)
                        else stringResource(R.string.action_pause),
                        onClick = {
                            if (state.paused) TransferManager.resume() else TransferManager.pause()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = { TransferManager.cancelTransfer() },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.size(12.dp))
                Text(
                    stringResource(R.string.transfer_resume_note),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                if (state.direction == "receive" && state.phase == TransferPhase.DONE) {
                    Button(onClick = onOpenReceived, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.nav_received))
                    }
                    Spacer(Modifier.size(10.dp))
                }
                Button(onClick = onDone, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_done))
                }
            }
            Spacer(Modifier.size(28.dp))
            }
          }
        }
    }
}

// ---------------------------------------------------------------------------
// QR scanner (Camera2 + ZXing decode; no extra dependencies)
// ---------------------------------------------------------------------------

@SuppressLint("MissingPermission") // caller requests CAMERA permission first
@Composable
fun QrScannerView(onResult: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var delivered by remember { mutableStateOf(false) }
    AndroidView(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerLow),
        factory = { ctx ->
            val textureView = TextureView(ctx)
            val thread = HandlerThread("novaro-qr").apply { start() }
            val handler = Handler(thread.looper)
            var cameraDevice: CameraDevice? = null
            var captureSession: CameraCaptureSession? = null
            var previewSurface: Surface? = null
            var imageReader: ImageReader? = null
            var closed = false
            var lastDecodeAt = 0L

            fun closeAll() {
                closed = true
                runCatching { captureSession?.close() }
                runCatching { cameraDevice?.close() }
                runCatching { previewSurface?.release() }
                runCatching { imageReader?.close() }
                runCatching { thread.quitSafely() }
            }

            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, w: Int, h: Int) {
                    runCatching {
                        val manager = ctx.getSystemService(CameraManager::class.java)
                        val cameraId = manager.cameraIdList.firstOrNull { id ->
                            manager.getCameraCharacteristics(id)
                                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                        } ?: manager.cameraIdList.firstOrNull() ?: return
                        surface.setDefaultBufferSize(1280, 720)
                        val reader = ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2)
                        imageReader = reader
                        val reader2 = MultiFormatReader()
                        reader.setOnImageAvailableListener({ r ->
                            val image = runCatching { r.acquireLatestImage() }.getOrNull()
                                ?: return@setOnImageAvailableListener
                            try {
                                if (delivered || closed) return@setOnImageAvailableListener
                                // Throttle decode to ~8 fps; full-rate ZXing
                                // burns CPU/battery for no benefit.
                                val now = System.currentTimeMillis()
                                if (now - lastDecodeAt < 120) return@setOnImageAvailableListener
                                lastDecodeAt = now
                                val plane = image.planes[0]
                                val buffer = plane.buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                val source = PlanarYUVLuminanceSource(
                                    bytes, plane.rowStride, image.height,
                                    0, 0, image.width, image.height, false,
                                )
                                val bitmap = BinaryBitmap(HybridBinarizer(source))
                                val result = runCatching { reader2.decode(bitmap) }.getOrNull()
                                if (result != null && result.text.startsWith("novaro://")) {
                                    delivered = true
                                    textureView.post { if (!closed) onResult(result.text) }
                                }
                            } catch (_: Exception) {
                                // Frame not decodable; wait for the next one.
                            } finally {
                                runCatching { image.close() }
                            }
                        }, handler)

                        manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                            override fun onOpened(camera: CameraDevice) {
                                if (closed) {
                                    runCatching { camera.close() }
                                    return
                                }
                                cameraDevice = camera
                                val ps = Surface(surface)
                                previewSurface = ps
                                val targets = listOf(ps, reader.surface)
                                val sessionCallback = object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        captureSession = session
                                        if (closed) {
                                            runCatching { session.close() }
                                            return
                                        }
                                        runCatching {
                                            val request = camera.createCaptureRequest(
                                                CameraDevice.TEMPLATE_PREVIEW
                                            ).apply {
                                                addTarget(ps)
                                                addTarget(reader.surface)
                                                set(
                                                    CaptureRequest.CONTROL_AF_MODE,
                                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                                                )
                                            }
                                            session.setRepeatingRequest(request.build(), null, handler)
                                        }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {}
                                }
                                runCatching {
                                if (Build.VERSION.SDK_INT >= 28) {
                                    camera.createCaptureSession(
                                        android.hardware.camera2.params.SessionConfiguration(
                                            android.hardware.camera2.params.SessionConfiguration.SESSION_REGULAR,
                                            targets.map {
                                                android.hardware.camera2.params.OutputConfiguration(it)
                                            },
                                            { runnable -> handler.post(runnable) },
                                            sessionCallback,
                                        )
                                    )
                                } else {
                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(targets, sessionCallback, handler)
                                }
                                }
                            }

                            override fun onDisconnected(camera: CameraDevice) {
                                runCatching { camera.close() }
                            }

                            override fun onError(camera: CameraDevice, error: Int) {
                                runCatching { camera.close() }
                            }
                        }, handler)
                    }
                }

                override fun onSurfaceTextureSizeChanged(s: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(s: android.graphics.SurfaceTexture): Boolean {
                    closeAll()
                    return true
                }
                override fun onSurfaceTextureUpdated(s: android.graphics.SurfaceTexture) {}
            }
            textureView
        },
    )
    @Suppress("UNUSED_EXPRESSION") context
}

