package se.wifislussen.portal

import okhttp3.HttpUrl
import org.jsoup.Jsoup
import se.wifislussen.data.PortalType
import se.wifislussen.data.secureUrl

data class Suggestion(
    val url: String = "",
    val type: PortalType = PortalType.FORM,
    val fields: String = "",
)

data class PortalForm(
    val action: HttpUrl,
    val userField: String,
    val passwordField: String,
    val submitLabel: String,
    val extras: List<Pair<String, String>>,
)

internal fun HttpUrl.sameOrigin(other: HttpUrl) =
    scheme == other.scheme && host == other.host && port == other.port

internal fun HttpUrl.sophosEndpoint() = newBuilder()
    .encodedPath("/login.xml").query(null).fragment(null).build()

internal fun HttpUrl.redirectTarget(raw: String): HttpUrl? {
    if (raw.isBlank() || raw.any { it.isISOControl() || it == '\\' }) return null
    val next = resolve(raw.trim()) ?: return null
    return next.takeIf { sameOrigin(it) && secureUrl(it.toString()) != null }
}

internal class PortalPage(private val url: HttpUrl, html: String) {
    private val page = Jsoup.parse(html, url.toString())

    /** A missing target means no refresh. An ambiguous refresh must stop navigation. */
    fun metaRefresh(): String? {
        val tags = page.select("meta[http-equiv=refresh]")
        if (tags.isEmpty()) return null
        val content = tags.singleOrNull()?.attr("content") ?: return ""
        val target = Regex("""^\s*\d+(?:\.\d+)?\s*;\s*url\s*=\s*(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(content)?.groupValues?.get(1) ?: return ""
        return target.trim().removeSurrounding("\"").removeSurrounding("'")
    }

    fun suggestion(): Suggestion {
        val known = url.encodedPath.endsWith("/login.xml", true) ||
            page.select("form[action], script").any {
                it.attr("action").substringBefore('?').endsWith("login.xml", true) ||
                    it.data().contains("login.xml", true)
            } || page.selectFirst("input[name=mode][value=191]") != null
        val form = form()
        return when {
            known -> Suggestion(url.sophosEndpoint().toString(), PortalType.SOPHOS, "Sophos / Cyberoam")
            form != null -> Suggestion(url.toString(), fields = "${form.userField} · ${form.passwordField}")
            else -> Suggestion(url.toString())
        }
    }

    /** Only accept one unambiguous POST form. Never run portal scripts or auto-accept terms. */
    fun form(): PortalForm? {
        val form = page.select("form:has(input[type=password])").singleOrNull() ?: return null
        if (!form.attr("method").equals("post", true)) return null
        if (form.hasAttr("enctype") &&
            !form.attr("enctype").equals("application/x-www-form-urlencoded", true)) return null
        if (form.select("[formaction], [formmethod], select, textarea, [disabled], [form]").isNotEmpty()) return null
        if (form.selectFirst("[autocomplete~=\\b(new-password|one-time-code)\\b], " +
                "[data-sitekey], iframe, .g-recaptcha, .h-captcha, .cf-turnstile") != null) return null
        val target = form.attr("action").ifBlank { url.toString() }
        val action = url.redirectTarget(target) ?: return null
        val inputs = form.select("input")
        val password = inputs.singleOrNull { it.attr("type").equals("password", true) } ?: return null
        val username = inputs.singleOrNull {
            it.attr("type").lowercase() in listOf("", "text", "email", "tel")
        } ?: return null
        val userName = username.attr("name")
        val passName = password.attr("name")
        if (userName.isBlank() || passName.isBlank() || userName == passName) return null
        if (inputs.any { it !== username && it !== password &&
                it.attr("type").lowercase() !in listOf("hidden", "submit") }) return null
        val submit = form.select("button:not([type]),button[type=submit],input[type=submit]")
            .singleOrNull() ?: return null
        val extras = (form.select("input[type=hidden]") + submit)
            .filter { it.attr("name").isNotBlank() }
            .map { it.attr("name") to it.attr("value") }
        if (extras.any { it.first == userName || it.first == passName }) return null
        val label = submit.text().ifBlank { submit.attr("value") }.ifBlank { "Logga in" }
        return PortalForm(action, userName, passName, label.take(60), extras)
    }
}
