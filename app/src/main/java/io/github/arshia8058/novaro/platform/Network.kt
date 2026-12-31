package io.github.arshia8058.novaro.platform

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder
import java.net.URLDecoder
import java.security.SecureRandom

/** Preferred port so Wi-Fi Direct peers know where to connect without NSD. */
const val NOVARO_PORT = 53317
const val NSD_SERVICE_TYPE = "_novaro._tcp"

data class ConnectInfo(
    val host: String,
    val port: Int,
    val code: String,
    val deviceName: String? = null,
    val hotspotSsid: String? = null,
    val hotspotPassword: String? = null,
) {
    fun toQrPayload(): String {
        val params = mutableListOf(
            "host=${enc(host)}",
            "port=$port",
            "code=${enc(code)}",
        )
        deviceName?.let { params.add("name=${enc(it)}") }
        hotspotSsid?.let { params.add("ssid=${enc(it)}") }
        hotspotPassword?.let { params.add("pass=${enc(it)}") }
        return "novaro://connect?" + params.joinToString("&")
    }

    companion object {
        private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
        private fun dec(value: String): String = URLDecoder.decode(value, "UTF-8")

        fun parse(payload: String): ConnectInfo? {
            val trimmed = payload.trim()
            if (!trimmed.startsWith("novaro://connect?")) return null
            val params = trimmed.substringAfter('?').split('&')
                .mapNotNull {
                    val parts = it.split('=', limit = 2)
                    if (parts.size == 2) {
                        // Malformed escapes in a scanned QR must not crash.
                        runCatching { parts[0] to dec(parts[1]) }.getOrNull()
                    } else null
                }.toMap()
            val host = params["host"]?.takeIf { it.isNotBlank() } ?: return null
            val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
            return ConnectInfo(
                host = host,
                port = port,
                code = code,
                deviceName = params["name"],
                hotspotSsid = params["ssid"],
                hotspotPassword = params["pass"],
            )
        }
    }
}

object PairingCodes {
    private val random = SecureRandom()
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no confusing 0/O/1/I/L

    /** 8-character code, displayed grouped as XXXX-XXXX. */
    fun generate(): String = (1..8).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")

    fun display(code: String): String =
        if (code.length == 8) "${code.take(4)}-${code.drop(4)}" else code
}

object QrCodes {
    fun bitmap(payload: String, sizePx: Int = 640): Bitmap? = runCatching {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        bitmap
    }.getOrNull()
}

object LocalAddresses {
    /** Gateway address of a local-only hotspot started by this device, if any. */
    fun hotspotIpv4(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
            // Prefer AP-style interfaces, then the classic 192.168.43.1 gateway.
            val sorted = interfaces.sortedByDescending {
                it.name.startsWith("ap") || it.name.startsWith("swlan") || it.name.contains("wlan1")
            }
            for (iface in sorted) {
                val address = iface.inetAddresses.toList()
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                if (address != null && (iface.name.startsWith("ap") ||
                        iface.name.startsWith("swlan") || address.hostAddress == "192.168.43.1")
                ) {
                    return address.hostAddress
                }
            }
            "192.168.43.1"
        }.getOrDefault("192.168.43.1")
    }

    /** Best-effort LAN IPv4 address (Wi-Fi first), or null when offline. */
    fun lanIpv4(context: Context): String? {
        // Prefer the active Wi-Fi network address.
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val network = cm.activeNetwork
            val caps = network?.let { cm.getNetworkCapabilities(it) }
            if (network != null && caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                val link = cm.getLinkProperties(network)
                link?.linkAddresses
                    ?.map { it.address }
                    ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    ?.hostAddress
                    ?.let { return it }
            }
        }
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan") }
            for (iface in interfaces) {
                val address = iface.inetAddresses.toList()
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                if (address != null) return address.hostAddress
            }
            null
        }.getOrNull()
    }
}

data class DiscoveredPeer(val name: String, val host: String, val port: Int)

