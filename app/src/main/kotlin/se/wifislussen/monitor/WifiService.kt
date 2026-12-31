package se.wifislussen.monitor

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.*
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import se.wifislussen.R
import se.wifislussen.SlussenApp
import se.wifislussen.WifiStatus
import se.wifislussen.data.Profile
import se.wifislussen.portal.*
import se.wifislussen.ui.MainActivity

private data class WifiLink(val network: Network, val ssid: String?, val state: LinkState)
private data class Decision(val link: WifiLink?, val profile: Profile?, val ignored: Boolean) {
    fun sessionKey() = if (link == null || profile == null) this
        else copy(link = link.copy(state = link.state.sessionKey()))
}

fun Context.canMonitor() = listOf(
    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES,
).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } &&
    getSystemService(android.location.LocationManager::class.java).isLocationEnabled

class WifiService : Service() {
    private val app get() = application as SlussenApp
    private val manager by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notices by lazy { getSystemService(NotificationManager::class.java) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val link = MutableStateFlow<WifiLink?>(null)
    private var registered = false
    private var submitted: Pair<Network, Profile>? = null

    private val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val ssid = (caps.transportInfo as? WifiInfo)?.ssid
                ?.takeUnless { it == WifiManager.UNKNOWN_SSID }
                ?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }
            val old = link.value?.takeIf { it.network == network && it.ssid == ssid }
            val state = transition(
                old?.state ?: LinkState.WAITING,
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            )
            link.value = WifiLink(network, ssid, state)
        }

        override fun onLost(network: Network) {
            if (link.value?.network == network) link.value = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (registered) return START_STICKY
        if (!canMonitor()) {
            stopSelf()
            return START_NOT_STICKY
        }
        notices.createNotificationChannels(listOf(
            NotificationChannel("monitor", "Wi-Fi-bevakning", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel("approval", "Nya nät", NotificationManager.IMPORTANCE_DEFAULT),
        ))
        try {
            startForeground(1, notice("monitor", "Bevakar Wi-Fi", "Öppna för att hantera nät eller pausa"))
            val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            manager.registerBestMatchingNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
            registered = true
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        app.status.value = WifiStatus(true, message = "Väntar på Wi-Fi")
        scope.launch {
            try {
                combine(link, app.repository.profiles, app.repository.ignored) { wifi, rows, ignored ->
                    val account = rows.firstOrNull { it.ssid == wifi?.ssid }
                    Decision(wifi, account, account == null && wifi?.ssid in ignored)
                }.distinctUntilChangedBy { it.sessionKey() }.collectLatest { decision ->
                    try {
                        handle(decision)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        update("Kunde inte läsa portalen. Kontrollera profilen.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                update("Databasen kunde inte öppnas")
                stopSelf()
            }
        }
        return START_STICKY
    }

    private suspend fun handle(decision: Decision) {
        notices.cancel(2)
        val (wifi, profile, ignored) = decision
        val last = submitted
        submitted = null
        if (wifi == null) return update("Väntar på Wi-Fi")
        val ssid = wifi.ssid ?: return update("Nätets namn är dolt. Kontrollera platsbehörigheten.")
        if (wifi.state == LinkState.ONLINE) {
            update("Internet är tillgängligt", online = true)
            if (last != null && last.first == wifi.network && last.second == profile) {
                app.repository.loggedIn(last.second)
            }
            return
        }
        if (wifi.state == LinkState.WAITING) return update("Väntar på Androids nätkontroll")
        if (profile == null) {
            if (ignored) return update("Nätet har avböjts")
            if (wifi.state != LinkState.PORTAL) return update("Internet saknas")
            update("Läser inloggningssidan…")
            val suggestion = try {
                PortalClient(wifiClient(wifi.network)).discover()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Suggestion()
            }
            update("Nätet kräver inloggning", suggestion)
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                notices.notify(2, notice("approval", "Godkänn nätet?", "Granska $ssid i WiFiSlussen"))
            }
            return
        }
        val transport = wifiClient(wifi.network)
        val result = loginSession(
            states = link.map { current ->
                current?.takeIf { it.network == wifi.network && it.ssid == ssid }?.state ?: LinkState.WAITING
            },
            probe = { PortalClient(transport).matchesPortal(profile.portalUrl) },
            waiting = { update("Internet saknas. Väntar på en bekräftad portal.") },
            attempt = { number ->
                update("Loggar in · försök $number av $MAX_ATTEMPTS")
                PortalClient(transport).login(profile) { form ->
                    update("Väntar på formulärhjälpen")
                    app.forms.connected.value && app.forms.confirm(profile, form)
                }
            },
            sent = {
                submitted = wifi.network to profile
                update("Kontrollerar anslutningen…")
                manager.reportNetworkConnectivity(wifi.network, true)
            },
        )
        // A validation callback can reach the live state before collectLatest cancels us.
        if (link.value?.state == LinkState.ONLINE) return
        if (result != Outcome.ACCEPTED && result != Outcome.SENT) submitted = null
        update(when (result) {
            Outcome.SENT -> "Ingen bekräftelse efter fem försök. Väntar på internet."
            Outcome.ACCEPTED -> "Portalen godkände inloggningen. Väntar på internet."
            Outcome.INVALID_CREDENTIALS -> "Kontrollera användarnamn och lösenord."
            Outcome.ACCOUNT_BLOCKED -> "Kontot är spärrat eller har gått ut. Kontakta nätägaren."
            Outcome.LIMIT_REACHED -> "Kontots kvot eller enhetsgräns har nåtts."
            Outcome.RATE_LIMITED -> "För många försök. Vänta innan du försöker igen."
            Outcome.REJECTED -> "Inloggningen nekades. Kontrollera kontot."
            Outcome.CANCELLED -> "Formuläret avbröts. Kontrollera tillgänglighetstjänsten."
            Outcome.UNSUPPORTED -> "Kontrollera HTTPS-adressen eller logga in manuellt."
            Outcome.RETRY -> "Ingen internetanslutning efter fem försök"
        })
    }

    private fun update(message: String, suggestion: Suggestion? = null, online: Boolean = false) {
        app.status.value = WifiStatus(true, link.value?.ssid, message, suggestion, online)
    }

    private fun notice(channel: String, title: String, detail: String): Notification {
        val intent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_wifi)
            .setContentTitle(title).setContentText(detail).setContentIntent(intent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(channel == "monitor").setAutoCancel(channel == "approval").build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (registered) manager.unregisterNetworkCallback(callback)
        notices.cancel(2)
        app.status.value = WifiStatus()
        super.onDestroy()
    }
}
