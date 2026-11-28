package com.example.timealarm

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private var tts: TextToSpeech? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var statusView: TextView
    private lateinit var notifyPermBtn: Button
    private lateinit var alarmsBox: LinearLayout
    private var voices: List<Voice> = emptyList()
    private val intervals = listOf(1, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)

        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val scroll = ScrollView(this).apply { fitsSystemWindows = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(root)

        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, pad / 2)
        }
        root.addView(statusView)

        root.addView(
            Switch(this).apply {
                text = "MASTER ALARM SWITCH (All Alarms)"
                textSize = 17f
                isChecked = prefs.getBoolean(KEY_MASTER_ON, true)
                setPadding(0, 0, 0, pad / 3)
                setOnCheckedChangeListener { _, isOn ->
                    prefs.edit().putBoolean(KEY_MASTER_ON, isOn).apply()
                    AlarmScheduler.syncAll(this@MainActivity)
                    renderAlarmList()
                }
            }
        )

        root.addView(
            Switch(this).apply {
                text = "Speak alarm label before time"
                isChecked = prefs.getBoolean(KEY_SPEAK_LABEL, true)
                setPadding(0, pad / 4, 0, pad / 4)
                setOnCheckedChangeListener { _, isOn ->
                    prefs.edit().putBoolean(KEY_SPEAK_LABEL, isOn).apply()
                }
            }
        )

        root.addView(
            Switch(this).apply {
                text = "Mute during phone calls"
                isChecked = prefs.getBoolean(KEY_SKIP_CALLS, true)
                setPadding(0, pad / 4, 0, pad / 2)
                setOnCheckedChangeListener { _, isOn ->
                    prefs.edit().putBoolean(KEY_SKIP_CALLS, isOn).apply()
                }
            }
        )

        root.addView(
            Button(this).apply {
                text = "1. Allow Exact Alarms"
                setOnClickListener { openExactAlarmSettings() }
            }
        )

        root.addView(
            Button(this).apply {
                text = "2. Battery Settings (Unrestricted)"
                setOnClickListener {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        )

        notifyPermBtn = Button(this).apply {
            text = "3. Allow Notifications (Android 13+)"
            visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) View.VISIBLE else View.GONE
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
                }
            }
        }
        root.addView(notifyPermBtn)

        root.addView(
            Button(this).apply {
                text = "+ ADD REPEAT ALARM"
                setOnClickListener { showAlarmDialog(existing = null) }
            }
        )

        alarmsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(alarmsBox)

        val savedRate = prefs.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 2.0f)
        val speedLabel = TextView(this).apply {
            text = "Speech speed: ${String.format(Locale.US, "%.2fx", savedRate)}"
            setPadding(0, pad / 2, 0, 4)
        }
        root.addView(speedLabel)

        root.addView(
            SeekBar(this).apply {
                max = 15
                progress = ((savedRate - 0.5f) * 10).toInt().coerceIn(0, 15)
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                            val r = 0.5f + (v * 0.1f)
                            speedLabel.text = "Speech speed: ${String.format(Locale.US, "%.2fx", r)}"
                            if (fromUser) {
                                prefs.edit().putFloat(KEY_SPEECH_RATE, r).apply()
                            }
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) {}
                        override fun onStopTrackingTouch(sb: SeekBar?) {}
                    }
                )
            }
        )

        root.addView(
            TextView(this).apply {
                text = "Voice:"
                setPadding(0, pad / 2, 0, 4)
            }
        )
        val voiceSpinner = Spinner(this)
        root.addView(voiceSpinner)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, pad / 2, 0, pad)
        }
        btnRow.addView(
            Button(this).apply {
                text = "Test Time Now"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val eng = tts ?: return@setOnClickListener
                    val rate = prefs.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 2.0f)
                    eng.setSpeechRate(rate)
                    val vName = prefs.getString(KEY_VOICE_NAME, null)
                    if (vName.isNullOrEmpty()) {
                        eng.defaultVoice?.let { eng.voice = it }
                    } else {
                        voices.firstOrNull { it.name == vName }?.let { eng.voice = it }
                    }
                    val now = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                    eng.speak("The time is $now", TextToSpeech.QUEUE_FLUSH, null, "test")
                }
            }
        )
        btnRow.addView(
            Button(this).apply {
                text = "Stop"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    tts?.stop()
                    sendBroadcast(Intent(ACTION_STOP_SPEAKING).setPackage(packageName))
                }
            }
        )
        root.addView(btnRow)

        setContentView(scroll)

        if (AlarmStorage.loadAlarms(this).isEmpty()) {
            val def = VoiceAlarm(
                id = 101,
                label = "Market Hours",
                intervalMinutes = 15,
                startHour = 9,
                startMinute = 15,
                endHour = 15,
                endMinute = 30,
                repeatMode = RepeatMode.START_ALIGNED,
                daysMask = WEEKDAYS_MASK,
                enabled = true
            )
            AlarmStorage.saveAlarms(this, listOf(def))
            AlarmScheduler.syncAll(this)
        }

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val eng = tts ?: return@TextToSpeech
                eng.language = Locale.getDefault()
                val loadedVoices = eng.voices
                    ?.filter { !it.isNetworkConnectionRequired }
                    ?.sortedWith(compareBy({ it.locale.displayName }, { it.name }))
                    .orEmpty()

                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    voices = loadedVoices

                    val labels = listOf("System default") + loadedVoices.mapIndexed { i, v ->
                        "${i + 1}. ${v.locale.displayName} (${v.name})"
                    }
                    voiceSpinner.adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_dropdown_item,
                        labels
                    )

                    val saved = prefs.getString(KEY_VOICE_NAME, null)
                    val idx = if (saved.isNullOrEmpty()) {
                        0
                    } else {
                        val match = loadedVoices.indexOfFirst { it.name == saved }
                        if (match >= 0) match + 1 else 0
                    }
                    voiceSpinner.setSelection(idx, false)

                    voiceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                            if (pos == 0) {
                                prefs.edit().remove(KEY_VOICE_NAME).apply()
                            } else {
                                voices.getOrNull(pos - 1)?.let {
                                    prefs.edit().putString(KEY_VOICE_NAME, it.name).apply()
                                }
                            }
                        }

                        override fun onNothingSelected(p: AdapterView<*>?) {}
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
        AlarmScheduler.syncAll(this)
        renderAlarmList()
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.fromParts("package", packageName, null)
                    }
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
            }
        }
    }

    private fun updatePermissionStatus() {
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        val exactOn = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        val notifOn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        }
        statusView.text = "Exact Alarms: ${if (exactOn) "ON" else "OFF (tap 1)"}  •  Notifications: ${if (notifOn) "ON" else "OFF"}"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifyPermBtn.visibility = if (notifOn) View.GONE else View.VISIBLE
        }
    }

    private fun renderAlarmList() {
        alarmsBox.removeAllViews()
        val masterOn = prefs.getBoolean(KEY_MASTER_ON, true)
        val alarms = AlarmStorage.loadAlarms(this)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val cardColor = Color.parseColor(if (isNight) "#1E242B" else "#F2F4F7")

        if (alarms.isEmpty()) {
            alarmsBox.addView(
                TextView(this).apply {
                    text = "No alarms yet. Tap '+ ADD REPEAT ALARM'."
                    setPadding(0, pad, 0, pad)
                }
            )
            return
        }

        val now = System.currentTimeMillis()
        for (alarm in alarms) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(cardColor)
                setPadding(pad, pad, pad, pad)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.setMargins(0, 0, 0, pad / 2)
                layoutParams = lp
            }

            val active = masterOn && alarm.enabled
            val state = if (active) "ACTIVE" else "OFF"
            card.addView(
                Switch(this).apply {
                    text = "${alarm.label} ($state)"
                    textSize = 16f
                    isChecked = alarm.enabled
                    setOnCheckedChangeListener { _, checked ->
                        val list = AlarmStorage.loadAlarms(this@MainActivity).map {
                            if (it.id == alarm.id) it.copy(enabled = checked) else it
                        }
                        AlarmStorage.saveAlarms(this@MainActivity, list)
                        AlarmScheduler.syncAll(this@MainActivity)
                        renderAlarmList()
                    }
                }
            )

            val nextMs = AlarmScheduler.computeNextTriggerMillis(alarm, now)
            val nextStr = if (nextMs != null) formatNextFire(now, nextMs) else "Not scheduled"
            val modeText = when (alarm.repeatMode) {
                RepeatMode.START_ALIGNED ->
                    "Start-aligned from ${String.format(Locale.US, "%02d:%02d", alarm.startHour, alarm.startMinute)}"
                RepeatMode.CLOCK_ALIGNED -> "Clock-aligned"
            }

            val info = listOf(
                "${alarm.formatInterval()} ($modeText)",
                "Window: ${alarm.formatWindow()}  •  ${alarm.formatDays()}",
                "Next Fire: $nextStr"
            ).joinToString("\n")

            card.addView(
                TextView(this).apply {
                    text = info
                    setPadding(0, 6, 0, 8)
                }
            )

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            actions.addView(
                Button(this).apply {
                    text = "Edit"
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { showAlarmDialog(existing = alarm) }
                }
            )
            actions.addView(
                Button(this).apply {
                    text = "Delete"
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Delete alarm?")
                            .setMessage("Remove \"${alarm.label}\"?")
                            .setPositiveButton("Delete") { _, _ ->
                                AlarmScheduler.cancel(this@MainActivity, alarm.id)
                                val left = AlarmStorage.loadAlarms(this@MainActivity)
                                    .filter { it.id != alarm.id }
                                AlarmStorage.saveAlarms(this@MainActivity, left)
                                renderAlarmList()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            )
            card.addView(actions)
            alarmsBox.addView(card)
        }
    }

    private fun formatNextFire(nowMs: Long, nextMs: Long): String {
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val nextCal = Calendar.getInstance().apply { timeInMillis = nextMs }
        val tomorrowCal = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }

        val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(nextMs))
        return when {
            nowCal.get(Calendar.YEAR) == nextCal.get(Calendar.YEAR) &&
                nowCal.get(Calendar.DAY_OF_YEAR) == nextCal.get(Calendar.DAY_OF_YEAR) ->
                "Today $timeStr"
            tomorrowCal.get(Calendar.YEAR) == nextCal.get(Calendar.YEAR) &&
                tomorrowCal.get(Calendar.DAY_OF_YEAR) == nextCal.get(Calendar.DAY_OF_YEAR) ->
                "Tomorrow $timeStr"
            else -> {
                val dayStr = SimpleDateFormat("EEE", Locale.getDefault()).format(Date(nextMs))
                "$dayStr $timeStr"
            }
        }
    }

    private fun intervalLabel(minutes: Int): String = when {
        minutes == 1 -> "Every 1 minute"
        minutes % 60 == 0 && minutes >= 60 -> {
            val h = minutes / 60
            if (h == 1) "Every 1 hour (60m)" else "Every $h hours (${minutes}m)"
        }
        else -> "Every $minutes minutes"
    }

    private fun showAlarmDialog(existing: VoiceAlarm?) {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val labelInput = EditText(this).apply {
            hint = "Label (e.g., Trading, Study, Hourly)"
            setText(existing?.label.orEmpty())
        }
        box.addView(labelInput)

        val defaultIntervalIdx = intervals.indexOf(existing?.intervalMinutes ?: 60).let {
            if (it >= 0) it else intervals.indexOf(60)
        }
        val intervalSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                intervals.map { intervalLabel(it) }
            )
            setSelection(defaultIntervalIdx)
        }
        box.addView(intervalSpinner)

        val startAlignedRb = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Start-aligned (e.g., 9:30, 10:30, 11:30...)"
        }
        val clockAlignedRb = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Clock-aligned (:00, :15, :30, :45)"
        }
        val modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(startAlignedRb)
            addView(clockAlignedRb)
            check(
                if ((existing?.repeatMode ?: RepeatMode.START_ALIGNED) == RepeatMode.START_ALIGNED) {
                    startAlignedRb.id
                } else {
                    clockAlignedRb.id
                }
            )
            setPadding(0, pad / 3, 0, pad / 3)
        }
        box.addView(modeGroup)

        var startH = existing?.startHour ?: 9
        var startM = existing?.startMinute ?: 30
        var endH = existing?.endHour ?: 21
        var endM = existing?.endMinute ?: 30

        box.addView(
            Button(this).apply {
                text = String.format(Locale.US, "Start Time: %02d:%02d", startH, startM)
                setOnClickListener {
                    TimePickerDialog(
                        this@MainActivity,
                        { _, h, m ->
                            startH = h
                            startM = m
                            text = String.format(Locale.US, "Start Time: %02d:%02d", h, m)
                        },
                        startH, startM, true
                    ).show()
                }
            }
        )

        box.addView(
            Button(this).apply {
                text = String.format(Locale.US, "End Time: %02d:%02d", endH, endM)
                setOnClickListener {
                    TimePickerDialog(
                        this@MainActivity,
                        { _, h, m ->
                            endH = h
                            endM = m
                            text = String.format(Locale.US, "End Time: %02d:%02d", h, m)
                        },
                        endH, endM, true
                    ).show()
                }
            }
        )

        val dayItems = listOf(
            Calendar.MONDAY to "Mon",
            Calendar.TUESDAY to "Tue",
            Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu",
            Calendar.FRIDAY to "Fri",
            Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun"
        )
        val initialMask = existing?.daysMask ?: ALL_DAYS_MASK
        val dayCheckBoxes = dayItems.map { (dow, title) ->
            dow to CheckBox(this).apply {
                text = title
                isChecked = (initialMask and (1 shl (dow - 1))) != 0
            }
        }

        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, pad / 3, 0, 4)
        }
        presetsRow.addView(
            Button(this).apply {
                text = "Every day"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { dayCheckBoxes.forEach { (_, cb) -> cb.isChecked = true } }
            }
        )
        presetsRow.addView(
            Button(this).apply {
                text = "Mon-Fri"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    dayCheckBoxes.forEach { (dow, cb) ->
                        cb.isChecked = dow != Calendar.SATURDAY && dow != Calendar.SUNDAY
                    }
                }
            }
        )
        box.addView(presetsRow)

        val daysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dayCheckBoxes.forEach { (_, cb) -> daysRow.addView(cb) }
        box.addView(HorizontalScrollView(this).apply { addView(daysRow) })

        val dialogScroll = ScrollView(this).apply { addView(box) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New Repeat Voice Alarm" else "Edit Repeat Voice Alarm")
            .setView(dialogScroll)
            .setPositiveButton("Save") { _, _ ->
                val list = AlarmStorage.loadAlarms(this)
                val rawLabel = labelInput.text.toString().trim()
                val name = rawLabel.ifEmpty { "Alarm ${existing?.id ?: (list.size + 1)}" }
                val pos = intervalSpinner.selectedItemPosition
                val selectedMode = if (modeGroup.checkedRadioButtonId == startAlignedRb.id) {
                    RepeatMode.START_ALIGNED
                } else {
                    RepeatMode.CLOCK_ALIGNED
                }
                var mask = 0
                dayCheckBoxes.forEach { (dow, cb) ->
                    if (cb.isChecked) mask = mask or (1 shl (dow - 1))
                }
                if (mask == 0) mask = ALL_DAYS_MASK

                if (existing == null) {
                    val nextId = (list.maxOfOrNull { it.id } ?: 100) + 1
                    list.add(
                        VoiceAlarm(
                            id = nextId,
                            label = name,
                            intervalMinutes = intervals[pos],
                            startHour = startH,
                            startMinute = startM,
                            endHour = endH,
                            endMinute = endM,
                            repeatMode = selectedMode,
                            daysMask = mask,
                            enabled = true
                        )
                    )
                } else {
                    val updated = existing.copy(
                        label = name,
                        intervalMinutes = intervals[pos],
                        startHour = startH,
                        startMinute = startM,
                        endHour = endH,
                        endMinute = endM,
                        repeatMode = selectedMode,
                        daysMask = mask
                    )
                    for (i in list.indices) {
                        if (list[i].id == existing.id) list[i] = updated
                    }
                }

                AlarmStorage.saveAlarms(this, list)
                AlarmScheduler.syncAll(this)
                renderAlarmList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
