package com.example.timealarm

import java.util.Calendar
import java.util.Locale

const val PREFS = "time_alarm_prefs"
const val KEY_MASTER_ON = "master_on"
const val KEY_ALARMS_JSON = "alarms_json"
const val KEY_SPEECH_RATE = "speech_rate"
const val KEY_VOICE_NAME = "voice_name"
const val KEY_SKIP_CALLS = "skip_calls"
const val KEY_SPEAK_LABEL = "speak_label"
const val EXTRA_ALARM_ID = "alarm_id"
const val EXTRA_SCHEDULED_AT = "scheduled_at"
const val ACTION_STOP_SPEAKING = "com.example.timealarm.ACTION_STOP_SPEAKING"

const val ALL_DAYS_MASK = 127 // bits 0..6 for Sun..Sat (Calendar.SUNDAY=1 .. Calendar.SATURDAY=7)
const val WEEKDAYS_MASK = 62  // Mon..Fri (bits 1..5)

enum class RepeatMode {
    START_ALIGNED,
    CLOCK_ALIGNED
}

data class VoiceAlarm(
    val id: Int,
    val label: String,
    val intervalMinutes: Int,
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int,
    val endMinute: Int,
    val repeatMode: RepeatMode = RepeatMode.START_ALIGNED,
    val daysMask: Int = ALL_DAYS_MASK,
    val enabled: Boolean = true
) {
    fun formatWindow(): String =
        String.format(Locale.US, "%02d:%02d - %02d:%02d", startHour, startMinute, endHour, endMinute)

    fun formatInterval(): String = when {
        intervalMinutes % 60 == 0 && intervalMinutes >= 60 -> {
            val hrs = intervalMinutes / 60
            if (hrs == 1) "Every 1 hour" else "Every $hrs hours"
        }
        intervalMinutes == 1 -> "Every 1 minute"
        else -> "Every $intervalMinutes minutes"
    }

    fun formatDays(): String {
        val mask = if (daysMask == 0) ALL_DAYS_MASK else daysMask
        if (mask == ALL_DAYS_MASK) return "Every day"
        if (mask == WEEKDAYS_MASK) return "Mon-Fri"
        val names = listOf(
            Calendar.MONDAY to "Mon",
            Calendar.TUESDAY to "Tue",
            Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu",
            Calendar.FRIDAY to "Fri",
            Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun"
        )
        return names.filter { (dow, _) -> isDayActive(dow) }.joinToString(", ") { it.second }
    }

    fun isDayActive(calendarDayOfWeek: Int): Boolean {
        val effectiveMask = if (daysMask == 0) ALL_DAYS_MASK else daysMask
        val bit = 1 shl (calendarDayOfWeek - 1)
        return (effectiveMask and bit) != 0
    }
}

object AlarmScheduleCalculator {
    fun computeNextTriggerMillis(alarm: VoiceAlarm, nowMillis: Long): Long? {
        val interval = alarm.intervalMinutes.coerceAtLeast(1)
        val stepMs = interval * 60_000L
        val startMins = alarm.startHour * 60 + alarm.startMinute
        val endMins = alarm.endHour * 60 + alarm.endMinute

        val todayMidnight = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        for (dayOffset in -1..7) {
            val windowStart = (todayMidnight.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, alarm.startHour)
                set(Calendar.MINUTE, alarm.startMinute)
            }
            if (!alarm.isDayActive(windowStart.get(Calendar.DAY_OF_WEEK))) continue

            val windowEnd = (todayMidnight.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, alarm.endHour)
                set(Calendar.MINUTE, alarm.endMinute)
            }
            if (endMins < startMins) {
                windowEnd.add(Calendar.DAY_OF_YEAR, 1)
            } else if (endMins == startMins) {
                windowEnd.add(Calendar.DAY_OF_YEAR, 1)
                windowEnd.timeInMillis -= 1L
            }

            val startMs = windowStart.timeInMillis
            val endMs = windowEnd.timeInMillis

            val candidateMs = when (alarm.repeatMode) {
                RepeatMode.START_ALIGNED -> {
                    when {
                        nowMillis < startMs -> startMs
                        nowMillis <= endMs -> {
                            val elapsed = nowMillis - startMs
                            val k = (elapsed / stepMs) + 1L
                            startMs + k * stepMs
                        }
                        else -> Long.MAX_VALUE
                    }
                }
                RepeatMode.CLOCK_ALIGNED -> {
                    val refMs = maxOf(nowMillis, startMs - 1L)
                    val refCal = Calendar.getInstance().apply {
                        timeInMillis = refMs
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    val minsOfDay = refCal.get(Calendar.HOUR_OF_DAY) * 60 + refCal.get(Calendar.MINUTE)
                    val nextSlotMins = ((minsOfDay / interval) + 1) * interval
                    refCal.set(Calendar.HOUR_OF_DAY, 0)
                    refCal.set(Calendar.MINUTE, 0)
                    refCal.add(Calendar.MINUTE, nextSlotMins)
                    refCal.timeInMillis
                }
            }

            if (candidateMs in (nowMillis + 1L)..endMs) {
                return candidateMs
            }
        }
        return null
    }

    fun isInsideWindow(timeMillis: Long, alarm: VoiceAlarm, graceMinutes: Int = 0): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = timeMillis }
        val currentMins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val startMins = alarm.startHour * 60 + alarm.startMinute
        val endMins = alarm.endHour * 60 + alarm.endMinute

        if (startMins == endMins) {
            return alarm.isDayActive(cal.get(Calendar.DAY_OF_WEEK))
        }

        val todayActive = alarm.isDayActive(cal.get(Calendar.DAY_OF_WEEK))
        val prevCal = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        val prevDayActive = alarm.isDayActive(prevCal.get(Calendar.DAY_OF_WEEK))

        return if (startMins < endMins) {
            todayActive && currentMins in startMins..(endMins + graceMinutes)
        } else {
            val inLatePart = todayActive && currentMins >= startMins
            val inEarlyPart = prevDayActive && currentMins <= (endMins + graceMinutes)
            inLatePart || inEarlyPart
        }
    }
}
