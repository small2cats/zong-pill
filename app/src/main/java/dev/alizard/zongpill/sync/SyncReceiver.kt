package dev.alizard.zongpill.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SyncReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            ACTION_SYNC_NOW -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        ZongSyncRepository.refresh(
                            context.applicationContext,
                            allowNetwork = true,
                            force = true
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_MORNING_EXPIRY_CHECK -> {
                SyncWorker.evaluateOfflineExpiryCheck(context)
                SyncWorker.enqueueImmediate(context)
                SyncWorker.scheduleMorningExpiryCheck(context)
            }
        }
    }

    companion object {
        const val ACTION_SYNC_NOW = "dev.alizard.zongpill.ACTION_SYNC_NOW"
        const val ACTION_MORNING_EXPIRY_CHECK = "dev.alizard.zongpill.ACTION_MORNING_EXPIRY_CHECK"
    }
}
