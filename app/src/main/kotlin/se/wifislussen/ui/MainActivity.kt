package se.wifislussen.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import se.wifislussen.data.Profile
import se.wifislussen.monitor.WifiService
import se.wifislussen.monitor.canMonitor

class MainActivity : ComponentActivity() {
    private val model by viewModels<SlussenModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { MaterialTheme(colorScheme = colors) { Slussen(model) } }
    }
}

private data class Edit(val ssid: String, val previous: Profile? = null)

@Composable
private fun Slussen(vm: SlussenModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("intro", Context.MODE_PRIVATE) }
    var intro by rememberSaveable { mutableStateOf(!prefs.getBoolean("seen", false)) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Edit?>(null) }
    var delete by remember { mutableStateOf<Profile?>(null) }
    var exportWarning by remember { mutableStateOf(false) }
    var permissionWarning by rememberSaveable { mutableStateOf(false) }
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val status by vm.wifi.collectAsStateWithLifecycle()
    val forms by vm.formEnabled.collectAsStateWithLifecycle()
    val code by vm.guestCode.collectAsStateWithLifecycle()
    val importing by vm.pendingImport.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }

    fun finishIntro() {
        prefs.edit { putBoolean("seen", true) }
        intro = false
        settings = false
    }
    fun start() {
        if (context.canMonitor()) {
            context.startForegroundService(Intent(context, WifiService::class.java))
            finishIntro()
        } else permissionWarning = true
    }
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { start() }
    val toggle: () -> Unit = {
        if (status.running) {
            context.stopService(Intent(context, WifiService::class.java))
        } else {
            permission.launch(arrayOf(
                Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS,
            ))
        }
    }
    val export = rememberLauncherForActivityResult(CreateDocument("application/json")) { it?.let(vm::export) }
    val open = rememberLauncherForActivityResult(OpenDocument()) { it?.let(vm::preview) }
    val accessibility = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    LaunchedEffect(vm) { vm.events.collect { snack.showSnackbar(it) } }
    BackHandler(enabled = edit != null || settings) {
        if (edit != null) edit = null else settings = false
    }
    Scaffold(snackbarHost = { SnackbarHost(snack) }) { insets ->
        val modifier = Modifier.fillMaxSize().padding(insets).imePadding()
        val editor = edit
        when {
            intro || settings -> Permissions(modifier, intro, status.running, forms,
                toggle, accessibility, ::finishIntro) { GuestSettings(vm) }
            editor != null -> ProfileEditor(modifier, editor.ssid, editor.previous,
                forms, accessibility, { edit = null }, vm::save)
            else -> Home(
                modifier, status, profiles, toggle, { settings = true },
                { edit = Edit(status.ssid.orEmpty()) }, { edit = Edit(it.ssid, it) },
                vm::select, { delete = it }, { exportWarning = true },
                { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            ) {
                val name = status.ssid
                val proposal = status.suggestion
                if (proposal != null && name != null) key(name, proposal) {
                    Approval(name, proposal, code?.takeIf { it.ssid == name }, forms,
                        accessibility, { vm.decline(name) }, vm::save)
                }
            }
        }
    }
    if (permissionWarning) {
        AlertDialog(onDismissRequest = { permissionWarning = false },
            title = { Text("Bevakning pausad") },
            text = { Text("Slå på plats i Android och tillåt exakt plats och enheter i närheten. Starta sedan bevakningen igen.") },
            confirmButton = {
                TextButton(onClick = {
                    permissionWarning = false
                    val location = context.getSystemService(android.location.LocationManager::class.java)
                    val intent = if (!location.isLocationEnabled) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                    context.startActivity(intent)
                }) { Text("Öppna inställningar") }
            }, dismissButton = { TextButton({ permissionWarning = false }) { Text("Stäng") } })
    }
    delete?.let { account ->
        Confirm("Radera ${account.ssid}?", "Kontot ${account.username} tas bort från den här telefonen.",
            "Radera", { delete = null }) { vm.remove(account) }
    }
    if (exportWarning) {
        Confirm("Exportera profiler?", "JSON-filen innehåller lösenord i klartext. Välj en säker lokal plats.",
            "Välj plats", { exportWarning = false }) { export.launch("WiFiSlussen.json") }
    }
    importing?.let { items ->
        Confirm("Godkänn ${items.size} profiler?",
            "Automatisk inloggning aktiveras för nya nät. Kontrollera varje adress innan du fortsätter.\n\n" +
                items.joinToString("\n\n") { "${it.ssid} · ${it.username}\n${it.portalUrl}" },
            "Importera", { vm.pendingImport.value = null }, closeOnConfirm = false, accept = vm::acceptImport)
    }
}

@Composable
private fun Confirm(
    title: String, body: String, yes: String, close: () -> Unit,
    closeOnConfirm: Boolean = true, accept: () -> Unit,
) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { Text(body, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ accept(); if (closeOnConfirm) close() }) { Text(yes) } },
        dismissButton = { TextButton(close) { Text("Avbryt") } })
}
