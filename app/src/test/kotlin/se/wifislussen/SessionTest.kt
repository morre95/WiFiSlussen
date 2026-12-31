package se.wifislussen

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import se.wifislussen.monitor.*
import se.wifislussen.portal.Outcome
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    @Test fun connectionAndLossWithoutReconnect() {
        assertEquals(LinkState.WAITING, transition(LinkState.WAITING, false, false))
        assertEquals(LinkState.PORTAL, transition(LinkState.WAITING, false, true))
        assertEquals(LinkState.ONLINE, transition(LinkState.PORTAL, true, false))
        assertEquals(LinkState.LOST_INTERNET, transition(LinkState.ONLINE, false, false))
        assertEquals(LinkState.LOST_INTERNET, transition(LinkState.LOST_INTERNET, false, false))
        assertEquals(LinkState.ONLINE, transition(LinkState.LOST_INTERNET, true, false))
    }

    @Test fun togglingCaptiveBitDoesNotRefreshAttemptBudget() {
        var state = LinkState.ONLINE
        val changes = listOf(false, true, true, false, true).map { captive ->
            state = transition(state, validated = false, captive = captive)
            state.forProfile()
        }
        assertEquals(listOf(LinkState.PORTAL), changes.distinct())
    }

    @Test fun backoffStopsAfterFiveIoFailures() = runTest {
        val times = mutableListOf<Long>()
        val result = loginSession({
            times.add(currentTime)
            throw IOException("offline")
        }, { error("unexpected success") })
        assertEquals(Outcome.RETRY, result)
        assertEquals(listOf(0L, 2000L, 6000L, 14000L, 30000L), times)
    }

    @Test fun validationCancelsRetries() = runTest {
        var sent = 0
        val job = launch { loginSession({ Outcome.SENT }, { sent++ }) }
        advanceTimeBy(3000)
        job.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(1, sent)
    }

    @Test fun noRetryOnRejection() = runTest {
        var attempts = 0
        val result = loginSession({ attempts++; Outcome.REJECTED }, {})
        assertEquals(Outcome.REJECTED, result)
        assertEquals(1, attempts)
    }
}