/** NSD (mDNS) advertise + discover on the local Wi-Fi network. */
class DiscoveryManager(context: Context) {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(NsdManager::class.java)
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _peers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<DiscoveredPeer>> = _peers

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = appContext.getSystemService(WifiManager::class.java)
            if (multicastLock == null) {
                multicastLock = wifi.createMulticastLock("novaro-nsd").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    fun register(deviceName: String, port: Int) {
        unregister()
        acquireMulticastLock()
        val info = NsdServiceInfo().apply {
            serviceName = deviceName.take(40).ifBlank { "Novaro" }
            serviceType = NSD_SERVICE_TYPE
            this.port = port
            if (Build.VERSION.SDK_INT >= 21) {
                setAttribute("app", "novaro")
                setAttribute("version", "1")
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun unregister() {
        registrationListener?.let { runCatching { nsd.unregisterService(it) } }
        registrationListener = null
        if (discoveryListener == null) releaseMulticastLock()
    }

    fun startDiscovery() {
        stopDiscovery()
        acquireMulticastLock()
        _peers.value = emptyList()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("novaro")) return
                resolve(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _peers.value = _peers.value.filterNot { it.name == service.serviceName }
            }
        }
        discoveryListener = listener
        runCatching { nsd.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun resolve(service: NsdServiceInfo) {
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val host = serviceInfo.host?.hostAddress ?: return
                val peer = DiscoveredPeer(serviceInfo.serviceName, host, serviceInfo.port)
                _peers.value = (_peers.value.filterNot { it.host == host && it.port == peer.port } + peer)
                    .sortedBy { it.name.lowercase() }
            }
        }
        runCatching { nsd.resolveService(service, resolveListener) }
    }

    fun stopDiscovery() {
        discoveryListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discoveryListener = null
        if (registrationListener == null) releaseMulticastLock()
    }
}

data class DirectPeer(val name: String, val address: String, val status: Int)

data class DirectState(
    val peers: List<DirectPeer> = emptyList(),
    val connected: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerAddress: String? = null,
    val message: String? = null,
)

/**
 * Wi-Fi Direct via WifiP2pManager. Implemented per platform docs; note this
 * path cannot be verified without two physical phones (see ARCHITECTURE.md).
 */
@SuppressLint("MissingPermission") // callers request NEARBY_WIFI_DEVICES / location first
class WifiDirectManager(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null

    private val _state = MutableStateFlow(DirectState())
    val state: StateFlow<DirectState> = _state

    private fun ensureChannel(): WifiP2pManager.Channel? {
        if (channel == null) {
            channel = runCatching {
                manager.initialize(appContext, Looper.getMainLooper(), null)
            }.getOrNull()
            if (channel != null) registerReceiver()
        }
        return channel
    }

    /**
     * Peer/connection results arrive asynchronously via these broadcasts;
     * without them discovery and connect never report anything.
     */
    private fun registerReceiver() {
        if (receiver != null) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION ->
                        requestConnectionInfo()
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val enabled = intent.getIntExtra(
                            WifiP2pManager.EXTRA_WIFI_STATE,
                            WifiP2pManager.WIFI_P2P_STATE_DISABLED,
                        ) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                        if (!enabled) {
                            _state.value = _state.value.copy(
                                connected = false,
                                message = "Wi-Fi is off; turn it on to use Wi-Fi Direct",
                            )
                        }
                    }
                }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(r, filter)
            }
            receiver = r
        }
    }

    private fun actionListener(onSuccess: () -> Unit, onFailure: (Int) -> Unit) =
        object : WifiP2pManager.ActionListener {
            override fun onSuccess() = onSuccess()
            override fun onFailure(reason: Int) = onFailure(reason)
        }

    fun discoverPeers() {
        val ch = ensureChannel() ?: run {
            _state.value = _state.value.copy(message = "Wi-Fi Direct is not available on this device")
            return
        }
        runCatching {
            manager.discoverPeers(ch, actionListener(
                onSuccess = { requestPeers() },
                onFailure = { reason ->
                    _state.value = _state.value.copy(message = "Peer discovery failed (code $reason)")
                },
            ))
        }.onFailure {
            _state.value = _state.value.copy(message = it.message ?: "Peer discovery failed")
        }
    }

    fun requestPeers() {
        val ch = ensureChannel() ?: return
        runCatching {
            manager.requestPeers(ch) { peerList ->
                _state.value = _state.value.copy(
                    peers = peerList.deviceList.map {
                        DirectPeer(it.deviceName ?: it.deviceAddress, it.deviceAddress, it.status)
                    }
                )
            }
        }
    }

    fun connect(peerAddress: String) {
        val ch = ensureChannel() ?: run {
            _state.value = _state.value.copy(message = "Wi-Fi Direct is not available on this device")
            return
        }
        val config = WifiP2pConfig().apply {
            deviceAddress = peerAddress
            wps.setup = android.net.wifi.WpsInfo.PBC
            groupOwnerIntent = 0 // prefer being the client; receiver owns the group
        }
        runCatching {
            manager.connect(ch, config, actionListener(
                onSuccess = { requestConnectionInfo() },
                onFailure = { reason ->
                    _state.value = _state.value.copy(message = "Wi-Fi Direct connect failed (code $reason)")
                },
            ))
        }.onFailure {
            _state.value = _state.value.copy(message = it.message ?: "Wi-Fi Direct connect failed")
        }
    }

    /** Receiver side: create a group so senders can join this device directly. */
    fun createGroup() {
        val ch = ensureChannel() ?: run {
            _state.value = _state.value.copy(message = "Wi-Fi Direct is not available on this device")
            return
        }
        runCatching {
            manager.createGroup(ch, actionListener(
                onSuccess = { requestConnectionInfo() },
                onFailure = { reason ->
                    _state.value = _state.value.copy(message = "Could not create Wi-Fi Direct group (code $reason)")
                },
            ))
        }.onFailure {
            _state.value = _state.value.copy(message = it.message ?: "Could not create group")
        }
    }

    fun requestConnectionInfo() {
        val ch = ensureChannel() ?: return
        runCatching {
            manager.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
                if (info != null) {
                    _state.value = _state.value.copy(
                        connected = info.groupFormed,
                        isGroupOwner = info.isGroupOwner,
                        groupOwnerAddress = info.groupOwnerAddress?.hostAddress,
                    )
                }
            }
        }
    }

    fun disconnect() {
        val ch = channel
        if (ch != null) {
            runCatching { manager.removeGroup(ch, null) }
            runCatching { manager.stopPeerDiscovery(ch, null) }
            // Channel.close() was added in API 27; on API 26 dropping the
            // reference after removeGroup/stopPeerDiscovery is all we can do.
            if (Build.VERSION.SDK_INT >= 27) runCatching { ch.close() }
        }
        channel = null
        receiver?.let { runCatching { appContext.unregisterReceiver(it) } }
        receiver = null
        _state.value = DirectState()
    }
}

