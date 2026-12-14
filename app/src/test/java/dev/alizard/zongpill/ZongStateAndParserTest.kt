package dev.alizard.zongpill

import dev.alizard.zongpill.data.KARACHI_ZONE
import dev.alizard.zongpill.data.ZongSnapshot
import dev.alizard.zongpill.sync.MyZongDbParser
import dev.alizard.zongpill.sync.isFreshWidgetUpdate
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
    fun parserIgnoresNonDataBucketsAndSummaryUnitMismatch() {
        // Summary claims 2 (wrong units) while unit-tagged buckets say 2048 MB;
        // voice/SMS sub-resources must not pollute the internet total.
        val json = """
            {
              "ResultContent": {
                "ResourceDetails": [
                  {
                    "PromotionName": "monthly 4gb",
                    "PackageSubscriptionDetail": [
                      {
                        "ExpiresOn": "23:59:59 20-12-2026",
                        "PromName": "Make own bundle-30 days",
                        "RemainingResources": "2048",
                        "ResourceUnit": "MBs",
                        "TotalResources": "4096"
                      },
                      {
                        "ExpiresOn": "23:59:59 20-12-2026",
                        "PromName": "Make own bundle-30 days",
                        "RemainingResources": "45",
                        "ResourceUnit": "Mins",
                        "TotalResources": "100"
                      },
                      {
                        "ExpiresOn": "23:59:59 20-12-2026",
                        "PromName": "Make own bundle-30 days",
                        "RemainingResources": "12",
                        "ResourceUnit": "SMS",
                        "TotalResources": "100"
                      }
                    ]
                  }
                ],
                "ResourceSummary": {
                  "RemainingInternet": 2,
                  "RemainingSms": 12,
                  "RemainingVoice": 45
                },
                "UserInf": { "Balance": "10" }
              }
            }
        """.trimIndent()
        val parsed = MyZongDbParser.parse(json)
        assertNotNull(parsed)
        assertEquals(2048.0, parsed!!.remainingInternetMb!!, 0.01)
        assertEquals(4096.0, parsed.totalPackageMb!!, 0.01)
        assertEquals(1, parsed.activeBuckets.size)
    }

    @Test
    fun dbContentHashAndMonotonicGuard() {
        assertEquals(
            ZongSnapshot.dbContentHash(sampleDbJson),
            ZongSnapshot.dbContentHash("  $sampleDbJson\n")
        )
        assertFalse(
            ZongSnapshot.dbContentHash(sampleDbJson) ==
                ZongSnapshot.dbContentHash(sampleDbJson.replace("654", "650"))
        )

        // Same cycle, untrusted DB source jumps from 600 live back to stale 4096 -> reject.
        assertFalse(
            ZongSnapshot.acceptServerRemainingMb(
                prevLiveMb = 600.0, newMb = 4096.0,
                cycleChanged = false, trustedFreshSource = false
            )
        )
        // Small upward correction within tolerance -> accept.
        assertTrue(
            ZongSnapshot.acceptServerRemainingMb(
                prevLiveMb = 600.0, newMb = 615.0,
                cycleChanged = false, trustedFreshSource = false
            )
        )
        // Cycle change (new bundle/add-on) -> accept regardless.
        assertTrue(
            ZongSnapshot.acceptServerRemainingMb(
                prevLiveMb = 600.0, newMb = 4096.0,
                cycleChanged = true, trustedFreshSource = false
            )
        )
        // Fresh widget fetch -> accept regardless.
        assertTrue(
            ZongSnapshot.acceptServerRemainingMb(
                prevLiveMb = 600.0, newMb = 4096.0,
                cycleChanged = false, trustedFreshSource = true
            )
        )
        // No previous estimate -> accept.
        assertTrue(
            ZongSnapshot.acceptServerRemainingMb(
                prevLiveMb = null, newMb = 4096.0,
                cycleChanged = false, trustedFreshSource = false
            )
        )
    }

    @Test
    fun widgetFreshnessAcceptsPlaceholderThenSameMinuteData() {
        // The widget re-renders its placeholder after APPWIDGET_UPDATE; the next data
        // frame is the server response even when the minute-resolution clock is equal.
        assertTrue(isFreshWidgetUpdate("10:24", "10:24", sawPlaceholderAfterTrigger = true))
        // Without the placeholder, an unchanged clock means a stale repaint.
        assertFalse(isFreshWidgetUpdate("10:24", "10:24", sawPlaceholderAfterTrigger = false))
        // Clock advanced -> genuine refresh even if the placeholder was missed.
        assertTrue(isFreshWidgetUpdate("10:24", "10:25", sawPlaceholderAfterTrigger = false))
        // No cached frame captured -> any timestamped frame counts as new.
        assertTrue(isFreshWidgetUpdate(null, "10:24", sawPlaceholderAfterTrigger = false))
        // Blank timestamp -> never fresh.
        assertFalse(isFreshWidgetUpdate("10:24", "  ", sawPlaceholderAfterTrigger = true))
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
