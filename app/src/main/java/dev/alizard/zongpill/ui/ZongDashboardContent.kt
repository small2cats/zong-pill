package dev.alizard.zongpill.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.alizard.zongpill.data.AlertSettings
import dev.alizard.zongpill.data.ZongSnapshot
import dev.alizard.zongpill.sync.ZongSyncRepository
import dev.alizard.zongpill.sync.ZongWidgetBridge
import java.util.Locale

fun resolveDefaultDataSubId(context: Context): Int {
    val subId = SubscriptionManager.getDefaultDataSubscriptionId()
    if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) return subId
    return try {
        Settings.Global.getInt(context.contentResolver, "multi_sim_data_call", -1)
    } catch (_: Exception) {
        -1
    }
}

@SuppressLint("MissingPermission")
fun isMobileDataEnabledSys(context: Context): Boolean {
    val subId = resolveDefaultDataSubId(context)
    val hasPhonePerm = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_PHONE_STATE
    ) == PackageManager.PERMISSION_GRANTED
    if (hasPhonePerm) {
        try {
            val tm = context.getSystemService(TelephonyManager::class.java)
            if (tm != null) {
                val subTm = if (subId >= 0) tm.createForSubscriptionId(subId) else tm
                return subTm.isDataEnabled
            }
        } catch (_: Exception) {
        }
    }
    if (subId >= 0) {
        try {
            return Settings.Global.getInt(context.contentResolver, "mobile_data$subId") == 1
        } catch (_: Settings.SettingNotFoundException) {
        }
    }
    return try {
        Settings.Global.getInt(context.contentResolver, "mobile_data", 1) == 1
    } catch (_: Exception) {
        false
    }
}

fun openMobileNetworkSettings(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
        Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS)
    )
    for (intent in candidates) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            return
        }
    }
}

fun openMyZongApp(context: Context): Boolean {
    val launch = context.packageManager.getLaunchIntentForPackage(ZongWidgetBridge.ZONG_PKG)
        ?: return false
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(launch)
    return true
}

fun formatRelativeSyncAge(lastSyncEpochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (lastSyncEpochMs <= 0L) return "Never synced"
    val diffSec = ((nowMs - lastSyncEpochMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "Just now"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86400L}d ago"
    }
}

