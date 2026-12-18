package com.alkaidlab.sunshine.usb

import android.content.Context
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.os.*
import android.util.Log
import android.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import com.alkaidlab.sunshine.controller.ControllerNative
import com.alkaidlab.sunshine.service.IUsbPointerService
import java.io.File

private fun traceUsbPointer(message: String) {
    if (Log.isLoggable("SunshineUsbPointer", Log.DEBUG)) Log.d("SunshineUsbPointer", message)
}

/** Shell-backed, process-owned global pointer remapper. It leaves display touchscreens alone. */
class UsbPointerUserService(context: Context) : IUsbPointerService.Stub() {
    constructor() : this(systemContext())
    companion object {
        private fun systemContext(): Context {
            val type = Class.forName("android.app.ActivityThread")
            val thread = type.getMethod("currentActivityThread").invoke(null) ?: type.getMethod("systemMain").invoke(null)
            return type.getMethod("getSystemContext").invoke(thread) as Context
        }
    }
    private val lock = Any()
    private val thread = HandlerThread("Sunshine-USB-Pointer-IO").apply { start() }
    private val handler = Handler(thread.looper)
    private val shellContext = context
    private val swipeThread = HandlerThread("Sunshine-USB-Swipe").apply { start() }
    private val swipeHandler = Handler(swipeThread.looper)
    private var guestKeyboard: UsbGuestKeyboard? = null
    private var destroying = false
    private var loadError = false
    private var running = false
    private var owner: IBinder? = null
    private val death = IBinder.DeathRecipient { destroy() }
    private var wakeFd = -1
    private var watchFd = -1
    private var virtualFd = -1
    private var rotation = 0
    private var allowed = emptySet<Int>()
    private var nextScan = 0L
    private var virtualReadyAt = 0L
    private var reportCount = 0L
    private var tapCount = 0L
    private var dragCount = 0L
    private var recentReportAgeMs = 0L
    private var peakReportAgeMs = 0L
    private var detail = "waiting"
    private data class Physical(val fd: Int, val vid: Int, val pid: Int, val kind: String,
        val pogo: PogoPointer = PogoPointer { traceUsbPointer(it) }, val held: MutableSet<Int> = mutableSetOf(),
        var x: Int = 0, var y: Int = 0, var wheel: Int = 0, var hwheel: Int = 0,
        var gestureLeft: Boolean = false, var dropped: Boolean = false,
        val clicks: PointerClickPulse = PointerClickPulse()) {
        fun holds(code: Int) = code in held || code in clicks.buttons || (code == 272 && gestureLeft)
    }
    private val inputs = linkedMapOf<String, Physical>()

