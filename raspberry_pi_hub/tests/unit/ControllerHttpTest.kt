package org.aerovision.hub

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress

class ControllerHttpTest {
    @Test fun explicitlyConfiguredCampusWifiHostUsesTheSameDemoOnlyRoutes() {
        val endpoint = ControllerEndpoints.local("132.68.34.87")
        assertEquals("http://132.68.34.87:5001/demo-aerovision/europe-west1/api/api/v1", endpoint.api)
        for (host in listOf("0.0.0.0", "224.0.0.1", "255.255.255.255", "132.068.34.87", "example.com", "132.68.34.87/path"))
            assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints.local(host) }
    }

    @Test fun transportUsesHeaderAuthRespectsRetryAfterAndNeverFollowsRedirects() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var redirected = false
        server.createContext("/original") { exchange ->
            assertEquals("Bearer synthetic-token", exchange.requestHeaders.getFirst("Authorization"))
            assertEquals("synthetic-body", exchange.requestBody.bufferedReader().use { it.readText() })
            exchange.responseHeaders.add("Location", "/other")
            exchange.responseHeaders.add("Retry-After", "3")
            exchange.sendResponseHeaders(302, -1); exchange.close()
        }
        server.createContext("/other") { redirected = true; it.sendResponseHeaders(200, -1); it.close() }
        server.start()
        try {
            val result = UrlControllerTransport().send("POST", "http://127.0.0.1:${server.address.port}/original", "synthetic-body", "synthetic-token", false)
            assertEquals(302, result.status); assertEquals(3000L, result.retryAfterMillis)
            assertFalse(redirected)
        } finally { server.stop(0) }
    }

    @Test fun oversizedNetworkRepliesAreRejected() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val bytes = ByteArray(270000) { 'x'.code.toByte() }
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }; exchange.close()
        }
        server.start()
        try {
            assertThrows(IOException::class.java) { UrlControllerTransport().send("GET", "http://127.0.0.1:${server.address.port}/", null, null, false) }
        } finally { server.stop(0) }
    }

    @Test fun signInCachesOnlyTheBackendVerifiedSurferAndPreservesThePriorAccountOnFailure() {
        val owner = "00000000-0000-4000-8000-000000000901"
        val credentials = MemoryControllerCredentials()
        var verified = false
        var role = "coach"
        val endpoints = ControllerEndpoints.local("127.0.0.1")
        val http = ControllerTransport { _, url, body, _, _ ->
            if (url.contains("signInWithPassword")) {
                assertEquals("synthetic-password", JSONObject(body!!).getString("password"))
                ControllerResponse(200, JSONObject().put("localId", "synthetic-uid").put("idToken", "synthetic-token")
                    .put("refreshToken", "synthetic-refresh").put("expiresIn", "3600").toString())
            } else ControllerResponse(200, JSONObject().put("email_verified", verified).put("email", "surfer@example.test")
                .put("user", JSONObject().put("user_id", owner).put("user_type", role)).toString())
        }
        val auth = ControllerAuth(endpoints, http, credentials)
        assertThrows(ControllerAuthError::class.java) { auth.signIn("surfer@example.test", "synthetic-password") }
        assertNull(credentials.value)
        verified = true
        assertThrows(ControllerAuthError::class.java) { auth.signIn("surfer@example.test", "synthetic-password") }
        role = "surfer"
        auth.signIn("surfer@example.test", "synthetic-password")
        assertEquals(owner, auth.current!!.ownerId)
        assertFalse(credentials.value.toString().contains("synthetic-password"))
        role = "coach"
        assertThrows(ControllerAuthError::class.java) { auth.signIn("surfer@example.test", "synthetic-password") }
        assertEquals(owner, auth.current!!.ownerId)
        auth.signOut(); assertNull(credentials.value); assertNull(auth.current)
    }
}
