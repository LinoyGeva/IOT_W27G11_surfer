package org.aerovision.hub

import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic dialog outcomes; these credentials are never sent to authentication. */
@RunWith(AndroidJUnit4::class)
class SurferSignInDialogTest {
    @Test fun validationBusyStateAndMismatchKeepDialogOpenUntilVerifiedConnection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
            .putExtra(SessionActivity.EXTRA_AUTO_GENERATE_MOCK, false)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            var complete: ((Result<Unit>) -> Unit)? = null
            var closed = 0
            lateinit var signIn: SurferSignInDialog
            lateinit var fields: List<EditText>
            scenario.onActivity { activity ->
                signIn = SurferSignInDialog(activity, submit = { email, password, callback ->
                    assertEquals("surfer@example.test", email)
                    assertEquals("synthetic-password", password)
                    complete = callback
                }, closed = { closed++ })
                signIn.dialog.show()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val dialog = signIn.dialog
                val views = descendants(dialog.window!!.decorView).toList()
                fields = views.filterIsInstance<EditText>()
                val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                positive.performClick()
                assertTrue(dialog.isShowing)
                assertNull(complete)
                assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "Enter your email and password." })
                fields[0].setText("surfer@example.test")
                fields[1].setText("synthetic-password")
                positive.performClick()
                assertTrue(dialog.isShowing)
                assertFalse(positive.isEnabled)
                assertFalse(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled)
                assertTrue(fields.none { it.isEnabled })
                assertFalse(fields[1].isSaveEnabled)
                complete!!(Result.failure(ControllerAuthError("Email or password does not match.")))
                assertTrue(dialog.isShowing)
                assertEquals(0, closed)
                assertTrue(positive.isEnabled)
                assertTrue(fields[1].text.isEmpty())
                assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "Email or password does not match." })
                fields[1].setText("synthetic-password")
                positive.performClick()
                complete!!(Result.success(Unit))
                assertFalse(dialog.isShowing)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                assertEquals(1, closed)
                assertTrue(fields[1].text.isEmpty())
            }
        }
    }

    @Test fun dismissedActivityWaitsForPendingConnectionAndReleasesAccountGateOnlyOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
            .putExtra(SessionActivity.EXTRA_AUTO_GENERATE_MOCK, false)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            var complete: ((Result<Unit>) -> Unit)? = null
            var closed = 0
            lateinit var signIn: SurferSignInDialog
            scenario.onActivity { activity ->
                signIn = SurferSignInDialog(activity, submit = { _, _, done -> complete = done }, closed = { closed++ })
                signIn.dialog.show()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val fields = descendants(signIn.dialog.window!!.decorView).filterIsInstance<EditText>().toList()
                fields[0].setText("surfer@example.test"); fields[1].setText("synthetic-password")
                signIn.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                signIn.dialog.dismiss() // Activity destruction can dismiss a non-cancelable dialog.
                assertEquals(0, closed)
                complete!!(Result.success(Unit))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { assertEquals(1, closed) }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(descendants(view.getChildAt(it))) }
    }
}
