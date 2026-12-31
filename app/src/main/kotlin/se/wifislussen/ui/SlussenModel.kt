package se.wifislussen.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import se.wifislussen.community.CommunityWorker
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import se.wifislussen.SlussenApp
import se.wifislussen.data.*

class SlussenModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SlussenApp
    private val repo = app.repository
    private val messages = Channel<String>(Channel.BUFFERED)
    val events = messages.receiveAsFlow()
    val wifi = app.status.asStateFlow()
    val formEnabled = app.forms.connected.asStateFlow()
    val profiles = repo.profiles.catch {
        messages.send("Databasen kunde inte öppnas. Dina profiler har inte ändrats.")
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pendingImport = MutableStateFlow<List<Profile>?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val guestCode = wifi.map { if (it.suggestion != null) it.ssid else null }
        .distinctUntilChanged().flatMapLatest { name ->
            if (name == null) flowOf(null) else app.guests.suggestion(name)
        }.catch { emit(null) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val catalogStatus = WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(CommunityWorker.JOB)
        .map { jobs ->
            val job = jobs.firstOrNull { !it.state.isFinished } ?: jobs.firstOrNull()
            when (job?.state) {
                null -> ""
                WorkInfo.State.SUCCEEDED -> "Hämtade ${job.outputData.getInt("count", 0)} gästkoder"
                WorkInfo.State.FAILED -> "Hämtningen misslyckades. Kontrollera fil och region."
                WorkInfo.State.CANCELLED -> "Avbruten"
                else -> "Hämtar…"
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), "")

    fun updateCatalog(url: String, region: String) {
        CommunityWorker.enqueue(app, url, region)
    }

    fun clearCatalog() = perform("Kunde inte radera gästkoderna") {
        app.guests.replace(emptyList())
        messages.send("Gästkoderna har raderats. Sparade profiler finns kvar.")
    }

    private fun perform(error: String, work: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { work() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messages.send(error)
            }
        }
    }

    fun save(item: Profile, old: Profile?, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.save(item, old) }
                onResult(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onResult(false)
            }
        }
    }

    fun remove(profile: Profile) = perform("Kunde inte radera kontot") { repo.delete(profile) }
    fun select(profile: Profile) = perform("Kunde inte välja kontot") { repo.select(profile) }
    fun decline(ssid: String) = perform("Kunde inte spara ditt val") { repo.ignore(ssid) }

    fun export(uri: Uri) = perform("Exporten misslyckades") {
        val bytes = ProfileJson.encode(repo.profiles.first())
        checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        messages.send("Profilerna har exporterats")
    }

    fun preview(uri: Uri) = perform("Ogiltig, tom eller för stor profilfil") {
        val bytes = checkNotNull(app.contentResolver.openInputStream(uri)).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(output.size() + n <= ProfileJson.MAX_BYTES)
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        }
        pendingImport.value = ProfileJson.decode(bytes)
    }

    fun acceptImport() = perform("Importen avbröts. Kontrollera om kontot redan finns.") {
        val items = pendingImport.getAndUpdate { null } ?: return@perform
        repo.importNew(items)
        messages.send("Importerade ${items.size} profiler")
    }
}
