package dev.alizard.zongpill.alerts

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.alizard.zongpill.R
import dev.alizard.zongpill.data.KARACHI_ZONE
import dev.alizard.zongpill.data.StateStore
import dev.alizard.zongpill.data.ZongSnapshot
import dev.alizard.zongpill.sync.ZongWidgetBridge
import dev.alizard.zongpill.ui.DetailDialogActivity
import java.time.Instant

object AlertManager {

    const val CHANNEL_ID = "zong_alerts"
    private const val NOTIF_ID_LOW_DATA = 4101
    private const val NOTIF_ID_EXPIRY_TODAY = 4102

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notif_channel_desc)
        }
        nm.createNotificationChannel(channel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun evaluateAndNotify(
        context: Context,
        snapshot: ZongSnapshot,
        liveRemainingMb: Double?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        ensureChannel(context)
        val store = StateStore.getInstance(context)
        val settings = store.getAlertSettings()
        var history = store.getAlertHistory()

        val cycleSig = snapshot.cycleSignature()
        if (cycleSig.isNotBlank() && cycleSig != history.lastCycleSignature) {
            history = history.copy(
                lowDataAlertSentForCycle = false,
                lastCycleSignature = cycleSig
            )
        }

        val balanceLabel = snapshot.balancePkr?.let { ZongSnapshot.formatBalanceExact(it) } ?: "—"
        val pkgLabel = snapshot.packageName ?: "Active package"

        // 1. Low data alert (< threshold MB)
        if (settings.lowDataAlertEnabled && liveRemainingMb != null) {
            val threshold = settings.lowDataThresholdMb.toDouble()
            if (liveRemainingMb < threshold) {
                if (!history.lowDataAlertSentForCycle && hasNotificationPermission(context)) {
                    val dataStr = ZongSnapshot.formatDataCompact(liveRemainingMb)
                    val (_, expBadge) = snapshot.formatDetailExpiry(nowMs)
                    postNotification(
                        context = context,
                        id = NOTIF_ID_LOW_DATA,
                        title = "Zong data low: $dataStr left",
                        body = "$pkgLabel · $expBadge · Balance $balanceLabel"
                    )
                    history = history.copy(lowDataAlertSentForCycle = true)
                }
            } else if (liveRemainingMb >= threshold + 50.0 && history.lowDataAlertSentForCycle) {
                history = history.copy(lowDataAlertSentForCycle = false)
            }
        }

        // 2. Expiring today alert (exact calendar day in Asia/Karachi)
        if (settings.expiryTodayAlertEnabled && snapshot.isExpiringToday(nowMs)) {
            val todayStr = Instant.ofEpochMilli(nowMs).atZone(KARACHI_ZONE).toLocalDate().toString()
            if (history.lastExpiryAlertDate != todayStr && hasNotificationPermission(context)) {
                val (expFormatted, _) = snapshot.formatDetailExpiry(nowMs)
                val dataStr = liveRemainingMb?.let { ZongSnapshot.formatDataCompact(it) } ?: "—"
                val title = if (snapshot.isExpired(nowMs)) {
                    "Zong package expired today"
                } else {
                    "Zong package expires today"
                }
                postNotification(
                    context = context,
                    id = NOTIF_ID_EXPIRY_TODAY,
                    title = title,
                    body = "$pkgLabel ends $expFormatted · $dataStr left · $balanceLabel"
                )
                history = history.copy(lastExpiryAlertDate = todayStr)
            }
        }

        store.saveAlertHistory(history)
    }

    private fun postNotification(
        context: Context,
        id: Int,
        title: String,
        body: String
    ) {
        val detailIntent = Intent(context, DetailDialogActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val detailPending = PendingIntent.getActivity(
            context,
            id,
            detailIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_zong)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(detailPending)

        val launchZong = context.packageManager.getLaunchIntentForPackage(ZongWidgetBridge.ZONG_PKG)
        if (launchZong != null) {
            launchZong.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val zongPending = PendingIntent.getActivity(
                context,
                id + 100,
                launchZong,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Open My Zong", zongPending)
        }

        try {
            NotificationManagerCompat.from(context).notify(id, builder.build())
        } catch (_: SecurityException) {
        }
    }
}
