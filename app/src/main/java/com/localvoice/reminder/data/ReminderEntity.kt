package com.localvoice.reminder.data

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class ReminderStatus {
    SCHEDULED,
    DONE,
    POSTPONED,
    CANCELLED
}

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val title: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val reminderMinutes: Int = 0,
    val postponedUntilEpochMs: Long? = null,
    val calendarEventId: Long? = null,
    val status: ReminderStatus = ReminderStatus.SCHEDULED,
    val createdAtEpochMs: Long = System.currentTimeMillis()
) {
    /**
     * Момент срабатывания будильника приложения:
     * - для POSTPONED -> postponedUntilEpochMs
     * - для SCHEDULED -> startEpochMs - reminderMinutes * 60_000L
     */
    fun computeAlarmTriggerEpochMs(): Long {
        return if (status == ReminderStatus.POSTPONED && postponedUntilEpochMs != null) {
            postponedUntilEpochMs
        } else {
            startEpochMs - reminderMinutes * 60_000L
        }
    }
}
