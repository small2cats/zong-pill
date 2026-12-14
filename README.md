<div align="center">

# ZongPill

**A live 2×1 Android Quick Settings pill that shows your remaining mobile data, package expiry, and prepaid credit right in your notification shade — even when mobile data is OFF.**

[![Android CI](https://github.com/small2cats/zong-pill/actions/workflows/ci.yml/badge.svg)](https://github.com/small2cats/zong-pill/actions/workflows/ci.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%20%2F%20Material%203-7F52FF.svg)](app/build.gradle.kts)
[![Release](https://img.shields.io/github/v/release/small2cats/zong-pill?label=Download%20APK&color=2EA44F)](https://github.com/small2cats/zong-pill/releases/latest)

[**Download Latest APK (~1.9 MB)**](https://github.com/small2cats/zong-pill/releases/latest) · [**Architecture**](docs/ARCHITECTURE.md)

</div>

---

## Why This Exists

On Android, checking your remaining prepaid mobile data on **Zong 4G** (Pakistan) normally forces you into three bad options:

1. **Paid USSD codes** (`*102#` / `*222#`) that silently deduct balance on every query.
2. **Opening the heavy My Zong app** every time you want to glance at how many MBs or days remain.
3. **Android's stock Mobile Data tile**, which Android clears to blank/generic labels as soon as Mobile Data is turned off (`MobileDataTileMapper` drops `secondaryLabel`).

**ZongPill** replaces the stock Quick Settings tile with a live Material 3 2×1 pill (`ZongTileService`) displaying **remaining MB + expiry countdown + PKR credit** whether data is **ON or OFF**, paired with live `TrafficStats` delta tracking and smart low-data / expiry alerts.

---

## Screenshots

<p align="center">
  <img src="docs/assets/qs_pill.png" alt="ZongPill 2x1 Quick Settings Tile" width="320" />
  &nbsp;&nbsp;&nbsp;
  <img src="docs/assets/dashboard.png" alt="ZongPill Material 3 Detail Sheet" width="320" />
</p>

<p align="center">
  <em>Left: Live 2×1 Quick Settings pill (remaining MB, expiry &amp; credit) &nbsp;|&nbsp; Right: Material 3 dashboard &amp; Smart Alerts</em>
</p>

---

## Key Features

- **Always-Visible 2×1 Quick Settings Pill:** Shows `654 MB · 17d` / `Rs 100 · On` (or `Off` / `Low data`) directly inside Quick Settings; single tap toggles mobile data (`svc data enable/disable` when rooted, or opens Network settings cleanly), long-press (`QS_TILE_PREFERENCES`) opens a floating Material 3 detail dialog.
- **Zero-USSD Headless Widget Bridge (`ZongWidgetBridge`):** Binds a headless `AppWidgetHost` (`HOST_ID = 0x5A4F4E47`) to `com.zong.customercare/.widget.MyZongWidget` to extract live balance, MB, minutes, and SMS silently without opening the My Zong app.
- **Real-Time Traffic Delta Subtraction:** Between background syncs (every 30 min via `WorkManager` or when Quick Settings opens stale >15 min), subtracts live `TrafficStats` mobile bytes (with elapsed-boot reboot guard) so your MB counter ticks down smoothly in real time.
- **SQLite Package Metadata (Root Optional):** Reads `myzong_db` (`user_usage`) via `su -M` on rooted devices (filtering exhausted `0 MB` buckets) for exact package names, total capacity, and expiry timestamps.
- **Smart Cycle-Deduped Alerts (`AlertManager`):** Configurable low-data threshold notifications (`150` / `250` / `500 MB`) plus an `08:30 AM` daily `AlarmManager` same-day expiry warning (`Asia/Karachi`).

---

## Architecture Overview

```mermaid
flowchart LR
    subgraph Sources["Carrier Data Sources"]
        WID["MyZongWidget<br/>(Headless AppWidgetHost)"]
        DB["myzong_db SQLite<br/>(Optional Root su -M)"]
        TS["Android TrafficStats<br/>(Live Mobile RX+TX Delta)"]
    end

    subgraph Core["ZongPill Core"]
        SYNC["ZongSyncRepository +<br/>30m WorkManager / AlarmManager"]
        STORE["StateStore<br/>(Snapshot + Baseline Bytes)"]
        ALERT["AlertManager<br/>(Low MB & Expiry Warnings)"]
    end

    subgraph UI["Quick Settings & Material 3"]
        TILE["ZongTileService<br/>(2×1 QS Pill + Tap Toggle)"]
        DLG["DetailDialogActivity &<br/>MainActivity (Compose)"]
    end

    WID --> SYNC
    DB --> SYNC
    SYNC --> STORE
    TS --> STORE
    STORE --> TILE
    STORE --> DLG
    STORE --> ALERT
```

---

## Setup & Installation

1. **Prerequisites:** Install and log into **My Zong** once on your device.
2. **Install APK:** Download the latest `zong-pill-v1.0.2.apk` from [**Releases**](https://github.com/small2cats/zong-pill/releases/latest) (`Android 12+ / minSdk 31`).
3. **Grant Headless Widget Bind (1-time via ADB, no root needed for widget sync):**
   ```bash
   adb shell appwidget grantbind --package dev.alizard.zongpill --user 0
   adb shell cmd deviceidle whitelist +dev.alizard.zongpill
   ```
   *(Root users with KernelSU / Magisk can also grant superuser access to unlock 1-tap `svc data` toggling and `myzong_db` package expiry reads.)*
4. **Add the Quick Settings Tile:** Open the ZongPill app and tap **Add Quick Settings Pill** (or edit your Quick Settings panel and resize the Zong tile to `2×1`).

---

## Building from Source

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
export ANDROID_HOME=/path/to/Android/Sdk
./gradlew --no-daemon testDebugUnitTest assembleRelease
```

---

## License

Released under the **GNU General Public License v3.0** — see [`LICENSE`](LICENSE).
