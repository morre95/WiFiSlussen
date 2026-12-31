package se.wifislussen.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import se.wifislussen.data.secureUrl

@Composable
fun GuestSettings(vm: SlussenModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("guest", Context.MODE_PRIVATE) }
    var url by remember { mutableStateOf(prefs.getString("url", "").orEmpty()) }
    var region by remember { mutableStateOf(prefs.getString("region", "").orEmpty()) }
    val status by vm.catalogStatus.collectAsStateWithLifecycle()
    val valid = secureUrl(url)?.let { it.query == null } == true && region.isNotBlank()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider()
        Text("Community · valfritt", fontWeight = FontWeight.Bold)
        Text("Hämta en regional JSON-fil med offentliga gästkoder från nätägaren. Filen och portalen ska ha samma HTTPS-värd och port. Dina nät skickas aldrig med.")
        Text("WorkManager kan hålla telefonen vaken under hämtningen och återuppta ett avbrutet jobb efter omstart.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(url, { if (it.length <= 2048) url = it }, Modifier.fillMaxWidth(),
            label = { Text("Filens HTTPS-adress") }, singleLine = true)
        OutlinedTextField(region, { if (it.length <= 64) region = it }, Modifier.fillMaxWidth(),
            label = { Text("Region, t.ex. SE") }, singleLine = true)
        Button({
            prefs.edit { putString("url", url); putString("region", region) }
            vm.updateCatalog(url, region)
        }, enabled = valid && status != "Hämtar…") { Text("Uppdatera community-data") }
        if (status.isNotEmpty()) Text(status)
        TextButton(vm::clearCatalog, enabled = status != "Hämtar…") { Text("Radera gästkoder") }
    }
}
