package com.nova.iptv.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nova.iptv.NovaApp
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Periodic background refresh (every 12 h, network required, battery not low): catalogue of every
 * profile, then its XMLTV guide. Errors are stored on the profile and shown in Settings.
 */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as NovaApp).container
        val profiles = container.db.profileDao().all()
        if (profiles.isEmpty()) return Result.success()
        // An overdue refresh starts with the app itself (a TV in standby runs nothing): let the UI open first.
        delay(3_000)
        if (RefreshGate.isPlaying) return Result.retry()
        profiles.forEach { profile ->
            val syncedAt = profile.lastSyncAt
            if (syncedAt != null && System.currentTimeMillis() - syncedAt < MIN_AGE_MS) return@forEach
            container.sync.syncAndWait(profile.id)
            // A successful sync starts the guide refresh; wait for it too.
            container.epg.join(profile.id)
        }
        return Result.success()
    }

    companion object {
        /** No new request to the provider when the catalogue was refreshed recently (e.g. by hand). */
        private const val MIN_AGE_MS = 6 * 3_600_000L
        private const val NAME = "nova-periodic-refresh"

        fun schedule(context: Context, enabled: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!enabled) {
                work.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<RefreshWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
