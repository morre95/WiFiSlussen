package se.wifislussen.monitor

import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.delay
import se.wifislussen.portal.Outcome

enum class LinkState { WAITING, ONLINE, PORTAL, LOST_INTERNET }

/** Latch a loss of validation until validation returns or this Wi-Fi network disappears. */
fun transition(previous: LinkState, validated: Boolean, captive: Boolean): LinkState = when {
    validated -> LinkState.ONLINE
    captive -> LinkState.PORTAL
    previous != LinkState.WAITING -> LinkState.LOST_INTERNET
    else -> LinkState.WAITING
}

// Validation may disappear before the captive bit arrives. Both events describe one outage.
fun LinkState.forProfile() = if (this == LinkState.LOST_INTERNET) LinkState.PORTAL else this

const val MAX_ATTEMPTS = 5

/** The caller cancels this job on Android validation, disconnect or profile change. */
suspend fun loginSession(
    attempt: suspend (Int) -> Outcome,
    sent: () -> Unit,
): Outcome {
    for (number in 1..MAX_ATTEMPTS) {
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
                sent()
                delay(8_000)
            }
            Outcome.RETRY -> Unit
            else -> return result
        }
        if (number < MAX_ATTEMPTS) delay(2_000L shl (number - 1))
    }
    return Outcome.RETRY
}
