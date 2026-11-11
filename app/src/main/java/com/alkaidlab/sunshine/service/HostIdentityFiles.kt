package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.engine.NativeServer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

/** Publishes a complete first-use identity without rotating an existing host. */
internal object HostIdentityFiles {
    data class Identity(val certificate: File, val privateKey: File)

    @Synchronized
    fun prepare(
        directory: File,
        generate: (certificate: File, privateKey: File) -> Unit = { certificate, key ->
            if (!NativeServer.generateHostCredentials(certificate.absolutePath, key.absolutePath)) {
                throw IOException("Could not generate the host identity")
            }
        }
    ): Identity {
        FileOutputStream(File(directory, "host-identity.lock"), true).channel.use { channel ->
            channel.lock().use { return prepareLocked(directory, generate) }
        }
    }

    private fun prepareLocked(directory: File, generate: (File, File) -> Unit): Identity {
        val published = File(directory, "host-identity")
        if (published.exists()) return requireComplete(identity(published))

        val legacy = Identity(File(directory, "cacert.pem"), File(directory, "cakey.pem"))
        // Existing installations keep their original paths and exact bytes.
        if (legacy.certificate.exists() || legacy.privateKey.exists()) return requireComplete(legacy)

        if (File(directory, "sunshine_state.json").exists() ||
            File(directory, "sunshine_state.json.before-official").exists()) {
            throw IOException("Host identity is missing but pairing state exists; restore the original certificate and key")
        }

        val staging = Files.createTempDirectory(directory.toPath(), ".host-identity-").toFile()
        try {
            val pending = identity(staging)
            generate(pending.certificate, pending.privateKey)
            requireComplete(pending)
            // Both files become visible together on the same filesystem.
            if (!staging.renameTo(published)) throw IOException("Could not publish the host identity")
            return requireComplete(identity(published))
        } finally {
            // This directory belongs only to this attempt, never an existing host.
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun identity(directory: File) = Identity(File(directory, "cacert.pem"), File(directory, "cakey.pem"))

    private fun requireComplete(identity: Identity): Identity {
        if (!identity.certificate.isFile || identity.certificate.length() == 0L ||
            !identity.privateKey.isFile || identity.privateKey.length() == 0L) {
            throw IOException("Host identity is incomplete; restore the original certificate and key")
        }
        return identity
    }
}
