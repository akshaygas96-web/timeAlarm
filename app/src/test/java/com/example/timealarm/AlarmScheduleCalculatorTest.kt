package com.example.timealarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.Calendar

class AlarmScheduleCalculatorTest {
    private fun cal(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Calendar =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }

    @Test
    fun startAlignedHourlyFrom930To2130FiresAtHalfPastEveryHour() {
        val alarm = VoiceAlarm(
            id = 1,
            label = "Hourly",
            intervalMinutes = 60,
            startHour = 9,
            startMinute = 30,
            endHour = 21,
            endMinute = 30,
            repeatMode = RepeatMode.START_ALIGNED,
            daysMask = ALL_DAYS_MASK,
            enabled = true
        )

        var cursor = cal(2026, Calendar.NOVEMBER, 28, 9, 0).timeInMillis
        val actual = mutableListOf<String>()
        for (i in 0 until 14) {
            val next = AlarmScheduleCalculator.computeNextTriggerMillis(alarm, cursor)
                ?: throw AssertionError("Expected non-null trigger")
            val c = Calendar.getInstance().apply { timeInMillis = next }
            actual.add("${c.get(Calendar.DAY_OF_MONTH)}-${c.get(Calendar.HOUR_OF_DAY)}:${c.get(Calendar.MINUTE)}")
            cursor = next + 1_000L        }

        assertEquals(
            listOf(
                "28-9:30", "28-10:30", "28-11:30", "28-12:30",
                "28-13:30", "28-14:30", "28-15:30", "28-16:30",
                "28-17:30", "28-18:30", "28-19:30", "28-20:30",
                "28-21:30", "29-9:30"
            ),
            actual
        )
    }

    @Test
    fun clockAlignedFiresOnWallClockSlots() {
        val alarm = VoiceAlarm(
            id = 2,
            label = "Clock 15m",
            intervalMinutes = 15,
            startHour = 9,
            startMinute = 15,
            endHour = 15,
            endMinute = 30,
            repeatMode = RepeatMode.CLOCK_ALIGNED,
            daysMask = ALL_DAYS_MASK,
            enabled = true
        )

        val next = AlarmScheduleCalculator.computeNextTriggerMillis(
            alarm,
            cal(2026, Calendar.NOVEMBER, 28, 9, 10).timeInMillis
        )
        assertEquals(cal(2026, Calendar.NOVEMBER, 28, 9, 15).timeInMillis, next)
    }

    @Test
    fun weekdaysOnlySkipsSaturdayAndSunday() {
        val alarm = VoiceAlarm(
            id = 3,
            label = "Market",
            intervalMinutes = 60,
            startHour = 9,
            startMinute = 30,
            endHour = 21,
            endMinute = 30,
            repeatMode = RepeatMode.START_ALIGNED,
            daysMask = WEEKDAYS_MASK,
            enabled = true
        )

        val friNight = cal(2026, Calendar.NOVEMBER, 27, 21, 35).timeInMillis
        val next = AlarmScheduleCalculator.computeNextTriggerMillis(alarm, friNight)
        assertEquals(cal(2026, Calendar.NOVEMBER, 30, 9, 30).timeInMillis, next)
    }

    @Test
    fun overnightWindowHandlesMidnightCrossing() {
        val alarm = VoiceAlarm(
            id = 4,
            label = "Night",
            intervalMinutes = 60,
            startHour = 22,
            startMinute = 0,
            endHour = 2,
            endMinute = 0,
            repeatMode = RepeatMode.START_ALIGNED,
            daysMask = ALL_DAYS_MASK,
            enabled = true
        )

        val at0030 = cal(2026, Calendar.NOVEMBER, 28, 0, 30).timeInMillis
        val next = AlarmScheduleCalculator.computeNextTriggerMillis(alarm, at0030)
        assertEquals(cal(2026, Calendar.NOVEMBER, 28, 1, 0).timeInMillis, next)
    }
}
