package se.wifislussen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import se.wifislussen.R
import se.wifislussen.WifiStatus
import se.wifislussen.data.PortalType
import se.wifislussen.data.Profile
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val ink = Color(0xFF123834)
private val sea = Color(0xFF006B60)
private val mint = Color(0xFFB5F5D6)
private val muted = Color(0xFF50645F)
val colors = lightColorScheme(
    primary = sea, onPrimary = Color.White, background = Color(0xFFF3F7F5),
    onBackground = ink, onSurface = ink, surface = Color.White, onSurfaceVariant = muted,
    surfaceContainerHigh = Color.White, secondaryContainer = mint, onSecondaryContainer = ink,
    outline = Color(0xFF809791),
)

@Composable
private fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(38.dp).background(sea, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_wifi), null, tint = mint)
        }
        Text("WiFiSlussen", fontWeight = FontWeight.Bold, fontSize = 21.sp)
    }
}

@Composable
private fun Description(title: String, description: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.padding(top = 7.dp).size(8.dp).background(sea, CircleShape))
        Column {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(description, color = muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun Permissions(
    modifier: Modifier, intro: Boolean, running: Boolean, enabled: Boolean,
    toggle: () -> Unit, accessibility: () -> Unit, close: () -> Unit,
    guestSettings: @Composable () -> Unit,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Brand()
        Text(if (intro) "Logga in på Wi-Fi automatiskt" else "Behörigheter",
            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Godkänn nätet och portalen en gång. Konton sparas krypterat på telefonen.")
        Description("Enheter i närheten och plats",
            "Wi-Fi-åtkomst och exakt plats visar nätets namn. Appen läser inga koordinater.")
        Description("Nätverksstatus och internet",
            "Hittar portaler, loggar in på godkända adresser och ber Android kontrollera anslutningen.")
        Description("Bevakning och aviseringar",
            "En förgrundstjänst känner igen nät i bakgrunden. Nya nät visas i en avisering.")
        Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
            Column(Modifier.padding(16.dp)) {
                Text("Formulärhjälp · valfri", fontWeight = FontWeight.Bold)
                Text("Vanliga formulär skickas i bakgrunden. Tillgänglighetstjänsten behövs bara om du väljer en synlig formulärvy i profilen.",
                    style = MaterialTheme.typography.bodyMedium, color = muted)
                TextButton(accessibility) { Text(if (enabled) "Aktiv · ändra i Android" else "Öppna tillgänglighet") }
            }
        }
        Button(toggle, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(if (running) "Pausa bevakning" else "Aktivera bevakning")
        }
        TextButton(close, Modifier.fillMaxWidth()) { Text(if (intro) "Fortsätt utan bevakning" else "Tillbaka") }
        if (!intro) guestSettings()
    }
}

@Composable
fun Home(
    modifier: Modifier, status: WifiStatus, profiles: List<Profile>, toggle: () -> Unit,
    settings: () -> Unit, add: () -> Unit, edit: (Profile) -> Unit, select: (Profile) -> Unit,
    delete: (Profile) -> Unit, export: () -> Unit, import: () -> Unit, approval: @Composable () -> Unit,
) {
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Brand()
                TextButton(settings) { Text("Inställningar") }
            }
        }
        item {
            Surface(shape = RoundedCornerShape(26.dp), color = ink, contentColor = Color.White) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(9.dp).background(if (status.running) mint else Color.LightGray, CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text(if (status.running) "Bevakning på" else "Bevakning av",
                            color = mint, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Switch(status.running, { toggle() }, colors = SwitchDefaults.colors(
                            checkedTrackColor = mint, checkedThumbColor = ink))
                    }
                    Text(status.ssid ?: if (status.running) "Inget Wi-Fi" else "Pausad",
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(status.message, color = if (status.online) mint else Color.White)
                }
            }
        }
        if (status.suggestion != null) item { approval() }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Godkända nät", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                FilledTonalButton(add) { Text("+ Lägg till") }
            }
        }
        if (profiles.isEmpty()) item {
            Surface(shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Inga sparade nät ännu", fontWeight = FontWeight.SemiBold)
                    Text("Lägg till ett konto eller anslut till ett Wi-Fi med inloggningssida när bevakningen är på.",
                        color = muted)
                }
            }
        }
        val groups = profiles.groupBy { it.ssid }
        items(profiles) { profile ->
            val accounts = groups.getValue(profile.ssid)
            Surface(shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp)) {
                    Text(profile.ssid, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    val type = when (profile.portalType) {
                        PortalType.SOPHOS -> "Sophos"
                        PortalType.FORM -> "Formulär"
                        PortalType.ASSISTED_FORM -> "Formulärhjälp"
                    }
                    Text("${profile.username} · $type")
                    val time = profile.lastLoginAt?.let {
                        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    }
                    Text(time?.let { "Senast inloggad $it" } ?: "Ingen bekräftad inloggning",
                        style = MaterialTheme.typography.bodySmall, color = muted)
                    if (accounts.size > 1) {
                        if (profile == accounts.first()) Text("Valt konto", color = sea, fontWeight = FontWeight.Bold)
                        else TextButton({ select(profile) }) { Text("Använd automatiskt") }
                    }
                    Row {
                        TextButton({ edit(profile) }) { Text("Redigera") }
                        TextButton({ delete(profile) }) { Text("Radera", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(import) { Text("Importera JSON") }
                TextButton(export, enabled = profiles.isNotEmpty()) { Text("Exportera JSON") }
            }
        }
    }
}
