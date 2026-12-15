package org.aerovision.hub

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class ControllerEndpoints(val api: String, val auth: String) {
    init {
        val backend = URI(api); val login = URI(auth)
        require(backend.host != null && login.host != null)
        require(backend.scheme == "http" && login.scheme == "http" && backend.host == login.host)
        require(backend.userInfo == null && login.userInfo == null && backend.query == null && login.query == null)
        require(backend.fragment == null && login.fragment == null && login.path.isNullOrEmpty())
        require(backend.path in listOf("/demo-aerovision/europe-west1/api/api/v1", "/demo-aerovision-test/europe-west1/api/api/v1"))
        val address = backend.host.split('.').mapNotNull(String::toIntOrNull)
        // Campus Wi-Fi may assign public-range addresses. This explicitly configured
        // debug endpoint still accepts only demo emulator paths, never production.
        require(backend.host == "localhost" || address.size == 4 && address.joinToString(".") == backend.host &&
            address.all { it in 0..255 } && address[0] in 1..223)
    }
    companion object {
        fun local(host: String) = ControllerEndpoints("http://$host:5001/demo-aerovision/europe-west1/api/api/v1", "http://$host:9099")
    }
}
data class ControllerResponse(val status: Int, val body: String, val retryAfterMillis: Long = 0)
fun interface ControllerTransport {
    fun send(method: String, url: String, body: String?, token: String?, form: Boolean): ControllerResponse
}
class UrlControllerTransport : ControllerTransport {
    override fun send(method: String, url: String, body: String?, token: String?, form: Boolean): ControllerResponse {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000; connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/json")
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (output.size() <= 262144) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            } ?: byteArrayOf()
            if (bytes.size > 262144) throw IOException("Response exceeded the local limit")
            val retry = connection.getHeaderField("Retry-After")?.let { value ->
                value.toLongOrNull()?.coerceIn(0, 86400)?.times(1000) ?: runCatching {
                    (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - Instant.now().toEpochMilli())
                        .coerceIn(0, 86_400_000)
                }.getOrDefault(0)
            } ?: 0
            return ControllerResponse(status, String(bytes, Charsets.UTF_8), retry)
        } finally { connection.disconnect() }
    }
}
