package com.localvoice.reminder.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.net.Uri
import android.util.Log
import com.localvoice.reminder.data.ReminderEntity
import com.localvoice.reminder.data.ReminderStatus

/**
 * Планировщик точных будильников через AlarmManager.setExactAndAllowWhileIdle.
 * Молчаливый fallback на неточные будильники запрещён ТЗ.
 */
class ReminderScheduler(private val context: Context) {

    companion object {
        private const val TAG = "ReminderScheduler"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
    }

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    /**
     * Проверяет, выдано ли приложению разрешение SCHEDULE_EXACT_ALARM (Android 12+ / 13+).
     */
    fun canScheduleExactAlarms(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
    }

    /**
     * Создаёт Intent для перехода в системные настройки разрешения точных будильников.
     */
    fun createExactAlarmSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Планирует точный будильник. Возвращает true, если будильник поставлен,
     * или false, если отсутствует разрешение SCHEDULE_EXACT_ALARM (без fallback).
     */
    fun scheduleExact(reminder: ReminderEntity): Boolean {
        if (reminder.status != ReminderStatus.SCHEDULED && reminder.status != ReminderStatus.POSTPONED) {
            cancel(reminder.id)
            return false
        }

        if (!canScheduleExactAlarms()) {
            Log.w(TAG, "Cannot schedule exact alarm: SCHEDULE_EXACT_ALARM permission missing")
            return false
        }

        val triggerAtMillis = reminder.computeAlarmTriggerEpochMs()
        val pendingIntent = buildTriggerPendingIntent(reminder.id)

        return try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
            )
            Log.i(TAG, "Exact alarm scheduled for id=${reminder.id} at $triggerAtMillis")
            true
        } catch (se: SecurityException) {
            Log.e(TAG, "SecurityException scheduling exact alarm", se)
            false
        }
    }

    fun cancel(reminderId: Int) {
        val pendingIntent = buildTriggerPendingIntent(reminderId)
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
        Log.i(TAG, "Cancelled alarm for id=$reminderId")
    }

    private fun buildTriggerPendingIntent(reminderId: Int): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ReminderReceiver.ACTION_TRIGGER_REMINDER
            putExtra(EXTRA_REMINDER_ID, reminderId)
        }
        return PendingIntent.getBroadcast(
            context,
            reminderId, // requestCode = id согласно ТЗ
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
