package com.nihil.music.feature.downloader

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.nihil.music.NihilMusicApp
import com.nihil.music.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

@AndroidEntryPoint
class DownloadService : Service() {

    @Inject
    lateinit var downloadManager: DownloadManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Long>(Channel.UNLIMITED)
    private val stateLock = Any()
    private var pendingCount = 0
    private var notificationManager: NotificationManager? = null
    // Run 1 heavy download/conversion at a time to prevent CPU spikes and overheating
    private val concurrency = Semaphore(1)

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        startForegroundSafely(buildNotification("Nihil Music", "Подготовка загрузки...", 0, true))
        scope.launch {
            for (jobId in queue) {
                val worker = launch {
                    try {
                        concurrency.withPermit {
                            if (!downloadManager.isCancelled(jobId)) {
                                downloadManager.executeJob(jobId) { title, message, progress ->
                                    if (progress >= 100) {
                                        postCompletionNotification(title, message)
                                    } else {
                                        updateNotification(title, message, progress, ongoing = true)
                                    }
                                }
                            }
                        }
                    } finally {
                        val shouldStop = synchronized(stateLock) {
                            pendingCount = (pendingCount - 1).coerceAtLeast(0)
                            pendingCount == 0
                        }
                        if (shouldStop) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
                downloadManager.registerActiveJob(jobId, worker)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val jobId = if (intent?.action == ACTION_START_JOB) {
            intent.getLongExtra(EXTRA_JOB_ID, -1L)
        } else {
            -1L
        }
        if (jobId > 0L) {
            synchronized(stateLock) {
                pendingCount++
            }
            queue.trySend(jobId)
        } else {
            val shouldStop = synchronized(stateLock) { pendingCount == 0 }
            if (shouldStop) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundSafely(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification(title: String, message: String, progress: Int, ongoing: Boolean) {
        notificationManager?.notify(NOTIF_ID, buildNotification(title, message, progress, ongoing))
    }

    private fun postCompletionNotification(title: String, message: String) {
        val notif = NotificationCompat.Builder(this, NihilMusicApp.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        notificationManager?.notify(SUMMARY_NOTIF_ID, notif)
    }

    private fun buildNotification(title: String, text: String, progress: Int, ongoing: Boolean): Notification {
        return NotificationCompat.Builder(this, NihilMusicApp.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setProgress(100, progress.coerceIn(0, 100), progress <= 0 && ongoing)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        queue.close()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_JOB = "com.nihil.music.action.START_DOWNLOAD"
        const val EXTRA_JOB_ID = "extra_job_id"
        private const val NOTIF_ID = 4042
        private const val SUMMARY_NOTIF_ID = 4043
    }
}
