package se.wifislussen

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import se.wifislussen.data.ProfileRepository
import se.wifislussen.data.SlussenDb
import se.wifislussen.community.GuestRepository
import se.wifislussen.portal.FormBridge
import se.wifislussen.portal.Suggestion

data class WifiStatus(
    val running: Boolean = false,
    val ssid: String? = null,
    val message: String = "Bevakningen är avstängd",
    val suggestion: Suggestion? = null,
    val online: Boolean = false,
)

class SlussenApp : Application() {
    private val db = lazy { SlussenDb.open(this) }
    val repository = ProfileRepository(db)
    val guests = GuestRepository(db)
    val status = MutableStateFlow(WifiStatus())
    val forms = FormBridge()
}
