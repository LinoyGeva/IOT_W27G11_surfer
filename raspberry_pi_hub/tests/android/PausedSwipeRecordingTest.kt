package org.aerovision.hub

import UIKit.app.data.TouchDirection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.aerovision.hub.maverick.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Injected SDK gestures and synthetic samples in isolated native SQLite. Never uploaded. */
@RunWith(AndroidJUnit4::class)
class PausedSwipeRecordingTest {
    @Test fun tapsResumeTheSameSessionAndPausedSwipesDurablyEndBeforeTheNextSession() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "synthetic-paused-swipe-${UUID.randomUUID()}.db"
        val native = AndroidRecordingDatabase(context, name)
        val closed = CountDownLatch(1)
        val database = object : RecordingDatabase by native {
            override fun close() { native.close(); closed.countDown() }
        }
        val mono = AtomicLong(1_000_000_000)
        val handler = Handler(Looper.getMainLooper())
        val worker = RecordingWorker({ RecordingStore(database) }, { RecordingWorker.SYNTHETIC_OWNER },
            { handler.post(it) }, { error(it) }, monotonicClock = mono::get)
        val controller = SessionController(simulatorEnabled = true, recording = worker)
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        lateinit var screen: SessionHudScreen
        main {
            screen = SessionHudScreen({ controller.sideInput(it, mono.get() / 1_000_000) })
            controller.onChange = { screen.submit(HudScene.frame(it)) }
        }
        fun touch(direction: TouchDirection, seconds: Long) {
            mono.set(seconds * 1_000_000_000)
            main { screen.onTouch(direction) }
            val deadline = SystemClock.elapsedRealtime() + 5_000
            var busy = true
            while (busy && SystemClock.elapsedRealtime() < deadline) {
                main { busy = controller.state.recordingBusy }
                if (busy) Thread.sleep(10)
            }
            assertFalse("Local recording operation timed out", busy)
            main { assertNull(controller.state.recordingError) }
        }
        try {
            touch(TouchDirection.tap, 1)
            val first = controller.state.recordingId!!
            main {
                assertTrue(controller.state.active)
                assertTrue(screen.latestFrame!!.marks.any { it is HudSessionDot })
                controller.acceptMock(UiMetrics(heartRateBpm = 72.0), 2_000_000_000)
            }
            touch(TouchDirection.forward, 3)
            assertEquals(MetricsPage.COURSE_SPEED, controller.state.page)
            assertEquals(first, controller.state.recordingId)
            touch(TouchDirection.tap, 4)
            main {
                assertFalse(controller.state.active)
                assertEquals(first, controller.state.recordingId)
                assertTrue(screen.latestFrame!!.marks.containsAll(HudScene.sessionMarks(controller.state)))
                controller.acceptMock(UiMetrics(heartRateBpm = 99.0), 4_500_000_000) // Paused: rejected.
            }
            touch(TouchDirection.tap, 5)
            main {
                assertEquals(first, controller.state.recordingId)
                controller.acceptMock(UiMetrics(heartRateBpm = 73.0), 6_000_000_000)
            }
            touch(TouchDirection.tap, 7)
            touch(TouchDirection.forward, 8)
            main {
                assertFalse(controller.state.hasSession)
                assertTrue(screen.latestFrame!!.marks.any { it is HudRing })
                screen.onTouch(TouchDirection.tap) // Same-timestamp swipe tail: ignored.
                assertFalse(controller.state.hasSession)
            }
            val rows = worker.storeForSync()!!.pending()
            assertEquals(listOf("start", "heart_rate", "heart_rate", "end"), rows.map { it.kind })
            assertTrue(rows.all { it.sessionId == first })
            touch(TouchDirection.tap, 9)
            val second = controller.state.recordingId!!
            assertNotEquals(first, second)
            touch(TouchDirection.tap, 10)
            touch(TouchDirection.backward, 11)
            assertFalse(controller.state.hasSession)
            assertEquals(listOf("start", "end"), worker.storeForSync()!!.pending()
                .filter { it.sessionId == second }.map { it.kind })
        } finally {
            main { controller.onChange = {} }
            worker.close()
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            context.deleteDatabase(name)
        }
    }
}
