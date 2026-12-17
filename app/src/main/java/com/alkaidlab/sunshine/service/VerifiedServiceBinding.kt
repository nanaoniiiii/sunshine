package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

internal class ServiceBindingTimeout : IllegalStateException(tr("显示服务连接超时", "Display service connection timed out"))

/** Publishes a service only after its handshake; callbacks belong to one bind attempt. */
internal class VerifiedServiceBinding<T : Any>(
    private val transport: Transport<T>,
    private val alive: (T) -> Boolean,
    private val verify: suspend (T) -> Unit,
    private val onLost: () -> Unit,
    private val timeoutMs: Long = 8000
) {
    interface Callback<T> {
        fun connected(service: T)
        fun disconnected()
    }
    interface Transport<T> {
        suspend fun prepare()
        fun bind(callback: Callback<T>)
        fun unbind(callback: Callback<T>)
    }

    private val serial = Mutex()
    private val guard = Any()
    private var closed = false
    private var attempt: Attempt? = null
    private inner class Attempt : Callback<T> {
        val result = CompletableDeferred<T>()
        var ready: T? = null
        var lost = false
        var bindingStarted = false
        var bindingFinished = false
        var retiring = false
        var disposed = false
        override fun connected(service: T) = synchronized(guard) {
            if (!closed && attempt === this && !lost) result.complete(service)
            Unit
        }
        override fun disconnected() {
            val notify = synchronized(guard) {
                if (closed || attempt !== this || lost) return
                lost = true
                result.completeExceptionally(IllegalStateException(tr("显示服务已断开", "Display service disconnected")))
                ready != null
            }
            if (notify) onLost()
        }
    }

    val current: T? get() = synchronized(guard) {
        attempt?.takeUnless { it.lost }?.ready?.takeIf(alive)
    }

    suspend fun connect(): T = serial.withLock {
        synchronized(guard) { check(!closed) { tr("显示连接已释放", "Display connection was released") } }
        current?.let { return@withLock it }
        // Retire the old registration before starting a replacement. A late
        // disconnect from the old callback cannot erase the new connection.
        synchronized(guard) { attempt }?.let(::dispose)
        transport.prepare()
        val next = synchronized(guard) {
            check(!closed) { tr("显示连接已释放", "Display connection was released") }
            Attempt().also { attempt = it }
        }
        try {
            synchronized(guard) {
                check(!closed && attempt === next) { tr("显示连接已释放", "Display connection was released") }
                next.bindingStarted = true
            }
            try { transport.bind(next) } finally {
                val retire = synchronized(guard) { next.bindingFinished = true; next.retiring }
                if (retire) dispose(next)
            }
            val service = withTimeoutOrNull(timeoutMs) { next.result.await() } ?: throw ServiceBindingTimeout()
            synchronized(guard) {
                check(!closed && attempt === next && !next.lost && alive(service)) { tr("显示服务在准备期间已断开", "Display service disconnected during setup") }
            }
            verify(service)
            coroutineContext.ensureActive()
            synchronized(guard) {
                check(!closed && attempt === next && !next.lost && alive(service)) { tr("显示服务在准备期间已断开", "Display service disconnected during setup") }
                next.ready = service
            }
            service
        } catch (error: Exception) {
            dispose(next)
            throw error
        }
    }

    private fun dispose(value: Attempt) {
        val remove = synchronized(guard) {
            value.retiring = true
            if (attempt === value) attempt = null
            if (value.disposed) false else {
                if (!value.bindingStarted) { value.disposed = true; false }
                else if (!value.bindingFinished) false
                else { value.disposed = true; true }
            }
        }
        if (remove) try { transport.unbind(value) } catch (_: Exception) {}
    }

    fun close(release: (T) -> Unit) {
        val previous = synchronized(guard) {
            if (closed) return
            closed = true
            attempt.also {
                attempt = null
                it?.result?.completeExceptionally(IllegalStateException(tr("显示连接已释放", "Display connection was released")))
            }
        }
        try { previous?.ready?.let(release) } finally { previous?.let(::dispose) }
    }
}
