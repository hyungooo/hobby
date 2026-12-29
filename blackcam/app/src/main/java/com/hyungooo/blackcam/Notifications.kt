package com.hyungooo.blackcam

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notifications {
    const val RECORDING_ID = 1
    private const val ALERT_ID = 2
    private const val CHANNEL_RECORDING = "recording"
    private const val CHANNEL_ALERTS = "alerts"

    fun createChannels(context: Context) {
        NotificationManagerCompat.from(context).createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(CHANNEL_RECORDING, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.channel_recording))
                    .setDescription(context.getString(R.string.channel_recording_desc))
                    .setShowBadge(false)
                    .build(),
                NotificationChannelCompat.Builder(CHANNEL_ALERTS, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName(context.getString(R.string.channel_alerts))
                    .setDescription(context.getString(R.string.channel_alerts_desc))
                    .build(),
            ),
        )
    }

    /** 촬영 내내 떠 있는 알림. 실수로 끝나지 않도록 종료 버튼은 두지 않고, 누르면 앱이 열린다. */
    fun recording(context: Context, state: RecorderState): Notification {
        val (title, text) = when {
            state.phase == Phase.SAVING -> R.string.notif_saving_title to null
            state.phase == Phase.STARTING -> R.string.status_starting to null
            state.cameraBlocked -> R.string.notif_blocked_title to R.string.notif_blocked_text
            else -> R.string.notif_recording_title to R.string.notif_recording_text
        }
        // Android 14부터는 진행 중 알림도 밀어서 지울 수 있다. 촬영 사실이 늘 보이도록 다시 띄운다.
        val repost = PendingIntent.getService(
            context,
            0,
            Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_REPOST),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setColor(context.getColor(R.color.record_red))
            .setContentTitle(context.getString(title))
            .setContentText(text?.let(context::getString))
            .setContentIntent(openApp(context))
            .setDeleteIntent(repost)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (state.phase == Phase.RECORDING) {
                    setUsesChronometer(true)
                    setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - state.startedAt))
                } else {
                    setShowWhen(false)
                }
            }
            .build()
    }

    fun alert(context: Context, message: Message) = post(
        context,
        ALERT_ID,
        NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setColor(context.getColor(R.color.record_red))
            .setContentTitle(context.getString(R.string.notif_stopped_title))
            .setContentText(context.getString(message.text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(message.text)))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build(),
    )

    @SuppressLint("MissingPermission") // areNotificationsEnabled()가 POST_NOTIFICATIONS 거부도 걸러 낸다.
    fun post(context: Context, id: Int, notification: Notification) {
        val manager = NotificationManagerCompat.from(context)
        if (manager.areNotificationsEnabled()) manager.notify(id, notification)
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )
}
