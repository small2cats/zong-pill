package dev.alizard.zongpill.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.SystemClock
import android.util.Log
import dev.alizard.zongpill.alerts.AlertManager
import dev.alizard.zongpill.data.RootShell
import dev.alizard.zongpill.data.StateStore
import dev.alizard.zongpill.data.ZongSnapshot
import dev.alizard.zongpill.qs.ZongTileService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object ZongSyncRepository {

    private const val TAG = "ZongSyncRepo"
    private val syncLock = Mutex()

    fun readCurrentMobileBytes(): Long {
        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            return -1L
        }
        return (rx + tx).coerceAtLeast(0L)
    }

    fun isNetworkConnected(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun refresh(
        context: Context,
        allowNetwork: Boolean = true,
        force: Boolean = false
    ): ZongSnapshot = syncLock.withLock {
        val appCtx = context.applicationContext
        val store = StateStore.getInstance(appCtx)
        val prev = store.getSnapshot()
        val nowMs = System.currentTimeMillis()

        // 1. Always inspect My Zong local SQLite cache (instant & gives package expiry/total MB)
        val dbRead = withContext(Dispatchers.IO) { RootShell.readMyZongDbUsage() }
        val parsedDb = dbRead?.let { MyZongDbParser.parse(it.usageJson) }
        val dbMtimeSec = dbRead?.mtimeSec ?: prev.lastDbMtimeSec
        val dbIsNewer = dbRead != null && (dbRead.mtimeSec > prev.lastDbMtimeSec || !prev.hasData)

        var merged = prev.copy(
            totalPackageMb = parsedDb?.totalPackageMb ?: prev.totalPackageMb,
            balanceExpiryText = parsedDb?.balanceExpiryText ?: prev.balanceExpiryText,
            packageName = parsedDb?.packageName ?: prev.packageName,
            expiresAtEpochMs = parsedDb?.expiresAtEpochMs ?: prev.expiresAtEpochMs,
            expiresOnRaw = parsedDb?.expiresOnRaw ?: prev.expiresOnRaw,
            activeBuckets = if (parsedDb != null) parsedDb.activeBuckets else prev.activeBuckets,
            lastDbMtimeSec = dbMtimeSec
        )

        if (dbIsNewer && parsedDb != null) {
            val bytesNow = readCurrentMobileBytes()
            val elapsedNow = SystemClock.elapsedRealtime()
            val dbEpochMs = (dbMtimeSec * 1000L).takeIf { it > 0L } ?: nowMs
            merged = merged.copy(
                serverRemainingMb = parsedDb.remainingInternetMb ?: merged.serverRemainingMb,
                balancePkr = parsedDb.balancePkr ?: merged.balancePkr,
                remainingMins = parsedDb.remainingMins ?: merged.remainingMins,
                remainingSms = parsedDb.remainingSms ?: merged.remainingSms,
                lastSyncEpochMs = maxOf(prev.lastSyncEpochMs, dbEpochMs),
                lastSyncSource = "My Zong cache",
                baselineMobileBytes = bytesNow,
                baselineBootElapsedMs = elapsedNow,
                lastError = null
            )
            Log.i(
                TAG,
                "Updated from newer myzong_db mtime=$dbMtimeSec rem=${merged.serverRemainingMb} bal=${merged.balancePkr}"
            )
        }

        // 2. If online, trigger silent headless widget refresh so balance & MB stay live
        val withinCooldown = !force && prev.hasData && (nowMs - prev.lastSyncEpochMs < 15_000L)
        if (allowNetwork && !withinCooldown && isNetworkConnected(appCtx)) {
            val widgetRes = ZongWidgetBridge.fetchLiveFromWidget(appCtx)
            if (widgetRes != null) {
                val bytesNow = readCurrentMobileBytes()
                val elapsedNow = SystemClock.elapsedRealtime()
                merged = merged.copy(
                    serverRemainingMb = widgetRes.remainingDataMb ?: merged.serverRemainingMb,
                    balancePkr = widgetRes.balancePkr ?: merged.balancePkr,
                    remainingMins = widgetRes.mins ?: merged.remainingMins,
                    remainingSms = widgetRes.sms ?: merged.remainingSms,
                    lastSyncEpochMs = widgetRes.fetchedAtMs,
                    lastSyncSource = "Zong live",
                    baselineMobileBytes = bytesNow,
                    baselineBootElapsedMs = elapsedNow,
                    lastError = null
                )
                Log.i(
                    TAG,
                    "Live widget sync ok: rem=${merged.serverRemainingMb}MB bal=${merged.balancePkr}"
                )
            } else if (!merged.hasData) {
                val hint = if (!ZongWidgetBridge.isBound(appCtx)) {
                    "Widget bridge not bound yet"
                } else {
                    "Live widget refresh timed out"
                }
                merged = merged.copy(lastError = hint)
            }
        } else if (!merged.hasData && dbRead == null) {
            merged = merged.copy(lastError = "No cached data yet — grant root or open My Zong once")
        }

        store.saveSnapshot(merged)

        val liveMb = merged.computeLiveRemainingMb(
            readCurrentMobileBytes(),
            SystemClock.elapsedRealtime()
        )
        AlertManager.evaluateAndNotify(appCtx, merged, liveMb, System.currentTimeMillis())
        ZongTileService.requestTileUpdate(appCtx)
        merged
    }

    /**
     * Lightweight local-only check when QS opens: checks if My Zong DB updated recently
     * without hitting the network.
     */
    suspend fun refreshFromLocalDbOnly(context: Context): ZongSnapshot {
        return refresh(context, allowNetwork = false)
    }
}
