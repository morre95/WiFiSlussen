package se.wifislussen

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import se.wifislussen.community.parseCatalog

class CatalogTest {
    private val source = "https://guest.example:8090/catalog/se.json"
    private val data = """
        {"region":"SE","publicGuestCodes":[
          {"ssid":"Visit","bssid":"","encryption":"Open","password":"voucher",
           "lastSeen":123,"origin":"https://unrelated.example/"}
        ]}
    """.trimIndent()

    @Test fun guestCodeCanOnlyBeOfferedOnSourceOrigin() {
        val code = parseCatalog(data.toByteArray(), source, "SE").single()
        assertEquals("https://guest.example:8090/", code.origin)
        assertEquals("Visit", code.ssid)
    }

    @Test fun wrongRegionAndEmptyCodesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            parseCatalog(data.toByteArray(), source, "NO")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCatalog(data.replace("voucher", "").toByteArray(), source, "SE")
        }
    }
}
