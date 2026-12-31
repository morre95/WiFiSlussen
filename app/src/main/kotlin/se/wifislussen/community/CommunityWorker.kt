package se.wifislussen.community

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import se.wifislussen.SlussenApp
import se.wifislussen.data.secureUrl

class CommunityWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val url = requireNotNull(inputData.getString("url")?.let(::secureUrl))
            require(url.query == null)
            val region = requireNotNull(inputData.getString("region"))
            val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false).retryOnConnectionFailure(false).build()
            val request = Request.Builder().url(url).build()
            val rows = client.newCall(request).execute().use { response ->
                require(response.isSuccessful && !response.body.source().request(2_000_001L))
                parseCatalog(response.body.bytes(), url.toString(), region)
            }
            ensureActive()
            (applicationContext as SlussenApp).guests.replace(rows)
            Result.success(workDataOf("count" to rows.size))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        }
    }

    companion object {
        const val JOB = "guest-catalog"

        fun enqueue(context: Context, url: String, region: String) {
            val work = OneTimeWorkRequestBuilder<CommunityWorker>()
                .setInputData(workDataOf("url" to url, "region" to region)).build()
            WorkManager.getInstance(context).enqueueUniqueWork(JOB, ExistingWorkPolicy.KEEP, work)
        }
    }
}
