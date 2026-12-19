package com.localvoice.reminder.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.localvoice.reminder.data.ReminderDatabase
import com.localvoice.reminder.data.ReminderStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Перерегистрирует активные напоминания (SCHEDULED и POSTPONED) после перезагрузки устройства.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        scope.launch {
            try {
                val dao = ReminderDatabase.getInstance(context).reminderDao()
                val scheduler = ReminderScheduler(context)
                val now = System.currentTimeMillis()

                val activeList = dao.getActiveReminders()
                var rescheduledCount = 0

                for (reminder in activeList) {
                    val triggerAt = reminder.computeAlarmTriggerEpochMs()
                    val isFuture = when (reminder.status) {
                        ReminderStatus.SCHEDULED -> triggerAt > now
                        ReminderStatus.POSTPONED -> (reminder.postponedUntilEpochMs ?: 0L) > now
                        else -> false
                    }

                    if (isFuture) {
                        if (scheduler.scheduleExact(reminder)) {
                            rescheduledCount++
                        }
                    }
                }
                Log.i(TAG, "BOOT_COMPLETED: rescheduled $rescheduledCount active reminders")
            } catch (e: Exception) {
                Log.e(TAG, "Error rescheduling alarms on boot", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
