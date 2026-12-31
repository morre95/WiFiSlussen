package se.wifislussen.portal

import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import se.wifislussen.R
import se.wifislussen.SlussenApp

/** Render the extracted POST form with native controls. No scripts, WebView or external windows. */
class PortalActivity : ComponentActivity() {
    private var active: FormRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val bridge = (application as SlussenApp).forms
        lifecycleScope.launch {
            bridge.pending.collect { request ->
                if (request == null) {
                    finishAndRemoveTask()
                } else {
                    active = request
                    render(request)
                }
            }
        }
    }

    private fun render(request: FormRequest) {
        val (profile, form) = request.profile to request.form
        val panel = LinearLayout(this).apply {
            id = R.id.portal_form
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setPadding(48, 132, 48, 48)
        }
        panel.addView(TextView(this).apply {
            textSize = 22f
            text = getString(R.string.portal_title, profile.ssid)
            setTextColor(Color.rgb(0, 83, 75))
        })
        panel.addView(TextView(this).apply { text = form.action.host })
        fun input(viewId: Int, label: String, kind: Int) = EditText(this).apply {
            id = viewId
            hint = label
            inputType = InputType.TYPE_CLASS_TEXT or kind
            isSingleLine = true
            isSaveEnabled = false
            showSoftInputOnFocus = false
            panel.addView(this)
        }
        val user = input(R.id.portal_user, form.userField, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val password = input(R.id.portal_password, form.passwordField, InputType.TYPE_TEXT_VARIATION_PASSWORD)
        panel.addView(Button(this).apply {
            id = R.id.portal_submit
            text = form.submitLabel
            setOnClickListener {
                request.submitted.complete(
                    user.text.toString() == profile.username && password.text.toString() == profile.password
                )
            }
        })
        panel.addView(Button(this).apply {
            setText(R.string.cancel)
            setOnClickListener { request.submitted.complete(false) }
        })
        setContentView(ScrollView(this).apply { addView(panel) })
    }

    override fun onDestroy() {
        if (isFinishing) active?.submitted?.complete(false)
        super.onDestroy()
    }
}
