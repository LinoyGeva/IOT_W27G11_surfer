package org.aerovision.hub

import java.io.IOException
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class MemoryClockStorage(var value: ClockAnchor? = null) : ClockStorage {
    override fun load() = value
    override fun save(anchor: ClockAnchor) { value = anchor }
}

class ControllerClockTest {
    private val endpoint = ControllerEndpoints.cloud("clock-tests")
    private val nonce = "00000000-0000-4000-8000-000000000901"
    private val utc = Instant.parse("2026-12-15T12:00:00Z")
    private fun reply() = JSONObject().put("contract_version", 1).put("nonce", nonce).put("server_time", utc.toString())

    @Test fun bootstrapWithoutAccountAnchorsUtcToMonotonicTimeAndContinuesOffline() {
        var mono = 1_000_000_000L
        val cache = MemoryClockStorage()
        val network = ControllerTransport { method, url, body, token, form ->
            assertEquals("GET", method)
            assertEquals(endpoint.api + "/controller/time?nonce=$nonce", url)
            assertNull(body); assertNull(token); assertFalse(form)
            mono += 600_000_000
            ControllerResponse(200, reply().toString())
        }
        val clock = ControllerClock(endpoint, 7, cache, { mono }, network, { nonce })
        assertFalse(clock.ready)
        assertThrows(IllegalStateException::class.java) { clock.now() }
        clock.refreshIfDue()
        assertTrue(clock.ready)
        assertEquals(utc.plusMillis(300), clock.now())
        assertEquals(301L, cache.value!!.uncertaintyMillis)
        mono += 3_600_000_000_000L // No network or Android wall-clock dependency.
        assertEquals(utc.plusMillis(3_600_300), clock.now())
        val offline = ControllerClock(endpoint, 7, cache, { mono },
            ControllerTransport { _, _, _, _, _ -> throw IOException("offline") })
        assertTrue(offline.ready)
        assertEquals(clock.now(), offline.now())
        offline.refreshIfDue()
        assertTrue(offline.ready)
        assertTrue(offline.status.contains("last calibration"))
    }

    @Test fun persistedAnchorCannotCrossBootSourceOrMonotonicReset() {
        val cache = MemoryClockStorage(ClockAnchor(endpoint.api, 7, utc, 100, 1))
        val network = ControllerTransport { _, _, _, _, _ -> throw IOException("offline") }
        for ((source, boot, mono) in listOf(Triple(endpoint, 8, 1000L), Triple(endpoint, -1, 1000L),
            Triple(endpoint, 7, 50L), Triple(ControllerEndpoints.cloud("other-tests"), 7, 1000L))) {
            val piDate = utc.minusSeconds(500_000)
            val clock = ControllerClock(source, boot, cache, { mono }, network, wallClock = { piDate })
            assertFalse(clock.ready)
            clock.refreshIfDue()
            assertThrows(IllegalStateException::class.java) { clock.now() }
            assertEquals(RecordingTime(piDate, RecordingTimeQuality.DEVICE_UNVERIFIED), clock.recordingTime())
        }
    }

    @Test fun invalidUnmatchedSlowAndUnsuccessfulRepliesNeverUnlockLiveTime() {
        val bodies = listOf("not json", reply().put("nonce", "other").toString(),
            reply().put("contract_version", "1").toString(), reply().put("extra", true).toString(),
            reply().put("server_time", "2026-12-15T12:00:00+00:00").toString(),
            reply().put("server_time", "bad").toString())
        for ((status, body, duration) in bodies.map { Triple(200, it, 100L) } + listOf(
            Triple(503, reply().toString(), 100L), Triple(302, reply().toString(), 100L),
            Triple(200, reply().toString(), 5_000_000_001L), Triple(200, reply().toString(), -1L))) {
            var mono = 100L
            val cache = MemoryClockStorage()
            val clock = ControllerClock(endpoint, 7, cache, { mono }, ControllerTransport { _, _, _, _, _ ->
                mono += duration; ControllerResponse(status, body)
            }, { nonce })
            clock.refreshIfDue()
            assertFalse(clock.ready)
            assertNull(cache.value)
        }
    }

    @Test fun failuresBackOffNetworkFlapsAreCoalescedAndSuccessfulTimeRefreshesPeriodically() {
        var mono = 0L
        var requests = 0
        val clock = ControllerClock(endpoint, 7, MemoryClockStorage(), { mono }, ControllerTransport { _, _, _, _, _ ->
            requests++
            ControllerResponse(if (requests == 1) 503 else 200, reply().toString())
        }, { nonce })
        clock.refreshIfDue()
        repeat(10) { clock.networkAvailable(); clock.refreshIfDue() }
        assertEquals(1, requests)
        mono += ControllerClock.RETRY_MIN_NANOS
        clock.refreshIfDue()
        assertTrue(clock.ready)
        repeat(10) { clock.refreshIfDue() }
        assertEquals(2, requests)
        mono += ControllerClock.REFRESH_NANOS
        clock.refreshIfDue()
        assertEquals(3, requests)
    }

    @Test fun storageFailureKeepsCurrentCalibrationUsableButNeverPretendsItWasCached() {
        val storage = object : ClockStorage {
            override fun load(): ClockAnchor? = error("Unreadable")
            override fun save(anchor: ClockAnchor) = error("Disk failure")
        }
        val clock = ControllerClock(endpoint, 7, storage, { 100L },
            ControllerTransport { _, _, _, _, _ -> ControllerResponse(200, reply().toString()) }, { nonce })
        clock.refreshIfDue()
        assertTrue(clock.ready)
        assertEquals(utc, clock.now())
        assertTrue(clock.status.contains("app restart"))
    }

    @Test fun unconfiguredBuildKeepsRecordingAvailableWithExplicitUnverifiedTime() {
        val cache = MemoryClockStorage(ClockAnchor(endpoint.api, 7, utc, 100, 1))
        val clock = ControllerClock(null, 7, cache, { 200L }, ControllerTransport { _, _, _, _, _ ->
            error("No network request expected")
        }, wallClock = { utc.minusSeconds(100) })
        clock.refreshIfDue()
        assertFalse(clock.ready)
        assertThrows(IllegalStateException::class.java) { clock.now() }
        assertEquals(RecordingTimeQuality.DEVICE_UNVERIFIED, clock.recordingTime().quality)
        assertEquals(utc.minusSeconds(100), clock.recordingTime().utc)
    }
}
