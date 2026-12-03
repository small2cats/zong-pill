package dev.alizard.zongpill.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.alizard.zongpill.alerts.AlertManager
import dev.alizard.zongpill.data.KARACHI_ZONE
import dev.alizard.zongpill.data.StateStore
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val allowNet = ZongSyncRepository.isNetworkConnected(applicationContext)
            ZongSyncRepository.refresh(applicationContext, allowNetwork = allowNet)
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "SyncWorker failed: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "ZongSyncWorker"
        private const val PERIODIC_WORK_NAME = "zong_pill_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "zong_pill_immediate_sync"
        private const val MORNING_ALARM_REQ_CODE = 5102

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
            scheduleMorningExpiryCheck(context.applicationContext)
        }

        fun enqueueImmediate(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }

        fun scheduleMorningExpiryCheck(context: Context) {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(AlarmManager::class.java) ?: return
            val now = ZonedDateTime.now(KARACHI_ZONE)
            var nextRun = now.withHour(8).withMinute(30).withSecond(0).withNano(0)
            if (!nextRun.isAfter(now.plusMinutes(1))) {
                nextRun = nextRun.plusDays(1)
            }
            val intent = Intent(appCtx, SyncReceiver::class.java).apply {
                action = SyncReceiver.ACTION_MORNING_EXPIRY_CHECK
            }
            val pending = PendingIntent.getBroadcast(
                appCtx,
                MORNING_ALARM_REQ_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                nextRun.toInstant().toEpochMilli(),
                pending
            )
        }

        fun evaluateOfflineExpiryCheck(context: Context) {
            val appCtx = context.applicationContext
            val store = StateStore.getInstance(appCtx)
            val snapshot = store.getSnapshot()
            val liveMb = snapshot.computeLiveRemainingMb(
                ZongSyncRepository.readCurrentMobileBytes(),
                android.os.SystemClock.elapsedRealtime()
            )
            AlertManager.evaluateAndNotify(appCtx, snapshot, liveMb)
        }
    }
}
