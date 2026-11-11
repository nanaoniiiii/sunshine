package com.alkaidlab.sunshine.api

import android.app.Application
import fi.iki.elonen.NanoHTTPD
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ManagementLifecycleTest {
    @Test
    fun replacementOnSamePortRejectsOldCredentialAndExistingClientUsesNewCredential() {
        val app = RuntimeEnvironment.getApplication()
        val first = SunshineApiServer(app, 0)
        var replacement: SunshineApiServer? = null
        try {
            first.start()
            val port = first.listeningPort
            val oldAuthorization = LocalApiAccess.authorization(port)
            assertNotNull(oldAuthorization)
            val client = SunshineApiClient.okHttpClient
            val request = Request.Builder().url("http://127.0.0.1:$port/api/update-status").build()
            client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertTrue(response.body!!.string().contains("installedVersion"))
            }

            first.stop()
            val next = SunshineApiServer(app, port)
            replacement = next
            next.start()
            assertEquals(port, next.listeningPort)
            val newAuthorization = LocalApiAccess.authorization(port)
            assertNotNull(newAuthorization)
            assertNotEquals(oldAuthorization, newAuthorization)

            assertEquals(401, getStatus(port, oldAuthorization))
            assertEquals(200, getStatus(port, newAuthorization))

            // A delayed stop from the old service must not revoke the replacement.
            first.stop()
            assertEquals(newAuthorization, LocalApiAccess.authorization(port))
            client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertTrue(response.body!!.string().contains("installedVersion"))
            }
        } finally {
            first.stop()
            replacement?.stop()
        }
    }

    @Test
    fun authenticatedClientReturnsRedirectWithoutRequestingAnyRedirectTarget() {
        val origin = RedirectProbeServer()
        val otherOrigin = RedirectProbeServer()
        try {
            origin.start()
            otherOrigin.start()
            val authorization = "Bearer ${LocalApiAccess.newToken()}"
            LocalApiAccess.publish(origin.listeningPort, origin, authorization.removePrefix("Bearer "))

            val destinations = listOf(
                "http://127.0.0.1:${origin.listeningPort}/credential-target",
                "http://127.0.0.1:${otherOrigin.listeningPort}/credential-target",
                "http://localhost:${otherOrigin.listeningPort}/credential-target"
            )
            val request = Request.Builder()
                .url("http://127.0.0.1:${origin.listeningPort}/api/redirect")
                .build()
            for (destination in destinations) {
                origin.redirectLocation = destination
                SunshineApiClient.okHttpClient.newCall(request).execute().use { response ->
                    assertEquals(301, response.code)
                    assertEquals(destination, response.header("Location"))
                    response.body!!.string()
                }
            }

            // The same-origin target could receive Authorization if redirects were enabled.
            assertEquals(destinations.size, origin.requests.size)
            assertTrue(origin.requests.all { it == ObservedRequest("/api/redirect", authorization) })
            assertTrue(otherOrigin.requests.isEmpty())
        } finally {
            LocalApiAccess.release(origin.listeningPort, origin)
            origin.stop()
            otherOrigin.stop()
        }
    }

    private fun getStatus(port: Int, authorization: String?): Int {
        val connection = URL("http://127.0.0.1:$port/api/update-status")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.connectTimeout = 2000
        connection.readTimeout = 2000
        connection.setRequestProperty("Connection", "close")
        if (authorization != null) connection.setRequestProperty("Authorization", authorization)
        return try {
            val status = connection.responseCode
            val body = if (status >= 400) connection.errorStream else connection.inputStream
            body?.bufferedReader()?.use { it.readText() }
            status
        } finally {
            connection.disconnect()
        }
    }

    private data class ObservedRequest(val path: String, val authorization: String?)

    private class RedirectProbeServer : NanoHTTPD("127.0.0.1", 0) {
        val requests = ConcurrentLinkedQueue<ObservedRequest>()

        @Volatile
        var redirectLocation = ""

        override fun serve(session: IHTTPSession): Response {
            requests.add(ObservedRequest(session.uri, session.headers["authorization"]))
            return if (session.uri == "/api/redirect") {
                newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "redirect").apply {
                    addHeader("Location", redirectLocation)
                }
            } else {
                newFixedLengthResponse(Response.Status.OK, "text/plain", "target reached")
            }
        }
    }
}
