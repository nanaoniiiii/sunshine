package com.alkaidlab.sunshine.service

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HostIdentityFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun completeLegacyIdentityKeepsItsPathsAndBytes() {
        val directory = temporary.newFolder()
        val cert = File(directory, "cacert.pem").apply { writeText("original cert") }
        val key = File(directory, "cakey.pem").apply { writeText("original key") }
        val state = File(directory, "sunshine_state.json").apply { writeText("original pairing state") }

        val identity = HostIdentityFiles.prepare(directory, ::unexpectedGeneration)

        assertEquals(cert, identity.certificate)
        assertEquals(key, identity.privateKey)
        assertEquals("original cert", cert.readText())
        assertEquals("original key", key.readText())
        assertEquals("original pairing state", state.readText())
    }

    @Test fun incompleteIdentitiesAreNeverReplaced() {
        for (location in listOf("", "host-identity")) {
            for (remaining in listOf("cacert.pem", "cakey.pem")) {
                val directory = temporary.newFolder()
                val identityRoot = if (location.isEmpty()) directory else File(directory, location).apply { mkdir() }
                val original = File(identityRoot, remaining).apply { writeText("original") }
                assertThrows(IOException::class.java) { HostIdentityFiles.prepare(directory, ::unexpectedGeneration) }
                assertEquals("original", original.readText())
                assertEquals(listOf(remaining), identityRoot.list()!!.filter { it.endsWith(".pem") })
            }
        }
    }

    @Test fun pairingStateWithoutIdentityIsNotTreatedAsAFreshHost() {
        for (name in listOf("sunshine_state.json", "sunshine_state.json.before-official")) {
            val directory = temporary.newFolder()
            val state = File(directory, name).apply { writeText("existing pairing state") }
            assertThrows(IOException::class.java) { HostIdentityFiles.prepare(directory, ::unexpectedGeneration) }
            assertEquals("existing pairing state", state.readText())
            assertFalse(File(directory, "host-identity").exists())
        }
    }

    @Test fun generationFailureLeavesNoPublishedIdentityAndAllowsRetry() {
        val directory = temporary.newFolder()
        assertThrows(IOException::class.java) {
            HostIdentityFiles.prepare(directory) { cert, _ ->
                cert.writeText("partial")
                throw IOException("injected write failure")
            }
        }
        assertFalse(File(directory, "host-identity").exists())
        assertTrue(directory.list()!!.none { it.startsWith(".host-identity-") })

        val identity = HostIdentityFiles.prepare(directory, ::writePair)
        assertEquals("new cert", identity.certificate.readText())
        assertEquals("new key", identity.privateKey.readText())
        assertEquals(identity, HostIdentityFiles.prepare(directory, ::unexpectedGeneration))
    }

    @Test fun concurrentFirstUsePublishesOneCompleteIdentity() {
        val directory = temporary.newFolder()
        val generatorEntered = CountDownLatch(1)
        val allowPublication = CountDownLatch(1)
        val generated = AtomicInteger()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val prepare = {
                HostIdentityFiles.prepare(directory) { cert, key ->
                    generated.incrementAndGet()
                    cert.writeText("new cert")
                    generatorEntered.countDown()
                    check(allowPublication.await(5, TimeUnit.SECONDS))
                    key.writeText("new key")
                }
            }
            val first = executor.submit<HostIdentityFiles.Identity>(prepare)
            assertTrue(generatorEntered.await(5, TimeUnit.SECONDS))
            assertFalse(File(directory, "host-identity").exists())
            val second = executor.submit<HostIdentityFiles.Identity>(prepare)
            allowPublication.countDown()
            val identity = first.get(5, TimeUnit.SECONDS)
            assertEquals(identity, second.get(5, TimeUnit.SECONDS))
            assertEquals(1, generated.get())
            assertEquals("new cert", identity.certificate.readText())
            assertEquals("new key", identity.privateKey.readText())
        } finally {
            allowPublication.countDown()
            executor.shutdownNow()
        }
    }

    private fun unexpectedGeneration(cert: File, key: File): Unit = error("Unexpected generation of ${cert.name} and ${key.name}")

    private fun writePair(cert: File, key: File) {
        cert.writeText("new cert")
        key.writeText("new key")
    }
}
