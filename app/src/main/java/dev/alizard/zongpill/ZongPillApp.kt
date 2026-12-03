package dev.alizard.zongpill

import android.app.Application
import dev.alizard.zongpill.alerts.AlertManager
import dev.alizard.zongpill.sync.SyncWorker

class ZongPillApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AlertManager.ensureChannel(this)
        SyncWorker.schedulePeriodic(this)
    }
}
