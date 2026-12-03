package dev.alizard.zongpill.qs

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import dev.alizard.zongpill.R
import dev.alizard.zongpill.data.RootShell
import dev.alizard.zongpill.data.StateStore
import dev.alizard.zongpill.sync.ZongSyncRepository
import dev.alizard.zongpill.ui.DetailDialogActivity
import dev.alizard.zongpill.ui.isMobileDataEnabledSys
import dev.alizard.zongpill.ui.resolveDefaultDataSubId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ZongTileService : TileService() {

    private var tileScope: CoroutineScope? = null
    private var settingsObserver: ContentObserver? = null

    override fun onStartListening() {
        super.onStartListening()
        tileScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        tileScope = scope

        registerSettingsObserver()
        renderTile()

        scope.launch {
            ZongSyncRepository.refreshFromLocalDbOnly(applicationContext)
            renderTile()

            val snap = StateStore.getInstance(applicationContext).getSnapshot()
            val ageMs = System.currentTimeMillis() - snap.lastSyncEpochMs
            if (ageMs > STALE_THRESHOLD_MS && ZongSyncRepository.isNetworkConnected(applicationContext)) {
                ZongSyncRepository.refresh(applicationContext, allowNetwork = true)
                renderTile()
            }
        }
    }

    override fun onStopListening() {
        unregisterSettingsObserver()
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val airplaneOn = isAirplaneModeOn()
        if (airplaneOn) {
            openDetailDialog(needsRootHint = false)
            return
        }

        val currentlyOn = isMobileDataEnabled()
        val targetOn = !currentlyOn

        // Optimistic immediate UI update for crisp tap responsiveness
        renderTile(overrideMobileDataOn = targetOn)

        val scope = tileScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                RootShell.setMobileDataEnabled(targetOn)
            }
            if (!ok) {
                renderTile()
                openDetailDialog(needsRootHint = true)
                return@launch
            }
            delay(180L)
            renderTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openDetailDialog(needsRootHint: Boolean) {
        val intent = Intent(this, DetailDialogActivity::class.java).apply {
            putExtra(DetailDialogActivity.EXTRA_NEEDS_ROOT_HINT, needsRootHint)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                701,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun renderTile(overrideMobileDataOn: Boolean? = null) {
        val tile = qsTile ?: return
        val appCtx = applicationContext
        val store = StateStore.getInstance(appCtx)
        val snap = store.getSnapshot()
        val settings = store.getAlertSettings()

        val liveMb = snap.computeLiveRemainingMb(
            ZongSyncRepository.readCurrentMobileBytes(),
            SystemClock.elapsedRealtime()
        )

        val mobileDataOn = overrideMobileDataOn ?: isMobileDataEnabled()
        val airplaneOn = isAirplaneModeOn()
        val netLabel = resolveCellularTypeLabel(mobileDataOn, airplaneOn)

        val label = snap.formatTileLabel(liveMb)
        val subtitle = snap.formatTileSubtitle(mobileDataOn, airplaneOn, netLabel)

        val isWarn = (liveMb != null && settings.lowDataAlertEnabled && liveMb < settings.lowDataThresholdMb) ||
            snap.isExpiringToday()

        val iconRes = when {
            airplaneOn || !mobileDataOn -> R.drawable.ic_qs_zong_data_off
            isWarn -> R.drawable.ic_qs_zong_data_warn
            else -> R.drawable.ic_qs_zong_data
        }

        tile.state = if (!airplaneOn && mobileDataOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = label
        tile.subtitle = subtitle
        tile.icon = Icon.createWithResource(this, iconRes)
        tile.contentDescription = "$label, $subtitle"
        tile.updateTile()
    }

    private fun isMobileDataEnabled(): Boolean = isMobileDataEnabledSys(this)

    private fun isAirplaneModeOn(): Boolean {
        return try {
            Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveCellularTypeLabel(mobileDataOn: Boolean, airplaneOn: Boolean): String? {
        if (airplaneOn || !mobileDataOn) return null
        val cm = getSystemService(ConnectivityManager::class.java) ?: return "On"
        val active = cm.activeNetwork ?: return "On"
        val caps = cm.getNetworkCapabilities(active) ?: return "On"
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            return "On"
        }

        val hasPhonePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhonePerm) return "Cell"

        val tm = getSystemService(TelephonyManager::class.java) ?: return "Cell"
        return try {
            when (tm.dataNetworkType) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G"
                TelephonyManager.NETWORK_TYPE_LTE -> "4G"
                TelephonyManager.NETWORK_TYPE_HSPAP,
                TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_HSDPA,
                TelephonyManager.NETWORK_TYPE_HSUPA,
                TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                TelephonyManager.NETWORK_TYPE_EDGE,
                TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                else -> "Cell"
            }
        } catch (_: SecurityException) {
            "Cell"
        }
    }

    private fun registerSettingsObserver() {
        if (settingsObserver != null) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                renderTile()
            }
        }
        val subId = resolveDefaultDataSubId(this)
        if (subId >= 0) {
            Settings.Global.getUriFor("mobile_data$subId")?.let {
                contentResolver.registerContentObserver(it, false, observer)
            }
        }
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor("mobile_data"),
            false,
            observer
        )
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),
            false,
            observer
        )
        settingsObserver = observer
    }

    private fun unregisterSettingsObserver() {
        settingsObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (_: Exception) {
            }
        }
        settingsObserver = null
    }

    companion object {
        private const val STALE_THRESHOLD_MS = 15 * 60_000L

        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, ZongTileService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }
}
