package se.wifislussen.portal

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import se.wifislussen.SlussenApp
import se.wifislussen.data.Profile

class FormRequest(val profile: Profile, val form: PortalForm) {
    val submitted = CompletableDeferred<Boolean>()
    var filled = false
}

class FormBridge {
    val pending = MutableStateFlow<FormRequest?>(null)
    val connected = MutableStateFlow(false)

    suspend fun confirm(profile: Profile, form: PortalForm): Boolean {
        val request = FormRequest(profile, form)
        pending.value = request
        return try {
            withTimeoutOrNull(60_000) { request.submitted.await() } == true
        } finally {
            pending.compareAndSet(request, null)
        }
    }
}

/** Package filter in XML plus checks of the active window and the entire form before any write. */
class FormService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bridge get() = (application as SlussenApp).forms
    private var observer: Job? = null

    override fun onServiceConnected() {
        bridge.connected.value = true
        observer?.cancel()
        observer = scope.launch {
            bridge.pending.filterNotNull().collect {
                startActivity(Intent(this@FormService, PortalActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val request = bridge.pending.value ?: return
        if (event == null || event.packageName != packageName || request.filled) return
        val root = rootInActiveWindow ?: return
        if (event.windowId != root.windowId) return
        fillPortal(root, request)
    }

    override fun onInterrupt() {
        bridge.pending.value?.submitted?.complete(false)
    }

    override fun onDestroy() {
        bridge.connected.value = false
        scope.cancel()
        super.onDestroy()
    }
}

internal fun fillPortal(root: AccessibilityNodeInfo, request: FormRequest): Boolean {
    val appId = "se.wifislussen"
    if (request.filled || request.submitted.isCompleted || root.packageName != appId) return false
    fun node(parent: AccessibilityNodeInfo, name: String): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(parent)
        var match: AccessibilityNodeInfo? = null
        var visited = 0
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (++visited > 64 || current.packageName != appId) return null
            if (current.viewIdResourceName == "$appId:id/$name") {
                if (match != null || !current.isVisibleToUser || !current.isEnabled) return null
                match = current
            }
            repeat(current.childCount) { current.getChild(it)?.let(queue::add) }
        }
        return match
    }
    val form = node(root, "portal_form") ?: return false
    val user = node(form, "portal_user")?.takeIf { it.isEditable && !it.isPassword } ?: return false
    val password = node(form, "portal_password")?.takeIf { it.isEditable && it.isPassword } ?: return false
    val submit = node(form, "portal_submit")?.takeIf { it.isClickable } ?: return false

    fun setText(field: AccessibilityNodeInfo, value: String) =
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        })
    request.filled = true
    val ok = setText(user, request.profile.username) && setText(password, request.profile.password) &&
        submit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    if (!ok) request.submitted.complete(false)
    return ok
}
