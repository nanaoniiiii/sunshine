package com.alkaidlab.sunshine.usb

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.alkaidlab.sunshine.controller.ControllerNative
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Own just physical keyboards, and only while the stock DroidDeck session has focus. */
internal class UsbGuestKeyboard {
    private val worker = HandlerThread("Sunshine-USB-Guest-Keys").apply { start() }
    private val handler = Handler(worker.looper)
    private val focusWorker = HandlerThread("Sunshine-USB-Guest-Focus").apply { start() }
    private val focusHandler = Handler(focusWorker.looper)
    private val gate = Any()
    private val wake = ControllerNative.createWake()
    @Volatile private var enabled = false
    @Volatile private var disposed = false
    @Volatile private var usbIds = emptySet<Int>()
    private val devices = linkedMapOf<String, Keyboard>()
    private var nextScan = 0L
    @Volatile private var guestFocused = false
    @Volatile private var generation = 0
    private var wasFocused = false
    private val provider = DroidDeckInputProvider()
    private val watchFocus = object : Runnable {
        override fun run() {
            val current = generation
            if (!enabled || disposed) return
            val foreground = focused()
            synchronized(gate) {
                if (!enabled || disposed || current != generation) return
                if (guestFocused != foreground) {
                    guestFocused = foreground
                    ControllerNative.wake(wake)
                }
                focusHandler.postDelayed(this, 160L)
            }
        }
    }
    private data class Keyboard(
        val input: Int, val output: Int, val id: Int, val pogo: Boolean,
        val readyAt: Long, var grabbed: Boolean = false, var dropped: Boolean = false,
        val routing: DroidDeckKeyboardRouting = DroidDeckKeyboardRouting(),
    )

    fun start(ids: Set<Int>) = synchronized(gate) {
        usbIds = ids
        if (!enabled && !disposed && wake >= 0) {
            enabled = true
            focusHandler.post(watchFocus)
            handler.post(tick)
        }
    }

    fun configure(ids: Set<Int>) {
        if (usbIds == ids) return
        usbIds = ids
        if (wake >= 0) ControllerNative.wake(wake)
    }

    fun stop() = synchronized(gate) {
        enabled = false
        generation++
        guestFocused = false
        focusHandler.removeCallbacks(watchFocus)
        if (wake >= 0) ControllerNative.wake(wake)
        handler.removeCallbacks(tick)
        handler.post { clear(); wasFocused = false; nextScan = 0 }
    }

    fun close(onClosed: () -> Unit) = synchronized(gate) {
        disposed = true
        stop()
        focusWorker.quitSafely()
        handler.post {
            ControllerNative.close(wake)
            try { onClosed() } finally { worker.quitSafely() }
        }
    }

    private fun shell(vararg args: String): String? = runCatching {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        // Each command emits at most one small matching line.
        if (!p.waitFor(1, TimeUnit.SECONDS)) { p.destroyForcibly(); null }
        else if (p.exitValue() == 0) p.inputStream.bufferedReader().use { it.readText() }
        else null
    }.getOrNull()

    private fun focused(): Boolean = UsbSwipeActions.guestFocus(
        shell("sh", "-c", "dumpsys window | grep -m 1 'mCurrentFocus='") ?: ""
    ) == true

