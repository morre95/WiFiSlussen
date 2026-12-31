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
        chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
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
