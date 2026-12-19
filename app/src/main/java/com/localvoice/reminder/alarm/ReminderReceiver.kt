package com.localvoice.reminder.alarm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.localvoice.reminder.MainActivity
import com.localvoice.reminder.data.ReminderDatabase
import com.localvoice.reminder.data.ReminderEntity
import com.localvoice.reminder.data.ReminderStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Обрабатывает срабатывание будильников и нажатия кнопок в уведомлении:
 * - «Выполнено» -> status = DONE, отмена будильника, закрытие уведомления
 * - «Отложить на 10 мин» -> status = POSTPONED, новый точный будильник на now + 10 мин
 */
class ReminderReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ReminderReceiver"
        const val CHANNEL_ID = "local_voice_reminders_channel"
        const val CHANNEL_NAME = "Голосовые напоминания"

        const val ACTION_TRIGGER_REMINDER = "com.localvoice.reminder.ACTION_TRIGGER_REMINDER"
        const val ACTION_MARK_DONE = "com.localvoice.reminder.ACTION_MARK_DONE"
        const val ACTION_POSTPONE_10M = "com.localvoice.reminder.ACTION_POSTPONE_10M"

        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm")
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val reminderId = intent.getIntExtra(ReminderScheduler.EXTRA_REMINDER_ID, -1)
        if (reminderId == -1) return

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        scope.launch {
            try {
                val dao = ReminderDatabase.getInstance(context).reminderDao()
                val scheduler = ReminderScheduler(context)
                val notificationManager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

                val entity = dao.getById(reminderId) ?: return@launch

                when (action) {
                    ACTION_TRIGGER_REMINDER -> {
                        if (entity.status == ReminderStatus.DONE || entity.status == ReminderStatus.CANCELLED) {
                            return@launch
                        }
                        showReminderNotification(context, notificationManager, entity)
                    }

                    ACTION_MARK_DONE -> {
                        val updated = entity.copy(
                            status = ReminderStatus.DONE,
                            postponedUntilEpochMs = null
                        )
                        dao.update(updated)
                        scheduler.cancel(reminderId)
                        notificationManager.cancel(reminderId)
                        Log.i(TAG, "Reminder $reminderId marked DONE from notification")
                    }

                    ACTION_POSTPONE_10M -> {
                        val now = System.currentTimeMillis()
                        val postponeUntil = now + 10 * 60_000L
                        val updated = entity.copy(
                            status = ReminderStatus.POSTPONED,
                            postponedUntilEpochMs = postponeUntil
                        )
                        dao.update(updated)
                        scheduler.cancel(reminderId)
                        scheduler.scheduleExact(updated)
                        notificationManager.cancel(reminderId)
                        Log.i(TAG, "Reminder $reminderId postponed until $postponeUntil")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling receiver action $action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showReminderNotification(
        context: Context,
        notificationManager: NotificationManager,
        reminder: ReminderEntity
    ) {
        ensureNotificationChannel(notificationManager)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                Log.w(TAG, "POST_NOTIFICATIONS permission not granted, skipping notification")
                return
            }
        }

        val eventTimeText = Instant.ofEpochMilli(reminder.startEpochMs)
            .atZone(ZoneId.systemDefault())
            .format(TIME_FORMATTER)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(ReminderScheduler.EXTRA_REMINDER_ID, reminder.id)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            reminder.id,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val doneIntent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_MARK_DONE
            putExtra(ReminderScheduler.EXTRA_REMINDER_ID, reminder.id)
        }
        val donePendingIntent = PendingIntent.getBroadcast(
            context,
            reminder.id * 10 + 1,
            doneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val postponeIntent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_POSTPONE_10M
            putExtra(ReminderScheduler.EXTRA_REMINDER_ID, reminder.id)
        }
        val postponePendingIntent = PendingIntent.getBroadcast(
            context,
            reminder.id * 10 + 2,
            postponeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val defaultSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(reminder.title)
            .setContentText("Время события: $eventTimeText")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setSound(defaultSoundUri)
            .setAutoCancel(false)
            .setContentIntent(contentPendingIntent)
            .addAction(
                android.R.drawable.checkbox_on_background,
                "Выполнено",
                donePendingIntent
            )
            .addAction(
                android.R.drawable.ic_popup_sync,
                "Отложить на 10 мин",
                postponePendingIntent
            )
            .build()

        notificationManager.notify(reminder.id, notification)
    }

    private fun ensureNotificationChannel(notificationManager: NotificationManager) {
        if (notificationManager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Уведомления локального голосового календаря"
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }
}
