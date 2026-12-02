package dev.youdroid.mobideck.platform.relay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.youdroid.mobideck.MobiDeckApplication
import dev.youdroid.mobideck.R
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import dev.youdroid.mobideck.domain.remote.TransferLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while the phone routes a transfer between computers, so routing goes on
 * when MobiDeck is in the background (foreground service type `dataSync`). Its notification shows
 * only a name ("report.pdf", "3 files", "Clipboard") and a percentage — never file contents or
 * clipboard text. It stops itself as soon as nothing is running.
 */
class RelayTransferService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null

    private val relay: ComputerRelay get() = (application as MobiDeckApplication).container.relay

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val summary = TransferSummary.of(relay.transfers.value)
        if (summary == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(summary), foregroundType())
        if (watching == null) watching = scope.launch { followTransfers() }
        return START_NOT_STICKY
    }

    private suspend fun followTransfers() {
        relay.transfers.map(TransferSummary::of).distinctUntilChanged().collect { summary ->
            if (summary == null) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else if (NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(summary))
            }
        }
    }

    /** Android 15+: `dataSync` has a daily time limit. Stop cleanly; routing continues while the app is open. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(summary: TransferSummary): Notification {
        ensureChannel(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle(summary.title(this))
            .setContentText(getString(R.string.relay_notification_percent, summary.percent))
            .setProgress(PERCENT_MAX, summary.percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(packageManager.getLaunchIntentForPackage(packageName)?.let(::launchIntent))
            .build()
    }

    /** Tapping the notification brings MobiDeck back (no extras, no data: nothing to trust). */
    private fun launchIntent(intent: Intent): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0

    companion object {
        private const val CHANNEL_ID = "relay-transfers"
        private const val NOTIFICATION_ID = 16
        private const val PERCENT_MAX = 100

        /**
         * Starts the service for a transfer that just began. Android 12+ refuses to start a foreground
         * service from the background; then routing simply continues for as long as the process lives.
         */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, RelayTransferService::class.java))
            } catch (_: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (API 31+) is an IllegalStateException.
            } catch (_: SecurityException) {
                // A missing foreground-service permission must never crash routing.
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.relay_notification_channel), NotificationManager.IMPORTANCE_LOW)
            manager.createNotificationChannel(channel)
        }
    }
}

/** What the notification shows: one label for all running transfers and their combined percentage. */
internal data class TransferSummary(val label: TransferLabel?, val count: Int, val percent: Int) {

    fun title(context: Context): String = when {
        count > 1 -> context.resources.getQuantityString(R.plurals.relay_transfer_count, count, count)
        else -> when (val single = label) {
            is TransferLabel.File -> single.name
            is TransferLabel.Files -> context.resources.getQuantityString(R.plurals.relay_file_count, single.count, single.count)
            TransferLabel.Clipboard, null -> context.getString(R.string.relay_clipboard_label)
        }
    }

    companion object {
        fun of(transfers: List<RelayTransfer>): TransferSummary? {
            val running = transfers.filter { it.isRunning }
            if (running.isEmpty()) return null
            val total = running.sumOf { it.totalBytes }
            val received = running.sumOf { it.receivedBytes }
            val percent = if (total > 0) (received * PERCENT / total).toInt().coerceIn(0, PERCENT) else 0
            return TransferSummary(running.first().label, running.size, percent)
        }

        private const val PERCENT = 100
    }
}
