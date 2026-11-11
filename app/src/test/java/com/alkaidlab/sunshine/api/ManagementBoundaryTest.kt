package com.alkaidlab.sunshine.api

import android.app.Application
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ManagementBoundaryTest {
    private fun request(port: Int, method: String = "GET", auth: String? = null, body: String? = null): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:$port/api/" + if (method == "POST") "config" else "update-status")
            .openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        connection.connectTimeout = 2000
        connection.readTimeout = 2000
        connection.requestMethod = method
        if (auth != null) connection.setRequestProperty("Authorization", auth)
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        return try {
            val status = connection.responseCode
            val input = if (status >= 400) connection.errorStream else connection.inputStream
            status to input.bufferedReader().use { it.readText() }
        } finally { connection.disconnect() }
    }

    @Test fun unauthenticatedReadAndWriteAreRejectedBeforeHandlersRun() {
        val app = RuntimeEnvironment.getApplication()
        val server = SunshineApiServer(app, 0)
        server.start()
        try {
            val config = File(app.filesDir, "sunshine.conf")
            val before = config.readText()
            assertEquals(401, request(server.listeningPort).first)
            assertEquals(401, request(server.listeningPort, "POST", body = "{\"max_stream_fps\":\"60\"}").first)
            assertEquals(before, config.readText())
            assertEquals(401, request(server.listeningPort, auth = "Bearer invalid").first)
        } finally { server.stop() }
    }

    @Test fun appClientAutomaticallyUsesCurrentServerCredential() {
        val server = SunshineApiServer(RuntimeEnvironment.getApplication(), 0)
        server.start()
        try {
            assertEquals("127.0.0.1", server.hostname)
            val request = Request.Builder().url("http://127.0.0.1:${server.listeningPort}/api/update-status").build()
            SunshineApiClient.okHttpClient.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertTrue(response.body!!.string().contains("installedVersion"))
            }
        } finally { server.stop() }
    }

    @Test fun stoppedServerWithdrawsCredentialAndClientDoesNotSendRequests() {
        val server = SunshineApiServer(RuntimeEnvironment.getApplication(), 0)
        server.start()
        val port = server.listeningPort
        server.stop()
        assertNull(LocalApiAccess.authorization(port))
        val request = Request.Builder().url("http://127.0.0.1:$port/api/update-status").build()
        assertThrows(java.io.IOException::class.java) { SunshineApiClient.okHttpClient.newCall(request).execute().close() }
    }

    @Test fun failedBindDoesNotPublishManagementCredential() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            val server = SunshineApiServer(RuntimeEnvironment.getApplication(), occupied.localPort)
            try {
                assertThrows(java.io.IOException::class.java) { server.start() }
                assertNull(LocalApiAccess.authorization(occupied.localPort))
            } finally { server.stop() }
        }
    }
}
