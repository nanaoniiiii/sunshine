package com.alkaidlab.sunshine.service

/** Owns one generation of discovery resources, including in-flight registrations. */
internal class DiscoveryRegistrations<T>(
    private val release: (T) -> Unit,
    private val releaseError: (Exception) -> Unit = {}
) {
    private val guard = Any()
    private var generation = 0L
    private var stopped = false
    private val owned = mutableListOf<T>()

    fun begin(): Long? {
        val (revision, previous) = synchronized(guard) {
            if (stopped) return null
            ++generation to owned.toList().also { owned.clear() }
        }
        previous.forEach(::dispose)
        return revision
    }

    fun install(revision: Long, create: () -> T, announce: (T) -> Unit): Boolean {
        if (synchronized(guard) { stopped || generation != revision }) return false
        val value = create()
        var retained = false
        try {
            announce(value)
            retained = synchronized(guard) {
                if (stopped || generation != revision) false else { owned += value; true }
            }
            return retained
        } finally {
            if (!retained) dispose(value)
        }
    }

    fun close(schedule: (() -> Unit) -> Unit = { it() }) {
        val previous = synchronized(guard) {
            if (stopped) return
            stopped = true
            ++generation
            owned.toList().also { owned.clear() }
        }
        schedule { previous.forEach(::dispose) }
    }

    private fun dispose(value: T) {
        try { release(value) } catch (error: Exception) {
            try { releaseError(error) } catch (_: Exception) {}
        }
    }
}
