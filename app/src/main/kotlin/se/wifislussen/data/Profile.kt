package se.wifislussen.data

import androidx.room3.Entity
import androidx.room3.PrimaryKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
enum class PortalType { SOPHOS, FORM, ASSISTED_FORM }

@Serializable
@Entity(tableName = "profiles", primaryKeys = ["ssid", "username"])
data class Profile(
    val ssid: String,
    val portalType: PortalType,
    val username: String,
    val password: String,
    val portalUrl: String,
    val lastLoginAt: Long? = null,
    val preferred: Boolean = true,
) {
    fun checkValid() {
        require(ssid.isNotBlank() && ssid.toByteArray().size <= 32 && ssid.none(Char::isISOControl))
        require(username.isNotBlank() && username.length <= 256 && username.none(Char::isISOControl))
        require(password.isNotEmpty() && password.length <= 2048)
        require(secureUrl(portalUrl) != null)
        require(lastLoginAt == null || lastLoginAt >= 0)
    }

    override fun toString() = "Profile([skyddad])"
}

@Entity(tableName = "ignored")
data class Ignored(@PrimaryKey val ssid: String)

fun secureUrl(raw: String): HttpUrl? = raw.toHttpUrlOrNull()?.takeIf {
    raw.length <= 2048 && raw.startsWith("https://", ignoreCase = true) &&
        raw.none { c -> c.isISOControl() || c.isWhitespace() || c == '\\' } &&
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
}

object ProfileJson {
    private val format = Json { prettyPrint = true; encodeDefaults = true }
    const val MAX_BYTES = 2_000_000

    fun encode(profiles: List<Profile>): ByteArray {
        return format.encodeToString(profiles).toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun decode(bytes: ByteArray): List<Profile> {
        require(bytes.size <= MAX_BYTES)
        val items = format.decodeFromString<List<Profile>>(bytes.decodeToString(throwOnInvalidSequence = true))
        require(items.isNotEmpty())
        items.forEach(Profile::checkValid)
        require(items.distinctBy { it.ssid to it.username }.size == items.size)
        return items
    }
}
