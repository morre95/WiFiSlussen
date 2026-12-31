package se.wifislussen.portal

import org.jsoup.Jsoup
import org.jsoup.parser.Parser

enum class Outcome {
    SENT, ACCEPTED, RETRY, REJECTED, INVALID_CREDENTIALS, ACCOUNT_BLOCKED, LIMIT_REACHED,
    RATE_LIMITED, UNSUPPORTED, CANCELLED,
}

internal fun httpFailure(code: Int): Outcome? = when (code) {
    408, in 500..599 -> Outcome.RETRY
    429 -> Outcome.RATE_LIMITED
    in 400..499 -> Outcome.REJECTED
    else -> null
}

/** Classify bounded portal responses locally. Never display raw server text or treat it as validation. */
internal fun portalResponse(body: String): Outcome {
    if (body.isBlank()) return Outcome.SENT
    val xml = body.contains("<status", true) || body.contains("<message", true) ||
        body.contains("<ack>", true)
    val page = if (xml) Jsoup.parse(body, "", Parser.xmlParser()) else Jsoup.parse(body)
    page.select("script, style, template, noscript").remove()
    val status = page.selectFirst("status")?.text()?.trim()?.uppercase()
    val message = (page.selectFirst("message") ?: page).text().lowercase()
    val errorFlag = page.select("input[name=err_flag]").any {
        it.attr("value").trim().lowercase() !in setOf("", "0", "false", "none")
    }
    fun mentions(vararg phrases: String) = phrases.any { it in message }

    return when {
        mentions("account disabled", "account is disabled", "account locked", "account is locked",
            "account expired", "account has expired", "user is disabled", "user is inactive",
            "account suspended", "kontot är spärrat") -> Outcome.ACCOUNT_BLOCKED
        mentions("quota exceeded", "quota exhausted", "quota has been exhausted", "limit reached",
            "limit exceeded", "maximum number of devices", "maximum number of concurrent",
            "simultaneous login limit", "kvoten är slut") -> Outcome.LIMIT_REACHED
        mentions("too many attempts", "too many requests", "too many login attempts") -> Outcome.RATE_LIMITED
        mentions("invalid password", "incorrect password", "wrong password", "invalid credentials",
            "invalid username", "invalid user name", "username or password is incorrect",
            "invalid login", "felaktigt lösenord") -> Outcome.INVALID_CREDENTIALS
        status == "CHALLENGE" -> Outcome.UNSUPPORTED
        mentions("temporarily unavailable", "server busy", "server is busy",
            "tillfälligt otillgänglig") -> Outcome.RETRY
        errorFlag || status in setOf("LOGIN", "FAILED", "FAIL", "LOGIN_FAILED", "DENIED", "ERROR", "NACK", "NOTOK") ||
            page.selectFirst("ack")?.text().equals("NACK", true) ||
            mentions("login failed", "authentication failed", "access denied", "inloggningen misslyckades") ->
            Outcome.REJECTED
        status in setOf("LIVE", "SUCCESS", "AUTHENTICATED") ||
            mentions("you have successfully logged in", "login successful", "already logged in") ->
            Outcome.ACCEPTED
        else -> Outcome.SENT
    }
}
