package com.example.data.processing

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

/**
 * Builds and updates live DocVault background processing notifications.
 * Strictly privacy-safe: displays filenames, page counts, and summary stats—never extracted text.
 */
object ProcessingNotificationHelper {

    const val ONGOING_CHANNEL_ID = "docvault_processing_ongoing"
    const val SUMMARY_CHANNEL_ID = "docvault_processing_summary"
    const val ONGOING_NOTIFICATION_ID = 4101
    const val SUMMARY_NOTIFICATION_ID = 4102
    const val EXTRA_OPEN_PROCESSING_HISTORY = "extra_open_processing_history"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val ongoingChannel = NotificationChannel(
            ONGOING_CHANNEL_ID,
            "Document processing",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows live progress while DocVault extracts text in the background."
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }

        val summaryChannel = NotificationChannel(
            SUMMARY_CHANNEL_ID,
            "Processing complete",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifies you when background document processing completes or encounters errors."
        }

        manager.createNotificationChannel(ongoingChannel)
        manager.createNotificationChannel(summaryChannel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun buildOngoingNotification(
        context: Context,
        activeDocumentTitle: String,
        currentDocNumber: Int,
        totalDocs: Int,
        currentPage: Int,
        totalPages: Int,
        overallPercent: Int,
        completedCount: Int
    ): Notification {
        ensureChannels(context)
        val clampedPercent = overallPercent.coerceIn(0, 100)
        val safeDocNum = currentDocNumber.coerceAtLeast(1)
        val safeTotalDocs = totalDocs.coerceAtLeast(safeDocNum)

        val progressLine = buildString {
            append("Document $safeDocNum of $safeTotalDocs")
            if (totalPages > 0) {
                append(" · Page ${currentPage.coerceAtMost(totalPages)} of $totalPages")
            }
        }
        val detailLine = buildString {
            append(progressLine)
            append("\n$completedCount / $safeTotalDocs completed ($clampedPercent% overall)")
        }

        return NotificationCompat.Builder(context, ONGOING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_docvault)
            .setContentTitle("Processing your documents")
            .setContentText("Processing $activeDocumentTitle")
            .setSubText("$clampedPercent%")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Processing $activeDocumentTitle\n$detailLine"))
            .setProgress(100, clampedPercent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(createOpenHistoryIntent(context))
            .addAction(0, "Cancel", createCancelIntent(context))
            .addAction(0, "Open", createOpenHistoryIntent(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun showSummaryNotification(
        context: Context,
        completedCount: Int,
        failedCount: Int,
        cancelledCount: Int
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val total = completedCount + failedCount + cancelledCount
        val (title, body) = when {
            cancelledCount > 0 && completedCount == 0 && failedCount == 0 ->
                "Document processing cancelled" to "$cancelledCount document(s) cancelled. Originals remain safe in DocVault."
            failedCount > 0 && completedCount > 0 ->
                "Processing finished with errors" to "$completedCount completed, $failedCount failed. Tap to review and retry."
            failedCount > 0 ->
                "Processing failed" to "$failedCount document(s) could not be extracted. Tap to view error details and retry."
            cancelledCount > 0 ->
                "Processing stopped" to "$completedCount completed, $cancelledCount cancelled."
            total == 1 ->
                "1 document processed successfully" to "Text extracted and indexed for offline search."
            else ->
                "$completedCount documents processed successfully" to "All files extracted and indexed for offline search."
        }

        val notification = NotificationCompat.Builder(context, SUMMARY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_docvault)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(createOpenHistoryIntent(context))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(SUMMARY_NOTIFICATION_ID, notification)
        }
    }

    fun notifyOngoingIfPermitted(context: Context, notification: Notification) {
        if (!hasNotificationPermission(context)) return
        runCatching {
            NotificationManagerCompat.from(context).notify(ONGOING_NOTIFICATION_ID, notification)
        }
    }

    fun clearOngoing(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(ONGOING_NOTIFICATION_ID)
        }
    }

    private fun createOpenHistoryIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PROCESSING_HISTORY, true)
        }
        return PendingIntent.getActivity(
            context,
            1001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createCancelIntent(context: Context): PendingIntent {
        val intent = Intent(context, CancelProcessingReceiver::class.java).apply {
            action = CancelProcessingReceiver.ACTION_CANCEL_PROCESSING
        }
        return PendingIntent.getBroadcast(
            context,
            1002,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
