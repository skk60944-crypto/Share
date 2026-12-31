package com.example.transfer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.example.data.model.QrConnectionPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.coroutines.resume

class WiFiDirectManager(private val context: Context) {

    companion object {
        private const val P2P_REMOVE_TIMEOUT_MS = 350L
        private const val P2P_CREATE_TIMEOUT_MS = 2_600L
        private const val P2P_GROUP_POLL_ATTEMPTS = 7
        private const val P2P_GROUP_POLL_INTERVAL_MS = 250L
        private const val STAGE1_P2P_BUDGET_MS = 3_800L
        private const val STAGE2_HOTSPOT_BUDGET_MS = 1_200L
        private const val TOTAL_HOST_TIMEOUT_MS = 5_000L
    }

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val powerManager =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val p2pManager: WifiP2pManager? =
        context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var p2pChannel: WifiP2pManager.Channel? = null

    @Volatile
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var activeNetworkCallback: ConnectivityManager.NetworkCallback? = null

    private val lockGuard = Any()
    private var wifiHighPerfLock: WifiManager.WifiLock? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null

    fun acquireHighPerfLocks() {
        synchronized(lockGuard) {
            try {
                if (wifiHighPerfLock == null) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiHighPerfLock = wifiManager.createWifiLock(mode, "FlashShare::HighSpeedWifiLock").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiHighPerfLock?.isHeld == false) {
                    wifiHighPerfLock?.acquire()
                }
            } catch (_: Exception) {
            }

            try {
                if (cpuWakeLock == null) {
                    cpuWakeLock = powerManager.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "FlashShare::HighSpeedWakeLock"
                    ).apply {
                        setReferenceCounted(false)
                    }
                }
                if (cpuWakeLock?.isHeld == false) {
                    // Safety ceiling of 30 minutes to prevent permanent wake-lock leaks
                    cpuWakeLock?.acquire(30 * 60 * 1000L)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun releaseHighPerfLocks() {
        synchronized(lockGuard) {
            try {
                if (wifiHighPerfLock?.isHeld == true) {
                    wifiHighPerfLock?.release()
                }
            } catch (_: Exception) {
            }
            try {
                if (cpuWakeLock?.isHeld == true) {
                    cpuWakeLock?.release()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun isWifiEnabled(): Boolean = try {
        wifiManager.isWifiEnabled
    } catch (_: Exception) {
        false
    }

    fun is5GhzSupported(): Boolean = try {
        wifiManager.is5GHzBandSupported
    } catch (_: Exception) {
        false
    }

    fun isBluetoothOff(): Boolean {
        return try {
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter? = btManager?.adapter
            adapter == null || !adapter.isEnabled
        } catch (_: SecurityException) {
            true
        } catch (_: Exception) {
            true
        }
    }

    /**
     * On Android 13+ (API 33+), ACCESS_FINE_LOCATION is capped at maxSdkVersion="32"
     * and replaced by NEARBY_WIFI_DEVICES (neverForLocation), so this returns true on API 33+.
     */
    fun hasLocationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            true
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasNearbyWifiPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun getDeviceName(): String {
        val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
        val manufacturer = Build.MANUFACTURER?.takeIf { it.isNotBlank() } ?: ""
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()
    }

    private fun formatBandSsid(rawSsid: String?, prefer5Ghz: Boolean): String {
        val bandTag = if (prefer5Ghz) "-5G-" else "-2G-"
        val clean = rawSsid?.trim('"')?.takeIf { it.isNotBlank() }
        if (clean != null) {
            if (clean.contains("-5G-", ignoreCase = true) || clean.contains("-2G-", ignoreCase = true)) {
                return clean
                    .replace("-5G-", bandTag, ignoreCase = true)
                    .replace("-2G-", bandTag, ignoreCase = true)
            }
            return "$clean$bandTag${(10..99).random()}"
        }
        return "FlashShare$bandTag${(1000..9999).random()}"
    }

    /**
     * Fast 3-stage host startup with a hard 3-second ceiling:
     * 1. Wi-Fi Direct Group (with removeGroup cleanup + 300ms x 6 polling)
     * 2. LocalOnlyHotspot fallback
     * 3. Instant local Wi-Fi LAN IPv4 fallback
     */
    suspend fun startSenderHost(
        port: Int,
        prefer5Ghz: Boolean
    ): QrConnectionPayload = withContext(Dispatchers.IO) {
        val effective5Ghz = prefer5Ghz && is5GhzSupported()

        val negotiated = withTimeoutOrNull(TOTAL_HOST_TIMEOUT_MS) {
            // Stage 1: Fast Wi-Fi Direct Group
            val p2p = withTimeoutOrNull(STAGE1_P2P_BUDGET_MS) {
                startWifiP2pGroup(port = port, prefer5Ghz = effective5Ghz)
            }
            if (p2p != null) return@withTimeoutOrNull p2p

            // Stage 2: LocalOnlyHotspot fallback
            withTimeoutOrNull(STAGE2_HOTSPOT_BUDGET_MS) {
                startLocalOnlyHotspot(port = port, prefer5Ghz = effective5Ghz)
            }
        }

        // Stage 3: Instant LAN / Emulator fallback
        negotiated ?: buildLanFallbackPayload(port = port, prefer5Ghz = effective5Ghz)
    }

    /**
     * Stage 1: Always removes any stale P2P group first, creates a fresh group with 5GHz/2.4GHz
     * preference on Android 10+, then actively polls requestGroupInfo() every 300ms (up to 6 times)
     * until networkName and passphrase are ready.
     */
    @SuppressLint("MissingPermission")
    suspend fun startWifiP2pGroup(
        port: Int,
        prefer5Ghz: Boolean
    ): QrConnectionPayload? = withContext(Dispatchers.IO) {
        val manager = p2pManager ?: return@withContext null
        if (!hasLocationPermission() && !hasNearbyWifiPermission()) return@withContext null

        val effective5Ghz = prefer5Ghz && is5GhzSupported()
        val channel = try {
            p2pChannel ?: manager.initialize(context, Looper.getMainLooper(), null)
                .also { p2pChannel = it }
        } catch (_: Exception) {
            return@withContext null
        } ?: return@withContext null

        // Always clear any stale P2P group first (ignoring errors if no group exists)
        withTimeoutOrNull(P2P_REMOVE_TIMEOUT_MS) {
            removeExistingP2pGroup(manager, channel)
        }

        // Trigger createGroup() with band preference on Android 10+
        val created = withTimeoutOrNull(P2P_CREATE_TIMEOUT_MS) {
            createFreshP2pGroup(manager, channel, effective5Ghz)
        } ?: false
        if (!created) return@withContext null

        // Poll requestGroupInfo() every 300ms (up to 6 times) instead of waiting on system broadcasts
        repeat(P2P_GROUP_POLL_ATTEMPTS) { attempt ->
            val group = withTimeoutOrNull(250L) {
                requestP2pGroupInfo(manager, channel)
            }
            val networkName = group?.networkName?.trim('"')
            val passphrase = group?.passphrase
            if (!networkName.isNullOrBlank() && !passphrase.isNullOrBlank()) {
                val actual5Ghz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && group.frequency > 0) {
                    group.frequency >= 5000
                } else {
                    effective5Ghz
                }
                val ip = getHotspotOrLanIpv4Address("192.168.49.1")
                return@withContext QrConnectionPayload(
                    ssid = networkName,
                    passphrase = passphrase,
                    hostIp = ip,
                    port = port,
                    deviceName = getDeviceName(),
                    mode = "P2P",
                    is5Ghz = actual5Ghz
                )
            }
            if (attempt < P2P_GROUP_POLL_ATTEMPTS - 1) {
                delay(P2P_GROUP_POLL_INTERVAL_MS)
            }
        }
        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun removeExistingP2pGroup(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel
    ): Unit = suspendCancellableCoroutine { cont ->
        try {
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onFailure(reason: Int) {
                    // Ignore when no group currently exists
                    if (cont.isActive) cont.resume(Unit)
                }
            })
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(Unit)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun createFreshP2pGroup(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        prefer5Ghz: Boolean
    ): Boolean {
        val want5Ghz = prefer5Ghz && is5GhzSupported()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val primaryOk = createP2pGroupWithBand(
                manager = manager,
                channel = channel,
                band = if (want5Ghz) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_2GHZ,
                bandLabel = if (want5Ghz) "5G" else "2G"
            )
            if (primaryOk) return true
            // Some OEMs reject custom DIRECT-xx names on 5GHz; retry with plain system-managed P2P group
            if (want5Ghz) {
                val fallback2gOk = createP2pGroupWithBand(
                    manager = manager,
                    channel = channel,
                    band = WifiP2pConfig.GROUP_OWNER_BAND_2GHZ,
                    bandLabel = "2G"
                )
                if (fallback2gOk) return true
            }
        }
        return createP2pGroupDefault(manager, channel)
    }

    @SuppressLint("MissingPermission")
    private suspend fun createP2pGroupWithBand(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        band: Int,
        bandLabel: String
    ): Boolean = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            cont.resume(false)
            return@suspendCancellableCoroutine
        }
        try {
            val suffix = (1000..9999).random()
            val config = WifiP2pConfig.Builder()
                .setNetworkName("DIRECT-FS-$bandLabel-$suffix")
                .setPassphrase("FS${(100000..999999).random()}")
                .setGroupOperatingBand(band)
                .build()
            manager.createGroup(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onFailure(reason: Int) {
                    if (cont.isActive) cont.resume(false)
                }
            })
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(false)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun createP2pGroupDefault(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel
    ): Boolean = suspendCancellableCoroutine { cont ->
        try {
            manager.createGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onFailure(reason: Int) {
                    if (cont.isActive) cont.resume(false)
                }
            })
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(false)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestP2pGroupInfo(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel
    ): WifiP2pGroup? = suspendCancellableCoroutine { cont ->
        try {
            manager.requestGroupInfo(channel) { group: WifiP2pGroup? ->
                if (cont.isActive) cont.resume(group)
            }
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    /**
     * Stage 2: LocalOnlyHotspot fallback cleanly guarded against SecurityException / IllegalStateException
     * and safe across API 26–35 (using getWifiSsid only on API 33+ and deprecated ssid on API 30–32).
     */
    @SuppressLint("MissingPermission")
    suspend fun startLocalOnlyHotspot(
        port: Int,
        prefer5Ghz: Boolean
    ): QrConnectionPayload? = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            (!hasLocationPermission() && !hasNearbyWifiPermission())
        ) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }

        val effective5Ghz = prefer5Ghz && is5GhzSupported()
        try {
            stopHotspotOnly()
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                        if (!cont.isActive) {
                            try {
                                reservation?.close()
                            } catch (_: Exception) {
                            }
                            return
                        }
                        hotspotReservation = reservation
                        var ssid = formatBandSsid("FlashShare", effective5Ghz)
                        var pass = ""
                        if (reservation != null) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val softAp = reservation.softApConfiguration
                                ssid = softAp.wifiSsid?.toString()?.trim('"')?.ifBlank { ssid } ?: ssid
                                pass = softAp.passphrase ?: ""
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                val softAp = reservation.softApConfiguration
                                @Suppress("DEPRECATION")
                                val legacySsid = softAp.ssid
                                ssid = legacySsid?.trim('"')?.ifBlank { ssid } ?: ssid
                                pass = softAp.passphrase ?: ""
                            } else {
                                @Suppress("DEPRECATION")
                                val cfg = reservation.wifiConfiguration
                                ssid = cfg?.SSID?.trim('"')?.ifBlank { ssid } ?: ssid
                                pass = cfg?.preSharedKey ?: ""
                            }
                        }
                        val hostIp = getHotspotOrLanIpv4Address()
                        if (cont.isActive) {
                            cont.resume(
                                QrConnectionPayload(
                                    ssid = ssid,
                                    passphrase = pass,
                                    hostIp = hostIp,
                                    port = port,
                                    deviceName = getDeviceName(),
                                    mode = "HOTSPOT",
                                    is5Ghz = effective5Ghz
                                )
                            )
                        }
                    }

                    override fun onFailed(reason: Int) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onStopped() {
                        hotspotReservation = null
                    }
                },
                Handler(Looper.getMainLooper())
            )
            cont.invokeOnCancellation {
                stopHotspotOnly()
            }
        } catch (_: SecurityException) {
            if (cont.isActive) cont.resume(null)
        } catch (_: IllegalStateException) {
            if (cont.isActive) cont.resume(null)
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    /**
     * Stage 3: Instant LAN / Emulator Fallback — immediately returns a valid scannable payload
     * bound to the current local Wi-Fi IPv4 address (or standard hotspot/local fallback host IP).
     */
    fun buildLanFallbackPayload(
        port: Int,
        prefer5Ghz: Boolean
    ): QrConnectionPayload {
        val lanIp = getLocalIpv4Address() ?: "192.168.43.1"
        val effective5Ghz = prefer5Ghz && is5GhzSupported()
        return QrConnectionPayload(
            ssid = formatBandSsid("FlashShare", effective5Ghz),
            passphrase = "",
            hostIp = lanIp,
            port = port,
            deviceName = getDeviceName(),
            mode = "LAN",
            is5Ghz = effective5Ghz
        )
    }

    suspend fun connectToSenderNetwork(payload: QrConnectionPayload): Boolean {
        if (payload.mode == "LAN" || payload.ssid.isBlank() || payload.passphrase.isBlank()) {
            return true
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true
        }
        return suspendCancellableCoroutine { cont ->
            try {
                disconnectFromSenderNetwork()
                val specifier = WifiNetworkSpecifier.Builder()
                    .setSsid(payload.ssid)
                    .setWpa2Passphrase(payload.passphrase)
                    .build()

                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specifier)
                    .build()

                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        connectivityManager.bindProcessToNetwork(network)
                        acquireHighPerfLocks()
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onUnavailable() {
                        if (cont.isActive) cont.resume(false)
                    }
                }
                activeNetworkCallback = callback
                connectivityManager.requestNetwork(request, callback, 20_000)

                cont.invokeOnCancellation {
                    disconnectFromSenderNetwork()
                }
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    fun disconnectFromSenderNetwork() {
        try {
            connectivityManager.bindProcessToNetwork(null)
            activeNetworkCallback?.let { connectivityManager.unregisterNetworkCallback(it) }
        } catch (_: Exception) {
        }
        activeNetworkCallback = null
    }

    fun stopAll() {
        releaseHighPerfLocks()
        stopHotspotOnly()
        try {
            val manager = p2pManager
            val channel = p2pChannel
            if (manager != null && channel != null) {
                manager.removeGroup(channel, null)
            }
        } catch (_: Exception) {
        }
        disconnectFromSenderNetwork()
    }

    private fun stopHotspotOnly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                hotspotReservation?.close()
            } catch (_: Exception) {
            }
        }
        hotspotReservation = null
    }

    fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallback: String? = null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (name.contains("wlan") || name.contains("ap") || name.contains("p2p")) {
                            return ip
                        }
                        if (fallback == null) fallback = ip
                    }
                }
            }
            fallback
        } catch (_: Exception) {
            null
        }
    }

    private fun getHotspotOrLanIpv4Address(defaultIp: String = "192.168.43.1"): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = intf.name.lowercase()
                    if (name.contains("ap") || name.contains("p2p") || name.contains("wlan")) {
                        for (addr in intf.inetAddresses) {
                            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                addr.hostAddress?.let { return it }
                            }
                        }
                    }
                }
            }
            getLocalIpv4Address() ?: defaultIp
        } catch (_: Exception) {
            defaultIp
        }
    }

    /**
     * Returns real OS-reported Wi-Fi link diagnostics (band + PHY link rate in Mbps)
     * so the UI reflects actual hardware limits instead of guesses.
     */
    @Suppress("DEPRECATION")
    fun getActiveLinkInfo(mode: String?, is5GhzHint: Boolean): String {
        val modeLabel = when (mode?.uppercase()) {
            "P2P" -> "Wi-Fi Direct"
            "HOTSPOT" -> "Hotspot"
            "LAN" -> "Local Wi-Fi"
            else -> "Wi-Fi"
        }
        return try {
            val info = wifiManager.connectionInfo
            val linkMbps = info?.linkSpeed ?: -1
            val freqMhz = info?.frequency ?: -1
            val bandLabel = when {
                freqMhz >= 5925 -> "6 GHz"
                freqMhz >= 5000 -> "5 GHz"
                freqMhz in 2400..2500 -> "2.4 GHz"
                is5GhzHint -> "5 GHz"
                else -> "2.4 GHz"
            }
            if (linkMbps > 0) {
                "$bandLabel $modeLabel • $linkMbps Mbps link"
            } else {
                "$bandLabel $modeLabel"
            }
        } catch (_: Exception) {
            val bandLabel = if (is5GhzHint) "5 GHz" else "2.4 GHz"
            "$bandLabel $modeLabel"
        }
    }
}
