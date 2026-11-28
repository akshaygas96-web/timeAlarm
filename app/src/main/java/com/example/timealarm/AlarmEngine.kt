package com.example.timealarm

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

const val PREFS = "time_alarm_prefs"
const val KEY_MASTER_ON = "master_on"
const val KEY_ALARMS_JSON = "alarms_json"
const val KEY_SPEECH_RATE = "speech_rate"
const val KEY_VOICE_NAME = "voice_name"
const val EXTRA_ALARM_ID = "alarm_id"

data class VoiceAlarm(
    val id: Int,
    val label: String,
    val intervalMinutes: Int,
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int,
    val endMinute: Int,
    val clockAligned: Boolean,
    val enabled: Boolean
) {
    fun formatWindow(): String =
        String.format(Locale.US, "%02d:%02d - %02d:%02d", startHour, startMinute, endHour, endMinute)
}

object AlarmStorage {
    fun loadAlarms(context: Context): MutableList<VoiceAlarm> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ALARMS_JSON, null) ?: return mutableListOf()
        val arr = JSONArray(raw)
        val list = mutableListOf<VoiceAlarm>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                VoiceAlarm(
                    id = o.getInt("id"),
                    label = o.optString("label", "Alarm ${i + 1}"),
                    intervalMinutes = o.getInt("intervalMinutes"),
                    startHour = o.getInt("startHour"),
                    startMinute = o.getInt("startMinute"),
                    endHour = o.getInt("endHour"),
                    endMinute = o.getInt("endMinute"),
                    clockAligned = o.optBoolean("clockAligned", true),
                    enabled = o.optBoolean("enabled", true)
                )
            )
        }
        return list
    }

    fun saveAlarms(context: Context, alarms: List<VoiceAlarm>) {
        val arr = JSONArray()
        for (a in alarms) {
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("label", a.label)
                put("intervalMinutes", a.intervalMinutes)
                put("startHour", a.startHour)
                put("startMinute", a.startMinute)
                put("endHour", a.endHour)
                put("endMinute", a.endMinute)
                put("clockAligned", a.clockAligned)
                put("enabled", a.enabled)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ALARMS_JSON, arr.toString())
            .apply()
    }
}

object AlarmScheduler {

    fun syncAll(context: Context) {
        val masterOn = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_MASTER_ON, true)
        val alarms = AlarmStorage.loadAlarms(context)
        for (alarm in alarms) {
            if (masterOn && alarm.enabled) {
                scheduleNext(context, alarm)
            } else {
                cancel(context, alarm.id)
            }
        }
    }

    fun scheduleNext(context: Context, alarm: VoiceAlarm) {
        val masterOn = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_MASTER_ON, true)
        if (!masterOn || !alarm.enabled) {
            cancel(context, alarm.id)
            return
        }

        val nextMillis = computeNextTriggerMillis(alarm, System.currentTimeMillis())
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_ALARM_ID, alarm.id)
        }
        val pi = PendingIntent.getBroadcast(
            context, alarm.id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextMillis, pi)
        } else {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextMillis, pi)
        }
    }

    fun cancel(context: Context, alarmId: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            context, alarmId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pi)
    }

    fun computeNextTriggerMillis(alarm: VoiceAlarm, nowMillis: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (alarm.clockAligned) {
            if (alarm.intervalMinutes >= 60) {
                cal.set(Calendar.MINUTE, 0)
                cal.add(Calendar.HOUR_OF_DAY, 1)
            } else {
                val currentMin = cal.get(Calendar.MINUTE)
                val nextSlot = ((currentMin / alarm.intervalMinutes) + 1) * alarm.intervalMinutes
                cal.add(Calendar.MINUTE, nextSlot - currentMin)
            }
        } else {
            cal.timeInMillis = nowMillis + (alarm.intervalMinutes * 60_000L)
        }

        if (!isInsideWindow(cal, alarm)) {
            val startToday = (cal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, alarm.startHour)
                set(Calendar.MINUTE, alarm.startMinute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (startToday.timeInMillis <= nowMillis) {
                startToday.add(Calendar.DAY_OF_YEAR, 1)
            }
            return startToday.timeInMillis
        }

        return cal.timeInMillis
    }

    fun isInsideWindow(cal: Calendar, alarm: VoiceAlarm): Boolean {
        val currentMins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val startMins = alarm.startHour * 60 + alarm.startMinute
        val endMins = alarm.endHour * 60 + alarm.endMinute

        return when {
            startMins == endMins -> true
            startMins < endMins -> currentMins in startMins..endMins
            else -> currentMins >= startMins || currentMins <= endMins
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_MASTER_ON, true)) return

        val alarmId = intent?.getIntExtra(EXTRA_ALARM_ID, -1) ?: -1
        val alarm = AlarmStorage.loadAlarms(context).firstOrNull { it.id == alarmId } ?: return
        if (!alarm.enabled) return

        AlarmScheduler.scheduleNext(context, alarm)

        if (AlarmScheduler.isInsideWindow(Calendar.getInstance(), alarm)) {
            val serviceIntent = Intent(context, SpeakTimeService::class.java).apply {
                putExtra("alarm_label", alarm.label)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            AlarmScheduler.syncAll(context)
        }
    }
}

class SpeakTimeService : Service(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var alarmLabel: String = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        alarmLabel = intent?.getStringExtra("alarm_label").orEmpty()
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        tts = TextToSpeech(this, this)
    }

    private fun startForegroundNotification() {
        val channelId = "voice_alarm_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Voice Time Alarm", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(this, channelId)
                .setContentTitle("Time Voice Alarm")
                .setContentText("Speaking current time...")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .build()
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(this)
                .setContentTitle("Time Voice Alarm")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .build()
        }
        startForeground(2001, notification)
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            stopSelf()
            return
        }
        val engine = tts ?: return
            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            engine.language = Locale.getDefault()
            engine.setSpeechRate(prefs.getFloat(KEY_SPEECH_RATE, 1.0f))

            val savedVoice = prefs.getString(KEY_VOICE_NAME, null)
            if (!savedVoice.isNullOrEmpty()) {
                engine.voices?.firstOrNull { it.name == savedVoice }?.let { engine.voice = it }
            }

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    stopSelf()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    stopSelf()
                }
            })

            val timeText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            val prefix = if (alarmLabel.isNotBlank()) "$alarmLabel. " else ""
            engine.speak(
                "${prefix}The time is $timeText",
                TextToSpeech.QUEUE_FLUSH,
                null,
                "time_alarm"
            )
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
