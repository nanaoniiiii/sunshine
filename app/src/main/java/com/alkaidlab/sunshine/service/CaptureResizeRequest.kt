package com.alkaidlab.sunshine.service

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The GL thread can publish only while the caller still accepts this resize. */
internal class CaptureResizeRequest<T : Any> {
    private val result = CompletableFuture<T?>()
    val pending: Boolean get() = !result.isDone

    @Synchronized fun publish(value: T, install: () -> Unit): Boolean {
        if (!pending) return false
        install()
        result.complete(value)
        return true
    }

    @Synchronized fun finishWithoutReplacement(): T? {
        result.complete(null)
        return result.getNow(null)
    }

    fun await(timeoutMs: Long): T? = try {
        result.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
        finishWithoutReplacement()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        finishWithoutReplacement()
    }
}
