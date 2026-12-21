package org.aerovision.hub

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress

class ControllerHttpTest {
    @Test fun mismatchedCredentialsHaveAnActionableErrorAndKeepThePreviousConnection() {
        val prior = ControllerAccount("synthetic-uid", "00000000-0000-4000-8000-000000000901",
            "prior@example.test", "synthetic-token", "synthetic-refresh", Long.MAX_VALUE)
        val credentials = MemoryControllerCredentials().apply { save(prior) }
        val auth = ControllerAuth(ControllerEndpoints.local("127.0.0.1"),
            ControllerTransport { _, _, _, _, _ -> ControllerResponse(400, "untrusted server error body") }, credentials)
        val failure = assertThrows(ControllerAuthError::class.java) {
            auth.signIn("wrong@example.test", "synthetic-password")
        }
        assertEquals("Email or password does not match, or the account is unavailable.", failure.message)
        assertEquals(prior, auth.current)
        assertEquals(prior, credentials.value)
    }

    @Test fun onlineSignInAndRefreshUseGoogleHostsAndRevalidateTheSameSurfer() {
        val endpoints = ControllerEndpoints.cloud("aerovision-iot")
        val owner = "00000000-0000-4000-8000-000000000901"
        val urls = mutableListOf<String>()
        val network = ControllerTransport { method, url, body, token, form ->
            urls += url
            when {
                url.startsWith("https://identitytoolkit.googleapis.com/") -> {
                    assertEquals("POST", method); assertFalse(form); assertNull(token)
                    assertEquals("synthetic-password", JSONObject(body!!).getString("password"))
                    ControllerResponse(200, JSONObject().put("localId", "synthetic-uid").put("idToken", "synthetic-first")
                        .put("refreshToken", "synthetic-refresh").put("expiresIn", "3600").toString())
                }
                url.startsWith("https://securetoken.googleapis.com/") -> {
                    assertTrue(form); assertEquals("grant_type=refresh_token&refresh_token=synthetic-refresh", body)
                    ControllerResponse(200, JSONObject().put("user_id", "synthetic-uid").put("id_token", "synthetic-renewed")
                        .put("refresh_token", "synthetic-refresh-next").put("expires_in", "3600").toString())
                }
                else -> {
                    assertEquals(endpoints.api + "/me", url)
                    assertTrue(token in listOf("synthetic-first", "synthetic-renewed"))
                    ControllerResponse(200, JSONObject().put("email_verified", true).put("email", "surfer@example.test")
                        .put("user", JSONObject().put("user_id", owner).put("user_type", "surfer")).toString())
                }
            }
        }
        val credentials = MemoryControllerCredentials()
        val auth = ControllerAuth(endpoints, network, credentials, apiKey = "synthetic-key")
        auth.signIn("surfer@example.test", "synthetic-password")
        assertEquals("synthetic-renewed", auth.token(owner, force = true))
        assertEquals(owner, credentials.value!!.ownerId)
        assertEquals(4, urls.size)
        assertTrue(urls.none { it.startsWith("http:") || it.contains("127.0.0.1") })
    }

    @Test fun cloudEndpointsPinHttpsProjectHostingAndGoogleAuthentication() {
        val endpoint = ControllerEndpoints.cloud("aerovision-iot")
        assertEquals("https://aerovision-iot.web.app/api/v1", endpoint.api)
        assertEquals("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=synthetic-key", endpoint.signInUrl("synthetic-key"))
        assertEquals("https://securetoken.googleapis.com/v1/token?key=synthetic-key", endpoint.refreshUrl("synthetic-key"))
        assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints.cloud("demo-aerovision") }
        assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints.cloud("aerovision-iot.example.com") }
        assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints("http://aerovision-iot.web.app/api/v1", endpoint.auth, "aerovision-iot") }
        assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints(endpoint.api, "https://example.com", "aerovision-iot") }
        assertThrows(IllegalArgumentException::class.java) { ControllerAuth(endpoint, ControllerTransport { _, _, _, _, _ -> error("No network") }, MemoryControllerCredentials()) }
    }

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
        assertEquals("Verify your email in the dashboard before connecting.",
            assertThrows(ControllerAuthError::class.java) { auth.signIn("surfer@example.test", "synthetic-password") }.message)
        assertNull(credentials.value)
        verified = true
        assertEquals("This account is not a surfer. Sign in with a surfer account.",
            assertThrows(ControllerAuthError::class.java) { auth.signIn("surfer@example.test", "synthetic-password") }.message)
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
