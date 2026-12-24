package dev.aw.engineremotecontroller

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.SystemClock.elapsedRealtime
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

data class UsbTarget(val model: String, val path: String, val name: String)

class RetryGate(private val automatic: Boolean) {
    private var delay = 1000L
    var next = 0L
        private set
    fun failed(now: Long) {
        next = if (automatic) now + delay else Long.MAX_VALUE
        delay = minOf(30000, delay * 2)
    }
    fun received() { delay = 1000 }
    fun permission(granted: Boolean) { next = if (granted) 0 else Long.MAX_VALUE }
}

// Never open another port while the previous session is unwinding its finally block.
internal class UsbWorker(private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private var job: Job? = null
    fun replace(task: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch { mutex.withLock { ensureActive(); task() } }
    }
    fun close() { scope.cancel() }
}

class UsbSerialManager(private val context: Context) {
    private val prefs = BatteryPreferences(context)
    private val usb get() = context.getSystemService(UsbManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reset = AtomicBoolean()
    private val worker = UsbWorker(scope)
    val settings = MutableStateFlow(prefs.load())
    val state = MutableStateFlow(BatteryState())
    val targets = MutableStateFlow<List<UsbTarget>>(emptyList())

    init { start(settings.value, null, false) }

    private fun drivers() = UsbSerialProber.getDefaultProber().findAllDrivers(usb)
        .filter { it is CdcAcmSerialDriver || it is Ch34xSerialDriver }

    private fun target(driver: UsbSerialDriver) = with(driver.device) {
        UsbTarget("%04x:%04x".format(vendorId, productId), deviceName, productName ?: "USB")
    }

    fun refresh() {
        scope.launch { targets.value = runCatching { drivers().map(::target) }.getOrDefault(emptyList()) }
    }

    fun resetStats() { reset.set(true) }

    fun apply(s: BatterySettings, path: String?) {
        if (!s.valid()) return
        prefs.save(s)
        settings.value = s
        start(s, path, true)
    }

    // Serialize restarts even when the previous port is still inside a bounded read.
    private fun start(s: BatterySettings, path: String?, manual: Boolean) {
        worker.replace {
            state.value = BatteryState()
            if (s.enabled) {
                try { Session(s, path, manual).run() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { state.value = BatteryState(Link.ERROR) }
            }
        }
    }

    fun close() { worker.close() }

    private inner class Session(val config: BatterySettings, val path: String?, var ask: Boolean) {
        private val monitor = BatteryMonitor(config)
        private val lines = VoltageLines()
        private val gate = RetryGate(config.reconnect)
        private val action = context.packageName + ".USB." + java.util.UUID.randomUUID()
        private val answered = AtomicBoolean()
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) answered.set(true)
            }
        }
        private var port: UsbSerialPort? = null
        private var connection: UsbDeviceConnection? = null
        private var request: PendingIntent? = null
        private var requestedPath: String? = null
        private var ambiguous = config.requirePath
        private var opened = false
        private var notified = Alarm.NONE
        private var lastNotification = -60000L
        private val notifications get() = context.getSystemService(NotificationManager::class.java)

        private fun disconnect() {
            runCatching { port?.close() }
            runCatching { connection?.close() }
            port = null
            connection = null
            lines.reset()
        }

        private fun connect() {
            val all = drivers()
            targets.value = all.map(::target)
            val matches = all.filter { target(it).model == config.model }
            if (matches.size > 1) ambiguous = true
            val driver = if (ambiguous || (!opened && path != null)) matches.singleOrNull { it.device.deviceName == path }
                else matches.singleOrNull()
            val now = elapsedRealtime()
            if (driver == null) {
                monitor.connection(if (matches.isEmpty() && config.model.isNotEmpty()) Link.ABSENT else Link.SELECT, now)
                gate.failed(now)
                return
            }
            val device = driver.device
            if (!usb.hasPermission(device)) {
                monitor.connection(Link.PERMISSION, now)
                if (ask && (path == null || path == device.deviceName)) {
                    ask = false
                    requestedPath = device.deviceName
                    // Immutable callback is only a wake-up. Recheck the actual grant with UsbManager.
                    request = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                    usb.requestPermission(device, request!!)
                }
                gate.failed(now)
                return
            }
            ask = false
            val handle = checkNotNull(usb.openDevice(device))
            connection = handle
            val serial = driver.ports.first()
            port = serial
            serial.open(handle)
            serial.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            serial.dtr = true
            opened = true
            monitor.connection(Link.WAIT, elapsedRealtime())
        }

        private fun notifyAlarm(alarm: Alarm) {
            if (notified == alarm) return
            if (alarm == Alarm.NONE) notifications.cancel(73)
            else {
                notifications.createNotificationChannel(NotificationChannel("battery", "バッテリー警告", NotificationManager.IMPORTANCE_DEFAULT))
                val now = elapsedRealtime()
                val silent = now - lastNotification < 60000
                notifications.notify(73, NotificationCompat.Builder(context, "battery")
                    .setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("バッテリー監視")
                    .setContentText(alarm.label).setSilent(silent).build())
                if (!silent) lastNotification = now
            }
            notified = alarm
        }

        suspend fun run() {
            val buffer = ByteArray(512)
            var checkAt = 0L
            var lastBytes = 0L
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            try {
                while (currentCoroutineContext().isActive) {
                    if (reset.getAndSet(false)) monitor.resetStats()
                    try {
                        if (answered.getAndSet(false)) {
                            val granted = usb.deviceList[requestedPath]?.let { usb.hasPermission(it) } == true
                            gate.permission(granted)
                            if (!granted) monitor.connection(Link.DENIED, elapsedRealtime())
                        }
                        if (port == null && elapsedRealtime() >= gate.next) connect()
                        val serial = port
                        if (serial != null) {
                            if (elapsedRealtime() >= checkAt) {
                                checkAt = elapsedRealtime() + 1000
                                check(usb.deviceList.containsKey(serial.driver.device.deviceName))
                            }
                            val n = serial.read(buffer, 100)
                            val receivedAt = elapsedRealtime()
                            if (receivedAt - lastBytes >= 3000) lines.reset()
                            if (n > 0) lastBytes = receivedAt
                            lines.feed(buffer, n) {
                                monitor.sample(it, receivedAt, System.currentTimeMillis())
                                gate.received()
                            }
                        }
                    } catch (_: Exception) {
                        disconnect()
                        monitor.connection(Link.ERROR, elapsedRealtime())
                        gate.failed(elapsedRealtime())
                    }
                    val snapshot = monitor.snapshot(elapsedRealtime(), System.currentTimeMillis())
                    if (snapshot.link == Link.STALE && state.value.link != Link.STALE) lines.reset()
                    state.value = snapshot
                    runCatching { notifyAlarm(snapshot.alarm) }.onFailure { notified = snapshot.alarm }
                    delay(if (port == null) 250 else 5)
                }
            } finally {
                disconnect()
                runCatching { request?.cancel() }
                runCatching { context.unregisterReceiver(receiver) }
                runCatching { notifications.cancel(73) }
            }
        }
    }
}
