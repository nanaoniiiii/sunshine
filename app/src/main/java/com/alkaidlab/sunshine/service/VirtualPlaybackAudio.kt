package com.alkaidlab.sunshine.service

import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.SystemClock
import android.util.Log

/** AOSP VirtualAudioSession-style exclusive remote-submix routing, scoped to
 * application UIDs actually on the owned secondary display. Runs as the
 * authorized Shizuku shell service, never as the ordinary application UID.
 * No RENDER flag: selected audio is diverted, not duplicated to the speaker. */
internal class VirtualPlaybackAudio(private val shell: Context) {
    private val lock = Any()
    private var enabledDisplay = -1
    private var uids = emptySet<Int>()
    private var generation = 0
    private var nextScan = 0L
    private var policy: Any? = null
    private var record: AudioRecord? = null
    private var status = 1 // 0 = routed; 1 = no eligible app; -1 = backend unavailable
    private var firstFailure = ""
    private var toneTest = false
    private var toneN = 0
    private var tone440c = 0.0; private var tone440s = 0.0
    private var tone880c = 0.0; private var tone880s = 0.0
    private fun resetToneTest() { toneN=0; tone440c=0.0; tone440s=0.0; tone880c=0.0; tone880s=0.0 }
    private fun checkTone(pcm: ShortArray, count: Int) {
        if (!toneTest) return
        for (i in 0 until count step 2) {
            val sample = (pcm[i].toInt()+pcm[i+1].toInt())/2.0
            val angle = 2.0 * kotlin.math.PI * toneN / 48000
            tone440c += sample*kotlin.math.cos(angle*440); tone440s += sample*kotlin.math.sin(angle*440)
            tone880c += sample*kotlin.math.cos(angle*880); tone880s += sample*kotlin.math.sin(angle*880)
            if (++toneN == 48000) {
                Log.i("SunshineVirtualAudio", "test tones amplitude local440=${(2*kotlin.math.hypot(tone440c,tone440s)/toneN).toInt()} remote880=${(2*kotlin.math.hypot(tone880c,tone880s)/toneN).toInt()}")
                resetToneTest()
            }
        }
    }
    private val manager: AudioManager get() = shell.getSystemService(AudioManager::class.java)
    private val activityManager: ActivityManager get() = shell.getSystemService(ActivityManager::class.java)
    private val format = AudioFormat.Builder().setSampleRate(48000)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
    private val ruleClass by lazy { Class.forName("android.media.audiopolicy.AudioMixingRule") }
    private val ruleBuilderClass by lazy { Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder") }
    private val mixClass by lazy { Class.forName("android.media.audiopolicy.AudioMix") }
    private val mixBuilderClass by lazy { Class.forName("android.media.audiopolicy.AudioMix\$Builder") }
    private val policyClass by lazy { Class.forName("android.media.audiopolicy.AudioPolicy") }
    private val policyBuilderClass by lazy { Class.forName("android.media.audiopolicy.AudioPolicy\$Builder") }

    fun start(displayId: Int): Boolean = synchronized(lock) {
        if (displayId <= 0) return@synchronized false
        stopLocked()
        enabledDisplay = displayId
        nextScan = 0L
        true
    }
    fun stop() = synchronized(lock) { stopLocked() }
    private fun stopLocked() {
        enabledDisplay = -1; nextScan = 0; releaseRoute(); status = 1
    }
    private fun releaseRoute() {
        generation++
        val r = record; record = null
        runCatching { r?.stop() }; runCatching { r?.release() }
        val old = policy; policy = null
        if (old != null) {
            // Synchronous unregister releases the remote submix and restores
            // normal physical audio routing before applying another UID set.
            try { manager.javaClass.getMethod("unregisterAudioPolicy", policyClass).invoke(manager, old) }
            catch (error: Exception) { Log.w("SunshineVirtualAudio", "Unregister failed", error) }
        }
        uids = emptySet(); toneTest = false; resetToneTest()
    }

    private fun selectedUids(displayId: Int): Set<Int> {
        @Suppress("DEPRECATION") val tasks = activityManager.getRunningTasks(1000)
        val excluded = setOf(shell.applicationInfo.uid, shell.packageManager.getApplicationInfo("com.alkaidlab.sunshine", 0).uid)
        fun uidOf(pkg: String, user: Int): Int {
            if (user == 0) return shell.packageManager.getApplicationInfo(pkg, 0).uid
            return shell.packageManager.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.javaPrimitiveType)
                .invoke(shell.packageManager, pkg, user) as Int
        }
        val items = tasks.map { task ->
            val type = task.javaClass
            val id = type.getField("displayId").getInt(task)
            val user = type.getField("userId").getInt(task)
            val components = listOfNotNull(task.topActivity, task.baseActivity).map { it.packageName }.distinct()
            VirtualAudioUidPolicy.Task(id, components.map { uidOf(it, user) }.toSet())
        }
        return VirtualAudioUidPolicy.select(items, displayId, excluded)
    }

