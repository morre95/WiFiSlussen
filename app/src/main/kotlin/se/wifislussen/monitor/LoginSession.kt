package se.wifislussen.monitor

import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import se.wifislussen.portal.Outcome

enum class LinkState { WAITING, ONLINE, PORTAL, LOST_INTERNET }

/** Latch a loss of validation until validation returns or this Wi-Fi network disappears. */
fun transition(previous: LinkState, validated: Boolean, captive: Boolean): LinkState = when {
    validated -> LinkState.ONLINE
    captive -> LinkState.PORTAL
    previous != LinkState.WAITING -> LinkState.LOST_INTERNET
    else -> LinkState.WAITING
}

// Use only for deduplication. Login decisions always use the current, unmodified state.
internal fun LinkState.sessionKey() = if (this == LinkState.LOST_INTERNET) LinkState.PORTAL else this

const val MAX_ATTEMPTS = 5
private const val LOSS_GRACE_MS = 3_000L
private const val PROBE_TIMEOUT_MS = 7_000L
private const val VALIDATION_WAIT_MS = 20_000L

/** Give Android a chance to resolve brief losses. A failed check is never evidence of a portal. */
private suspend fun Flow<LinkState>.checkLoss(probe: suspend () -> Boolean): Boolean {
    val change = withTimeoutOrNull(LOSS_GRACE_MS) { first { it != LinkState.LOST_INTERNET } }
    if (change != null) return false
    return try {
        withTimeoutOrNull(PROBE_TIMEOUT_MS) { probe() } == true
    } catch (_: IOException) {
        false
    }
}

/** States must replay the current link. Validation, disconnect or profile change cancel this job. */
suspend fun loginSession(
    states: Flow<LinkState>,
    probe: suspend () -> Boolean,
    waiting: () -> Unit,
    attempt: suspend (Int) -> Outcome,
    sent: () -> Unit,
): Outcome {
    var matchedRedirect = false
    if (states.first() == LinkState.LOST_INTERNET) {
        waiting()
        matchedRedirect = states.checkLoss(probe)
    }
    for (number in 1..MAX_ATTEMPTS) {
        // A later Android signal can wake this same job without refreshing its attempt budget.
        if (!matchedRedirect && number > 1 && states.first() == LinkState.LOST_INTERNET) waiting()
        when (states.first { matchedRedirect || it != LinkState.LOST_INTERNET }) {
            LinkState.PORTAL -> matchedRedirect = false
            LinkState.LOST_INTERNET -> Unit // The anonymous redirect matched the approved origin.
            LinkState.WAITING, LinkState.ONLINE -> return Outcome.CANCELLED
        }
        val result = try {
            attempt(number)
        } catch (_: SSLException) {
            return Outcome.UNSUPPORTED
        } catch (_: IOException) {
            Outcome.RETRY
        }
        when (result) {
            Outcome.ACCEPTED -> {
                sent()
                return result
            }
            Outcome.SENT -> {
                matchedRedirect = false
                sent()
                delay(VALIDATION_WAIT_MS)
                if (number == MAX_ATTEMPTS) return result
            }
            Outcome.RETRY -> Unit
            else -> return result
        }
        if (number < MAX_ATTEMPTS) delay(2_000L shl (number - 1))
    }
    return Outcome.RETRY
}
