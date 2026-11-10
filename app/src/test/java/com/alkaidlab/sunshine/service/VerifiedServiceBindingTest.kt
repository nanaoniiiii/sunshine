package com.alkaidlab.sunshine.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VerifiedServiceBindingTest {
    private class Peer(var live: Boolean = true, val accepted: Boolean = true)
    private class Port : VerifiedServiceBinding.Transport<Peer> {
        val calls = mutableListOf<VerifiedServiceBinding.Callback<Peer>>()
        val removed = mutableListOf<VerifiedServiceBinding.Callback<Peer>>()
        var bindFailure = false
        var duringBind: () -> Unit = {}
        override suspend fun prepare() = Unit
        override fun bind(callback: VerifiedServiceBinding.Callback<Peer>) {
            calls += callback
            duringBind()
            check(!bindFailure) { "bind rejected" }
        }
        override fun unbind(callback: VerifiedServiceBinding.Callback<Peer>) { removed += callback }
    }
    private fun link(port: Port, lost: () -> Unit = {}, verify: suspend (Peer) -> Unit = { check(it.accepted) }) =
        VerifiedServiceBinding(port, { it.live }, verify, lost, timeoutMs = 100)

    @Test fun simultaneousRequestsShareOneValidatedConnection() = runBlocking {
        val port = Port()
        var checks = 0
        val connection = link(port, verify = { checks++ })
        val first = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        val second = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        assertEquals(1, port.calls.size)
        val peer = Peer()
        port.calls.single().connected(peer)
        assertSame(peer, first.await())
        assertSame(peer, second.await())
        assertEquals(1, checks)
        assertSame(peer, connection.connect())
        assertEquals(1, port.calls.size)
    }

    @Test fun serviceIsUnavailableUntilHandshakeCompletes() = runBlocking {
        val port = Port()
        val checked = CompletableDeferred<Unit>()
        val allow = CompletableDeferred<Unit>()
        val connection = link(port, verify = { checked.complete(Unit); allow.await() })
        val request = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        val peer = Peer()
        port.calls.single().connected(peer)
        checked.await()
        assertNull(connection.current)
        allow.complete(Unit)
        assertSame(peer, request.await())
        assertSame(peer, connection.current)
    }

    @Test fun rejectedServiceCannotBeCachedOrUsedByNextCaller() = runBlocking {
        val port = Port()
        val connection = link(port)
        val bad = async(start = CoroutineStart.UNDISPATCHED) { runCatching { connection.connect() } }
        port.calls[0].connected(Peer(accepted = false))
        assertTrue(bad.await().isFailure)
        assertNull(connection.current)
        assertEquals(listOf(port.calls[0]), port.removed)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        val accepted = Peer()
        port.calls[1].connected(accepted)
        assertSame(accepted, retry.await())
    }

    @Test fun oldDeathAndConnectedCallbacksCannotChangeReplacement() = runBlocking {
        val port = Port()
        var losses = 0
        val connection = link(port, lost = { losses++ })
        val first = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        port.calls[0].connected(Peer())
        first.await()
        port.calls[0].disconnected()
        assertNull(connection.current)
        assertEquals(1, losses)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        val next = Peer()
        port.calls[1].connected(next)
        retry.await()
        port.calls[0].connected(Peer())
        port.calls[0].disconnected()
        assertSame(next, connection.current)
        assertEquals(1, losses)
    }

    @Test fun synchronousBindFailureIsUnregisteredAndCanRetry() = runBlocking<Unit> {
        val port = Port().apply { bindFailure = true }
        val connection = link(port)
        assertTrue(runCatching { connection.connect() }.isFailure)
        assertEquals(1, port.removed.size)
        port.bindFailure = false
        val retry = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        port.calls[1].connected(Peer())
        retry.await()
    }

    @Test fun releaseDuringBindUnregistersAfterRegistrationReturns() = runBlocking {
        val port = Port()
        val connection = link(port)
        port.duringBind = { connection.close {} }
        assertTrue(runCatching { connection.connect() }.isFailure)
        assertNull(connection.current)
        assertEquals(1, port.removed.size)
    }

    @Test fun releaseCancelsPendingWaitAndIgnoresLateDelivery() = runBlocking {
        val port = Port()
        val connection = link(port)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { runCatching { connection.connect() } }
        connection.close { fail("unverified service was published") }
        assertTrue(pending.await().isFailure)
        port.calls.single().connected(Peer())
        assertNull(connection.current)
        assertEquals(1, port.removed.size)
        assertTrue(runCatching { connection.connect() }.isFailure)
        assertEquals(1, port.calls.size)
    }

    @Test fun cancelledCallerReleasesRegistrationBeforeRetry() = runBlocking {
        val port = Port()
        val connection = link(port)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        pending.cancel()
        pending.join()
        assertEquals(1, port.removed.size)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        val peer = Peer()
        port.calls[1].connected(peer)
        assertSame(peer, retry.await())
    }

    @Test fun timeoutDoesNotAllowOldDeliveryToCompleteNewRequest() = runBlocking {
        val port = Port()
        val connection = link(port)
        assertTrue(runCatching { connection.connect() }.exceptionOrNull() is ServiceBindingTimeout)
        assertEquals(1, port.removed.size)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        port.calls[0].connected(Peer())
        yield()
        assertFalse(retry.isCompleted)
        val peer = Peer()
        port.calls[1].connected(peer)
        assertSame(peer, retry.await())
    }

    @Test fun enclosingTimeoutRemainsCallerCancellation() = runBlocking {
        val port = Port()
        val connection = link(port)
        val error = runCatching { withTimeout(10) { connection.connect() } }.exceptionOrNull()
        assertTrue(error is TimeoutCancellationException)
        assertEquals(1, port.removed.size)
        assertNull(connection.current)
    }

    @Test fun disconnectedDeliveryCannotRunHandshake() = runBlocking {
        val port = Port()
        var checks = 0
        val connection = link(port, verify = { checks++ })
        val pending = async(start = CoroutineStart.UNDISPATCHED) { runCatching { connection.connect() } }
        port.calls.single().connected(Peer())
        port.calls.single().disconnected()
        assertTrue(pending.await().isFailure)
        assertEquals(0, checks)
        assertNull(connection.current)
    }

    @Test fun closeReleasesValidatedPeerOnceAndRejectsReconnect() = runBlocking {
        val port = Port()
        val connection = link(port)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { connection.connect() }
        val peer = Peer()
        port.calls.single().connected(peer)
        pending.await()
        var releases = 0
        connection.close { assertSame(peer, it); releases++ }
        connection.close { releases++ }
        assertEquals(1, releases)
        assertEquals(1, port.removed.size)
        assertNull(connection.current)
        assertTrue(runCatching { connection.connect() }.isFailure)
    }
}
