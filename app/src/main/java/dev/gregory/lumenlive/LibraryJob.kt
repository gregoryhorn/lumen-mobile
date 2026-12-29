package dev.gregory.lumenlive

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import dev.gregory.lumenlive.account.AccountStore
import dev.gregory.lumenlive.metadata.IdleTitles
import dev.gregory.lumenlive.metadata.PAGE_LIFETIME
import dev.gregory.lumenlive.metadata.retryIdle
import dev.gregory.lumenlive.metadata.TitleMetadataCache
import dev.gregory.lumenlive.xtream.XtreamClient
import dev.gregory.lumenlive.xtream.XtreamFailure
import kotlinx.coroutines.*

/** Android owns the overnight window. Never wake the screen or pass credentials in a job. */
class LibraryJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (inApp) return false
        running = this
        work = scope.launch {
            var completed = false
            val retry = try {
                withContext(Dispatchers.IO) {
                    val account = AccountStore(applicationContext).load(BuildConfig.DEBUG) ?: return@withContext false
                    IdleTitles(TitleMetadataCache(applicationContext), XtreamClient().apply {
                        languages = dev.gregory.lumenlive.xtream.BrowseLanguages.load(applicationContext)
                    }, account).resume()
                    completed = true
                    false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: XtreamFailure) {
                failure.retryIdle || failure.status == 429
            } catch (_: Exception) { true }
            if (running === this@LibraryJob) running = null
            // A different ID avoids replacing the running job. Android still owns retries.
            if (completed && !inApp) {
                schedule(this@LibraryJob, if (params.jobId == ID) NEXT_ID else ID, PAGE_LIFETIME)
            }
            jobFinished(params, retry && !inApp)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        if (running === this) running = null
        return !inApp
    }

    override fun onDestroy() {
        if (running === this) running = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ID = 3108
        private const val NEXT_ID = 3109
        private var inApp = false
        private var running: LibraryJob? = null
        fun foreground(context: Context) {
            inApp = true
            running?.work?.cancel()
            context.getSystemService(JobScheduler::class.java).apply {
                cancel(ID)
                cancel(NEXT_ID)
            }
        }
        fun background(context: Context) {
            inApp = false
            schedule(context, ID, 30_000L)
        }

        private fun schedule(context: Context, id: Int, latency: Long) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(id, ComponentName(context, LibraryJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setRequiresStorageNotLow(true)
                    .setMinimumLatency(latency)
                    .setBackoffCriteria(60000L, JobInfo.BACKOFF_POLICY_LINEAR)
                    .build()
            )
        }
    }
}
