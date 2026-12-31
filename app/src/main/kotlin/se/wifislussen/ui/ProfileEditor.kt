package se.wifislussen.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import se.wifislussen.data.PortalType
import se.wifislussen.data.Profile
import se.wifislussen.data.secureUrl
import se.wifislussen.portal.Suggestion
import se.wifislussen.portal.sophosEndpoint
import se.wifislussen.community.GuestCode
import se.wifislussen.community.origin

typealias SaveProfile = (Profile, Profile?, (Boolean) -> Unit) -> Unit

@Composable
fun Approval(
    name: String, proposal: Suggestion, code: GuestCode?, forms: Boolean, accessibility: () -> Unit,
    decline: () -> Unit, save: SaveProfile,
) {
    Surface(shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Godkänn nätet?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(name, fontWeight = FontWeight.Bold)
            Text(proposal.fields.takeIf { it.isNotBlank() }?.let { "Identifierat · $it" }
                ?: "Kontrollera portalens adress och välj inloggningssätt.")
            Fields(name, null, proposal, forms, accessibility, decline, save, code)
        }
    }
}

@Composable
fun ProfileEditor(
    modifier: Modifier, name: String, old: Profile?, forms: Boolean,
    accessibility: () -> Unit, close: () -> Unit, save: SaveProfile,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (old == null) "Lägg till nät" else "Redigera profil",
            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Fields(name, old, null, forms, accessibility, close, save)
    }
}

@Composable
private fun Fields(
    name: String, old: Profile?, proposal: Suggestion?, forms: Boolean,
    accessibility: () -> Unit, close: () -> Unit, save: SaveProfile,
    code: GuestCode? = null,
) {
    var ssid by remember { mutableStateOf(name) }
    var url by remember { mutableStateOf(old?.portalUrl ?: proposal?.url.orEmpty()) }
    var type by remember { mutableStateOf(old?.portalType ?: proposal?.type ?: PortalType.SOPHOS) }
    var user by remember { mutableStateOf(old?.username.orEmpty()) }
    var password by remember { mutableStateOf(old?.password.orEmpty()) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val width = Modifier.fillMaxWidth()
    if (proposal == null) {
        OutlinedTextField(ssid, { ssid = it }, width, singleLine = true, label = { Text("Nätverksnamn (SSID)") })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(type == PortalType.SOPHOS, { type = PortalType.SOPHOS }, { Text("Sophos") })
        FilterChip(type != PortalType.SOPHOS, { type = PortalType.FORM }, { Text("Formulär") })
    }
    OutlinedTextField(url, { url = it }, width, singleLine = true,
        label = { Text("Portalens HTTPS-adress") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    val parsed = secureUrl(url)
    val destination = if (type == PortalType.SOPHOS) parsed?.sophosEndpoint() else parsed
    Text(destination?.let { "Kontrollera adressen före godkännande.\n$it" }
        ?: "Ange en betrodd adress som börjar med https://", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(user, { user = it }, width, singleLine = true, label = { Text("Användarnamn") },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    val suggestion = code?.takeIf { it.origin == destination?.origin() }
    var useCode by remember(suggestion) { mutableStateOf(false) }
    if (suggestion != null) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(useCode, { useCode = it })
            Text("Använd föreslagen gästkod från ${suggestion.origin}")
        }
    }
    if (!useCode) {
        OutlinedTextField(password, { password = it }, width, singleLine = true, label = { Text("Lösenord") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    }
    val selectedPassword = if (useCode) suggestion?.password.orEmpty() else password
    if (type != PortalType.SOPHOS) {
        val assisted = type == PortalType.ASSISTED_FORM
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(assisted, { type = if (it) PortalType.ASSISTED_FORM else PortalType.FORM })
            Text("Använd formulärhjälpen i en synlig vy")
        }
        if (assisted && !forms) {
            Text("Aktivera tillgänglighetstjänsten eller avmarkera för inloggning i bakgrunden.")
            TextButton(accessibility) { Text("Öppna tillgänglighet") }
        }
    }
    Text("Det sparade kontot används automatiskt på det här nätet.", style = MaterialTheme.typography.bodyMedium)
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    Button(onClick = {
        val item = Profile(ssid, type, user, selectedPassword, destination.toString(),
            old?.takeIf { it.ssid == ssid && it.username == user && it.portalUrl == destination.toString() }?.lastLoginAt)
        if (runCatching { item.checkValid() }.isFailure) {
            error = "Kontrollera fälten. Ett nätverksnamn får vara högst 32 byte."
        } else {
            busy = true
            save(item, old) { ok ->
                busy = false
                if (!ok) error = "Kunde inte spara. Finns kontot redan?"
                else if (proposal == null) close()
            }
        }
    }, modifier = width, enabled = !busy && destination != null && user.isNotBlank() &&
        selectedPassword.isNotEmpty() && ssid.isNotBlank()) {
        Text(if (proposal != null) "Ja, godkänn" else "Spara profil")
    }
    TextButton(close, width, enabled = !busy) {
        Text(if (proposal != null) "Nej, fråga inte igen" else "Avbryt")
    }
}
