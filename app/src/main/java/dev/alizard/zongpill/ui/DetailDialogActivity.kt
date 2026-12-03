package dev.alizard.zongpill.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.alizard.zongpill.alerts.AlertManager
import dev.alizard.zongpill.data.RootShell
import dev.alizard.zongpill.data.StateStore
import dev.alizard.zongpill.qs.ZongTileService
import dev.alizard.zongpill.sync.ZongSyncRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailDialogActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val needsRootHintInitial = intent?.getBooleanExtra(EXTRA_NEEDS_ROOT_HINT, false) ?: false

        setContent {
            ZongPillTheme {
                val store = remember { StateStore.getInstance(applicationContext) }
                val snapshot by store.snapshotFlow.collectAsState()
                val alertSettings by store.alertSettingsFlow.collectAsState()
                val scope = rememberCoroutineScope()

                var mobileDataOn by remember { mutableStateOf(isMobileDataEnabledSys(this)) }
                var isSyncing by remember { mutableStateOf(false) }
                var hasRoot by remember { mutableStateOf(true) }
                var needsRootHint by remember { mutableStateOf(needsRootHintInitial) }

                LaunchedEffect(Unit) {
                    hasRoot = withContext(Dispatchers.IO) { RootShell.hasRoot() }
                    isSyncing = true
                    ZongSyncRepository.refreshFromLocalDbOnly(applicationContext)
                    isSyncing = false
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { finish() }
                        .padding(horizontal = 16.dp, vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(28.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 420.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {}
                    ) {
                        ZongDashboardContent(
                            snapshot = snapshot,
                            alertSettings = alertSettings,
                            mobileDataOn = mobileDataOn,
                            isSyncing = isSyncing,
                            hasRoot = hasRoot,
                            needsRootHint = needsRootHint,
                            onToggleMobileData = { target ->
                                mobileDataOn = target
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        RootShell.setMobileDataEnabled(target)
                                    }
                                    if (!ok) {
                                        hasRoot = false
                                        needsRootHint = true
                                    }
                                    mobileDataOn = isMobileDataEnabledSys(this@DetailDialogActivity)
                                    ZongTileService.requestTileUpdate(applicationContext)
                                }
                            },
                            onRefreshClick = {
                                if (isSyncing) return@ZongDashboardContent
                                scope.launch {
                                    isSyncing = true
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
                                    android.os.SystemClock.elapsedRealtime()
                                )
                                AlertManager.evaluateAndNotify(applicationContext, snapshot, liveMb)
                                ZongTileService.requestTileUpdate(applicationContext)
                            },
                            onOpenNetworkSettings = {
                                openMobileNetworkSettings(this@DetailDialogActivity)
                                finish()
                            },
                            onOpenMyZong = {
                                openMyZongApp(this@DetailDialogActivity)
                                finish()
                            },
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp)
                        )
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_NEEDS_ROOT_HINT = "needs_root_hint"
    }
}
