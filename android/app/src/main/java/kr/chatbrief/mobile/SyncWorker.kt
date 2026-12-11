package kr.chatbrief.mobile

import android.app.Application
import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BriefApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CaptureCore.initialize(this)
        Connection.init(this)
        WorkManager.getInstance(this).apply {
            enqueueUniquePeriodicWork(
                "expiry",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ExpiryWorker>(6, TimeUnit.HOURS).build(),
            )
            cancelUniqueWork("notion-periodic")
            cancelUniqueWork("notion-now")
        }
        // Retire old jobs and local relay credentials when upgrading in place.
        val old = getSharedPreferences("pickle.private.v1", Context.MODE_PRIVATE)
        if (old.all.isNotEmpty()) {
            val work = WorkManager.getInstance(this)
            work.cancelAllWorkByTag("kr.chatbrief.mobile.PickleUpload")
            work.cancelUniqueWork("pickle-refresh")
            check(old.edit().clear().commit())
        }
        if (DriveLink.active(this)) {
            DriveSync.schedule(this)
            DriveSync.enqueue(this)
        }
    }
}

class ExpiryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            CaptureCore.purge()
            Result.success()
        }
}

internal object SyncState {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("notion.sync", Context.MODE_PRIVATE)

    fun clear(ctx: Context) {
        prefs(ctx).edit().clear().commit()
    }

    fun stamp(ctx: Context, owner: String) = prefs(ctx).getLong("$owner/last", 0)

    fun status(ctx: Context, owner: String) = prefs(ctx).getString("$owner/status", "").orEmpty()


}

class SyncWorker(private val ctx: Context, params: WorkerParameters) :
    CoroutineWorker(ctx, params) {
    // Jobs created by the previous Notion version may still be persisted by WorkManager.
    override suspend fun doWork() = Result.success()

    companion object {
        internal val network =
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun enqueue(context: Context) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(
                    "notion-now",
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).build(),
                )
        }
    }
}
