package com.chris.mingalarpar.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Explicit, non-exported receiver; stale notification actions cannot cancel a newer alert. */
class SosAcknowledgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        com.taxi.core.core.concurrency.CrashGuard.run("SosAcknowledge") {
            SosRedAlert.acknowledge(context, intent.getStringExtra(SosRedAlert.TOKEN_EXTRA).orEmpty())
        }
    }
}