    private fun guestKey(code: Int, down: Boolean): Boolean {
        val body = JSONObject().put("type", "key").put("key", code.toString())
            .put("action", if (down) "down" else "up")
        val request = Base64.encodeToString(body.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val started = SystemClock.uptimeMillis()
        val ok = provider.input(request)?.let { JSONObject(it).optBoolean("ok", false) } == true
        if (code == 125 || code == 126) {
            Log.d("SunshineUsbKeys", "Guest Meta down=$down delivered=$ok rpcMs=${SystemClock.uptimeMillis() - started}")
        }
        return ok
    }

    private fun emit(d: Keyboard, code: Int, value: Int, route: DroidDeckKeyboardRouting.Route) {
        if (route == DroidDeckKeyboardRouting.Route.GUEST) {
            // Never fall back to Android for a guest chord: Android owns Meta shortcuts.
            guestKey(code, value == 1)
        } else {
            check(ControllerNative.writeUsbKeyboard(d.output, code, value))
        }
    }

    private fun detach(path: String) {
        val d = devices.remove(path) ?: return
        try {
            // Stop swallowing physical input promptly, then release the guest-owned keys.
            if (d.grabbed) ControllerNative.grab(d.input, false)
            d.routing.drain().forEach { (code, route) -> runCatching { emit(d, code, 0, route) } }
        } finally {
            ControllerNative.close(d.input)
            ControllerNative.destroyGamepad(d.output)
        }
    }

    private fun clear() {
        devices.keys.toList().forEach(::detach)
        provider.close()
    }

    private fun scan(now: Long) {
        val found = ControllerNative.usbKeyboards().mapNotNull { item ->
            val parts = item.split('|')
            if (parts.size != 5) return@mapNotNull null
            val vid = parts[2].toIntOrNull() ?: return@mapNotNull null
            val pid = parts[3].toIntOrNull() ?: return@mapNotNull null
            val pogo = parts[4] == "pogo"
            if (!pogo && (parts[4] != "keyboard" || ((vid shl 16) or pid) !in usbIds)) return@mapNotNull null
            parts[0] to Triple(vid, pid, pogo)
        }.toMap()
        devices.keys.toList().filter { it !in found }.forEach(::detach)
        found.forEach { (path, desc) ->
            if (path in devices) return@forEach
            val (vid, pid, pogo) = desc
            val input = ControllerNative.openUsbKeyboard(path, vid, pid)
            if (input < 0) return@forEach
            val output = ControllerNative.createUsbKeyboard(input)
            if (output < 0) { ControllerNative.close(input); return@forEach }
            devices[path] = Keyboard(input, output, (vid shl 16) or pid, pogo, now + 500)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!enabled || disposed) return
            try {
                val now = SystemClock.uptimeMillis()
                val foreground = guestFocused
                if (wasFocused != foreground) {
                    if (!foreground) clear()
                    wasFocused = foreground
                    nextScan = 0
                }
                if (foreground && now >= nextScan) {
                    if (provider.connect()) scan(now)
                    nextScan = now + 900
                }
                devices.keys.toList().forEach { path ->
                    val d = devices[path] ?: return@forEach
                    if (!d.pogo && d.id !in usbIds) { detach(path); return@forEach }
                    if (!d.grabbed && now >= d.readyAt && ControllerNative.grabUsbKeyboardIdle(d.input)) {
                        d.grabbed = true
                        Log.d("SunshineUsbKeys", "DroidDeck keyboard captured")
                    }
                }
                val fds = devices.values.filter { it.grabbed }.map { it.input }.toIntArray()
                ControllerNative.awaitInput(fds, wake, -1, if (fds.isEmpty()) 90 else 45)
                if (!enabled || disposed) return
                if (!guestFocused && wasFocused) {
                    synchronized(gate) { if (enabled && !disposed) handler.post(this) }
                    return
                }
                for ((path, d) in devices.toList()) {
                    if (!d.grabbed) continue
                    val events = ControllerNative.read(d.input)
                    if (events.firstOrNull()?.let { it < 0 } == true) { detach(path); continue }
                    for (i in 0 until events.size - 2 step 3) {
                        val type = events[i]; val code = events[i + 1]; val value = events[i + 2]
                        if (type == 0 && code == 3) {
                            d.routing.drain().forEach { (key, route) -> emit(d, key, 0, route) }
                            d.dropped = true
                        } else if (d.dropped) {
                            if (type == 0 && code == 0) d.dropped = false
                        } else if (type == 1) {
                            d.routing.edge(code, value)?.let { emit(d, code, value, it) }
                        }
                    }
                }
            } catch (failure: Exception) {
                Log.w("SunshineUsbKeys", "Keyboard capture released", failure)
                clear()
                nextScan = SystemClock.uptimeMillis() + 900
            }
            synchronized(gate) {
                if (enabled && !disposed) handler.post(this)
            }
        }
    }
}
