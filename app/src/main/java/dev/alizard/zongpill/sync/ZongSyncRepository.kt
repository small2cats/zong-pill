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
import kotlinx.coroutines.withTimeoutOrNull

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
        val prevLiveMb = prev.computeLiveRemainingMb(
            readCurrentMobileBytes(),
            SystemClock.elapsedRealtime()
        )

        // 1. Always inspect My Zong local SQLite cache (instant & gives package expiry/total MB).
        //    The DB mtime (incl. WAL) bumps on ANY SQLite write, so mtime alone must never
        //    re-anchor the countdown: only a genuine change of the usage payload may ingest.
        val dbRead = withContext(Dispatchers.IO) { RootShell.readMyZongDbUsage() }
        val parsedDb = dbRead?.let { MyZongDbParser.parse(it.usageJson) }
        val dbMtimeSec = dbRead?.mtimeSec ?: prev.lastDbMtimeSec
        val newDbHash = dbRead?.let { ZongSnapshot.dbContentHash(it.usageJson) }
        val dbContentChanged = parsedDb != null && newDbHash != prev.lastDbContentHash

        var merged = prev.copy(
            lastDbMtimeSec = dbMtimeSec,
            lastDbContentHash = newDbHash ?: prev.lastDbContentHash
        )

        if (dbContentChanged && parsedDb != null) {
            val cycleChanged =
                (parsedDb.packageName ?: prev.packageName) != prev.packageName ||
                    (parsedDb.expiresOnRaw ?: prev.expiresOnRaw) != prev.expiresOnRaw ||
                    (parsedDb.totalPackageMb ?: prev.totalPackageMb) != prev.totalPackageMb
            val newRemaining = parsedDb.remainingInternetMb
            val accepted = newRemaining == null || ZongSnapshot.acceptServerRemainingMb(
                prevLiveMb = prevLiveMb,
                newMb = newRemaining,
                cycleChanged = cycleChanged,
                trustedFreshSource = false
            )
            if (accepted) {
                // Re-anchor the TrafficStats baseline only when a new server-remaining
                // value is ingested; metadata/balance-only updates must not reset it.
                val reanchor = newRemaining != null
                merged = merged.copy(
                    totalPackageMb = parsedDb.totalPackageMb ?: merged.totalPackageMb,
                    balanceExpiryText = parsedDb.balanceExpiryText ?: merged.balanceExpiryText,
                    packageName = parsedDb.packageName ?: merged.packageName,
                    expiresAtEpochMs = parsedDb.expiresAtEpochMs ?: merged.expiresAtEpochMs,
                    expiresOnRaw = parsedDb.expiresOnRaw ?: merged.expiresOnRaw,
                    activeBuckets = parsedDb.activeBuckets,
                    serverRemainingMb = newRemaining ?: merged.serverRemainingMb,
                    balancePkr = parsedDb.balancePkr ?: merged.balancePkr,
                    remainingMins = parsedDb.remainingMins ?: merged.remainingMins,
                    remainingSms = parsedDb.remainingSms ?: merged.remainingSms,
                    lastSyncEpochMs = if (reanchor) nowMs else merged.lastSyncEpochMs,
                    lastSyncSource = if (reanchor) "My Zong cache" else merged.lastSyncSource,
                    baselineMobileBytes = if (reanchor) {
                        readCurrentMobileBytes()
                    } else {
                        merged.baselineMobileBytes
                    },
                    baselineBootElapsedMs = if (reanchor) {
                        SystemClock.elapsedRealtime()
                    } else {
                        merged.baselineBootElapsedMs
                    },
                    lastError = if (reanchor) null else merged.lastError
                )
                Log.i(
                    TAG,
                    "Updated from changed myzong_db content (mtime=$dbMtimeSec) " +
                        "rem=${merged.serverRemainingMb} bal=${merged.balancePkr}"
                )
            } else {
                Log.w(
                    TAG,
                    "Rejected implausible DB remaining jump-up: prevLive=$prevLiveMb " +
                        "new=$newRemaining sameCycle=${!cycleChanged}; keeping countdown"
                )
            }
        }

        // 2. If online, trigger silent headless widget refresh so balance & MB stay live.
        //    The bridge only returns results whose widget timestamp actually advanced, so
        //    a stale repaint can no longer masquerade as a live sync.
        val withinCooldown = !force && prev.hasData && (nowMs - prev.lastSyncEpochMs < 15_000L)
        if (allowNetwork && !withinCooldown && isNetworkConnected(appCtx)) {
            // Capture the baseline BEFORE triggering: the server snapshot is taken after
            // this moment, so traffic during the fetch must count against it.
            val preTriggerBytes = readCurrentMobileBytes()
            val preTriggerElapsed = SystemClock.elapsedRealtime()
            // Hard backstop: a wedged bridge must never hold syncLock indefinitely.
            val widgetRes = withTimeoutOrNull(25_000L) {
                ZongWidgetBridge.fetchLiveFromWidget(appCtx)
            }
            if (widgetRes != null) {
                Log.i(
                    TAG,
                    "Live widget frame: upd='${widgetRes.lastUpdatedText}' " +
                        "rem=${widgetRes.remainingDataMb} bal=${widgetRes.balancePkr} " +
                        "mins=${widgetRes.mins} sms=${widgetRes.sms}"
                )
                val reanchor = widgetRes.remainingDataMb != null
                merged = merged.copy(
                    serverRemainingMb = widgetRes.remainingDataMb ?: merged.serverRemainingMb,
                    balancePkr = widgetRes.balancePkr ?: merged.balancePkr,
                    remainingMins = widgetRes.mins ?: merged.remainingMins,
                    remainingSms = widgetRes.sms ?: merged.remainingSms,
                    lastSyncEpochMs = if (reanchor) widgetRes.fetchedAtMs else merged.lastSyncEpochMs,
                    lastSyncSource = if (reanchor) "Zong live" else merged.lastSyncSource,
                    baselineMobileBytes = if (reanchor) preTriggerBytes else merged.baselineMobileBytes,
                    baselineBootElapsedMs = if (reanchor) {
                        preTriggerElapsed
                    } else {
                        merged.baselineBootElapsedMs
                    },
                    lastError = if (reanchor) null else merged.lastError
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
