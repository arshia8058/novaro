package io.github.arshia8058.novaro.platform

import android.annotation.SuppressLint

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import io.github.arshia8058.novaro.MainActivity
import io.github.arshia8058.novaro.R
import io.github.arshia8058.novaro.core.DeviceInfo
import io.github.arshia8058.novaro.core.FileKind
import io.github.arshia8058.novaro.core.FileResult
import io.github.arshia8058.novaro.core.ManifestFile
import io.github.arshia8058.novaro.core.OutgoingFile
import io.github.arshia8058.novaro.core.ReceiverEngine
import io.github.arshia8058.novaro.core.SenderEngine
import io.github.arshia8058.novaro.core.SessionDecider
import io.github.arshia8058.novaro.core.SessionRequest
import io.github.arshia8058.novaro.core.SessionResult
import io.github.arshia8058.novaro.core.SocketConnection
import io.github.arshia8058.novaro.core.TransferCallback
import io.github.arshia8058.novaro.core.TransferControl
import io.github.arshia8058.novaro.core.TransferProgress
import io.github.arshia8058.novaro.data.DuplicatePolicy
import io.github.arshia8058.novaro.data.Format
import io.github.arshia8058.novaro.data.HistoryEntry
import io.github.arshia8058.novaro.data.HistoryStore
import io.github.arshia8058.novaro.data.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/** One file chosen in the UI, before it becomes an [OutgoingFile]. */
data class PickedFile(
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val relativeDir: String = "",
    val uri: Uri? = null,
    val appPackage: String? = null,
) {
    val isApp: Boolean get() = appPackage != null
    val key: String get() = appPackage ?: uri?.toString() ?: name
}

enum class TransferPhase {
    IDLE, PREPARING, CONNECTING, WAITING_ACCEPT, LISTENING,
    INCOMING_DECISION, TRANSFERRING, DONE, FAILED, CANCELLED,
}

data class TransferUiState(
    val phase: TransferPhase = TransferPhase.IDLE,
    val direction: String = "", // "send" | "receive"
    val peerName: String = "",
    val peerInfo: DeviceInfo? = null,
    val files: List<ManifestFile> = emptyList(),
    val pickedNames: List<String> = emptyList(),
    val progress: TransferProgress? = null,
    val results: Map<Int, FileResult> = emptyMap(),
    val error: String? = null,
    val paused: Boolean = false,
    // Receiving / listening info
    val listenHost: String? = null,
    val listenPort: Int = 0,
    val pairingCode: String = "",
    val connectInfo: ConnectInfo? = null,
    val incomingRequest: SessionRequest? = null,
) {
    val isActive: Boolean
        get() = phase in setOf(
            TransferPhase.PREPARING, TransferPhase.CONNECTING, TransferPhase.WAITING_ACCEPT,
            TransferPhase.INCOMING_DECISION, TransferPhase.TRANSFERRING,
        )
}

/**
 * Owns send/receive sessions, the foreground service and history recording.
 * UI only renders [state] and calls the public actions.
 */
object TransferManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = _state

    private var appContext: Context? = null
    private var control: TransferControl? = null
    private var job: Job? = null
    private var serverSocket: ServerSocket? = null
    private var decisionDeferred: CompletableDeferred<Set<Int>?>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var tempBundles: List<File> = emptyList()

    private var discoveryInstance: DiscoveryManager? = null
    private var hotspotInstance: HotspotManager? = null
    private var directInstance: WifiDirectManager? = null

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            // Sweep cache leftovers from a previous process (bundles/installs).
            scope.launch {
                runCatching {
                    val cache = context.cacheDir
                    File(cache, "bundles").deleteRecursively()
                    cache.listFiles { f -> f.name.startsWith("install-") }
                        ?.forEach { it.deleteRecursively() }
                }
            }
        }
    }

    private fun context(): Context = requireNotNull(appContext) { "TransferManager.init not called" }

    fun discoveryManager(): DiscoveryManager =
        discoveryInstance ?: DiscoveryManager(context()).also { discoveryInstance = it }

    fun hotspotManager(): HotspotManager =
        hotspotInstance ?: HotspotManager(context()).also { hotspotInstance = it }

    fun directManager(): WifiDirectManager =
        directInstance ?: WifiDirectManager(context()).also { directInstance = it }

    private fun localDevice(): DeviceInfo {
        val settings = SettingsStore(context()).load()
        return DeviceInfo(
            name = settings.deviceName,
            sdk = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(),
            appVersion = runCatching {
                context().packageManager.getPackageInfo(context().packageName, 0).versionName
            }.getOrNull() ?: "0.1.1",
        )
    }

    // ------------------------------------------------------------------ send

    fun startSend(picked: List<PickedFile>, target: ConnectInfo) {
        if (picked.isEmpty()) return
        if (_state.value.isActive || _state.value.phase == TransferPhase.LISTENING) return
        val ctx = context()
        val settings = SettingsStore(ctx).load()
        val transferControl = TransferControl()
        control = transferControl
        _state.value = TransferUiState(
            phase = TransferPhase.PREPARING,
            direction = "send",
            peerName = target.deviceName ?: target.host,
            pickedNames = picked.map { it.name },
        )
        startService(ctx)
        acquireWakeLockIfEnabled(settings.wakeLockDuringTransfer)
        job = scope.launch {
            var network: Network? = null
            try {
                // Join the receiver hotspot first when the QR carried credentials.
                if (target.hotspotSsid != null && target.hotspotPassword != null) {
                    update { it.copy(phase = TransferPhase.CONNECTING) }
                    val joined = CompletableDeferred<Pair<Network?, String?>>()
                    hotspotManager().joinHotspot(target.hotspotSsid, target.hotspotPassword) { net, error ->
                        if (!joined.isCompleted) joined.complete(net to error)
                    }
                    val (net, error) = withTimeoutOrNull(40_000) { joined.await() }
                        ?: (null to "Timed out joining hotspot")
                    if (transferControl.cancelled) {
                        hotspotManager().leaveHotspot()
                        update { it.copy(phase = TransferPhase.CANCELLED) }
                        return@launch
                    }
                    if (net == null) {
                        fail(error ?: "Could not join hotspot")
                        return@launch
                    }
                    network = net
                }

                update { it.copy(phase = TransferPhase.PREPARING) }
                val bundles = mutableListOf<File>()
                tempBundles = bundles
                val outgoing = picked.map { pick ->
                    when {
                        pick.appPackage != null -> {
                            val built = AppsRepository.buildBundle(ctx, pick.appPackage)
                            bundles.add(built.file)
                            OutgoingFile(
                                name = built.displayName,
                                relativePath = "",
                                size = built.file.length(),
                                mimeType = "application/octet-stream",
                                kind = FileKind.APP_BUNDLE,
                                appMeta = built.meta,
                                openStream = { FileInputStream(built.file) },
                            )
                        }
                        pick.uri != null -> OutgoingFile(
                            name = pick.name,
                            relativePath = pick.relativeDir,
                            size = pick.sizeBytes,
                            mimeType = pick.mimeType,
                            openStream = {
                                ctx.contentResolver.openInputStream(pick.uri)
                                    ?: throw IllegalStateException("Could not open ${pick.name}")
                            },
                        )
                        else -> throw IllegalStateException("Nothing to send for ${pick.name}")
                    }
                }
                val engine = SenderEngine(
                    connect = {
                        val socket = network?.socketFactory?.createSocket() ?: Socket()
                        socket.connect(InetSocketAddress(target.host, target.port), 15_000)
                        SocketConnection(socket)
                    },
                    pairingCode = target.code,
                    localDevice = localDevice(),
                    parallelStreams = settings.parallelStreams,
                    control = transferControl,
                    callback = engineCallback(),
                )
                val result = engine.send(outgoing)
                finishSession(result, direction = "send", manifestNames = outgoing.map { it.name }, sizes = outgoing.map { it.size })
            } catch (e: Exception) {
                if (transferControl.cancelled) {
                    update { it.copy(phase = TransferPhase.CANCELLED) }
                } else {
                    fail(e.message ?: "Send failed")
                }
            } finally {
                tempBundles.forEach { runCatching { it.delete() } }
                tempBundles = emptyList()
                hotspotManager().leaveHotspot()
                releaseWakeLock()
                stopService(ctx)
            }
        }
    }

    // --------------------------------------------------------------- receive

    fun startReceiving() {
        if (_state.value.phase == TransferPhase.LISTENING || _state.value.isActive) return
        val ctx = context()
        val settings = SettingsStore(ctx).load()
        val code = PairingCodes.generate()
        val transferControl = TransferControl()
        control = transferControl

        val socket = runCatching { ServerSocket(NOVARO_PORT) }
            .getOrElse { runCatching { ServerSocket(0) }.getOrNull() }
        if (socket == null) {
            fail("Could not open a listening port")
            return
        }
        serverSocket = socket
        val host = LocalAddresses.lanIpv4(ctx)
        val info = host?.let {
            ConnectInfo(it, socket.localPort, code, settings.deviceName)
        }
        _state.value = TransferUiState(
            phase = TransferPhase.LISTENING,
            direction = "receive",
            listenHost = host,
            listenPort = socket.localPort,
            pairingCode = code,
            connectInfo = info,
        )
        discoveryManager().register(settings.deviceName, socket.localPort)
        startService(ctx)

        job = scope.launch {
            try {
                while (!transferControl.cancelled && !socket.isClosed) {
                    val currentSettings = SettingsStore(ctx).load()
                    val sink = ReceivedSink(ctx, currentSettings.duplicatePolicy, currentSettings.saveTreeUri)
                    val engine = ReceiverEngine(
                        serverSocket = socket,
                        pairingCode = code,
                        localDevice = localDevice(),
                        sink = sink,
                        decider = SessionDecider { request ->
                            val deferred = CompletableDeferred<Set<Int>?>()
                            decisionDeferred = deferred
                            update {
                                it.copy(
                                    phase = TransferPhase.INCOMING_DECISION,
                                    incomingRequest = request,
                                    peerName = request.peer.name,
                                    peerInfo = request.peer,
                                    files = request.files,
                                    results = emptyMap(),
                                    progress = null,
                                    error = null,
                                )
                            }
                            val accepted = runBlocking {
                                withTimeoutOrNull(180_000) { deferred.await() }
                            }
                            decisionDeferred = null
                            if (accepted == null) {
                                update {
                                    it.copy(
                                        phase = TransferPhase.LISTENING,
                                        incomingRequest = null,
                                    )
                                }
                                null
                            } else {
                                // Duplicate handling: identical files and SKIP policy
                                // are removed from the accepted set before data flows.
                                val filtered = accepted.filter { id ->
                                    val file = request.files.firstOrNull { f -> f.id == id }
                                        ?: return@filter false
                                    when {
                                        runCatching { sink.isIdenticalDuplicate(file) }.getOrDefault(false) -> false
                                        currentSettings.duplicatePolicy == DuplicatePolicy.SKIP &&
                                            runCatching { sink.findExisting(file) != null }.getOrDefault(false) -> false
                                        else -> true
                                    }
                                }.toSet()
                                update {
                                    it.copy(
                                        phase = TransferPhase.TRANSFERRING,
                                        incomingRequest = null,
                                    )
                                }
                                acquireWakeLockIfEnabled(currentSettings.wakeLockDuringTransfer)
                                filtered
                            }
                        },
                        control = transferControl,
                        callback = engineCallback(),
                    )
                    val result = engine.serveOnce()
                    releaseWakeLock()
                    if (transferControl.cancelled || socket.isClosed) break
                    if (result.results.isNotEmpty()) {
                        recordHistory(result, "receive", requestFilesSnapshot(), requestSizesSnapshot())
                        update {
                            it.copy(
                                phase = if (result.allOk) TransferPhase.DONE else TransferPhase.FAILED,
                                error = result.error,
                                incomingRequest = null,
                            )
                        }
                        // Stay in DONE/FAILED so the user sees the outcome;
                        // they can tap "receive more" to listen again.
                        break
                    }
                    // Wrong code / stray connection: keep listening.
                    update { it.copy(phase = TransferPhase.LISTENING, incomingRequest = null) }
                }
            } catch (e: Exception) {
                if (!transferControl.cancelled) fail(e.message ?: "Receive failed")
            } finally {
                discoveryManager().unregister()
                hotspotManager().stopHotspot()
                directManager().disconnect()
                runCatching { socket.close() }
                if (serverSocket === socket) serverSocket = null
                releaseWakeLock()
                stopService(ctx)
            }
        }
    }

    private fun requestFilesSnapshot(): List<String> = _state.value.files.map { it.name }
    private fun requestSizesSnapshot(): List<Long> = _state.value.files.map { it.size }

    fun acceptIncoming(selectedIds: Set<Int>) {
        decisionDeferred?.complete(selectedIds)
    }

    fun rejectIncoming() {
        decisionDeferred?.complete(null)
    }

    fun stopReceiving() {
        decisionDeferred?.complete(null)
        control?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        discoveryManager().unregister()
        hotspotManager().stopHotspot()
        directManager().disconnect()
        update { TransferUiState() }
        appContext?.let { stopService(it) }
    }

    /** Refresh the QR payload after hotspot/direct state changes. */
    fun refreshConnectInfo(hotspotSsid: String?, hotspotPassword: String?) {
        val current = _state.value
        val host = if (hotspotSsid != null) {
            LocalAddresses.hotspotIpv4()
        } else {
            current.listenHost ?: appContext?.let { LocalAddresses.lanIpv4(it) }
        }
        if (host == null || current.listenPort == 0) return
        val settings = SettingsStore(context()).load()
        update {
            it.copy(
                listenHost = host,
                connectInfo = ConnectInfo(
                    host = host,
                    port = current.listenPort,
                    code = current.pairingCode,
                    deviceName = settings.deviceName,
                    hotspotSsid = hotspotSsid,
                    hotspotPassword = hotspotPassword,
                ),
            )
        }
    }

    // --------------------------------------------------------------- control

    fun pause() {
        control?.pause()
        update { it.copy(paused = true) }
    }

    fun resume() {
        control?.resume()
        update { it.copy(paused = false) }
    }

    fun cancelTransfer() {
        if (_state.value.direction == "receive" &&
            _state.value.phase in setOf(TransferPhase.LISTENING, TransferPhase.INCOMING_DECISION)
        ) {
            stopReceiving()
            return
        }
        decisionDeferred?.complete(null)
        control?.cancel()
        update { it.copy(phase = TransferPhase.CANCELLED, paused = false) }
    }

    fun reset() {
        if (_state.value.isActive) return
        if (_state.value.phase == TransferPhase.LISTENING) stopReceiving()
        _state.value = TransferUiState()
    }

    // ---------------------------------------------------------------- helpers

    private fun engineCallback(): TransferCallback = object : TransferCallback {
        override fun onProgress(progress: TransferProgress) {
            update { it.copy(progress = progress, phase = TransferPhase.TRANSFERRING) }
            appContext?.let { TransferService.updateNotification(it, _state.value) }
        }

        override fun onFileResult(file: ManifestFile, result: FileResult) {
            update { it.copy(results = it.results + (file.id to result)) }
        }

        override fun onPhase(phase: String) {
            update {
                it.copy(
                    phase = when (phase) {
                        "hashing" -> TransferPhase.PREPARING
                        "connecting" -> TransferPhase.CONNECTING
                        "waiting-accept" ->
                            if (it.direction == "send") TransferPhase.WAITING_ACCEPT else it.phase
                        "transferring" -> TransferPhase.TRANSFERRING
                        else -> it.phase
                    }
                )
            }
        }
    }

    private fun finishSession(
        result: SessionResult,
        direction: String,
        manifestNames: List<String>,
        sizes: List<Long>,
    ) {
        recordHistory(result, direction, manifestNames, sizes)
        update {
            it.copy(
                peerName = result.peer?.name ?: it.peerName,
                peerInfo = result.peer ?: it.peerInfo,
                phase = when {
                    result.cancelled -> TransferPhase.CANCELLED
                    result.allOk -> TransferPhase.DONE
                    else -> TransferPhase.FAILED
                },
                error = result.error,
                paused = false,
            )
        }
    }

    private fun recordHistory(
        result: SessionResult,
        direction: String,
        names: List<String>,
        sizes: List<Long>,
    ) {
        val ctx = appContext ?: return
        if (result.results.isEmpty()) return
        val entries = result.results.map { fileResult ->
            HistoryEntry(
                id = UUID.randomUUID().toString(),
                timestampMillis = System.currentTimeMillis(),
                direction = direction,
                peerName = result.peer?.name ?: _state.value.peerName,
                fileName = names.getOrElse(fileResult.fileId) { "file" },
                sizeBytes = sizes.getOrElse(fileResult.fileId) { 0L },
                ok = fileResult.ok,
                detail = fileResult.message,
            )
        }
        runCatching { HistoryStore(ctx).addAll(entries) }
    }

    private fun fail(message: String) {
        update { it.copy(phase = TransferPhase.FAILED, error = message, paused = false) }
    }

    private fun update(transform: (TransferUiState) -> TransferUiState) {
        _state.update(transform)
    }

    private fun acquireWakeLockIfEnabled(enabled: Boolean) {
        if (!enabled) return
        releaseWakeLock()
        runCatching {
            val pm = context().getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "novaro:transfer").apply {
                setReferenceCounted(false)
                acquire(2 * 60 * 60 * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun startService(ctx: Context) {
        runCatching {
            val intent = Intent(ctx, TransferService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
            else ctx.startService(intent)
        }
    }

    private fun stopService(ctx: Context) {
        runCatching { ctx.stopService(Intent(ctx, TransferService::class.java)) }
    }
}

/** Foreground service keeping transfers alive in the background with progress. */
class TransferService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel(this)
        val notification = buildNotification(this, TransferManager.state.value)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess
        if (!started) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> TransferManager.cancelTransfer()
            ACTION_PAUSE -> TransferManager.pause()
            ACTION_RESUME -> TransferManager.resume()
        }
        val phase = TransferManager.state.value.phase
        if (phase == TransferPhase.IDLE || phase == TransferPhase.DONE ||
            phase == TransferPhase.FAILED || phase == TransferPhase.CANCELLED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        updateNotification(this, TransferManager.state.value)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "novaro_transfers"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_CANCEL = "io.github.arshia8058.novaro.CANCEL"
        const val ACTION_PAUSE = "io.github.arshia8058.novaro.PAUSE"
        const val ACTION_RESUME = "io.github.arshia8058.novaro.RESUME"

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.notification_channel_transfers),
                        NotificationManager.IMPORTANCE_LOW,
                    )
                )
            }
        }

        @SuppressLint("MissingPermission") // POST_NOTIFICATIONS requested in UI; notify is best-effort
        fun updateNotification(context: Context, state: TransferUiState) {
            runCatching {
                createChannel(context)
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.notify(NOTIFICATION_ID, buildNotification(context, state))
            }
        }

        private fun buildNotification(context: Context, state: TransferUiState): Notification {
            val openIntent = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = when (state.phase) {
                TransferPhase.LISTENING -> context.getString(R.string.notification_waiting)
                TransferPhase.TRANSFERRING ->
                    if (state.direction == "send") context.getString(R.string.notification_sending)
                    else context.getString(R.string.notification_receiving)
                TransferPhase.DONE -> context.getString(R.string.notification_done)
                else -> context.getString(R.string.app_name)
            }
            val progress = state.progress
            val text = if (progress != null && progress.totalBytes > 0) {
                "${Format.size(progress.completedBytes)} / ${Format.size(progress.totalBytes)}" +
                    " · ${Format.speed(progress.speedBytesPerSecond)}"
            } else {
                state.peerName
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openIntent)
                .setOngoing(state.isActive || state.phase == TransferPhase.LISTENING)
                .setOnlyAlertOnce(true)
            if (progress != null && progress.totalBytes > 0) {
                builder.setProgress(100, (progress.fraction * 100).toInt(), false)
            }
            if (state.isActive) {
                val pauseAction = if (state.paused) ACTION_RESUME else ACTION_PAUSE
                val pauseLabel = if (state.paused) R.string.action_resume else R.string.action_pause
                builder.addAction(
                    0, context.getString(pauseLabel),
                    servicePendingIntent(context, pauseAction, 1),
                )
                builder.addAction(
                    0, context.getString(R.string.action_cancel),
                    servicePendingIntent(context, ACTION_CANCEL, 2),
                )
            }
            return builder.build()
        }

        private fun servicePendingIntent(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getService(
                context, requestCode,
                Intent(context, TransferService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
