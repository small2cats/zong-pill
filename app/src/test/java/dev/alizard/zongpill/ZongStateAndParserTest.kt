package dev.alizard.zongpill

import dev.alizard.zongpill.data.KARACHI_ZONE
import dev.alizard.zongpill.data.ZongSnapshot
import dev.alizard.zongpill.sync.MyZongDbParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ZongStateAndParserTest {

    private val sampleDbJson = """
        {
          "Code": "0000",
          "Result": true,
          "ResultContent": {
            "ResourceDetails": [
              {
                "PromotionName": "monthly 4gb",
                "PackageSubscriptionDetail": [
                  {
                    "ExpiresOn": "23:59:59 20-12-2026",
                    "PromName": "Make own bundle-30 days",
                    "RemainingResources": "654",
                    "ResourceUnit": "MBs",
                    "TotalResources": "4096"
                  },
                  {
                    "ExpiresOn": "23:59:59 03-12-2026",
                    "PromName": "Make own bundle-30 days",
                    "RemainingResources": "0",
                    "ResourceUnit": "MBs",
                    "TotalResources": "4096"
                  }
                ]
              }
            ],
            "ResourceSummary": {
              "RemainingInternet": 654,
              "RemainingSms": 12,
              "RemainingVoice": 45
            },
            "UserInf": {
              "Balance": "100.05",
              "BalanceExpiry": "20th May, 2027"
            }
          }
        }
    """.trimIndent()

    @Test
    fun parserIgnoresExhaustedBucketsWhenPickingExpiryAndTotal() {
        val parsed = MyZongDbParser.parse(sampleDbJson)
        assertNotNull(parsed)
        assertEquals(654.0, parsed!!.remainingInternetMb!!, 0.01)
        assertEquals(4096.0, parsed.totalPackageMb!!, 0.01)
        assertEquals(100.05, parsed.balancePkr!!, 0.001)
        assertEquals("20th May, 2027", parsed.balanceExpiryText)
        assertEquals("23:59:59 20-12-2026", parsed.expiresOnRaw)
        assertEquals(1, parsed.activeBuckets.size)
        assertEquals(45, parsed.remainingMins)
        assertEquals(12, parsed.remainingSms)
    }

    @Test
    fun liveCountdownAndRebootGuardWork() {
        val snap = ZongSnapshot(
            serverRemainingMb = 654.0,
            balancePkr = 100.05,
            expiresAtEpochMs = LocalDateTime.of(2026, 12, 20, 23, 59, 59)
                .atZone(KARACHI_ZONE).toInstant().toEpochMilli(),
            baselineMobileBytes = 100L * 1024L * 1024L,
            baselineBootElapsedMs = 10_000L
        )

        // 54 MB used since sync
        val live = snap.computeLiveRemainingMb(
            currentMobileBytes = 154L * 1024L * 1024L,
            currentElapsedMs = 20_000L
        )
        assertEquals(600.0, live!!, 0.01)

        // Reboot occurred (elapsed < baselineBootElapsedMs) -> falls back to serverRemainingMb
        val afterReboot = snap.computeLiveRemainingMb(
            currentMobileBytes = 5L * 1024L * 1024L,
            currentElapsedMs = 5_000L
        )
        assertEquals(654.0, afterReboot!!, 0.01)
    }

    @Test
    fun tileFormattingAndExpiryTodayDetection() {
        val expMs = LocalDateTime.of(2026, 12, 20, 23, 59, 59)
            .atZone(KARACHI_ZONE).toInstant().toEpochMilli()
        val snap = ZongSnapshot(
            serverRemainingMb = 654.0,
            balancePkr = 100.05,
            expiresAtEpochMs = expMs
        )

        val dec2 = LocalDateTime.of(2026, 12, 2, 15, 0, 0)
            .atZone(KARACHI_ZONE).toInstant().toEpochMilli()
        assertFalse(snap.isExpiringToday(dec2))
        assertEquals("654 MB · 18d", snap.formatTileLabel(654.0, dec2))
        assertEquals("Rs 100 · 4G", snap.formatTileSubtitle(mobileDataOn = true, airplaneOn = false, netLabel = "4G"))
        assertEquals("Rs 100 · Off", snap.formatTileSubtitle(mobileDataOn = false, airplaneOn = false, netLabel = null))

        val dec20 = LocalDateTime.of(2026, 12, 20, 9, 0, 0)
            .atZone(KARACHI_ZONE).toInstant().toEpochMilli()
        assertTrue(snap.isExpiringToday(dec20))
        assertEquals("654 MB · Today", snap.formatTileLabel(654.0, dec20))
    }
}
