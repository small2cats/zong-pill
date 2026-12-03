package dev.alizard.zongpill.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.alizard.zongpill.qs.ZongTileService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SyncWorker.schedulePeriodic(context)
            SyncWorker.enqueueImmediate(context)
            ZongTileService.requestTileUpdate(context)
        }
    }
}
