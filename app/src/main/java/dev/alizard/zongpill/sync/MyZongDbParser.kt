package dev.alizard.zongpill.sync

import dev.alizard.zongpill.data.DataBucket
import dev.alizard.zongpill.data.KARACHI_ZONE
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ParsedDbUsage(
    val remainingInternetMb: Double?,
    val totalPackageMb: Double?,
    val balancePkr: Double?,
    val balanceExpiryText: String?,
    val packageName: String?,
    val expiresOnRaw: String?,
    val expiresAtEpochMs: Long?,
    val remainingMins: Int?,
    val remainingSms: Int?,
    val activeBuckets: List<DataBucket>
)

object MyZongDbParser {

    private val FULL_EXPIRY_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss dd-MM-yyyy", Locale.US)
    private val DATE_ONLY_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.US)

    fun parse(rawJson: String): ParsedDbUsage? {
        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return null
        }
        val rc = root.optJSONObject("ResultContent") ?: return null

        val userInf = rc.optJSONObject("UserInf")
        val balancePkr = userInf?.optString("Balance")?.trim()?.toDoubleOrNull()
        val balanceExpiry = userInf?.optString("BalanceExpiry")?.trim()?.takeIf { it.isNotEmpty() }

        val summary = rc.optJSONObject("ResourceSummary")
        val summaryRemInternet = if (summary != null && summary.has("RemainingInternet")) {
            summary.optDouble("RemainingInternet").takeIf { !it.isNaN() }
        } else {
            null
        }
        val remVoice = if (summary != null && summary.has("RemainingVoice")) {
            summary.optInt("RemainingVoice")
        } else {
            null
        }
        val remSms = if (summary != null && summary.has("RemainingSms")) {
            summary.optInt("RemainingSms")
        } else {
            null
        }

        val allBuckets = mutableListOf<DataBucket>()
        val dataFlags = mutableListOf<Boolean>()
        val detailsArr = rc.optJSONArray("ResourceDetails")
        if (detailsArr != null) {
            for (i in 0 until detailsArr.length()) {
                val detail = detailsArr.optJSONObject(i) ?: continue
                val promoFallbackName = detail.optString("PromotionName").trim()
                val subsArr = detail.optJSONArray("PackageSubscriptionDetail") ?: continue
                for (j in 0 until subsArr.length()) {
                    val sub = subsArr.optJSONObject(j) ?: continue
                    val unit = sub.optString("ResourceUnit").trim()
                    val remRaw = sub.optString("RemainingResources").trim().toDoubleOrNull() ?: 0.0
                    val totRaw = sub.optString("TotalResources").trim().toDoubleOrNull() ?: 0.0
                    val remMb = toMegabytes(remRaw, unit)
                    val totMb = toMegabytes(totRaw, unit)
                    val expRaw = sub.optString("ExpiresOn").trim()
                    val expEpoch = parseExpiryEpochMs(expRaw)
                    val name = sub.optString("PromName").trim()
                        .ifEmpty { promoFallbackName }
                        .ifEmpty { sub.optString("ResourceName").trim() }
                    allBuckets.add(
                        DataBucket(
                            promName = name,
                            remainingMb = remMb,
                            totalMb = totMb,
                            expiresOnRaw = expRaw,
                            expiresAtEpochMs = expEpoch
                        )
                    )
                    dataFlags.add(isDataUnit(unit))
                }
            }
        }

        // A bundle can also carry voice/SMS sub-resources whose "RemainingResources" are
        // minutes/counts, not MB. Only data-unit buckets may contribute to internet totals.
        // If no bucket carries a recognisable data unit, fall back to treating all as data.
        val anyDataUnit = dataFlags.any { it }
        val dataBuckets = allBuckets.filterIndexed { idx, _ -> !anyDataUnit || dataFlags[idx] }
        val allDataEffective = if (anyDataUnit) dataBuckets else allBuckets

        // Critical: Zong keeps exhausted (0 MB) expired/used buckets in PackageSubscriptionDetail.
        // Always filter for RemainingResources > 0 before choosing active quota & expiry.
        val positiveBuckets = allDataEffective.filter { it.remainingMb > 0.0 }
        val chosenBuckets = if (positiveBuckets.isNotEmpty()) {
            positiveBuckets
        } else {
            // Fallback to most recently expiring bucket when all buckets are 0 MB
            val latest = allDataEffective.maxByOrNull { it.expiresAtEpochMs ?: Long.MIN_VALUE }
            if (latest != null) listOf(latest) else emptyList()
        }

        val soonestBucket = chosenBuckets.minByOrNull { it.expiresAtEpochMs ?: Long.MAX_VALUE }
            ?: chosenBuckets.firstOrNull()

        val totalPkgMb = if (positiveBuckets.isNotEmpty()) {
            positiveBuckets.sumOf { it.totalMb }.takeIf { it > 0.0 }
        } else {
            chosenBuckets.sumOf { it.totalMb }.takeIf { it > 0.0 }
        }

        val bucketSumMb = positiveBuckets.sumOf { it.remainingMb }
            .takeIf { positiveBuckets.isNotEmpty() }
        val effectiveRemMb = when {
            summaryRemInternet != null && bucketSumMb != null -> {
                // Cross-check: summary and the unit-tagged buckets should agree. A wild
                // disagreement means one side is in different units/format; trust the
                // buckets, which carry explicit ResourceUnit values.
                val toleranceMb = maxOf(50.0, bucketSumMb * 0.25)
                if (kotlin.math.abs(summaryRemInternet - bucketSumMb) > toleranceMb) {
                    bucketSumMb
                } else {
                    summaryRemInternet
                }
            }
            summaryRemInternet != null -> summaryRemInternet
            bucketSumMb != null -> bucketSumMb
            allDataEffective.isNotEmpty() -> 0.0
            else -> null
        }

        return ParsedDbUsage(
            remainingInternetMb = effectiveRemMb,
            totalPackageMb = totalPkgMb,
            balancePkr = balancePkr,
            balanceExpiryText = balanceExpiry,
            packageName = soonestBucket?.promName?.takeIf { it.isNotEmpty() },
            expiresOnRaw = soonestBucket?.expiresOnRaw?.takeIf { it.isNotEmpty() },
            expiresAtEpochMs = soonestBucket?.expiresAtEpochMs,
            remainingMins = remVoice,
            remainingSms = remSms,
            activeBuckets = positiveBuckets
        )
    }

    internal fun isDataUnit(unit: String): Boolean {
        return when (unit.trim().lowercase(Locale.US)) {
            "kb", "kbs", "mb", "mbs", "gb", "gbs", "tb", "tbs" -> true
            else -> false
        }
    }

    internal fun toMegabytes(value: Double, unit: String): Double {
        return when (unit.trim().lowercase(Locale.US)) {
            "tb", "tbs" -> value * 1024.0 * 1024.0
            "gb", "gbs" -> value * 1024.0
            "kb", "kbs" -> value / 1024.0
            else -> value
        }
    }

    internal fun parseExpiryEpochMs(raw: String): Long? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null
        try {
            val ldt = LocalDateTime.parse(cleaned, FULL_EXPIRY_FMT)
            return ldt.atZone(KARACHI_ZONE).toInstant().toEpochMilli()
        } catch (_: Exception) {
        }
        return try {
            val ld = LocalDate.parse(cleaned, DATE_ONLY_FMT)
            LocalDateTime.of(ld, LocalTime.of(23, 59, 59))
                .atZone(KARACHI_ZONE)
                .toInstant()
                .toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }
}
