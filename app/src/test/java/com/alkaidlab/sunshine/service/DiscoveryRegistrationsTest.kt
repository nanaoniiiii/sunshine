package com.alkaidlab.sunshine.service

import org.junit.Assert.*
import org.junit.Test

class DiscoveryRegistrationsTest {
    @Test fun successfulRegistrationLivesUntilClose() {
        val closed = mutableListOf<String>()
        val resources = DiscoveryRegistrations<String>({ closed += it })
        val revision = resources.begin()!!
        assertTrue(resources.install(revision, { "wifi" }, {}))
        assertTrue(closed.isEmpty())
        resources.close()
        resources.close()
        assertEquals(listOf("wifi"), closed)
    }
    @Test fun failedAnnouncementClosesThePartiallyCreatedResource() {
        val closed = mutableListOf<String>()
        val resources = DiscoveryRegistrations<String>({ closed += it })
        assertThrows(IllegalStateException::class.java) {
            resources.install(resources.begin()!!, { "partial" }, { error("registration failed") })
        }
        assertEquals(listOf("partial"), closed)
        resources.close()
        assertEquals(1, closed.size)
    }
    @Test fun newAddressesRetirePreviousRegistrationsAndRejectOldWork() {
        val closed = mutableListOf<String>()
        val resources = DiscoveryRegistrations<String>({ closed += it })
        val first = resources.begin()!!
        resources.install(first, { "old" }, {})
        val second = resources.begin()!!
        assertEquals(listOf("old"), closed)
        assertFalse(resources.install(first, { fail("obsolete factory called"); "bad" }, {}))
        assertTrue(resources.install(second, { "new" }, {}))
        resources.close()
        assertEquals(listOf("old", "new"), closed)
    }
    @Test fun stopDuringRegistrationClosesItsLateResource() {
        val closed = mutableListOf<String>()
        val resources = DiscoveryRegistrations<String>({ closed += it })
        assertFalse(resources.install(resources.begin()!!, { "late" }, { resources.close() }))
        assertEquals(listOf("late"), closed)
        assertNull(resources.begin())
    }
    @Test fun replacedGenerationCannotPublishAfterItsAnnouncementCompletes() {
        val closed = mutableListOf<String>()
        val resources = DiscoveryRegistrations<String>({ closed += it })
        var next = 0L
        assertFalse(resources.install(resources.begin()!!, { "obsolete" }, { next = resources.begin()!! }))
        assertEquals(listOf("obsolete"), closed)
        assertTrue(resources.install(next, { "current" }, {}))
        resources.close()
        assertEquals(listOf("obsolete", "current"), closed)
    }
    @Test fun oneCloseFailureDoesNotSkipOtherSockets() {
        val closed = mutableListOf<String>()
        var failures = 0
        val resources = DiscoveryRegistrations<String>({ closed += it; if (it == "bad") error("close failed") }, { failures++ })
        val revision = resources.begin()!!
        resources.install(revision, { "bad" }, {})
        resources.install(revision, { "good" }, {})
        resources.close()
        assertEquals(listOf("bad", "good"), closed)
        assertEquals(1, failures)
    }
    @Test fun stoppedRegistryDoesNotCreateMoreResources() {
        val resources = DiscoveryRegistrations<String>({})
        val revision = resources.begin()!!
        resources.close()
        assertFalse(resources.install(revision, { fail("closed factory called"); "bad" }, {}))
    }
    @Test fun asynchronousCloseFencesRegistrationBeforeCleanupRuns() {
        val closed = mutableListOf<String>()
        val resources = DiscoveryRegistrations<String>({ closed += it })
        val revision = resources.begin()!!
        resources.install(revision, { "old" }, {})
        var pending: (() -> Unit)? = null
        resources.close { pending = it }
        assertTrue(closed.isEmpty())
        assertNull(resources.begin())
        assertFalse(resources.install(revision, { fail("closed factory called"); "bad" }, {}))
        pending!!()
        assertEquals(listOf("old"), closed)
    }
}
