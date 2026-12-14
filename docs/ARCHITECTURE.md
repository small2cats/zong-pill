# Architecture Notes — ZongPill

## Problem & Technical Constraints

1. **Carrier API Auth Binding:** `MyZong`'s internal APIs bind user/session credentials to Android Keystore keys tied to `com.zong.customercare`'s UID. Instead of extracting secrets or replaying fragile private endpoints, ZongPill acts as a standard Android `AppWidgetHost` (`HOST_ID = 0x5A4F4E47`) bound to `MyZongWidget` and parses rendered `RemoteViews` text fields.
2. **Stale Legacy Settings & Reboots:** Modern Android multi-SIM / AOSP builds do not reliably mirror cellular state in legacy `Settings.Global["mobile_data"]`; ZongPill resolves `SubscriptionManager` active data `subId` (`mobile_data<subId>`) and falls back to `TelephonyManager.isDataEnabled`. Traffic delta calculation tracks `SystemClock.elapsedRealtime()` so device reboots reset the `TrafficStats` byte baseline safely without negative jumps.
3. **Bucket Filtering:** `MyZong`'s local `user_usage` database retains expired or depleted `0 MB` rows alongside active bundles; `MyZongDbParser` filters for `RemainingResources > 0` before computing totals and earliest/active package expiry.

## Package Structure

- `qs/ZongTileService.kt` — `TileService` lifecycle, `ContentObserver` cellular state listener, stale-check trigger (`> 15 min`), tap toggle, and long-press trampoline (`QS_TILE_PREFERENCES`).
- `sync/ZongWidgetBridge.kt` — Headless `AppWidgetHost` binding, `RemoteViews` traversal, and refresh timeout mutex. The widget only starts its server fetch for `android.appwidget.action.APPWIDGET_UPDATE`; its "Last updated" label is render time (`System.currentTimeMillis()`), so a fresh fetch is detected by the placeholder layout `onUpdate()` pushes after the trigger (or a loading spinner / advanced clock), never by the timestamp alone.
- `sync/MyZongDbParser.kt` & `data/RootShell.kt` — Optional `su -M` mount-namespace read of `myzong_db`.
- `sync/ZongSyncRepository.kt` & `sync/SyncWorker.kt` — Periodic 30-minute `WorkManager` sync and live `TrafficStats` interpolation.
- `alerts/AlertManager.kt` — Cycle-deduplicated low-data alerts and daily `08:30 AM` `Asia/Karachi` expiry notifications.
- `ui/` — Jetpack Compose Material 3 setup dashboard (`MainActivity`), floating Quick Settings long-press sheet (`DetailDialogActivity`), and shared theme (`ZongTheme`).
