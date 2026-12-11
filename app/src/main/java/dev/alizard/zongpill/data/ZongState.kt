package dev.alizard.zongpill.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToInt

val KARACHI_ZONE: ZoneId = ZoneId.of("Asia/Karachi")

data class DataBucket(
    val promName: String,
    val remainingMb: Double,
    val totalMb: Double,
    val expiresOnRaw: String,
    val expiresAtEpochMs: Long?
)

data class AlertSettings(
    val lowDataAlertEnabled: Boolean = true,
    val lowDataThresholdMb: Int = 250,
    val expiryTodayAlertEnabled: Boolean = true
)

data class AlertHistory(
    val lowDataAlertSentForCycle: Boolean = false,
    val lastExpiryAlertDate: String? = null,
    val lastCycleSignature: String? = null
)

data class ZongSnapshot(
    val serverRemainingMb: Double? = null,
    val totalPackageMb: Double? = null,
    val balancePkr: Double? = null,
    val balanceExpiryText: String? = null,
    val packageName: String? = null,
    val expiresAtEpochMs: Long? = null,
    val expiresOnRaw: String? = null,
    val remainingMins: Int? = null,
    val remainingSms: Int? = null,
    val activeBuckets: List<DataBucket> = emptyList(),
    val lastSyncEpochMs: Long = 0L,
    val lastSyncSource: String = "Not synced",
    val lastDbMtimeSec: Long = 0L,
    val lastDbContentHash: String? = null,
    val baselineMobileBytes: Long = -1L,
    val baselineBootElapsedMs: Long = 0L,
    val lastError: String? = null
) {
    val hasData: Boolean
        get() = serverRemainingMb != null || balancePkr != null

    fun liveUsedSinceSyncMb(currentMobileBytes: Long, currentElapsedMs: Long): Double {
        if (baselineMobileBytes < 0L || currentMobileBytes < 0L) return 0.0
        if (currentElapsedMs < baselineBootElapsedMs) return 0.0
        if (currentMobileBytes < baselineMobileBytes) return 0.0
        return (currentMobileBytes - baselineMobileBytes) / (1024.0 * 1024.0)
    }

    fun computeLiveRemainingMb(currentMobileBytes: Long, currentElapsedMs: Long): Double? {
        val base = serverRemainingMb ?: return null
        val used = liveUsedSinceSyncMb(currentMobileBytes, currentElapsedMs)
        return (base - used).coerceAtLeast(0.0)
    }

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        val exp = expiresAtEpochMs ?: return false
        return nowMs >= exp
    }

    fun expiryLocalDate(zone: ZoneId = KARACHI_ZONE): LocalDate? {
        val exp = expiresAtEpochMs ?: return null
        return Instant.ofEpochMilli(exp).atZone(zone).toLocalDate()
    }

    fun isExpiringToday(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = KARACHI_ZONE
    ): Boolean {
        val expDate = expiryLocalDate(zone) ?: return false
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return expDate == today
    }

    fun daysUntilExpiry(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = KARACHI_ZONE
    ): Long? {
        val expDate = expiryLocalDate(zone) ?: return null
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(today, expDate)
    }

    fun formatShortExpiry(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = KARACHI_ZONE
    ): String? {
        val exp = expiresAtEpochMs ?: return null
        if (nowMs >= exp) return "Exp"
        val days = daysUntilExpiry(nowMs, zone) ?: return null
        return when {
            days <= 0L -> "Today"
            else -> "${days}d"
        }
    }

    fun formatDetailExpiry(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = KARACHI_ZONE
    ): Pair<String, String> {
        val exp = expiresAtEpochMs ?: return "No active bundle" to "Unknown"
        val zdt = Instant.ofEpochMilli(exp).atZone(zone)
        val formatted = DETAIL_EXPIRY_FMT.format(zdt)
        val badge = when {
            nowMs >= exp -> "Expired"
            isExpiringToday(nowMs, zone) -> {
                val hrs = ((exp - nowMs) / 3_600_000.0).coerceAtLeast(0.0)
                if (hrs < 1.0) "<1h left" else "Today · ${hrs.roundToInt()}h"
            }
            else -> {
                val days = daysUntilExpiry(nowMs, zone) ?: 0L
                "${days}d left"
            }
        }
        return formatted to badge
    }

    fun formatTileLabel(
        liveMb: Double?,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = KARACHI_ZONE
    ): String {
        val mbText = liveMb?.let { formatDataCompact(it) } ?: return "Zong Data"
        val expText = formatShortExpiry(nowMs, zone)
        return if (expText != null) "$mbText · $expText" else mbText
    }

    fun formatTileSubtitle(
        mobileDataOn: Boolean,
        airplaneOn: Boolean,
        netLabel: String?
    ): String {
        val bal = balancePkr?.let { formatBalanceCompact(it) }
        val stateText = when {
            airplaneOn -> "Airplane"
            !mobileDataOn -> "Off"
            !netLabel.isNullOrBlank() -> netLabel
            else -> "On"
        }
        return if (bal != null) "$bal · $stateText" else stateText
    }

    fun cycleSignature(): String {
        return listOf(packageName.orEmpty(), expiresOnRaw.orEmpty()).joinToString("|")
    }

    /** Identity of the purchased quota for the monotonic guard (package + expiry + total). */
    fun guardCycleKey(): String {
        return listOf(
            packageName.orEmpty(),
            expiresOnRaw.orEmpty(),
            totalPackageMb?.toString().orEmpty()
        ).joinToString("|")
    }

    companion object {
        private val DETAIL_EXPIRY_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US)

        /** Stable hash of the raw My Zong DB payload, used to detect genuine content changes. */
        fun dbContentHash(rawJson: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(rawJson.trim().toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        /**
         * Monotonic guard: within the same package cycle an *untrusted* source (local DB
         * cache) must never raise the remaining amount far above the live estimate, because
         * that almost certainly means a stale snapshot was re-anchored (baseline reset to
         * now), making the pill jump up. Fresh widget fetches and cycle changes (new bundle,
         * add-on, new expiry/total) are always accepted. Small upward corrections within
         * tolerance are accepted.
         */
        fun acceptServerRemainingMb(
            prevLiveMb: Double?,
            newMb: Double,
            cycleChanged: Boolean,
            trustedFreshSource: Boolean
        ): Boolean {
            if (cycleChanged || trustedFreshSource) return true
            val prev = prevLiveMb ?: return true
            val toleranceMb = maxOf(25.0, prev * 0.01)
            return newMb <= prev + toleranceMb
        }

        fun formatDataCompact(mb: Double): String {
            val safe = mb.coerceAtLeast(0.0)
            return when {
                safe >= 10240.0 -> String.format(Locale.US, "%.1f GB", safe / 1024.0)
                safe >= 1024.0 -> String.format(Locale.US, "%.2f GB", safe / 1024.0)
                else -> "${safe.roundToInt()} MB"
            }
        }

        fun formatBalanceCompact(pkr: Double): String {
            val safe = pkr.coerceAtLeast(0.0)
            val roundedCents = (safe * 100.0).roundToInt()
            return if (safe < 10.0 && roundedCents % 100 != 0) {
                String.format(Locale.US, "Rs %.2f", safe)
            } else {
                "Rs ${safe.roundToInt()}"
            }
        }

        fun formatBalanceExact(pkr: Double): String {
            return String.format(Locale.US, "Rs %.2f", pkr.coerceAtLeast(0.0))
        }
    }
}
