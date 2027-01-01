package com.alkaidlab.sunshine.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

internal class AndroidHostMediaMutePort(context: Context) : HostMediaMutePort {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val prefs = app.getSharedPreferences("host_media_mute", Context.MODE_PRIVATE)

    fun enabled() = prefs.getBoolean("enabled", false)
    fun setEnabled(enabled: Boolean) = prefs.edit().putBoolean("enabled", enabled).commit()

    override fun snapshot(): HostMediaSnapshot? { return try {
        val manager = audio ?: return null
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        // Prefer the real media route where the public API exists. Older Android exposes
        // connected output topology only; avoid route-specific volume index operations.
        val outputs = if (Build.VERSION.SDK_INT >= 33) {
            manager.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        } else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val route = outputs.filter { it.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX }
            .map { "${it.type}:${it.id}" }.distinct().sorted().joinToString(",")
        if (route.isEmpty() || boot < 0) null else HostMediaSnapshot(boot, route,
            manager.isStreamMute(AudioManager.STREAM_MUSIC), manager.getStreamVolume(AudioManager.STREAM_MUSIC),
            !manager.isVolumeFixed, SystemClock.elapsedRealtime())
    } catch (_: RuntimeException) { null } }

    override fun load(): HostMediaMuteLease? {
        val boot = prefs.getInt("lease_boot", -1)
        val route = prefs.getString("lease_route", null)
        val seenAt = prefs.getLong("lease_seen", -1)
        return if (boot >= 0 && !route.isNullOrEmpty() && seenAt >= 0) HostMediaMuteLease(boot, route, seenAt) else null
    }

    override fun save(lease: HostMediaMuteLease?): Boolean = prefs.edit().apply {
        if (lease == null) {
            remove("lease_boot"); remove("lease_route"); remove("lease_seen")
        } else {
            putInt("lease_boot", lease.boot); putString("lease_route", lease.route); putLong("lease_seen", lease.seenAt)
        }
    }.commit()

    override fun setMuted(muted: Boolean): Boolean { return try {
        val manager = audio ?: return false
        // ADJUST_MUTE does not overwrite the saved media index. Other streams (ring,
        // alarm, call, notification) are not selected by this operation.
        manager.adjustStreamVolume(AudioManager.STREAM_MUSIC,
            if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
        manager.isStreamMute(AudioManager.STREAM_MUSIC) == muted
    } catch (_: RuntimeException) { false } }
}
