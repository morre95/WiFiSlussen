package se.wifislussen.portal

import android.net.Network
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okio.BufferedSink
import se.wifislussen.data.Profile
import se.wifislussen.data.PortalType
import se.wifislussen.data.secureUrl

private const val DISCOVERY = "http://connectivitycheck.gstatic.com/generate_204"
private const val MAX_PAGE = 262144L
private const val MAX_REDIRECTS = 5
private const val PAGE_TIMEOUT_MS = 45_000L

fun wifiClient(network: Network) = OkHttpClient.Builder()
    .socketFactory(network.socketFactory)
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
    })
    .proxy(Proxy.NO_PROXY)
    .build()

/** Keep cookies across the GET chain and POST, never across login attempts. */
private class FormCookies : CookieJar {
    private val jar = mutableMapOf<Triple<String, String, String>, Cookie>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (cookie in cookies) {
            val key = Triple(cookie.name, cookie.domain, cookie.path)
            if (cookie.expiresAt <= System.currentTimeMillis()) jar.remove(key) else jar[key] = cookie
        }
    }

    override fun loadForRequest(url: HttpUrl) = jar.values.filter {
        it.matches(url) && it.expiresAt > System.currentTimeMillis()
    }.sortedByDescending { it.path.length }
}

private data class Landing(val target: String? = null, val page: PortalPage? = null)
private class PortalFailure(val outcome: Outcome) : IOException()

// Even if the server responds with Retry-After: 0, retries belong to the session budget.
private class LoginBody(private val form: FormBody) : RequestBody() {
    override fun contentType() = form.contentType()
    override fun contentLength() = form.contentLength()
    override fun writeTo(sink: BufferedSink) = form.writeTo(sink)
    override fun isOneShot() = true
}

class PortalClient(base: OkHttpClient) {
    private val client = base.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        // OkHttp can replay a GET on 503 even with connection retries disabled.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 503 && response.header("Retry-After")?.toLongOrNull() == 0L) {
                response.newBuilder().removeHeader("Retry-After").build()
            } else response
        }
        .cookieJar(FormCookies())
        .build()

    // Isolate the plaintext discovery request from all HTTPS cookies and credentials.
    private val anonymous = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()

    private suspend fun portalLocation(): HttpUrl? {
        val landing = getLanding(DISCOVERY, anonymous)
        return landing.target?.let(::secureUrl)
    }

    suspend fun matchesPortal(approvedUrl: String): Boolean {
        val approved = secureUrl(approvedUrl) ?: return false
        val location = portalLocation() ?: return false
        return approved.sameOrigin(location)
    }

    suspend fun discover(): Suggestion {
        val url = portalLocation() ?: return Suggestion()
        return try {
            val page = readPage(url)
            val suggestion = withContext(Dispatchers.Default) { page.suggestion() }
            // Repeat the GET chain on reconnect to obtain fresh cookies and session URLs.
            if (suggestion.type == PortalType.FORM) suggestion.copy(url = url.toString()) else suggestion
        } catch (_: IOException) {
            Suggestion(url.toString())
        }
    }

    /** Only the explicitly selected assisted mode may open a window. */
    suspend fun login(profile: Profile, confirm: suspend (PortalForm) -> Boolean): Outcome {
        if (profile.portalType == PortalType.SOPHOS) return sophos(profile)
        val url = requireNotNull(secureUrl(profile.portalUrl))
        val page = try {
            readPage(url)
        } catch (e: PortalFailure) {
            return e.outcome
        }
        val form = withContext(Dispatchers.Default) { page.form() } ?: return Outcome.UNSUPPORTED
        if (profile.portalType == PortalType.ASSISTED_FORM && !confirm(form)) return Outcome.CANCELLED
        return submit(profile, form)
    }

    private suspend fun readPage(start: HttpUrl): PortalPage =
        withTimeoutOrNull(PAGE_TIMEOUT_MS) { followRedirects(start) }
            ?: throw PortalFailure(Outcome.RETRY)

    private suspend fun followRedirects(start: HttpUrl): PortalPage {
        val visited = mutableSetOf<HttpUrl>()
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!visited.add(url)) throw PortalFailure(Outcome.UNSUPPORTED)
            val result = getLanding(url.toString(), client)
            val target = result.target ?: return result.page ?: throw PortalFailure(Outcome.UNSUPPORTED)
            url = url.redirectTarget(target) ?: throw PortalFailure(Outcome.UNSUPPORTED)
        }
        throw PortalFailure(Outcome.UNSUPPORTED)
    }

    // Only GETs are navigable. A 307/308 after a POST must never replay the body.
    private suspend fun getLanding(url: String, transport: OkHttpClient): Landing {
        val request = Request.Builder().url(url).build()
        return execute(request, transport) { response ->
            httpFailure(response.code)?.let { throw PortalFailure(it) }
            when {
                response.code in listOf(301, 302, 303, 307, 308) ->
                    Landing(target = response.headers("Location").singleOrNull())
                !response.isSuccessful || response.body.source().request(MAX_PAGE + 1) -> Landing()
                else -> {
                    val page = PortalPage(request.url, response.body.string())
                    Landing(page.metaRefresh(), page)
                }
            }
        }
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
        execute(Request.Builder().url(url).post(LoginBody(body)).build()) { response ->
            httpFailure(response.code) ?: when {
                response.isRedirect -> Outcome.SENT
                response.isSuccessful -> try {
                    portalResponse(response.peekBody(32_768).string())
                } catch (_: IOException) {
                    // The portal received the POST. A broken response body may hide a success.
                    Outcome.SENT
                }
                else -> Outcome.RETRY
            }
        }

    private suspend fun <T> execute(
        request: Request,
        transport: OkHttpClient = client,
        read: (Response) -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { continuation ->
            val call = transport.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(read) })
                }
            })
        }
    }
}
