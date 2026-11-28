package com.example.timealarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MAX_STALE_ALARM_MS = 10 * 60_000L
private const val SERVICE_TIMEOUT_MS = 15_000L
private const val WAKELOCK_TIMEOUT_MS = 20_000L

object AlarmStorage {
    fun loadAlarms(context: Context): MutableList<VoiceAlarm> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ALARMS_JSON, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<VoiceAlarm>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val mode = when (o.optString("repeatMode", "")) {
                    RepeatMode.START_ALIGNED.name -> RepeatMode.START_ALIGNED
                    RepeatMode.CLOCK_ALIGNED.name -> RepeatMode.CLOCK_ALIGNED
                    else -> if (o.optBoolean("clockAligned", true)) {
                        RepeatMode.CLOCK_ALIGNED
                    } else {
                        RepeatMode.START_ALIGNED
                    }
                }
                list.add(
                    VoiceAlarm(
                        id = o.getInt("id"),
                        label = o.optString("label", "Alarm ${i + 1}"),
                        intervalMinutes = o.getInt("intervalMinutes"),
                        startHour = o.getInt("startHour"),
                        startMinute = o.getInt("startMinute"),
                        endHour = o.getInt("endHour"),
                        endMinute = o.getInt("endMinute"),
                        repeatMode = mode,
                        daysMask = o.optInt("daysMask", ALL_DAYS_MASK).let {
                            if (it == 0) ALL_DAYS_MASK else it
                        },
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveAlarms(context: Context, alarms: List<VoiceAlarm>) {
        val arr = JSONArray()
        for (a in alarms) {
            arr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("label", a.label)
                    put("intervalMinutes", a.intervalMinutes)
                    put("startHour", a.startHour)
                    put("startMinute", a.startMinute)
                    put("endHour", a.endHour)
                    put("endMinute", a.endMinute)
                    put("repeatMode", a.repeatMode.name)
                    put("clockAligned", a.repeatMode == RepeatMode.CLOCK_ALIGNED)
                    put("daysMask", a.daysMask)
                    put("enabled", a.enabled)
                }
            )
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

    fun scheduleNext(
        context: Context,
        alarm: VoiceAlarm,
        afterMillis: Long = System.currentTimeMillis()
    ) {
        val masterOn = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_MASTER_ON, true)
        if (!masterOn || !alarm.enabled) {
            cancel(context, alarm.id)
            return
        }

        val nextMillis = computeNextTriggerMillis(alarm, afterMillis) ?: run {
            cancel(context, alarm.id)
            return
        }

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_SCHEDULED_AT, nextMillis)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            alarm.id,
            intent,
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
            context,
            alarmId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pi)
    }

    fun computeNextTriggerMillis(alarm: VoiceAlarm, nowMillis: Long): Long? =
        AlarmScheduleCalculator.computeNextTriggerMillis(alarm, nowMillis)
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_MASTER_ON, true)) return

        val alarmId = intent?.getIntExtra(EXTRA_ALARM_ID, -1) ?: -1
        val alarm = AlarmStorage.loadAlarms(context).firstOrNull { it.id == alarmId } ?: return
        if (!alarm.enabled) return

        val now = System.currentTimeMillis()
        val scheduledAt = intent?.getLongExtra(EXTRA_SCHEDULED_AT, 0L) ?: 0L
        val nextAfter = maxOf(now, scheduledAt) + 1_000L
        AlarmScheduler.scheduleNext(context, alarm, nextAfter)

        if (scheduledAt > 0L && now - scheduledAt > MAX_STALE_ALARM_MS) {
            return
        }

        val inWindow = if (scheduledAt > 0L) {
            AlarmScheduleCalculator.isInsideWindow(scheduledAt, alarm)
        } else {
            AlarmScheduleCalculator.isInsideWindow(now, alarm, graceMinutes = 2)
        }

        if (inWindow) {
            val serviceIntent = Intent(context, SpeakTimeService::class.java).apply {
                putExtra("alarm_label", alarm.label)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
            } catch (_: Exception) {
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) {
            AlarmScheduler.syncAll(context)
        }
    }
}