    private fun openRoute(target: Set<Int>) {
        check(target.isNotEmpty())
        val rb = ruleBuilderClass.getConstructor().newInstance()
        val matchUid = ruleClass.getField("RULE_MATCH_UID").getInt(null)
        val matchUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
        val add = ruleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
        ruleBuilderClass.getMethod("setTargetMixRole", Int::class.javaPrimitiveType)
            .invoke(rb, ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null))
        target.sorted().forEach { add.invoke(rb, matchUid, it) }
        // Exclude calls, alarms, notifications and microphone paths. No opt-out
        // override for protected audio. These are the existing playback usages.
        listOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN).forEach {
            add.invoke(rb, matchUsage, AudioAttributes.Builder().setUsage(it).build())
        }
        ruleBuilderClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType).invoke(rb, false)
        val rule = ruleBuilderClass.getMethod("build").invoke(rb)
        val mb = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mb, format)
        mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
            .invoke(mb, mixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null))
        val mix = mixBuilderClass.getMethod("build").invoke(mb)
        val pb = policyBuilderClass.getConstructor(Context::class.java).newInstance(shell)
        policyBuilderClass.getMethod("addMix", mixClass).invoke(pb, mix)
        val nextPolicy = policyBuilderClass.getMethod("build").invoke(pb)
        val result = manager.javaClass.getMethod("registerAudioPolicy", policyClass).invoke(manager, nextPolicy) as Int
        check(result == 0) { "AudioPolicy registration=$result" }
        policy = nextPolicy
        // AudioPolicy's convenience sink may use ActivityThread's app package
        // rather than the actual shell UID. Build the same registered mix sink
        // with the real shell attribution on Android versions supporting it.
        val builder = AudioRecord.Builder()
        val contextSetter = runCatching { builder.javaClass.getMethod("setContext", Context::class.java) }.getOrNull()
        val r = if (contextSetter != null) {
            val attrs = AudioAttributes.Builder()
            attrs.javaClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(attrs, 8)
            val address = mixClass.getMethod("getRegistration").invoke(mix)
            attrs.javaClass.getMethod("addTag", String::class.java).invoke(attrs, "addr=$address")
            attrs.javaClass.getMethod("addTag", String::class.java).invoke(attrs, "fixedVolume")
            val input = AudioFormat.Builder(format).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            val recordingContext = if (android.os.Build.VERSION.SDK_INT >= 31 &&
                android.os.Process.myUid() == 2000 &&
                shell.packageManager.getApplicationInfo("com.android.shell", 0).uid == android.os.Process.myUid()) {
                ShellRecordingContext(shell)
            } else shell
            contextSetter.invoke(builder, recordingContext)
            builder.javaClass.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(builder, attrs.build())
            builder.setAudioFormat(input).setBufferSizeInBytes(
                AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            ).build()
        } else policyClass.getMethod("createAudioRecordSink", mixClass).invoke(nextPolicy, mix) as? AudioRecord
            ?: error("AudioPolicy returned no record")
        record = r
        check(r.state == AudioRecord.STATE_INITIALIZED) { "Remote submix not initialized" }
        r.startRecording()
        check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Remote submix not recording" }
        uids = target; status = 0; firstFailure = ""
        toneTest = com.alkaidlab.sunshine.BuildConfig.VERSION_NAME.contains("virtual-audio-test") && runCatching {
            target == setOf(shell.packageManager.getApplicationInfo("com.sunshine.audiotest.remote",0).uid)
        }.getOrDefault(false)
        Log.i("SunshineVirtualAudio", "exclusive audio route active for ${target.size} virtual-display UID(s)")
    }

    /** [generation, status, signed PCM samples...]. A bounded 10 ms read leaves the
     * display service free for input and teardown. A UID change invalidates all
     * old PCM in the host's buffer. Never fall back to a global capture. */
    fun read(displayId: Int, samples: Int): IntArray = synchronized(lock) {
        val n = samples.coerceIn(2, 1920) / 2 * 2
        if (enabledDisplay != displayId || displayId <= 0) return@synchronized intArrayOf(generation, 1)
        val now = SystemClock.uptimeMillis()
        if (now >= nextScan) {
            nextScan = now + 250L
            try {
                val selected = selectedUids(displayId)
                if (selected != uids || (selected.isNotEmpty() && record == null)) {
                    releaseRoute(); status = 1
                    if (selected.isNotEmpty()) openRoute(selected)
                    else firstFailure = ""
                } else if (selected.isEmpty()) status = 1
            } catch (error: Exception) {
                releaseRoute(); status = -1; nextScan = now + 1000L
                val message = (error.cause ?: error).message ?: error.javaClass.simpleName
                if (message != firstFailure) { firstFailure = message; Log.e("SunshineVirtualAudio", "Isolated routing unavailable: $message", error) }
            }
        }
        val r = record ?: return@synchronized intArrayOf(generation, status)
        val pcm = ShortArray(n)
        val read = try { r.read(pcm, 0, n, AudioRecord.READ_BLOCKING) } catch (_: Exception) { -1 }
        if (read < 0) { releaseRoute(); status = -1; return@synchronized intArrayOf(generation, status) }
        val count = read / 2 * 2
        checkTone(pcm, count)
        return@synchronized IntArray(count + 2) { i -> when (i) { 0 -> generation; 1 -> status; else -> pcm[i-2].toInt() } }
    }
}

/** A Shizuku starter can retain the launching app's attribution even after
 * createPackageContext. Use the actual, package-manager verified shell UID. */
@androidx.annotation.RequiresApi(31)
private class ShellRecordingContext(base: Context) : android.content.ContextWrapper(base) {
    private val identity = android.content.AttributionSource.Builder(android.os.Process.myUid())
        .setPackageName("com.android.shell").build()
    override fun getAttributionSource(): android.content.AttributionSource = identity
}