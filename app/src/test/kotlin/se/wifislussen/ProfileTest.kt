package se.wifislussen

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import se.wifislussen.data.*

class ProfileTest {
    private val profile = Profile("Café", PortalType.FORM, "alice", "säker +&=", "https://portal.example/login")

    @Test fun jsonPreservesTwoAccountsOnOneNetwork() {
        val items = listOf(profile, profile.copy(username = "bob", preferred = false, lastLoginAt = 123))
        assertEquals(items, ProfileJson.decode(ProfileJson.encode(items)))
        assertFalse(profile.toString().contains(profile.password))
    }

    @Test fun invalidImportsFailBeforeAnyWrite() {
        val invalid = listOf(profile.copy(ssid = "å".repeat(17)), profile.copy(password = ""),
            profile, profile.copy(username = ""), profile.copy(portalUrl = "http://example.org"))
        invalid.forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) {
                ProfileJson.decode(ProfileJson.encode(listOf(profile, bad)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { ProfileJson.decode("[]".toByteArray()) }
    }

    @Test fun rejectsUnsafePortalUrls() {
        listOf("https://a.com@other.example/", "javascript:alert(1)", "http://insecure.example",
            "https://a.com/#login", "https://a.com\\other", "https://a.com\n").forEach {
            assertNull(secureUrl(it), it)
        }
    }
}
