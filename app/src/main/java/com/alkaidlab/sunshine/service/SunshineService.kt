package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
import android.app.Notification
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.alkaidlab.sunshine.R
import com.alkaidlab.sunshine.api.SunshineApiServer
import com.alkaidlab.sunshine.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.combine
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.coroutines.coroutineContext

class SunshineService : Service() {

    companion object {
        // Process-wide ordering also covers a new Service instance starting
        // while the previous instance's mDNS goodbye/close is still pending.
        private val discoveryExecutor = java.util.concurrent.Executors.newSingleThreadExecutor {
            Thread(it, "SunshineDiscovery")
        }
        const val ACTION_START = "com.alkaidlab.sunshine.ACTION_START"
        const val ACTION_STOP = "com.alkaidlab.sunshine.ACTION_STOP"
        const val ACTION_EXIT_DESKTOP = "com.alkaidlab.sunshine.ACTION_EXIT_DESKTOP"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val EXTRA_AUTOMATIC_CAPTURE = "automatic_capture"

        private const val CHANNEL_ID = "sunshine_service_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentIp: String = "127.0.0.1"
            private set

        @Volatile
        var currentVpnIp: String? = null
            private set

        @Volatile
        var currentIpv6: String? = null
            private set

        data class NetworkSnapshot(
            val lanIp: String,
            val vpnIp: String?,
            val ipv6: String?
        )

        fun refreshNetworkAddresses(): NetworkSnapshot {
            var detectedLan: String? = null
            var detectedVpn: String? = null
            var detectedIpv6: String? = null

            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()

                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    val isVpnIface = name.startsWith("tun") || name.startsWith("tailscale") ||
                            name.startsWith("wg") || name.startsWith("utun") || name.startsWith("ppp")

                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr.isLoopbackAddress) continue

                        if (addr is java.net.Inet4Address) {
                            val ip = addr.hostAddress ?: continue
                            val isCgnat = isTailscaleCgnat(ip)
                            if (isVpnIface || isCgnat) {
                                if (detectedVpn == null) detectedVpn = ip
                            } else {
                                if (name.contains("wlan")) {
                                    detectedLan = ip
                                } else if (detectedLan == null) {
                                    detectedLan = ip
                                }
                            }
                        } else if (addr is java.net.Inet6Address) {
                            if (!addr.isLinkLocalAddress && !addr.isSiteLocalAddress && !addr.isMulticastAddress) {
                                val host = (addr.hostAddress ?: "").split("%")[0]
                                if (host.isNotBlank()) {
                                    if (detectedIpv6 == null || host.startsWith("2") || host.startsWith("3")) {
                                        detectedIpv6 = host
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                SunshineLogManager.log("NET_ERR", "Error detecting network: ${e.message}")
            }

            val finalLan = detectedLan ?: "127.0.0.1"
            currentIp = finalLan
            currentVpnIp = detectedVpn
            currentIpv6 = detectedIpv6
            return NetworkSnapshot(finalLan, detectedVpn, detectedIpv6)
        }

        private fun isTailscaleCgnat(ip: String): Boolean {
            val parts = ip.split(".")
            if (parts.size == 4 && parts[0] == "100") {
                val second = parts[1].toIntOrNull() ?: return false
                return second in 64..127
            }
            return false
        }

        fun start(context: Context, resultData: Intent? = null, automaticCapture: Boolean = false) {
            val intent = Intent(context, SunshineService::class.java).apply {
                action = ACTION_START
                if (resultData != null) putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_AUTOMATIC_CAPTURE, automaticCapture)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SunshineService::class.java))
        }

    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val management = ServiceResources<SunshineApiServer>({ it.stop() }, {
        SunshineLogManager.log("HTTP_SERVER_ERR", "Management resource close failed: ${it.message}")
    })
    private val discovery = ServiceResources<JmDNS>({ it.close() }, {
        SunshineLogManager.log("MDNS_ERR", "Discovery resource close failed: ${it.message}")
    })
    private val discoveryChanges = Channel<Unit>(Channel.CONFLATED)
    private val networkRevision = java.util.concurrent.atomic.AtomicLong()
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var watchingNetworks = false
    // Only touched by discoveryExecutor.
    private var advertisedNetwork: NetworkSnapshot? = null
    private var advertisedRevision = -1L
    private val networkEvents = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { networkRevision.incrementAndGet(); discoveryChanges.trySend(Unit) }
        override fun onLost(network: Network) { networkRevision.incrementAndGet(); discoveryChanges.trySend(Unit) }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) { discoveryChanges.trySend(Unit) }
    }
    private val streamingPower by lazy { StreamingPowerManager(this) }
    private val engineClient by lazy { SunshineEngineClient(this) }
    private val bootCapture by lazy { BootCaptureBootstrap(this, serviceScope) }
    private val startupWake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sunshine:CaptureStartup").apply {
            setReferenceCounted(false)
        }
    }

    private fun releaseStartupWake() { if (startupWake.isHeld) startupWake.release() }
    private var waitingForFirstUnlock = false
    private var watchingUnlock = false
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_USER_PRESENT || !waitingForFirstUnlock) return
            waitingForFirstUnlock = false
            serviceScope.launch(Dispatchers.Main.immediate) {
                // An earlier locked attempt can have timed out and entered
                // BootCaptureBootstrap's short retry backoff.
                delay(5500)
                if (isRunning && ServiceStartupSettings.read(this@SunshineService).instantConnect &&
                    SunshineRuntimeManager.getInstance().getMediaProjection() == null) {
                    if (getSystemService(KeyguardManager::class.java).isDeviceLocked) waitingForFirstUnlock = true
                    else prepareAutomaticCapture()
                }
            }
        }
    }

    private fun prepareAutomaticCapture() {
        if (!ServiceStartupSettings.read(this).instantConnect ||
            SunshineRuntimeManager.getInstance().getMediaProjection() != null) {
            waitingForFirstUnlock = false
            releaseStartupWake()
            return
        }
        waitingForFirstUnlock = getSystemService(KeyguardManager::class.java).isDeviceLocked
        startupWake.acquire(90000)
        bootCapture.prepare {
            if (SunshineRuntimeManager.getInstance().getMediaProjection() != null) waitingForFirstUnlock = false
            else if (ServiceStartupSettings.read(this).instantConnect && getSystemService(KeyguardManager::class.java).isDeviceLocked)
                waitingForFirstUnlock = true
            releaseStartupWake()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            androidx.core.content.ContextCompat.registerReceiver(this, unlockReceiver,
                IntentFilter(Intent.ACTION_USER_PRESENT), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            watchingUnlock = true
        } catch (error: RuntimeException) {
            SunshineLogManager.log("BOOT", "Unlock receiver unavailable: " + error.javaClass.simpleName)
        }
        SunshineRuntimeManager.getInstance().initialize(this)
        SunshineRuntimeManager.getInstance().engineClient = engineClient
        SunshineRuntimeManager.getInstance().captureRecovery = bootCapture
        // Observe local-only Wi-Fi and VPN interfaces too. Discovery does not
        // require internet validation and must not restart the streaming engine.
        try {
            val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            connectivity.registerNetworkCallback(request, networkEvents)
            watchingNetworks = true
        } catch (error: RuntimeException) {
            SunshineLogManager.log("NETWORK_WARN", "Network monitoring unavailable: ${error.message}")
        }
        serviceScope.launch {
            for (change in discoveryChanges) {
                delay(350)
                if (!isRunning) continue
                discoveryExecutor.execute { refreshDiscovery() }
            }
        }
        val runtime = SunshineRuntimeManager.getInstance()
        // Some OEMs recreate a foreground Service without a useful start
        // command. A restored notification alone is not a running host.
        serviceScope.launch(Dispatchers.Main.immediate) {
            delay(2000)
            if (HostRecoveryPolicy.recoverCreatedHost(ServiceStartupSettings.read(this@SunshineService).keepAlive, isRunning)) {
                try {
                    SunshineLogManager.log("RECOVERY", "Restored service without a running host; starting engine")
                    startForeground(NOTIFICATION_ID, buildNotification(tr("正在恢复 Sunshine 串流服务…", "Restoring Sunshine streaming…")),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    ensureHostStarted()
                    if (ServiceStartupSettings.read(this@SunshineService).instantConnect)
                        prepareAutomaticCapture()
                } catch (error: RuntimeException) {
                    SunshineLogManager.log("RECOVERY", "Background host restart rejected: ${error.javaClass.simpleName}")
                    stopSelf()
                }
            }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            runtime.engineReady.collect {
                if (isRunning) updateNotification(buildStatusString(refreshNetworkAddresses()))
            }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            combine(runtime.isStreaming, runtime.streamingSettings) { active, settings -> active to settings.wifiLowLatency }
                .collect { (active, lowLatency) -> streamingPower.update(active, lowLatency) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_EXIT_DESKTOP -> {
                if (!isRunning) {
                    // An old notification action can reach a restarted process.
                    if (ServiceStartupSettings.read(this).keepAlive) {
                        startForeground(NOTIFICATION_ID, buildNotification(tr("正在恢复 Sunshine 串流服务…", "Restoring Sunshine streaming…")),
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                        ensureHostStarted()
                        if (ServiceStartupSettings.read(this).instantConnect) prepareAutomaticCapture()
                    } else {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                }
                serviceScope.launch { SunshineRuntimeManager.getInstance().exitVirtualScreen() }
                return if (ServiceStartupSettings.read(this).keepAlive) START_STICKY else START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                val automatic = resultData == null && (intent == null || intent.getBooleanExtra(EXTRA_AUTOMATIC_CAPTURE, false))
                // Android 14 requires consent before a mediaProjection foreground service.
                val foregroundType = if (resultData != null || SunshineRuntimeManager.getInstance().getMediaProjection() != null) {
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }
                startForeground(NOTIFICATION_ID, buildNotification(tr("正在初始化推流服务...", "Starting the streaming service…")), foregroundType)
                ensureHostStarted()
                if (resultData != null && SunshineRuntimeManager.getInstance().getMediaProjection() == null) {
                    try {
                        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        val projection = mpm.getMediaProjection(-1, resultData)
                        projection.registerCallback(object : MediaProjection.Callback() {
                            override fun onStop() {
                                SunshineLogManager.log("MEDIA_PROJ", "MediaProjection stopped by system")
                                SunshineRuntimeManager.getInstance().onProjectionStopped(projection)
                                serviceScope.launch(Dispatchers.Main) {
                                    delay(150)
                                    if (isRunning) updateNotification(buildStatusString(refreshNetworkAddresses()))
                                }
                            }
                        }, null)
                        SunshineRuntimeManager.getInstance().setMediaProjection(projection)
                    } catch (e: Exception) {
                        SunshineLogManager.log("MEDIA_PROJ_ERR", "Error setting MediaProjection: ${e.message}")
                    }
                }

                updateNotification(buildStatusString(refreshNetworkAddresses()))
                if (automatic) {
                    prepareAutomaticCapture()
                }
            }
        }
        return if (ServiceStartupSettings.read(this).keepAlive) START_STICKY else START_NOT_STICKY
    }

    private fun buildStatusString(net: NetworkSnapshot): String {
        val runtime = SunshineRuntimeManager.getInstance()
        if (!runtime.engineReady.value) return tr("串流引擎正在启动或恢复，暂不可连接", "Streaming engine is starting. Try connecting again shortly.")
        if (runtime.getMediaProjection() == null) {
            if (runtime.hasIndependentDesktopCapture()) return tr("独立虚拟屏正在串流；主屏录制及音频已停止", "Independent desktop streaming; primary capture and audio have stopped.")
            return tr("等待录屏授权；点此打开 Sunshine", "Waiting for screen capture permission. Tap to open Sunshine.")
        }
        val sb = StringBuilder(tr("服务运行中: ", "Service running: ")).append(net.lanIp)
        if (net.vpnIp != null) sb.append(" | VPN: ").append(net.vpnIp)
        if (net.ipv6 != null) sb.append(" | IPv6")
        return sb.toString()
    }

    private fun ensureHostStarted() {
        if (isRunning) return
        // Optional controller setup must never gate the native host startup.
        initAndStartServers()
        try { com.alkaidlab.sunshine.controller.ControllerAdapter.start(this) }
        catch (error: RuntimeException) {
            SunshineLogManager.log("CONTROLLER_WARN", "Controller startup failed: ${error.message}")
        }
        try {
            com.alkaidlab.sunshine.usb.UsbGlobalPointerAdapter.start(this)
            com.alkaidlab.sunshine.usb.UsbPeerManager.syncIfEnabled(this)
        }
        catch (error: RuntimeException) { SunshineLogManager.log("USB_WARN", "USB pointer startup failed: ${error.message}") }
    }

    private fun initAndStartServers() {
        isRunning = true
        val net = refreshNetworkAddresses()
        updateNotification(buildStatusString(net))
        SunshineLogManager.log("NETWORK", "Detected LAN IPv4: ${net.lanIp}, VPN: ${net.vpnIp ?: "None"}, IPv6: ${net.ipv6 ?: "None"}")

        serviceScope.launch {
            try {
                // Prepare identity before the API creates its initial pairing state.
                val identity = HostIdentityFiles.prepare(filesDir)
                val stateFile = File(filesDir, "sunshine_state.json")

                // A stale management socket after a stop must not prevent the
                // streaming engine from coming back on its GameStream ports.
                SunshineRuntimeManager.getInstance().reloadConfig(this@SunshineService)
                val serverName = "Sunshine-${Build.MANUFACTURER}-${Build.MODEL}"
                // Discovery may wait on multicast for seconds at boot. It must
                // never gate engine startup or capture readiness.
                ensureActive()
                engineClient.start(serverName, identity.certificate.absolutePath, identity.privateKey.absolutePath, stateFile.absolutePath)
                serviceScope.launch { startManagement() }
                discoveryChanges.trySend(Unit)

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SunshineLogManager.log("INIT_ERR", "Error initializing SunshineService: ${e.message}")
                if (serviceScope.isActive) stopSelf()
            }
        }
    }

    private suspend fun startManagement() {
        repeat(4) { attempt ->
            coroutineContext.ensureActive()
            val generation = management.begin() ?: return
            try {
                if (management.install(generation, { SunshineApiServer(this, 47990) }, { it.start() })) {
                    SunshineLogManager.log("HTTP_SERVER", "Local management API listening on http://127.0.0.1:47990")
                }
                return
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                SunshineLogManager.log("HTTP_SERVER_ERR", "Management start failed (${attempt + 1}/4): ${error.message}")
            }
            if (attempt < 3) delay(1000L shl attempt)
        }
    }

    private fun refreshDiscovery() {
        if (!serviceScope.isActive || !isRunning) return
        val current = refreshNetworkAddresses()
        val topology = networkRevision.get()
        if (advertisedNetwork == current && advertisedRevision == topology) return
        advertisedNetwork = current
        advertisedRevision = topology
        updateNotification(buildStatusString(current))
        SunshineLogManager.log("NETWORK", "Host network refreshed: ${current.lanIp}, VPN=${current.vpnIp}, IPv6=${current.ipv6}")
        val revision = discovery.begin() ?: return
        registerMdns("Sunshine-${Build.MANUFACTURER}-${Build.MODEL}", current, revision)
    }

    private fun registerMdns(serverName: String, network: NetworkSnapshot, revision: Long) {
        val addresses = linkedMapOf(network.lanIp to serverName)
        network.vpnIp?.takeIf { it != network.lanIp }?.let { addresses[it] = "$serverName-VPN" }
        network.ipv6?.let { addresses[it] = "$serverName-IPv6" }
        for ((address, name) in addresses) {
            try {
                val ip = InetAddress.getByName(address)
                if (ip.isLoopbackAddress || ip.isAnyLocalAddress) continue
                val registered = discovery.install(revision, { JmDNS.create(ip) }) {
                    it.registerService(ServiceInfo.create("_nvstream._tcp.local.", name, 47989, "Sunshine on Android"))
                }
                if (registered) SunshineLogManager.log("MDNS", "Registered mDNS service on $address:47989 as $name")
            } catch (error: Exception) {
                SunshineLogManager.log("MDNS_ERR", "Registration failed on $address: ${error.message}")
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                tr("Sunshine 串流服务", "Sunshine streaming service"),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = tr("显示 Sunshine 串流服务的运行状态", "Shows the Sunshine streaming service status")
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(tr("Sunshine 串流服务", "Sunshine streaming service"))
            .setContentText(statusText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(0, tr("退出桌面 / 恢复主屏", "Exit desktop / restore main screen"), PendingIntent.getService(this, 2,
                Intent(this, SunshineService::class.java).setAction(ACTION_EXIT_DESKTOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (ServiceStartupSettings.read(this).keepAlive) {
            SunshineLogManager.log("SERVICE", "UI task removed; retaining sticky host service")
            if (!isRunning) ensureHostStarted()
            // Xiaomi can launch a new Service solely to deliver task removal;
            // no ACTION_START is supplied in that process. Restore capture,
            // not just the engine, when the user enabled instant-connect.
            if (ServiceStartupSettings.read(this).instantConnect &&
                SunshineRuntimeManager.getInstance().getMediaProjection() == null) {
                prepareAutomaticCapture()
            }
        } else stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        serviceScope.cancel()
        if (watchingUnlock) {
            try { unregisterReceiver(unlockReceiver) } catch (_: RuntimeException) {}
            watchingUnlock = false
        }
        waitingForFirstUnlock = false
        management.close()
        discoveryChanges.close()
        if (watchingNetworks) {
            try { connectivity.unregisterNetworkCallback(networkEvents) } catch (_: RuntimeException) {}
            watchingNetworks = false
        }
        // JmDNS.close() can wait seconds for goodbye traffic after Wi-Fi loss.
        // Fence new resources now; drain on the same queue as registration.
        discovery.close { cleanup -> discoveryExecutor.execute { cleanup() } }
        releaseStartupWake()
        com.alkaidlab.sunshine.controller.ControllerAdapter.stop()
        com.alkaidlab.sunshine.usb.UsbGlobalPointerAdapter.stop()
        com.alkaidlab.sunshine.usb.UsbPeerManager.close()
        engineClient.stop()
        SunshineRuntimeManager.getInstance().engineClient = null
        SunshineRuntimeManager.getInstance().captureRecovery = null
        SunshineRuntimeManager.getInstance().releaseAll()

        serviceScope.cancel()
        streamingPower.release()
        SunshineLogManager.log("SERVICE", "SunshineService destroyed")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun dump(fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        // ActivityManager enforces DUMP permission before invoking a Service dump.
        // Ordinary bug reports never include the management credential.
        if (args?.contains("--admin-token") == true) {
            val token = com.alkaidlab.sunshine.api.LocalApiAccess.authorization(47990)?.removePrefix("Bearer ")
            if (token != null) writer.println("SUNSHINE_ADMIN_TOKEN=$token")
            else writer.println("Sunshine management service is not ready")
        } else {
            val runtime = SunshineRuntimeManager.getInstance()
            writer.println("SunshineService running=$isRunning engineReady=${runtime.engineReady.value} captureReady=${runtime.getMediaProjection() != null}")
        }
    }
}