    init {
        try {
            val app = context.packageManager.getApplicationInfo("com.alkaidlab.sunshine", 0)
            System.load(File(app.nativeLibraryDir, "libsunshine_controller.so").absolutePath)
        } catch (_: Throwable) { loadError = true }
    }
    override fun start(owner: IBinder, attachedUsbIds: IntArray, rotation: Int) = synchronized(lock) {
        check(!destroying) { "USB service is closing" }
        check(!loadError) { "USB native library unavailable" }
        if (this.owner != owner) {
            owner.linkToDeath(death, 0)
            runCatching { this.owner?.unlinkToDeath(death, 0) }
            this.owner = owner
        }
        allowed = attachedUsbIds.toSet(); this.rotation = rotation and 3
        val keyboard = guestKeyboard ?: UsbGuestKeyboard(shellContext).also { guestKeyboard = it }
        keyboard.start(allowed)
        if (!running) {
            if (wakeFd < 0) wakeFd = ControllerNative.createWake()
            if (watchFd < 0) watchFd = ControllerNative.watchInputs()
            check(wakeFd >= 0) { "USB pointer wake unavailable" }
            running = true; nextScan = 0; handler.post(poll)
        }
    }
    override fun configure(attachedUsbIds: IntArray, rotation: Int) = synchronized(lock) {
        val ids = attachedUsbIds.toSet()
        val turn = rotation and 3
        if (ids != allowed || turn != this.rotation) {
            allowed = ids; this.rotation = turn; nextScan = 0L
            guestKeyboard?.configure(ids)
            if (wakeFd >= 0) ControllerNative.wake(wakeFd)
        }
    }
    override fun status(): String = synchronized(lock) { "$detail; devices=${inputs.size}; reports=$reportCount; taps=$tapCount; drags=$dragCount; inputAge=${recentReportAgeMs}ms; peakAge=${peakReportAgeMs}ms; rotation=$rotation" }
    private fun emit(dx: Int = 0, dy: Int = 0, wheel: Int = 0, hwheel: Int = 0, button: Int = 0, down: Boolean = false): Boolean {
        if (dx == 0 && dy == 0 && wheel == 0 && hwheel == 0 && button == 0) return true
        if (button != 0) traceUsbPointer("virtual button=$button down=$down")
        return virtualFd >= 0 && ControllerNative.writeUsbVirtualMouse(virtualFd, dx.coerceIn(-32767,32767), dy.coerceIn(-32767,32767),
            wheel.coerceIn(-127,127), hwheel.coerceIn(-127,127), button, down)
    }
    private fun release(path: String) {
        val input = inputs.remove(path) ?: return
        traceUsbPointer("release physical kind=${input.kind}")
        (input.held + input.clicks.buttons + if (input.gestureLeft) setOf(272) else emptySet()).forEach { code ->
            if (inputs.values.none { it.holds(code) }) emit(button=code, down=false)
        }
        try { ControllerNative.grab(input.fd, false) } finally { ControllerNative.close(input.fd) }
    }
    private fun scan(now: Long) {
        val found = ControllerNative.usbPointers().mapNotNull { val part = it.split('|'); if (part.size == 5) part else null }
            .filter { part ->
                val vid=part[2].toIntOrNull() ?: return@filter false
                val pid=part[3].toIntOrNull() ?: return@filter false
                if (part[4] == "pogo") vid == 0 && pid == 0
                else part[4] == "relative" && ((vid shl 16) or pid) in allowed
            }
        val paths = found.map { it[0] }.toSet()
        inputs.keys.toList().filter { it !in paths }.forEach(::release)
        if (found.isEmpty()) { detail = "no physical pointer"; return }
        if (virtualFd < 0) {
            virtualFd = ControllerNative.createUsbVirtualMouse()
            if (virtualFd < 0) { detail = "virtual mouse unavailable: $virtualFd; physical input unchanged"; return }
            virtualReadyAt = now + 650
            detail = "virtual mouse initializing"; return
        }
        if (now < virtualReadyAt) return
        found.filter { it[0] !in inputs }.forEach { part ->
            val vid=part[2].toInt(); val pid=part[3].toInt()
            val fd=ControllerNative.openUsbPointer(part[0],vid,pid)
            if (fd >= 0) {
                if (ControllerNative.grab(fd,true)) inputs[part[0]]=Physical(fd,vid,pid,part[4])
                else ControllerNative.close(fd)
            }
        }
        detail = if (inputs.isEmpty()) "physical pointer unavailable; system input unchanged" else "active"
    }
    private fun sendButton(d: Physical, code: Int, down: Boolean) {
        if (code !in 272..278) return
        if (d.kind == "pogo") d.pogo.button(code, down)
        if (down) finishClicks(code)
        val before = inputs.values.any { it.holds(code) }
        if (down) d.held.add(code) else d.held.remove(code)
        val after = inputs.values.any { it.holds(code) }
        if (before != after) check(emit(button=code,down=after))
    }
    private fun gestureLeft(d: Physical, down: Boolean) {
        if (down) finishClicks(272)
        val before = inputs.values.any { it.holds(272) }
        d.gestureLeft = down
        val after = inputs.values.any { it.holds(272) }
        if (before != after) check(emit(button=272,down=after))
    }
    private fun finishClick(d: Physical, code: Int) {
        if (d.clicks.release(code) && inputs.values.none { it.holds(code) })
            check(emit(button=code,down=false))
    }
    private fun finishClicks(code: Int) = inputs.values.forEach { finishClick(it,code) }
    private fun expireClicks(now: Long) {
        inputs.values.forEach { d -> d.clicks.due(now).forEach { code ->
            val before = inputs.values.any { it.holds(code) }
            d.clicks.advance(code,now)
            val after = inputs.values.any { it.holds(code) }
            if (before != after) check(emit(button=code,down=after))
        } }
    }
    private fun startClick(d: Physical, code: Int, count: Int = 1) {
        finishClicks(code) // independent consecutive taps, never merge two press pulses
        if (inputs.values.any { it.holds(code) }) return
        d.clicks.press(code,SystemClock.uptimeMillis(),count)
        check(emit(button=code,down=true))
        tapCount += count.toLong()
    }
    private fun shellResult(vararg args: String): String? = runCatching {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        if (!process.waitFor(2,TimeUnit.SECONDS)) {
            process.destroyForcibly()
            null
        } else if (process.exitValue() == 0) {
            process.inputStream.bufferedReader().use { it.readText() }
        } else null
    }.getOrNull()