data class HotspotState(
    val active: Boolean = false,
    val ssid: String? = null,
    val password: String? = null,
    val message: String? = null,
)

/**
 * Local-only hotspot on the receiver + joining it from the sender.
 * Joining uses WifiNetworkSpecifier (API 29+); older versions get a clear
 * message to connect manually from system Wi-Fi settings.
 */
class HotspotManager(context: Context) {
    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    @Volatile private var wantHotspot = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val _state = MutableStateFlow(HotspotState())
    val state: StateFlow<HotspotState> = _state

    @SuppressLint("MissingPermission")
    fun startHotspot() {
        if (reservation != null) return
        wantHotspot = true
        runCatching {
            wifi.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                        if (!wantHotspot) {
                            // Stopped before it finished starting.
                            runCatching { res.close() }
                            return
                        }
                        reservation = res
                        val (ssid, password) = readCredentials(res)
                        _state.value = HotspotState(
                            active = true,
                            ssid = ssid,
                            password = password,
                            message = if (ssid == null || password == null) {
                                "Hotspot is on but its name/password could not be read on this device; use the code and address instead"
                            } else null,
                        )
                    }

                    override fun onStopped() {
                        reservation = null
                        _state.value = HotspotState()
                    }

                    override fun onFailed(reason: Int) {
                        _state.value = HotspotState(message = "Hotspot failed to start (code $reason)")
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }.onFailure {
            _state.value = HotspotState(message = it.message ?: "Hotspot failed to start")
        }
    }

    private fun readCredentials(res: WifiManager.LocalOnlyHotspotReservation): Pair<String?, String?> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val config = runCatching { res.softApConfiguration }.getOrNull()
            val ssid = if (Build.VERSION.SDK_INT >= 33) {
                runCatching { config?.wifiSsid?.toString()?.trim('"') }.getOrNull()
            } else null
                ?: @Suppress("DEPRECATION") runCatching { config?.ssid }.getOrNull()
            ssid to config?.passphrase
        } else {
            @Suppress("DEPRECATION")
            val config: WifiConfiguration? = runCatching { res.wifiConfiguration }.getOrNull()
            config?.SSID?.trim('"') to config?.preSharedKey?.trim('"')
        }
    }

    fun stopHotspot() {
        wantHotspot = false
        runCatching { reservation?.close() }
        reservation = null
        _state.value = HotspotState()
    }

    /**
     * Joins a hotspot network (API 29+). [onResult] receives the bound
     * [Network] to create sockets on, or null + message on failure.
     */
    fun joinHotspot(ssid: String, password: String, onResult: (Network?, String?) -> Unit) {
        if (Build.VERSION.SDK_INT < 29) {
            onResult(null, "Join the hotspot manually from Wi-Fi settings on Android 9 and older, then retry")
            return
        }
        leaveHotspot()
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(password)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onResult(network, null)
            }

            override fun onUnavailable() {
                onResult(null, "Could not join hotspot $ssid")
            }
        }
        networkCallback = callback
        runCatching {
            connectivity.requestNetwork(request, callback, 30_000)
        }.onFailure {
            onResult(null, it.message ?: "Could not join hotspot")
        }
    }

    fun leaveHotspot() {
        networkCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        networkCallback = null
    }
}
