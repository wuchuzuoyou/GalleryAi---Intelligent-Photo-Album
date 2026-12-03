package com.galleryai.film

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.galleryai.MainActivity

internal class FilmExportNotifications(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private fun ensureChannel() {
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "胶片显影导出", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
    }

    fun running(title: String, progress: FilmExportProgress, taskId: String, focusVersion: Int): Notification {
        val builder = base(title, progress.text)
            .setOngoing(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (progress.canCancel) {
            val intent = Intent(context, FilmExportService::class.java)
                .setAction(FilmExportService.ACTION_CANCEL)
                .setData(Uri.fromParts("galleryai-film-export", taskId, null))
            builder.addAction(
                Notification.Action.Builder(
                    null, "取消导出", PendingIntent.getService(context, 0, intent, pendingFlags),
                ).build(),
            )
        }
        val extras = Bundle()
        if (Build.VERSION.SDK_INT >= 36) {
            extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
            val style = Notification.ProgressStyle()
                .setProgressSegments(listOf(Notification.ProgressStyle.Segment(100).setColor(Color.rgb(46, 125, 91))))
                .setProgress(progress.percent)
            builder.setStyle(style).setShortCriticalText(progress.compactText)
        } else {
            builder.setProgress(100, progress.percent, false)
        }
        runCatching { HyperIsland.attach(extras, context, focusVersion, title, progress) }
        return builder.addExtras(extras).build()
    }

    fun update(id: Int, notification: Notification) = manager.notify(id, notification)

    fun clearPreviousResult() = manager.cancel(RESULT_ID)

    fun result(title: String, text: String, saved: Uri?) {
        val builder = base(title, text).setAutoCancel(true)
        if (saved != null) {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(saved, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (view.resolveActivity(context.packageManager) != null) {
                builder.setContentIntent(PendingIntent.getActivity(context, 1, view, pendingFlags))
            }
        }
        manager.notify(RESULT_ID, builder.build())
    }

    private fun base(title: String, text: String): Notification.Builder {
        ensureChannel()
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, pendingFlags))
    }

    companion object {
        private const val RESULT_ID = 4202
        private const val CHANNEL = "film_export"
    }
}