    private fun dispatchSwipe(swipe: UsbSwipe) {
        // Do not block the evdev input thread while querying focus or sending key chords.
        swipeHandler.post {
            if (!synchronized(lock) { running }) return@post
            val focus = shellResult("sh","-c","dumpsys window displays | grep -m 1 'mCurrentFocus='")
                ?: return@post
            val guest = UsbSwipeActions.guestFocus(focus) ?: return@post
            if (guest) {
                // This is the existing, shell-DUMP-protected DroidDeck input API,
                // not arbitrary guest command execution. The APK remains untouched.
                val chord = UsbSwipeActions.guestChord(swipe)
                val payload = JSONObject().put("type","key").put("key",chord.key)
                    .put("modifiers",JSONArray(chord.modifiers)).put("action","tap").put("holdMs",40)
                val request = Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8),Base64.NO_WRAP)
                val result = shellResult("content","call","--uri","content://com.droiddeck.launcher.agent",
                    "--method","input","--extra","request:s:$request")
                traceUsbPointer("swipe action=$swipe guest=true delivered=${result?.contains("\"ok\":true") == true}")
                // A guest error must never fall back to Home/Recents on Android.
                return@post
            }
            val keys = UsbSwipeActions.androidKeys(swipe)
            val held = mutableListOf<Int>()
            val downTime = SystemClock.uptimeMillis()
            fun meta(): Int = held.fold(0) { state,code -> state or when(code) {
                KeyEvent.KEYCODE_META_LEFT -> KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
                KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                else -> 0
            } }
            val manager = shellContext.getSystemService(Context.INPUT_SERVICE) ?: return@post
            val inject = runCatching {
                manager.javaClass.getMethod("injectInputEvent",InputEvent::class.java,Int::class.javaPrimitiveType)
            }.getOrNull() ?: return@post
            fun send(code: Int, action: Int): Boolean {
                val ev = KeyEvent(downTime,SystemClock.uptimeMillis(),action,code,0,meta(),
                    KeyCharacterMap.VIRTUAL_KEYBOARD,0,KeyEvent.FLAG_FROM_SYSTEM,InputDevice.SOURCE_KEYBOARD)
                return runCatching {
                    InputEvent::class.java.getMethod("setDisplayId",Int::class.javaPrimitiveType).invoke(ev,0)
                    inject.invoke(manager,ev,0) == true
                }.getOrDefault(false)
            }
            try {
                for (key in keys) {
                    held.add(key)
                    if (!send(key,KeyEvent.ACTION_DOWN)) break
                }
            } finally {
                while (held.isNotEmpty()) {
                    val key = held.removeAt(held.lastIndex)
                    send(key,KeyEvent.ACTION_UP)
                }
            }
            traceUsbPointer("swipe action=$swipe guest=$guest")
        }
    }
    private val poll = object : Runnable {
        override fun run() {
            val waiting = synchronized(lock) {
                if (!running) return
                val deadline = minOf(nextScan, inputs.values.minOfOrNull { minOf(it.clicks.nextDeadline,it.pogo.nextTapDeadline,it.pogo.nextDragDeadline) } ?: Long.MAX_VALUE)
                inputs.values.map { it.fd }.toIntArray() to
                    (deadline - SystemClock.uptimeMillis()).coerceIn(0, 1000).toInt()
            }
            val flags = ControllerNative.awaitInput(waiting.first,wakeFd,watchFd,waiting.second)
            synchronized(lock) {
                if (!running) return
                try {
                    val now=SystemClock.uptimeMillis()
                    expireClicks(now)
                    // Native returns 2 on idle timeout, 3 only for wake/hotplug.
                    // Do not re-enumerate every /dev/input node after each idle poll.
                    val backlog = mutableSetOf<Int>()
                    deviceLoop@ for ((path,d) in inputs.toList()) {
                        // Drain queued reports before firing wall-clock tap timers.
                        // A second touch may be queued in the next native batch
                        // under CPU pressure. Firing the first click early would
                        // make a later drag look like window-manager double click.
                        for (batch in 0 until 8) {
                            val data=ControllerNative.read(d.fd)
                            if (data.size>=3 && data[0]<0) { release(path); continue@deviceLoop }
                            for (i in 0 until data.size-2 step 3) {
                                val type=data[i];val code=data[i+1];val v=data[i+2]
                                // Discard the rest of a lost report; incomplete contacts are unsafe.
                                if (d.dropped) {
                                    if (type == 0 && code == 0) d.dropped = false
                                    continue
                                }
                                when(type) {
                                    1 -> if(v==0||v==1) sendButton(d,code,v==1)
                                    2 -> when(code) {0->d.x+=v;1->d.y+=v;6->d.hwheel+=v;8->d.wheel+=v}
                                    3 -> if(d.kind=="pogo") d.pogo.abs(code,v)
                                    0 -> if(code==3) { // SYN_DROPPED: cancel held state and await a new report.
                                        traceUsbPointer("SYN_DROPPED kind=${d.kind}")
                                        gestureLeft(d,false)
                                        d.clicks.codes.toList().forEach { finishClick(d,it) }
                                        d.held.toList().forEach { sendButton(d,it,false) }
                                        d.dropped=true; d.pogo.reset();d.x=0;d.y=0;d.wheel=0;d.hwheel=0
                                    } else if(code==0) {
                                        // EVIOCSCLOCKID uses CLOCK_MONOTONIC; subtract modulo 32 bits.
                                        val at = SystemClock.uptimeMillis()
                                        val age = (at.toInt() - v).toLong().coerceAtLeast(0L)
                                        recentReportAgeMs = age
                                        peakReportAgeMs = maxOf(peakReportAgeMs, age)
                                        if(d.kind=="pogo") {
                                            val reportTime = at - age
                                            val timedTap = d.pogo.flushTap(reportTime)
                                            if(timedTap!=0) startClick(d,timedTap)
                                            if(d.pogo.flushDrag(reportTime)) { gestureLeft(d,true); dragCount++ }
                                            val frame=d.pogo.frame(reportTime,rotation)
                                            // Press before movement, release after movement. Physical and
                                            // synthesized buttons are independently owned across all devices.
                                            if(frame.drag > 0) { gestureLeft(d,true); dragCount++ }
                                            // Do not drag for the tail end of an unrelated single-click
                                            // pulse when a new contact starts moving immediately.
                                            if (frame.drag <= 0 && (frame.dx != 0 || frame.dy != 0) && d.clicks.isSingle(272))
                                                finishClick(d,272)
                                            check(emit(frame.dx,frame.dy,frame.wheel,frame.hwheel))
                                            if(frame.drag < 0) gestureLeft(d,false)
                                            if(frame.tap!=0) startClick(d,frame.tap,frame.clickCount)
                                            frame.swipe?.let(::dispatchSwipe)
                                        } else check(emit(d.x,d.y,d.wheel,d.hwheel))
                                        d.x=0;d.y=0;d.wheel=0;d.hwheel=0;reportCount++
                                    }
                                }
                            }
                            if (data.size < 128 * 3) break
                            if (batch == 7) backlog.add(d.fd)
                        }
                    }
                    val drainedAt = SystemClock.uptimeMillis()
                    inputs.values.filter { it.fd !in backlog }.forEach { d ->
                        val tap = d.pogo.flushTap(drainedAt)
                        if (tap != 0) startClick(d,tap)
                        if (d.pogo.flushDrag(drainedAt)) { gestureLeft(d,true); dragCount++ }
                    }
                    expireClicks(drainedAt)
                    // Drain ready input first; device discovery must not delay queued reports.
                    if (backlog.isEmpty() && ((flags and 3) == 3 || now >= nextScan)) {
                        scan(now)
                        nextScan = if (virtualFd >= 0 && inputs.isEmpty() && now < virtualReadyAt) virtualReadyAt else now + 1000
                    }
                } catch (_: Throwable) {
                    // If virtual injection dies, *release* original devices before exiting.
                    stopLocked(); handler.post { destroy() }; return
                }
                if(running) handler.post(this)
            }
        }
    }
    private fun stopLocked() {
        guestKeyboard?.stop()
        running=false; if(wakeFd>=0)ControllerNative.wake(wakeFd)
        handler.removeCallbacks(poll)
        swipeHandler.removeCallbacksAndMessages(null)
        inputs.keys.toList().forEach(::release)
        if(virtualFd>=0) {ControllerNative.destroyGamepad(virtualFd);virtualFd=-1}
        detail="stopped";nextScan=0L;recentReportAgeMs=0;peakReportAgeMs=0
    }
    override fun stop() = synchronized(lock) { stopLocked() }
    override fun destroy() {
        synchronized(lock) {
            if (destroying) return
            destroying = true
            stopLocked()
            runCatching { owner?.unlinkToDeath(death, 0) }
            owner = null
        }
        val finish = {
            handler.post {
                ControllerNative.close(wakeFd); ControllerNative.close(watchFd)
                swipeThread.quitSafely()
                System.exit(0)
            }
            Unit
        }
        guestKeyboard?.close(finish) ?: finish()
    }
}
