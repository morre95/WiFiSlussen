package se.wifislussen

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import se.wifislussen.data.*
import se.wifislussen.portal.*

class PortalTest {
    private val page = "https://guest.example:8090/portal"
    private val profile = Profile("Guest", PortalType.SOPHOS, "a+b", "x&=y", page)
    private val html = """
        <form method=post action="/login"><input type=hidden name=token value="x&amp;y">
        <input name=email type=email><input type=password name=pass>
        <button type=submit name=send value=ok>Logga in</button></form>
    """.trimIndent()

    // Only the test transport rewrites HTTPS to the in-process loopback server.
    private fun local(server: MockWebServer) = PortalClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val url = server.url("/").newBuilder().encodedPath(request.url.encodedPath)
            .encodedQuery(request.url.encodedQuery).build()
        chain.proceed(request.newBuilder().url(url).build())
    }.build())

    @Test fun sophosEncodesAndNeverReplaysRedirect() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(307).addHeader("Location", "https://other.example").build())
            val result = runBlocking { local(server).login(profile) { error("Unexpected UI") } }
            assertEquals(Outcome.SENT, result)
            val request = server.takeRequest()
            assertEquals("/login.xml", request.url.encodedPath)
            assertEquals("POST", request.method)
            assertTrue(request.body!!.utf8().startsWith("mode=191&username=a%2Bb&password=x%26%3Dy&"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun formCarriesHiddenFieldsAndCookies() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "session=abc; Path=/").body(html).build())
            server.enqueue(MockResponse.Builder().code(403).build())
            val client = local(server)
            runBlocking {
                val p = profile.copy(portalType = PortalType.FORM)
                assertEquals(Outcome.REJECTED, client.login(p) { error("Unexpected UI") })
            }
            assertEquals("GET", server.takeRequest().method)
            val post = server.takeRequest()
            assertEquals("/login", post.url.encodedPath)
            assertEquals("session=abc", post.headers["Cookie"])
            assertEquals("token=x%26y&send=ok&email=a%2Bb&pass=x%26%3Dy", post.body!!.utf8())
        }
    }

    @Test fun relativeRedirectsKeepFreshCookiesAndResolveActionAgainstFinalPage() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/guest/start")
                .addHeader("Set-Cookie", "session=old; Path=/").build())
            server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "nonce=abc; Path=/guest/")
                .body("""<meta http-equiv="Refresh" content="0; URL='next/form?id=7'">""").build())
            server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "session=new; Path=/")
                .body(html.replace("/login", "../submit")).build())
            server.enqueue(MockResponse.Builder().code(204).build())
            val result = runBlocking {
                local(server).login(profile.copy(portalType = PortalType.FORM)) { error("Unexpected UI") }
            }
            assertEquals(Outcome.SENT, result)
            assertEquals("/portal", server.takeRequest().url.encodedPath)
            assertEquals("session=old", server.takeRequest().headers["Cookie"])
            val form = server.takeRequest()
            assertEquals("/guest/next/form", form.url.encodedPath)
            assertEquals("id=7", form.url.query)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/guest/submit", post.url.encodedPath)
            assertEquals("nonce=abc; session=new", post.headers["Cookie"])
            assertTrue(post.body!!.utf8().contains("token=x%26y"))
        }
    }

    @Test fun discoveryKeepsTheEntryPointAndDiscardsPlaintextCookies() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "untrusted=1; Path=/")
                .body("""<meta http-equiv=refresh content="0;url=$page">""").build())
            server.enqueue(MockResponse.Builder().code(303).addHeader("Location", "/dynamic?id=1").build())
            server.enqueue(MockResponse.Builder().body(html).build())
            val suggestion = runBlocking { local(server).discover() }
            assertEquals(page, suggestion.url)
            assertEquals("email · pass", suggestion.fields)
            repeat(3) { assertNull(server.takeRequest().headers["Cookie"]) }
        }
    }

    @Test fun unsafeOrAmbiguousRedirectsNeverReceiveCredentials() {
        val cases = listOf("//other.example/", "http://guest.example:8090/",
            "https://guest.example:8080/", "https://user@guest.example:8090/", "/portal")
            .map { MockResponse.Builder().code(307).addHeader("Location", it).build() } +
            listOf(
                MockResponse.Builder().code(302).addHeader("Location", "/a").addHeader("Location", "/b").build(),
                MockResponse.Builder().body("""<meta http-equiv=refresh content="0;url=//other.example">$html""").build(),
                MockResponse.Builder().body("""<meta http-equiv=refresh content="0">$html""").build(),
            )
        MockWebServer().use { server ->
            server.start()
            cases.forEachIndexed { index, response ->
                server.enqueue(response)
                val result = runBlocking {
                    local(server).login(profile.copy(portalType = PortalType.FORM)) { error("Unexpected UI") }
                }
                assertEquals(Outcome.UNSUPPORTED, result)
                assertEquals(index + 1, server.requestCount)
                assertEquals("GET", server.takeRequest().method)
            }
        }
    }

    @Test fun onlyFiveRedirectsAreFollowed() {
        MockWebServer().use { server ->
            server.start()
            repeat(6) { server.enqueue(MockResponse.Builder().code(308).addHeader("Location", "/step$it").build()) }
            server.enqueue(MockResponse.Builder().body(html).build())
            val result = runBlocking {
                local(server).login(profile.copy(portalType = PortalType.FORM)) { error("Unexpected UI") }
            }
            assertEquals(Outcome.UNSUPPORTED, result)
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun onlyExplicitAssistedModeWaitsForConfirmationAndRespectsCancellation() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(html).build())
            val result = runBlocking {
                local(server).login(profile.copy(portalType = PortalType.ASSISTED_FORM)) { false }
            }
            assertEquals(Outcome.CANCELLED, result)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun identifiesPortalWithoutSendingCredentials() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", page).build())
            server.enqueue(MockResponse.Builder().body("<script>const login='login.xml'</script>").build())
            val suggestion = runBlocking { local(server).discover() }
            assertEquals(PortalType.SOPHOS, suggestion.type)
            assertEquals("https://guest.example:8090/login.xml", suggestion.url)
            repeat(2) { assertEquals("GET", server.takeRequest().method) }
        }
    }

    @Test fun sophosUsesStatusAndCdataEvenWhenHttpIsSuccessful() {
        MockWebServer().use { server ->
            server.start()
            val cases = listOf(
                Triple("LOGIN", "Invalid user name/password.", Outcome.INVALID_CREDENTIALS),
                Triple("LOGIN", "Account is disabled.", Outcome.ACCOUNT_BLOCKED),
                Triple("LOGIN", "Quota exceeded", Outcome.LIMIT_REACHED),
                Triple("LOGIN", "Server busy", Outcome.RETRY),
                Triple("LOGIN", "Denied", Outcome.REJECTED),
                Triple("CHALLENGE", "Enter OTP", Outcome.UNSUPPORTED),
                Triple("LIVE", "Authenticated", Outcome.ACCEPTED),
            )
            for ((status, message, expected) in cases) {
                val xml = """<requestresponse><status><![CDATA[$status]]></status>
                    <message><![CDATA[$message]]></message></requestresponse>"""
                server.enqueue(MockResponse.Builder().body(xml).build())
                val result = runBlocking { local(server).login(profile) { error("Unexpected UI") } }
                assertEquals(expected, result, message)
            }
            assertEquals(cases.size, server.requestCount)
        }
    }

    @Test fun responseChecksHiddenErrorFlagsAndIgnoresInactiveScriptText() {
        assertEquals(Outcome.REJECTED, portalResponse("<input value='1' type=hidden name=err_flag>"))
        assertEquals(Outcome.SENT, portalResponse("<input name=err_flag value=0>"))
        assertEquals(Outcome.SENT, portalResponse("<script>alert('Login failed')</script>"))
        assertEquals(Outcome.INVALID_CREDENTIALS, portalResponse("Invalid <b>password</b>"))
        assertEquals(Outcome.LIMIT_REACHED, portalResponse("Maximum number of devices reached"))
        assertEquals(Outcome.RATE_LIMITED, portalResponse("Too many login attempts. Try again later."))
        assertEquals(Outcome.SENT, portalResponse("<h1>Welcome</h1>"))
    }

    @Test fun transientHttpErrorsAllowBackoffButRateLimitsStopBothGetAndPost() {
        MockWebServer().use { server ->
            server.start()
            for (type in listOf(PortalType.FORM, PortalType.SOPHOS)) {
                for ((code, expected) in mapOf(408 to Outcome.RETRY, 503 to Outcome.RETRY, 429 to Outcome.RATE_LIMITED)) {
                    server.enqueue(MockResponse.Builder().code(code).build())
                    val result = runBlocking { local(server).login(profile.copy(portalType = type)) { false } }
                    assertEquals(expected, result, "$type $code")
                }
            }
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun lossProbeOnlyAcceptsApprovedHttpsOriginAndNeverFollowsRedirects() {
        MockWebServer().use { server ->
            server.start()
            val cases = mapOf(
                "https://guest.example:8090/session?key=123" to true,
                "http://guest.example:8090/portal" to false,
                "https://guest.example/portal" to false,
                "https://guest.example.other:8090/portal" to false,
                "https://user@guest.example:8090/portal" to false,
            )
            server.enqueue(MockResponse.Builder().code(204).build())
            val client = local(server)
            runBlocking {
                assertFalse(client.matchesPortal(page))
                for ((location, expected) in cases) {
                    server.enqueue(MockResponse.Builder().code(302).addHeader("Location", location).build())
                    assertEquals(expected, client.matchesPortal(page))
                }
            }
            assertEquals(1 + cases.size, server.requestCount)
            repeat(server.requestCount) {
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/generate_204", request.url.encodedPath)
                assertNull(request.url.query)
                assertNull(request.headers["Cookie"])
                assertNull(request.headers["Authorization"])
                assertEquals(0L, request.bodySize)
            }
        }
    }

    @Test fun transportDoesNotReplayPostOnImmediateRetryHeader() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            server.enqueue(MockResponse.Builder().code(200).build())
            val outcome = runBlocking { local(server).login(profile) { error("Unexpected UI") } }
            assertEquals(Outcome.RETRY, outcome)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun unreadableBodyAfterSuccessfulPostWaitsForValidation() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body("broken").build())
            val result = runBlocking { local(server).login(profile) { error("Unexpected UI") } }
            assertEquals(Outcome.SENT, result)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun anonymousCheckIsOneGetEvenIfServerAsksForImmediateRetry() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", page).build())
            assertThrows(java.io.IOException::class.java) {
                runBlocking { local(server).matchesPortal(page) }
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun ambiguousFormsAndUnapprovedDestinationsAreRejected() {
        val invalid = listOf(
            html + html, html.replace("post", "get"),
            html.replace("/login", "https://guest.example:9090/login"),
            html.replace("/login", "//evil.example/"), html.replace("/login", "http://guest.example/"),
            html.replace("<button", "<input type=checkbox name=terms><button"),
            html.replace("type=password", "type=password autocomplete=new-password"),
            html.replace("type=password", "type=password autocomplete=one-time-code"),
            html.replace("<button", "<div class=g-recaptcha></div><button"),
            html.replace("<button", "<button formaction='https://evil.example'"),
        )
        invalid.forEach { assertNull(PortalPage(page.toHttpUrl(), it).form()) }
    }
}
