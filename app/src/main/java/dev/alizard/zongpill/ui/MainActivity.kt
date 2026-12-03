package dev.alizard.zongpill.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.alizard.zongpill.R
import dev.alizard.zongpill.alerts.AlertManager
import dev.alizard.zongpill.data.RootShell
import dev.alizard.zongpill.data.StateStore
import dev.alizard.zongpill.qs.ZongTileService
import dev.alizard.zongpill.sync.ZongSyncRepository
import dev.alizard.zongpill.sync.ZongWidgetBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            ZongPillTheme {
                val store = remember { StateStore.getInstance(applicationContext) }
                val snapshot by store.snapshotFlow.collectAsState()
                val alertSettings by store.alertSettingsFlow.collectAsState()
                val scope = rememberCoroutineScope()

                var mobileDataOn by remember { mutableStateOf(isMobileDataEnabledSys(this)) }
                var isSyncing by remember { mutableStateOf(false) }
                var hasRoot by remember { mutableStateOf(false) }
                var widgetBound by remember { mutableStateOf(ZongWidgetBridge.isBound(this)) }
                var hasNotifPerm by remember { mutableStateOf(AlertManager.hasNotificationPermission(this)) }

                val notifLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    hasNotifPerm = granted
                }

                val bindWidgetLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) {
                    widgetBound = ZongWidgetBridge.isBound(this)
                    if (widgetBound) {
                        scope.launch {
                            isSyncing = true
                            ZongSyncRepository.refresh(applicationContext, allowNetwork = true)
                            isSyncing = false
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    hasRoot = withContext(Dispatchers.IO) { RootShell.hasRoot() }
                    widgetBound = withContext(Dispatchers.IO) {
                        ZongWidgetBridge.ensureBoundWidgetId(applicationContext) >= 0
                    }
                    isSyncing = true
                    ZongSyncRepository.refresh(
                        applicationContext,
                        allowNetwork = !snapshot.hasData || (System.currentTimeMillis() - snapshot.lastSyncEpochMs > 5 * 60_000L)
                    )
                    isSyncing = false
                }

                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .systemBarsPadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        ZongDashboardContent(
                            snapshot = snapshot,
                            alertSettings = alertSettings,
                            mobileDataOn = mobileDataOn,
                            isSyncing = isSyncing,
                            hasRoot = hasRoot,
                            needsRootHint = false,
                            onToggleMobileData = { target ->
                                mobileDataOn = target
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        RootShell.setMobileDataEnabled(target)
                                    }
                                    if (!ok) {
                                        hasRoot = false
                                        Toast.makeText(
                                            this@MainActivity,
                                            "Grant Superuser to ZongPill in KernelSU Manager",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        hasRoot = true
                                    }
                                    mobileDataOn = isMobileDataEnabledSys(this@MainActivity)
                                    ZongTileService.requestTileUpdate(applicationContext)
                                }
                            },
                            onRefreshClick = {
                                if (isSyncing) return@ZongDashboardContent
                                scope.launch {
                                    isSyncing = true
                                    hasRoot = withContext(Dispatchers.IO) { RootShell.hasRoot() }
                                    ZongSyncRepository.refresh(
                                        applicationContext,
                                        allowNetwork = true,
                                        force = true
                                    )
                                    isSyncing = false
                                }
                            },
                            onUpdateAlertSettings = { updated ->
                                store.saveAlertSettings(updated)
                                val liveMb = snapshot.computeLiveRemainingMb(
                                    ZongSyncRepository.readCurrentMobileBytes(),
                                    SystemClock.elapsedRealtime()
                                )
                                AlertManager.evaluateAndNotify(applicationContext, snapshot, liveMb)
                                ZongTileService.requestTileUpdate(applicationContext)
                            },
                            onOpenNetworkSettings = { openMobileNetworkSettings(this@MainActivity) },
                            onOpenMyZong = { openMyZongApp(this@MainActivity) }
                        )

                        // Quick Settings Pill & Integration Card
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "QUICK SETTINGS & SETUP",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )

                                Button(
                                    onClick = { requestAddTile() },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.AddToHomeScreen,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Add Quick Settings Pill")
                                }

                                Text(
                                    text = "Resize the Zong pill to 2×1 in Quick Settings edit mode; tap toggles data, long-press opens details.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Spacer(Modifier.height(2.dp))

                                StatusRowChip(
                                    label = "KernelSU Root (Toggle & Expiry)",
                                    ok = hasRoot,
                                    okText = "Granted",
                                    warnText = "Grant in KSU",
                                    onClick = {
                                        scope.launch {
                                            hasRoot = withContext(Dispatchers.IO) { RootShell.hasRoot() }
                                        }
                                    }
                                )

                                StatusRowChip(
                                    label = "Headless Widget Bridge",
                                    ok = widgetBound,
                                    okText = "Bound",
                                    warnText = "Tap to bind",
                                    onClick = if (!widgetBound) {
                                        {
                                            ZongWidgetBridge.createBindRequestIntent(this@MainActivity)
                                                ?.let { bindWidgetLauncher.launch(it) }
                                        }
                                    } else {
                                        null
                                    }
                                )

                                StatusRowChip(
                                    label = "Package & Low Data Alerts",
                                    ok = hasNotifPerm,
                                    okText = "Enabled",
                                    warnText = "Tap to allow",
                                    onClick = if (!hasNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                    } else {
                                        null
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun requestAddTile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sbm = getSystemService(StatusBarManager::class.java) ?: return
            sbm.requestAddTileService(
                ComponentName(this, ZongTileService::class.java),
                getString(R.string.tile_default_label),
                AndroidIcon.createWithResource(this, R.drawable.ic_qs_zong_data),
                mainExecutor
            ) { result ->
                val msg = when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                        "Zong pill added to Quick Settings!"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                        "Zong pill is already in Quick Settings."
                    else -> "You can also add Zong Data from Quick Settings edit."
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