@Composable
fun ZongDashboardContent(
    snapshot: ZongSnapshot,
    alertSettings: AlertSettings,
    mobileDataOn: Boolean,
    isSyncing: Boolean,
    hasRoot: Boolean,
    needsRootHint: Boolean,
    onToggleMobileData: (Boolean) -> Unit,
    onRefreshClick: () -> Unit,
    onUpdateAlertSettings: (AlertSettings) -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenMyZong: () -> Unit,
    modifier: Modifier = Modifier
) {
    val nowMs = System.currentTimeMillis()
    val mobileBytes = ZongSyncRepository.readCurrentMobileBytes()
    val elapsedMs = SystemClock.elapsedRealtime()
    val liveMb = snapshot.computeLiveRemainingMb(mobileBytes, elapsedMs)
    val usedSinceSyncMb = snapshot.liveUsedSinceSyncMb(mobileBytes, elapsedMs)

    val isLowData = liveMb != null &&
        alertSettings.lowDataAlertEnabled &&
        liveMb < alertSettings.lowDataThresholdMb
    val isExpToday = snapshot.isExpiringToday(nowMs)
    val isExpired = snapshot.isExpired(nowMs)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CellTower,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = "Zong 4G",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (mobileDataOn) "Mobile data ON" else "Mobile data OFF",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Switch(
                    checked = mobileDataOn,
                    onCheckedChange = onToggleMobileData
                )
                FilledTonalIconButton(
                    onClick = onRefreshClick,
                    enabled = !isSyncing
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh"
                        )
                    }
                }
            }
        }

        if (needsRootHint || !hasRoot) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Grant Superuser to ZongPill in KernelSU Manager for one-tap data toggle and package expiry reading.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        // Hero Remaining Data Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "REMAINING DATA",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (isLowData || isExpToday || isExpired) {
                        val badgeColor = if (isExpired || isLowData) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer
                        }
                        val badgeTextColor = if (isExpired || isLowData) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        }
                        val badgeText = when {
                            isExpired -> "Expired"
                            isLowData -> "Low Data"
                            else -> "Expires Today"
                        }
                        Surface(color = badgeColor, shape = CircleShape) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeTextColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                Text(
                    text = liveMb?.let { ZongSnapshot.formatDataCompact(it) } ?: "—",
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isLowData) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )

                val totalMb = snapshot.totalPackageMb
                val pkgSubtitle = buildString {
                    if (totalMb != null && totalMb > 0.0) {
                        append("of ${ZongSnapshot.formatDataCompact(totalMb)}")
                    }
                    if (!snapshot.packageName.isNullOrBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(snapshot.packageName)
                    }
                }
                if (pkgSubtitle.isNotEmpty()) {
                    Text(
                        text = pkgSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (liveMb != null && totalMb != null && totalMb > 0.0) {
                    val progress = (liveMb / totalMb).toFloat().coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape),
                        color = when {
                            isLowData || isExpired -> MaterialTheme.colorScheme.error
                            isExpToday -> ZongAccents.Amber
                            else -> ZongAccents.Emerald
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round
                    )
                }

                if (usedSinceSyncMb >= 0.5) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "Live countdown: -%.1f MB cellular used since last sync",
                            usedSinceSyncMb
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 2-Column Expiry & Balance Metrics
        val (expFormatted, expBadge) = snapshot.formatDetailExpiry(nowMs)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricCard(
                icon = Icons.Rounded.Schedule,
                label = "EXPIRES",
                primary = expBadge,
                secondary = expFormatted,
                highlightWarning = isExpToday || isExpired,
                modifier = Modifier.weight(1f)
            )
            MetricCard(
                icon = Icons.Rounded.AccountBalanceWallet,
                label = "CREDIT",
                primary = snapshot.balancePkr?.let { ZongSnapshot.formatBalanceExact(it) } ?: "—",
                secondary = snapshot.balanceExpiryText?.let { "Valid $it" } ?: "Prepaid balance",
                highlightWarning = false,
                modifier = Modifier.weight(1f)
            )
        }

        if (snapshot.remainingMins != null || snapshot.remainingSms != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Minutes: ${snapshot.remainingMins ?: 0}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "SMS: ${snapshot.remainingSms ?: 0}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Alert Settings Card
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsActive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "SMART ALERTS",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Low data alert",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Notify once below ${alertSettings.lowDataThresholdMb} MB",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = alertSettings.lowDataAlertEnabled,
                        onCheckedChange = {
                            onUpdateAlertSettings(alertSettings.copy(lowDataAlertEnabled = it))
                        }
                    )
                }

                if (alertSettings.lowDataAlertEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(150, 250, 500).forEach { threshold ->
                            FilterChip(
                                selected = alertSettings.lowDataThresholdMb == threshold,
                                onClick = {
                                    onUpdateAlertSettings(
                                        alertSettings.copy(lowDataThresholdMb = threshold)
                                    )
                                },
                                label = { Text("${threshold} MB") }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Notify on expiry day",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Same-day alert when package expires",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = alertSettings.expiryTodayAlertEnabled,
                        onCheckedChange = {
                            onUpdateAlertSettings(alertSettings.copy(expiryTodayAlertEnabled = it))
                        }
                    )
                }
            }
        }

        // Sync Status Caption
        val syncSummary = buildString {
            append("Synced ${formatRelativeSyncAge(snapshot.lastSyncEpochMs, nowMs)}")
            if (snapshot.lastSyncEpochMs > 0L) {
                append(" · ${snapshot.lastSyncSource}")
            }
            append(" · Auto every 30m")
        }
        Text(
            text = snapshot.lastError?.let { "$syncSummary ($it)" } ?: syncSummary,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Bottom Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onOpenNetworkSettings,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Network")
            }
            Button(
                onClick = onOpenMyZong,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("My Zong")
            }
        }
    }
}

@Composable
private fun MetricCard(
    icon: ImageVector,
    label: String,
    primary: String,
    secondary: String,
    highlightWarning: Boolean,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (highlightWarning) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (highlightWarning) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = primary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = secondary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun StatusRowChip(
    label: String,
    ok: Boolean,
    okText: String = "Ready",
    warnText: String = "Needs setup",
    onClick: (() -> Unit)? = null
) {
    Surface(
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        color = if (ok) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (ok) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                }
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = if (ok) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (ok) okText else warnText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (ok) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    }
                )
            }
        }
    }
}
