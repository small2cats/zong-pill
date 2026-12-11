package dev.alizard.zongpill.sync

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import dev.alizard.zongpill.data.RootShell
import dev.alizard.zongpill.data.StateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A widget frame is a genuine live refresh only when the widget's own "last updated"
 * timestamp text differs from the timestamp cached before the refresh trigger.
 * (The timestamp has minute resolution; a refresh landing in the same minute as the
 * previous one simply counts as not-new, which is safe: no re-anchor happens.)
 */
internal fun isFreshWidgetUpdate(cachedUpdatedText: String?, newUpdatedText: String): Boolean {
    val newText = newUpdatedText.trim()
    if (newText.isEmpty()) return false
    return newText != cachedUpdatedText?.trim()
}

object ZongWidgetBridge {

    private const val TAG = "ZongWidgetBridge"
    private const val HOST_ID = 0x5A4F4E47 // "ZONG"
    const val ZONG_PKG = "com.zong.customercare"
    const val ZONG_WIDGET_CLS = "com.zong.customercare.widget.MyZongWidget"

    // Fallback resource IDs observed in com.zong.customercare v5.20.20.123
    private const val FALLBACK_TV_BALANCE = 0x7f0a0a93
    private const val FALLBACK_TV_DATA = 0x7f0a0ad3
    private const val FALLBACK_TV_MINS = 0x7f0a0b64
    private const val FALLBACK_TV_SMS = 0x7f0a0be9
    private const val FALLBACK_TV_LAST_UPDATED = 0x7f0a0b4f
    private const val FALLBACK_PROGRESS_BAR = 0x7f0a0854
    private const val FALLBACK_IV_REFRESH = 0x7f0a059a

    private val TIME_PATTERN = Regex("""\d{1,2}:\d{2}""")
    private val NUMBER_PATTERN = Regex("""[-+]?\d+(?:[.,]\d+)?""")
    private val syncMutex = Mutex()

    data class WidgetResult(
        val balancePkr: Double?,
        val remainingDataMb: Double?,
        val mins: Int?,
        val sms: Int?,
        val lastUpdatedText: String,
        val fetchedAtMs: Long
    )

    private data class ZongViewIds(
        val tvBalance: Int,
        val tvData: Int,
        val tvMins: Int,
        val tvSms: Int,
        val tvLastUpdated: Int,
        val progressBar: Int,
        val ivRefresh: Int
    )

    fun providerComponent(): ComponentName = ComponentName(ZONG_PKG, ZONG_WIDGET_CLS)

    fun isBound(context: Context): Boolean {
        val appCtx = context.applicationContext
        val store = StateStore.getInstance(appCtx)
        val id = store.getAppWidgetId()
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return false
        val info = AppWidgetManager.getInstance(appCtx).getAppWidgetInfo(id)
        return info?.provider == providerComponent()
    }

