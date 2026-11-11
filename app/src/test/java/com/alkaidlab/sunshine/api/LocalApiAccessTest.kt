package com.alkaidlab.sunshine.api

import org.junit.Assert.*
import org.junit.Test

class LocalApiAccessTest {
    @Test fun credentialsAreIndependentAndHaveFullLength() {
        val first = LocalApiAccess.newToken()
        val second = LocalApiAccess.newToken()
        assertTrue(first.matches(Regex("[a-f0-9]{64}")))
        assertFalse(first == second)
    }
    @Test fun absentAndIncorrectCredentialsAreRejected() {
        val secret = LocalApiAccess.newToken()
        assertFalse(LocalApiAccess.accepts(secret, null))
        assertFalse(LocalApiAccess.accepts(secret, ""))
        assertFalse(LocalApiAccess.accepts(secret, "Basic $secret"))
        assertFalse(LocalApiAccess.accepts(secret, "Bearer incorrect"))
        assertFalse(LocalApiAccess.accepts("", "Bearer "))
        assertTrue(LocalApiAccess.accepts(secret, "Bearer $secret"))
        assertTrue(LocalApiAccess.accepts(secret, "bearer $secret"))
    }
    @Test fun oldOwnerCannotRemoveReplacementCredential() {
        val first = Any()
        val second = Any()
        val one = LocalApiAccess.newToken()
        val two = LocalApiAccess.newToken()
        try {
            LocalApiAccess.publish(10401, first, one)
            LocalApiAccess.publish(10401, second, two)
            LocalApiAccess.release(10401, first)
            assertTrue(LocalApiAccess.accepts(two, LocalApiAccess.authorization(10401)))
        } finally { LocalApiAccess.release(10401, second) }
        assertNull(LocalApiAccess.authorization(10401))
    }
    @Test fun differentPortsRetainIndependentOwners() {
        val first = Any()
        val second = Any()
        val one = LocalApiAccess.newToken()
        val two = LocalApiAccess.newToken()
        try {
            LocalApiAccess.publish(10402, first, one)
            LocalApiAccess.publish(10403, second, two)
            assertTrue(LocalApiAccess.accepts(one, LocalApiAccess.authorization(10402)))
            assertTrue(LocalApiAccess.accepts(two, LocalApiAccess.authorization(10403)))
            LocalApiAccess.release(10402, first)
            assertNull(LocalApiAccess.authorization(10402))
            assertTrue(LocalApiAccess.accepts(two, LocalApiAccess.authorization(10403)))
        } finally {
            LocalApiAccess.release(10402, first)
            LocalApiAccess.release(10403, second)
        }
    }
}