class SpeakTimeService : Service(), TextToSpeech.OnInitListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var utteranceSeq = 0L
    private val pendingMessages = ArrayDeque<String>()
    private val activeUtterances = mutableSetOf<String>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: Any? = null

    private val speechAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private val timeoutRunnable = Runnable {
        stopSelf()
    }

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STOP_SPEAKING) {
                pendingMessages.clear()
                activeUtterances.clear()
                tts?.stop()
                stopSelf()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        acquireWakeLock()
        startForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stopReceiver, IntentFilter(ACTION_STOP_SPEAKING), Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(stopReceiver, IntentFilter(ACTION_STOP_SPEAKING))
        }
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        resetSafetyTimeout()

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SKIP_CALLS, true) && isInCall()) {
            if (activeUtterances.isEmpty() && pendingMessages.isEmpty()) {
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val alarmLabel = intent?.getStringExtra("alarm_label").orEmpty().trim()
        val speakLabel = prefs.getBoolean(KEY_SPEAK_LABEL, true)
        val timeText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        val prefix = if (speakLabel && alarmLabel.isNotBlank()) "$alarmLabel. " else ""
        val message = "${prefix}The time is $timeText"

        if (ttsReady) {
            speakMessage(message)
        } else {
            pendingMessages.addLast(message)
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TimeAlarm:SpeakLock").apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    private fun resetSafetyTimeout() {
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.postDelayed(timeoutRunnable, SERVICE_TIMEOUT_MS)
    }

    private fun startForegroundNotification() {
        val channelId = "voice_alarm_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Voice Time Alarm",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
                .setContentTitle("Time Voice Alarm")
                .setContentText("Speaking current time...")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Time Voice Alarm")
                .setContentText("Speaking current time...")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .build()
        }
        startForeground(2001, notification)
    }

    override fun onInit(status: Int) {
        mainHandler.post {
            if (status != TextToSpeech.SUCCESS) {
                stopSelf()
                return@post
            }
            val engine = tts ?: run {
                stopSelf()
                return@post
            }

            engine.setAudioAttributes(speechAttributes)
            engine.language = Locale.getDefault()
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    mainHandler.post { onUtteranceFinished(utteranceId) }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { onUtteranceFinished(utteranceId) }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    mainHandler.post { onUtteranceFinished(utteranceId) }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    mainHandler.post { onUtteranceFinished(utteranceId) }
                }
            })

            ttsReady = true
            if (pendingMessages.isEmpty()) {
                stopSelf()
                return@post
            }
            while (pendingMessages.isNotEmpty()) {
                speakMessage(pendingMessages.removeFirst())
            }
        }
    }

    private fun speakMessage(message: String) {
        val engine = tts ?: run {
            stopSelf()
            return
        }
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        engine.setSpeechRate(prefs.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 2.0f))

        val savedVoice = prefs.getString(KEY_VOICE_NAME, null)
        if (savedVoice.isNullOrEmpty()) {
            engine.defaultVoice?.let { engine.voice = it }
        } else {
            engine.voices?.firstOrNull { it.name == savedVoice }?.let { engine.voice = it }
        }

        requestAudioFocus()
        utteranceSeq++
        val id = "time_alarm_$utteranceSeq"
        activeUtterances.add(id)

        val result = engine.speak(message, TextToSpeech.QUEUE_ADD, null, id)
        if (result == TextToSpeech.ERROR) {
            onUtteranceFinished(id)
        }
    }

    private fun onUtteranceFinished(utteranceId: String?) {
        if (utteranceId != null) {
            activeUtterances.remove(utteranceId)
        }
        if (activeUtterances.isEmpty() && pendingMessages.isEmpty()) {
            abandonAudioFocus()
            stopSelf()
        }
    }

    private fun isInCall(): Boolean {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return false
        return am.mode == AudioManager.MODE_IN_CALL ||
            am.mode == AudioManager.MODE_IN_COMMUNICATION ||
            am.mode == AudioManager.MODE_RINGTONE
    }

    private fun requestAudioFocus() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest != null) return
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(speechAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { }
                .build()
            if (am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusRequest = req
            }
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun abandonAudioFocus() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest as? AudioFocusRequest ?: return
            am.abandonAudioFocusRequest(req)
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(stopReceiver)
        } catch (_: IllegalArgumentException) {
        }
        abandonAudioFocus()
        tts?.shutdown()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
