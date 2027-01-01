package com.alkaidlab.sunshine.service

/** Only a mute that Sunshine itself acquired may be undone by Sunshine. */
enum class HostMediaMuteStatus { IDLE, MUTED, ALREADY_MUTED, USER_OVERRIDE, ROUTE_CHANGED, UNAVAILABLE, RESTORE_FAILED }

internal data class HostMediaSnapshot(val boot: Int, val route: String, val muted: Boolean, val volume: Int, val adjustable: Boolean, val now: Long) {
    fun sameRoute(lease: HostMediaMuteLease) = boot == lease.boot && route == lease.route
}
internal data class HostMediaMuteLease(val boot: Int, val route: String, val seenAt: Long)

internal interface HostMediaMutePort {
    fun snapshot(): HostMediaSnapshot?
    fun load(): HostMediaMuteLease?
    /** The lease must be written synchronously before changing system mute. */
    fun save(lease: HostMediaMuteLease?): Boolean
    fun setMuted(muted: Boolean): Boolean
}

/**
 * Never raises or rewrites a volume index. Honor manual overrides for the remainder of
 * the active streaming group; retry only after that group ends or an explicit disable.
 */
internal class HostMediaMuteController(private val port: HostMediaMutePort) {
    private var owned: HostMediaMuteLease? = null
    private var blocked: HostMediaMuteStatus? = null
    private var journalRevoked = false
    private companion object {
        const val HEARTBEAT_MS = 15_000L
        const val RECOVERY_WINDOW_MS = 60_000L
    }

    @Synchronized fun hasOwnedMute(): Boolean = owned != null

    @Synchronized fun recover(): HostMediaMuteStatus {
        // Used once on construction, not each time the Shizuku Binder reconnects.
        if (journalRevoked) return if (discard()) HostMediaMuteStatus.IDLE else HostMediaMuteStatus.RESTORE_FAILED
        val stale = port.load() ?: return HostMediaMuteStatus.IDLE
        val current = port.snapshot() ?: return HostMediaMuteStatus.RESTORE_FAILED
        if (current.sameRoute(stale) && current.muted &&
            (current.now < stale.seenAt || current.now - stale.seenAt > RECOVERY_WINDOW_MS)) {
            // An old lease does not prove the user still wants us to unmute.
            discard()
            return HostMediaMuteStatus.RESTORE_FAILED
        }
        return release(stale, current)
    }

