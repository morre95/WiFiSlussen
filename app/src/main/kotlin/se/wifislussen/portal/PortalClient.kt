package se.wifislussen.portal

import android.net.Network
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import se.wifislussen.data.Profile
import se.wifislussen.data.PortalType
import se.wifislussen.data.secureUrl

private const val DISCOVERY = "http://connectivitycheck.gstatic.com/generate_204"
private const val MAX_PAGE = 262144L

fun wifiClient(network: Network) = OkHttpClient.Builder()
    .socketFactory(network.socketFactory)
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
    })
    .proxy(Proxy.NO_PROXY)
    .build()

/** Ephemeral cookies for exactly one GET/POST pair. No shared login sessions. */
private class FormCookies : CookieJar {
    private var cookies = emptyList<Cookie>()
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { this.cookies = cookies }
    override fun loadForRequest(url: HttpUrl) = cookies.filter {
        it.matches(url) && it.expiresAt > System.currentTimeMillis()
    }
}

enum class Outcome { SENT, RETRY, REJECTED, UNSUPPORTED, CANCELLED }

class PortalClient(base: OkHttpClient) {
    private val client = base.newBuilder()
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(FormCookies())
        .build()

    // Android has already identified a portal. Never include a profile or follow a raw redirect.
    suspend fun discover(): Suggestion {
        val location = execute(Request.Builder().url(DISCOVERY).build()) {
            if (it.isRedirect) it.header("Location") else null
        }
        val url = location?.let(::secureUrl) ?: return Suggestion()
        return try {
            readPage(url)?.suggestion() ?: Suggestion(url.toString())
        } catch (_: IOException) {
            Suggestion(url.toString())
        }
    }

    /** Only the explicitly selected assisted mode may open a window. */
    suspend fun login(profile: Profile, confirm: suspend (PortalForm) -> Boolean): Outcome {
        if (profile.portalType == PortalType.SOPHOS) return sophos(profile)
        val url = requireNotNull(secureUrl(profile.portalUrl))
        val form = readPage(url)?.form() ?: return Outcome.UNSUPPORTED
        if (profile.portalType == PortalType.ASSISTED_FORM && !confirm(form)) return Outcome.CANCELLED
        return submit(profile, form)
    }

    private suspend fun readPage(url: HttpUrl): PortalPage? {
        val html = execute(Request.Builder().url(url).build()) { response ->
            if (!response.isSuccessful || response.body.source().request(MAX_PAGE + 1)) null
            else response.body.string()
        } ?: return null
        return withContext(Dispatchers.Default) { PortalPage(url, html) }
    }

    private suspend fun sophos(profile: Profile): Outcome {
        val url = requireNotNull(secureUrl(profile.portalUrl)).sophosEndpoint()
        // TODO: Verify the optional 'a' and 'producttype' fields on each appliance firmware.
        val body = FormBody.Builder().add("mode", "191")
            .add("username", profile.username).add("password", profile.password)
            .add("a", System.currentTimeMillis().toString()).add("producttype", "0").build()
        return post(url, body)
    }

    private suspend fun submit(profile: Profile, form: PortalForm): Outcome {
        val page = requireNotNull(secureUrl(profile.portalUrl))
        require(page.sameOrigin(form.action))
        val body = FormBody.Builder().apply {
            form.extras.forEach { (name, value) -> add(name, value) }
            add(form.userField, profile.username)
            add(form.passwordField, profile.password)
        }.build()
        return post(form.action, body)
    }

    private suspend fun post(url: HttpUrl, body: FormBody): Outcome =
        execute(Request.Builder().url(url).post(body).build()) { response ->
            val snippet = response.peekBody(8192).string()
            when {
                response.code in 400..499 -> Outcome.REJECTED
                response.code >= 500 -> Outcome.RETRY
                snippet.contains("invalid password", true) ||
                    snippet.contains("invalid credentials", true) ||
                    snippet.contains("login failed", true) -> Outcome.REJECTED
                // A 200 or redirect alone never counts as success. Wait for Android validation.
                response.isSuccessful || response.isRedirect -> Outcome.SENT
                else -> Outcome.RETRY
            }
        }

    private suspend fun <T> execute(request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(read) })
                }
            })
        }
}
