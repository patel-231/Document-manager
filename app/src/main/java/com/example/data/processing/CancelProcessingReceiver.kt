package com.example.data.processing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.DocVaultApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles the "Cancel" action button directly from the live processing notification.
 */
class CancelProcessingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_CANCEL_PROCESSING) return
        val pendingResult = goAsync()
        val app = context.applicationContext as? DocVaultApp
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app?.container?.processingManager?.cancelAll()
                ProcessingNotificationHelper.clearOngoing(context)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_CANCEL_PROCESSING = "com.example.docvault.ACTION_CANCEL_PROCESSING"
    }
}
