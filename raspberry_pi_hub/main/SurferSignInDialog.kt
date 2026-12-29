package org.aerovision.hub

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.IOException

/** Keeps credentials local to this dialog; completion follows backend verification. */
internal class SurferSignInDialog(
    context: Context,
    private val submit: (String, String, (Result<Unit>) -> Unit) -> Unit,
    private val closed: () -> Unit,
) {
    private val email = EditText(context).apply {
        hint = "Surfer email"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        isSaveEnabled = false
    }
    private val password = EditText(context).apply {
        hint = "Password"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    private val feedback = TextView(context).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var submitting = false
    private var closeNotified = false
    val dialog: AlertDialog = AlertDialog.Builder(context).setTitle("Sign in surfer")
        .setView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, padding)
            addView(email); addView(password); addView(feedback)
        }).setNegativeButton("Cancel", null).setPositiveButton("Sign in", null).create()

    init {
        dialog.setOnDismissListener {
            password.text.clear()
            if (!submitting) notifyClosed()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (submitting) return@setOnClickListener
                val address = email.text.toString().trim()
                if (address.isEmpty() || password.text.isEmpty()) {
                    feedback.text = "Enter your email and password."
                    return@setOnClickListener
                }
                setSubmitting(true)
                feedback.text = "Connecting and verifying surfer account…"
                submit(address, password.text.toString()) complete@ { result ->
                    setSubmitting(false)
                    if (!dialog.isShowing) { notifyClosed(); return@complete }
                    result.fold(onSuccess = { dialog.dismiss() }, onFailure = {
                        feedback.text = when (it) {
                            is ControllerAuthError -> it.message
                            is ControllerUnavailable -> "Sign-in is temporarily unavailable. Wait a moment and try again."
                            is IOException -> "Could not connect. Check Wi-Fi and try again."
                            else -> "Unable to connect. Please try again."
                        }
                        password.text.clear()
                        password.requestFocus()
                    })
                }
            }
        }
    }

    private fun notifyClosed() {
        if (closeNotified) return
        closeNotified = true
        closed()
    }

    private fun setSubmitting(busy: Boolean) {
        submitting = busy
        email.isEnabled = !busy
        password.isEnabled = !busy
        dialog.setCancelable(!busy)
        dialog.setCanceledOnTouchOutside(!busy)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = !busy
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !busy
    }
}