    @Synchronized fun update(enabled: Boolean, hasStreams: Boolean, primaryAudioReady: Boolean): HostMediaMuteStatus {
        if (!enabled || !hasStreams) {
            blocked = null
            return owned?.let { release(it) } ?: recover()
        }
        if (!primaryAudioReady) {
            val result = release(owned)
            if (result != HostMediaMuteStatus.IDLE) blocked = result
            return blocked ?: result
        }
        owned?.let { lease ->
            val current = port.snapshot()
            if (current == null) {
                // The next check can retry, but never set mute again during uncertainty.
                return HostMediaMuteStatus.UNAVAILABLE
            }
            if (!current.sameRoute(lease) || !current.muted) {
                val status = if (!current.sameRoute(lease)) HostMediaMuteStatus.ROUTE_CHANGED else HostMediaMuteStatus.USER_OVERRIDE
                val cleared = discard()
                blocked = if (cleared) status else HostMediaMuteStatus.RESTORE_FAILED
                return blocked!!
            }
            if (current.now - lease.seenAt >= HEARTBEAT_MS) {
                val refreshed = lease.copy(seenAt = current.now)
                if (port.save(refreshed)) owned = refreshed
                // A write failure only limits crash recovery; live ownership still
                // allows a normal release. Never reassert system mute.
            }
            return HostMediaMuteStatus.MUTED
        }
        blocked?.let { return it }

        // Journal left by a previous process; resolve it before trying a new lease.
        val recovered = recover()
        if (recovered != HostMediaMuteStatus.IDLE) {
            blocked = recovered
            return recovered
        }

        val previous = port.snapshot()
        if (previous == null || !previous.adjustable || previous.boot < 0 || previous.route.isEmpty()) {
            blocked = HostMediaMuteStatus.UNAVAILABLE
            return blocked!!
        }
        if (previous.muted || previous.volume <= 0) {
            blocked = HostMediaMuteStatus.ALREADY_MUTED
            return blocked!!
        }
        val lease = HostMediaMuteLease(previous.boot, previous.route, previous.now)
        if (!port.save(lease)) {
            blocked = HostMediaMuteStatus.UNAVAILABLE
            return blocked!!
        }
        val beforeMute = port.snapshot()
        if (beforeMute == null || !beforeMute.sameRoute(lease) || !beforeMute.adjustable ||
            beforeMute.muted || beforeMute.volume != previous.volume) {
            val cleared = discard()
            blocked = if (!cleared) HostMediaMuteStatus.RESTORE_FAILED
                else if (beforeMute == null || !beforeMute.adjustable) HostMediaMuteStatus.UNAVAILABLE
                else if (!beforeMute.sameRoute(lease)) HostMediaMuteStatus.ROUTE_CHANGED
                else HostMediaMuteStatus.USER_OVERRIDE
            return blocked!!
        }
        // If the process is killed after this write, a later host launch can recover
        // this same-boot, same-route lease. Do not assume that an exception means no
        // mute was applied; read back the system state.
        owned = lease
        port.setMuted(true)
        val after = port.snapshot()
        if (after == null) return HostMediaMuteStatus.UNAVAILABLE
        if (after.sameRoute(lease) && after.muted) return HostMediaMuteStatus.MUTED
        val cleared = discard()
        blocked = if (!cleared) HostMediaMuteStatus.RESTORE_FAILED
            else if (!after.sameRoute(lease)) HostMediaMuteStatus.ROUTE_CHANGED else HostMediaMuteStatus.UNAVAILABLE
        return blocked!!
    }

    private fun discard(): Boolean {
        owned = null
        val cleared = port.save(null)
        journalRevoked = !cleared
        return cleared
    }

    private fun release(lease: HostMediaMuteLease?, known: HostMediaSnapshot? = null): HostMediaMuteStatus {
        if (lease == null) return HostMediaMuteStatus.IDLE
        val current = known ?: port.snapshot() ?: return HostMediaMuteStatus.RESTORE_FAILED
        // Never change a new route, a later boot, or a user-unmuted stream.
        if (!current.sameRoute(lease)) {
            return if (!discard()) HostMediaMuteStatus.RESTORE_FAILED
                else if (current.boot != lease.boot) HostMediaMuteStatus.IDLE else HostMediaMuteStatus.ROUTE_CHANGED
        }
        if (!current.muted) {
            return if (discard()) HostMediaMuteStatus.USER_OVERRIDE else HostMediaMuteStatus.RESTORE_FAILED
        }
        // Clear the durable ownership marker before unmuting so a crash can't leave
        // stale authority to unmute a user's later, independent mute.
        if (!port.save(null)) return HostMediaMuteStatus.RESTORE_FAILED
        owned = null
        val beforeRelease = port.snapshot() ?: return HostMediaMuteStatus.RESTORE_FAILED
        if (!beforeRelease.sameRoute(lease)) return HostMediaMuteStatus.ROUTE_CHANGED
        if (!beforeRelease.muted) return HostMediaMuteStatus.USER_OVERRIDE
        if (!beforeRelease.adjustable) return HostMediaMuteStatus.RESTORE_FAILED
        port.setMuted(false)
        return if (port.snapshot()?.let { it.sameRoute(lease) && !it.muted } == true) HostMediaMuteStatus.IDLE
            else HostMediaMuteStatus.RESTORE_FAILED
    }
}
