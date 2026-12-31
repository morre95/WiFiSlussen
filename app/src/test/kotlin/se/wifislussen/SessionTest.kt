package se.wifislussen

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import se.wifislussen.monitor.*
import se.wifislussen.portal.Outcome
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    private suspend fun confirmedSession(attempt: suspend (Int) -> Outcome, sent: () -> Unit) =
        loginSession(MutableStateFlow(LinkState.PORTAL), { error("unexpected probe") },
            { error("unexpected wait") }, attempt, sent)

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
            state.sessionKey()
        }
        assertEquals(listOf(LinkState.PORTAL), changes.distinct())
    }

    @Test fun backoffStopsAfterFiveIoFailures() = runTest {
        val times = mutableListOf<Long>()
        val result = confirmedSession({
            times.add(currentTime)
            throw IOException("offline")
        }, { error("unexpected success") })
        assertEquals(Outcome.RETRY, result)
        assertEquals(listOf(0L, 2000L, 6000L, 14000L, 30000L), times)
    }

    @Test fun slowValidationCancelsRetries() = runTest {
        var sent = 0
        val job = launch { confirmedSession({ Outcome.SENT }, { sent++ }) }
        advanceTimeBy(19_000)
        job.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(1, sent)
    }

    @Test fun acceptedLoginWaitsForValidationWithoutResubmitting() = runTest {
        var attempts = 0
        var sent = 0
        val result = confirmedSession({ attempts++; Outcome.ACCEPTED }, { sent++ })
        assertEquals(Outcome.ACCEPTED, result)
        assertEquals(1, attempts)
        assertEquals(1, sent)
    }

    @Test fun noRetryOnRejection() = runTest {
        for (outcome in listOf(Outcome.REJECTED, Outcome.INVALID_CREDENTIALS, Outcome.ACCOUNT_BLOCKED,
            Outcome.LIMIT_REACHED, Outcome.RATE_LIMITED, Outcome.UNSUPPORTED, Outcome.CANCELLED)) {
            var attempts = 0
            val result = confirmedSession({ attempts++; outcome }, { error("unexpected success") })
            assertEquals(outcome, result)
            assertEquals(1, attempts)
        }
    }

    @Test fun briefLossRecoversWithoutAnyRequest() = runTest {
        val link = MutableStateFlow(LinkState.LOST_INTERNET)
        val job = launch {
            loginSession(link, { error("unexpected probe") }, {}, { error("unexpected login") }, {})
        }
        advanceTimeBy(2_900)
        link.value = LinkState.ONLINE
        advanceUntilIdle()
        assertTrue(job.isCompleted)
    }

    @Test fun portalSignalDuringGraceSkipsTheAnonymousCheck() = runTest {
        val link = MutableStateFlow(LinkState.LOST_INTERNET)
        val job = async {
            loginSession(link, { error("unexpected probe") }, {}, { Outcome.ACCEPTED }, {})
        }
        advanceTimeBy(800)
        link.value = LinkState.PORTAL
        assertEquals(Outcome.ACCEPTED, job.await())
        assertEquals(800L, currentTime)
    }

    @Test fun inconclusiveProbeNeverPollsOrSubmitsAndLatePortalWakesSession() = runTest {
        val checks = listOf<suspend () -> Boolean>({ false }, { throw IOException("DNS") }, { awaitCancellation() })
        for (check in checks) {
            val link = MutableStateFlow(LinkState.LOST_INTERNET)
            var probes = 0
            var attempts = 0
            val job = async {
                loginSession(link, { probes++; check() }, {}, { attempts++; Outcome.ACCEPTED }, {})
            }
            advanceTimeBy(600_000)
            assertEquals(1, probes)
            assertEquals(0, attempts)
            link.value = LinkState.PORTAL
            assertEquals(Outcome.ACCEPTED, job.await())
            assertEquals(1, attempts)
        }
    }

    @Test fun matchingRedirectAllowsTransientRecoveryButDoesNotAuthorizeRepeatedSubmissions() = runTest {
        val link = MutableStateFlow(LinkState.LOST_INTERNET)
        var probes = 0
        val times = mutableListOf<Long>()
        val job = launch {
            loginSession(link, { probes++; true }, {}, { number ->
                times.add(currentTime)
                if (number == 1) Outcome.RETRY else Outcome.SENT
            }, {})
        }
        advanceTimeBy(120_000)
        assertEquals(1, probes)
        assertEquals(listOf(3_000L, 5_000L), times)
        job.cancelAndJoin()
    }

    @Test fun portalDisappearingDuringBackoffPausesWithoutResettingBudget() = runTest {
        val link = MutableStateFlow(LinkState.PORTAL)
        val attempts = mutableListOf<Int>()
        val job = async {
            loginSession(link, { error("unexpected probe") }, {}, { number ->
                attempts.add(number)
                link.value = LinkState.LOST_INTERNET
                Outcome.RETRY
            }, {})
        }
        for (number in 1..5) {
            advanceTimeBy(60_000)
            assertEquals((1..number).toList(), attempts)
            link.value = LinkState.PORTAL
        }
        assertEquals(Outcome.RETRY, job.await())
        assertEquals(5, attempts.size)
    }

    @Test fun disconnectDuringProbeCancelsBeforeSendingAnyCredentials() = runTest {
        val link = MutableStateFlow(LinkState.LOST_INTERNET)
        var cancelled = false
        val job = launch {
            loginSession(link, {
                try { awaitCancellation() } finally { cancelled = true }
            }, {}, { error("unexpected login") }, {})
        }
        advanceTimeBy(4_000)
        job.cancelAndJoin()
        assertTrue(cancelled)
    }

    @Test fun staleRedirectCannotTriggerLoginAfterNetworkRecovery() = runTest {
        val link = MutableStateFlow(LinkState.LOST_INTERNET)
        val result = loginSession(link, {
            link.value = LinkState.ONLINE
            true
        }, {}, { error("unexpected login") }, {})
        assertEquals(Outcome.CANCELLED, result)
    }
}