    fun ensureBoundWidgetId(context: Context, forceRebind: Boolean = false): Int {
        val appCtx = context.applicationContext
        val store = StateStore.getInstance(appCtx)
        val mgr = AppWidgetManager.getInstance(appCtx)
        val target = providerComponent()
        val host = AppWidgetHost(appCtx, HOST_ID)

        val existingId = store.getAppWidgetId()
        if (existingId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            if (forceRebind) {
                try {
                    host.deleteAppWidgetId(existingId)
                } catch (_: Exception) {
                }
                store.saveAppWidgetId(AppWidgetManager.INVALID_APPWIDGET_ID)
            } else {
                val info = mgr.getAppWidgetInfo(existingId)
                if (info?.provider == target) {
                    return existingId
                }
            }
        }

        val newId = host.allocateAppWidgetId()
        val allowed = try {
            mgr.bindAppWidgetIdIfAllowed(newId, target)
        } catch (e: Exception) {
            Log.w(TAG, "bindAppWidgetIdIfAllowed failed: ${e.message}")
            false
        }
        return if (allowed) {
            store.saveAppWidgetId(newId)
            Log.i(TAG, "Bound headless MyZongWidget id=$newId (forceRebind=$forceRebind)")
            newId
        } else {
            try {
                host.deleteAppWidgetId(newId)
            } catch (_: Exception) {
            }
            AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    fun createBindRequestIntent(context: Context): Intent? {
        val appCtx = context.applicationContext
        val host = AppWidgetHost(appCtx, HOST_ID)
        val newId = host.allocateAppWidgetId()
        StateStore.getInstance(appCtx).saveAppWidgetId(newId)
        return Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, newId)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, providerComponent())
        }
    }

    suspend fun fetchLiveFromWidget(
        context: Context,
        timeoutMs: Long = 16_000L
    ): WidgetResult? = syncMutex.withLock {
        val appCtx = context.applicationContext
        var widgetId = ensureBoundWidgetId(appCtx, forceRebind = false)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            Log.w(TAG, "MyZongWidget is not bound (grant appwidget bind first)")
            return@withLock null
        }
        val ids = resolveZongViewIds(appCtx)

        var triggerSentAtMs = Long.MAX_VALUE
        var cachedUpdatedText: String? = null
        var sawLoadingAfterTrigger = false
        var stalePostTriggerResult: WidgetResult? = null
        val liveDeferred = CompletableDeferred<WidgetResult>()
        var host: SilentWidgetHost? = null
        var hostView: SilentWidgetHostView? = null

        suspend fun attachHost(id: Int): Boolean {
            val info = AppWidgetManager.getInstance(appCtx).getAppWidgetInfo(id) ?: return false
            withContext(Dispatchers.Main) {
                try {
                    host?.stopListening()
                } catch (_: Exception) {
                }
                host = SilentWidgetHost(
                    context = appCtx,
                    hostId = HOST_ID,
                    ids = ids,
                    onLoading = {
                        if (System.currentTimeMillis() >= triggerSentAtMs) {
                            sawLoadingAfterTrigger = true
                        }
                    },
                    onResult = { result ->
                        val now = System.currentTimeMillis()
                        if (now < triggerSentAtMs) {
                            cachedUpdatedText = result.lastUpdatedText
                        } else if (!liveDeferred.isCompleted) {
                            // Fresh ONLY if the widget's own "last updated" clock moved.
                            // A loading spinner followed by a repaint of the same timestamp
                            // means My Zong failed to fetch new data; accepting it as live
                            // would re-anchor the countdown to a stale (too high) value.
                            if (isFreshWidgetUpdate(cachedUpdatedText, result.lastUpdatedText)) {
                                liveDeferred.complete(result)
                            } else {
                                stalePostTriggerResult = result
                            }
                        }
                    }
                )
                hostView = host!!.createView(appCtx, id, info) as? SilentWidgetHostView
                host!!.startListening()
            }
            return true
        }

        try {
            if (!attachHost(widgetId)) {
                Log.w(TAG, "Missing AppWidgetProviderInfo for id=$widgetId")
                return@withLock null
            }

            delay(150L)
            triggerSentAtMs = System.currentTimeMillis()

            val broadcastSent = withContext(Dispatchers.IO) {
                RootShell.triggerMyZongWidgetBroadcast()
            }

            if (!broadcastSent) {
                var clickable = withContext(Dispatchers.Main) {
                    val rv = hostView?.findViewById<View>(ids.ivRefresh)
                    rv != null && rv.hasOnClickListeners()
                }

                // MyZongWidget omits setOnClickPendingIntent on async data updates; rebinding
                // forces onUpdate() to re-attach ivRefresh's PendingIntent without needing root.
                if (!clickable) {
                    val reboundId = ensureBoundWidgetId(appCtx, forceRebind = true)
                    if (reboundId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        widgetId = reboundId
                        attachHost(widgetId)
                        for (attempt in 0 until 20) {
                            clickable = withContext(Dispatchers.Main) {
                                val rv = hostView?.findViewById<View>(ids.ivRefresh)
                                rv != null && rv.hasOnClickListeners()
                            }
                            if (clickable) break
                            delay(100L)
                        }
                    }
                }

                triggerSentAtMs = System.currentTimeMillis()
                val clicked = withContext(Dispatchers.Main) {
                    val rv = hostView?.findViewById<View>(ids.ivRefresh)
                    rv != null && rv.hasOnClickListeners() && rv.performClick()
                }
                Log.d(TAG, "Non-root ivRefresh.performClick()=$clicked (widgetId=$widgetId)")
            }

            val fresh = withTimeoutOrNull(timeoutMs) {
                liveDeferred.await()
            }
            if (fresh == null && stalePostTriggerResult != null) {
                Log.i(
                    TAG,
                    "Widget repainted stale data (updated='${stalePostTriggerResult!!.lastUpdatedText}', " +
                        "sawLoading=$sawLoadingAfterTrigger); discarding instead of re-anchoring"
                )
            }
            // Never fall back to a stale frame: returning null lets the repository keep
            // counting down from the previous genuine baseline via TrafficStats.
            return@withLock fresh
        } catch (e: CancellationException) {
            // Never swallow cancellation as a "null result": callers (tile scope, repo
            // timeout) cancel precisely to abort the sync and keep the previous snapshot.
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetchLiveFromWidget error: ${e.message}")
            return@withLock null
        } finally {
            withContext(Dispatchers.Main) {
                try {
                    host?.stopListening()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun resolveZongViewIds(context: Context): ZongViewIds {
        return try {
            val zongCtx = context.createPackageContext(ZONG_PKG, 0)
            val res = zongCtx.resources
            fun idOr(name: String, fallback: Int): Int {
                val id = res.getIdentifier(name, "id", ZONG_PKG)
                return if (id != 0) id else fallback
            }
            ZongViewIds(
                tvBalance = idOr("tvBalance", FALLBACK_TV_BALANCE),
                tvData = idOr("tvData", FALLBACK_TV_DATA),
                tvMins = idOr("tvMins", FALLBACK_TV_MINS),
                tvSms = idOr("tvSms", FALLBACK_TV_SMS),
                tvLastUpdated = idOr("tvLastUpdated", FALLBACK_TV_LAST_UPDATED),
                progressBar = idOr("progressBar", FALLBACK_PROGRESS_BAR),
                ivRefresh = idOr("ivRefresh", FALLBACK_IV_REFRESH)
            )
        } catch (_: Exception) {
            ZongViewIds(
                tvBalance = FALLBACK_TV_BALANCE,
                tvData = FALLBACK_TV_DATA,
                tvMins = FALLBACK_TV_MINS,
                tvSms = FALLBACK_TV_SMS,
                tvLastUpdated = FALLBACK_TV_LAST_UPDATED,
                progressBar = FALLBACK_PROGRESS_BAR,
                ivRefresh = FALLBACK_IV_REFRESH
            )
        }
    }

    private fun parseNumber(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.replace(",", "").trim()
        val match = NUMBER_PATTERN.find(cleaned)?.value ?: return null
        val num = match.toDoubleOrNull() ?: return null
        return if (cleaned.contains("GB", ignoreCase = true)) num * 1024.0 else num
    }

    private class SilentWidgetHost(
        context: Context,
        hostId: Int,
        private val ids: ZongViewIds,
        private val onLoading: () -> Unit,
        private val onResult: (WidgetResult) -> Unit
    ) : AppWidgetHost(context, hostId) {
        override fun onCreateView(
            context: Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo?
        ): AppWidgetHostView {
            return SilentWidgetHostView(context, ids, onLoading, onResult)
        }
    }

    private class SilentWidgetHostView(
        context: Context,
        private val ids: ZongViewIds,
        private val onLoading: () -> Unit,
        private val onResult: (WidgetResult) -> Unit
    ) : AppWidgetHostView(context) {

        override fun updateAppWidget(remoteViews: RemoteViews?) {
            super.updateAppWidget(remoteViews)
            if (remoteViews == null) return

            val prog = findViewById<ProgressBar>(ids.progressBar)
            val progVis = prog?.visibility ?: View.GONE
            val balText = findViewById<TextView>(ids.tvBalance)?.text?.toString()?.trim().orEmpty()
            val dataText = findViewById<TextView>(ids.tvData)?.text?.toString()?.trim().orEmpty()
            val minsText = findViewById<TextView>(ids.tvMins)?.text?.toString()?.trim().orEmpty()
            val smsText = findViewById<TextView>(ids.tvSms)?.text?.toString()?.trim().orEmpty()
            val updatedText = findViewById<TextView>(ids.tvLastUpdated)?.text?.toString()?.trim().orEmpty()

            Log.d(
                TAG,
                "frame: progVis=$progVis upd='$updatedText' bal='$balText' data='$dataText' mins='$minsText' sms='$smsText'"
            )

            if (progVis == View.VISIBLE) {
                onLoading()
                return
            }
            if (!TIME_PATTERN.containsMatchIn(updatedText)) return

            val bal = parseNumber(balText)
            val dataMb = parseNumber(dataText)
            if (bal == null && dataMb == null) return

            onResult(
                WidgetResult(
                    balancePkr = bal,
                    remainingDataMb = dataMb,
                    mins = parseNumber(minsText)?.toInt(),
                    sms = parseNumber(smsText)?.toInt(),
                    lastUpdatedText = updatedText,
                    fetchedAtMs = System.currentTimeMillis()
                )
            )
        }
    }
}
