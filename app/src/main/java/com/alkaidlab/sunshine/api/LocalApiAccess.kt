package com.alkaidlab.sunshine.api

import java.security.MessageDigest
import java.security.SecureRandom

/** One short-lived management credential per bound loopback server. */
internal object LocalApiAccess {
    private data class Lease(val owner: Any, val token: String)
    private val leases = mutableMapOf<Int, Lease>()
    private val random = SecureRandom()

    fun newToken(): String = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    @Synchronized fun publish(port: Int, owner: Any, token: String) {
        leases[port] = Lease(owner, token)
    }
    @Synchronized fun release(port: Int, owner: Any) {
        if (leases[port]?.owner === owner) leases.remove(port)
    }
    @Synchronized fun authorization(port: Int): String? = leases[port]?.let { "Bearer ${it.token}" }

    fun accepts(expected: String, authorization: String?): Boolean {
        if (expected.isBlank() || authorization == null || !authorization.startsWith("Bearer ", ignoreCase = true)) return false
        val supplied = authorization.substring(7).trim()
        return supplied.isNotEmpty() && MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), supplied.toByteArray(Charsets.UTF_8))
    }
}
