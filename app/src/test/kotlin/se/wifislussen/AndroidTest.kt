package se.wifislussen

import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.os.Looper
import androidx.room3.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import se.wifislussen.data.*
import se.wifislussen.portal.*
import se.wifislussen.community.GuestCode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidTest {
    private val profile = Profile("Guest", PortalType.FORM, "user", "secret", "https://portal.example/")
    private val request = FormRequest(profile, PortalForm(profile.portalUrl.toHttpUrl(),
        "user", "password", "Logga in", emptyList()))

    private fun node(id: String) = AccessibilityNodeInfo().apply {
        packageName = "se.wifislussen"
        viewIdResourceName = "se.wifislussen:id/$id"
        isEnabled = true
        isVisibleToUser = true
    }

    private val user = node("portal_user").apply { isEditable = true }
    private val password = node("portal_password").apply { isEditable = true; isPassword = true }
    private val submit = node("portal_submit").apply { isClickable = true }
    private val actions = mutableListOf<Pair<Int, String?>>()
    private val root = node("portal_form").also { form ->
        listOf(user, password, submit).forEach {
            shadowOf(form).addChild(it)
            shadowOf(it).setOnPerformActionListener { action, extras ->
                actions += action to extras?.getCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE
                )?.toString()
                true
            }
        }
    }

    @Test fun onlyFillsOnceAndClicksTheApprovedForm() {
        assertTrue(fillPortal(root, request))
        assertFalse(fillPortal(root, request))
        assertEquals(listOf(
            AccessibilityNodeInfo.ACTION_SET_TEXT to profile.username,
            AccessibilityNodeInfo.ACTION_SET_TEXT to profile.password,
            AccessibilityNodeInfo.ACTION_CLICK to null,
        ), actions)
    }

    @Test fun neverTouchesOtherAppsOrUnmaskedPasswords() {
        assertFalse(fillPortal(node("portal_form").apply { packageName = "other" }, request))
        password.isPassword = false
        assertFalse(fillPortal(root, request))
        assertTrue(actions.isEmpty())
    }

    @Test fun extractedFormRequiresTheSelectedAccountAndClosesWhenSessionEnds() {
        val app = RuntimeEnvironment.getApplication() as SlussenApp
        app.forms.pending.value = request
        val controller = Robolectric.buildActivity(PortalActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val userField = activity.findViewById<EditText>(R.id.portal_user)
            val passField = activity.findViewById<EditText>(R.id.portal_password)
            val submitButton = activity.findViewById<Button>(R.id.portal_submit)
            assertEquals(request.form.userField, userField.hint)
            assertEquals(request.form.passwordField, passField.hint)
            assertEquals(request.form.submitLabel, submitButton.text)
            userField.setText(profile.username)
            passField.setText(profile.password)
            submitButton.performClick()
            assertTrue(runBlocking { request.submitted.await() })
            app.forms.pending.value = null
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
        } finally {
            app.forms.pending.value = null
            controller.pause().stop().destroy()
        }
    }

    @Test fun accountsAreSelectedAtomicallyAndDenialsPersist() {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SlussenDb::class.java).build()
        try {
            runBlocking {
                val dao = db.profiles()
                val catalog = db.community()
                val suggestion = GuestCode("Guest", "", "Open", "example", 0, "https://portal.example/")
                catalog.replace(listOf(suggestion))
                assertEquals(suggestion, catalog.suggestion("Guest").first())
                assertEquals(0, dao.count("Guest"))
                val second = profile.copy(username = "second")
                dao.save(profile, null)
                dao.save(second, null)
                assertEquals(second, dao.observe().first().first())
                dao.select(profile.ssid, profile.username)
                assertEquals(profile, dao.observe().first().first())
                val failed = runCatching { dao.importNew(listOf(profile.copy(ssid = "X"), profile)) }
                assertTrue(failed.isFailure)
                assertEquals(0, dao.count("X"))
                dao.remove(second)
                dao.remove(profile)
                assertEquals(listOf("Guest"), dao.ignored().first())
                dao.save(profile, null)
                assertTrue(dao.ignored().first().isEmpty())
                catalog.clear()
                assertEquals(profile, dao.observe().first().single())
                val edited = profile.copy(username = "renamed", password = "changed")
                dao.save(edited, profile)
                assertEquals(edited, dao.observe().first().single())
                assertTrue(dao.ignored().first().isEmpty())
            }
        } finally {
            db.close()
        }
    }
}
