package com.example.timealarm

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private var tts: TextToSpeech? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var alarmsBox: LinearLayout
    private var voices: List<Voice> = emptyList()
    private val intervals = listOf(1, 5, 10, 15, 30, 60)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)

        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(root)

        val masterSwitch = Switch(this).apply {
            text = "MASTER ALARM SWITCH (All Alarms)"
            textSize = 17f
            isChecked = prefs.getBoolean(KEY_MASTER_ON, true)
            setPadding(0, 0, 0, pad / 2)
            setOnCheckedChangeListener { _, isOn ->
                prefs.edit()
                    .putBoolean(KEY_MASTER_ON, isOn)
                    .apply()
                AlarmScheduler.syncAll(this@MainActivity)
                renderAlarmList()
            }
        }
        root.addView(masterSwitch)

        root.addView(
            Button(this).apply {
                text = "1. Allow Exact Alarms"
                setOnClickListener {
                    if (Build.VERSION.SDK_INT >= 31) {
                        val action = Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
                        startActivity(Intent(action))
                    }
                }
            }
        )

        root.addView(
            Button(this).apply {
                text = "2. Battery Settings (Unrestricted)"
                setOnClickListener {
                    val action = Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                    startActivity(Intent(action))
                }
            }
        )

        root.addView(
            Button(this).apply {
                text = "+ ADD NEW REPEATING ALARM"
                setOnClickListener { showAddAlarmDialog() }
            }
        )

        alarmsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(alarmsBox)

        val savedRate = prefs.getFloat(KEY_SPEECH_RATE, 1.0f)
        val speedLabel = TextView(this).apply {
            val fmt = String.format(Locale.US, "%.2fx", savedRate)
            text = "Speech speed: $fmt"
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
                            val fmt = String.format(Locale.US, "%.2fx", r)
                            speedLabel.text = "Speech speed: $fmt"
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

        root.addView(
            Button(this).apply {
                text = "Test Time Announcement Now"
                setOnClickListener {
                    val eng = tts ?: return@setOnClickListener
                    val rate = prefs.getFloat(KEY_SPEECH_RATE, 1.0f)
                    eng.setSpeechRate(rate)
                    val vName = prefs.getString(KEY_VOICE_NAME, null)
                    voices.firstOrNull { it.name == vName }?.let { eng.voice = it }
                    val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
                    val now = fmt.format(Date())
                    eng.speak("The time is $now", TextToSpeech.QUEUE_FLUSH, null, "test")
                }
            }
        )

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
                clockAligned = true,
                enabled = true
            )
            AlarmStorage.saveAlarms(this, listOf(def))
            AlarmScheduler.syncAll(this)
        }

        renderAlarmList()

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val eng = tts ?: return@TextToSpeech
                eng.language = Locale.getDefault()
                voices = eng.voices
                    ?.filter { !it.isNetworkConnectionRequired }
                    ?.sortedBy { it.locale.displayName }
                    .orEmpty()

                val labels = voices.mapIndexed { i, v ->
                    val loc = v.locale.displayName
                    "${i + 1}. $loc (${v.name})"
                }
                voiceSpinner.adapter = ArrayAdapter(
                    this,
                    android.R.layout.simple_spinner_dropdown_item,
                    labels
                )

                val saved = prefs.getString(KEY_VOICE_NAME, null)
                val idx = voices.indexOfFirst { it.name == saved }
                if (idx >= 0) {
                    voiceSpinner.setSelection(idx)
                }

                voiceSpinner.onItemSelectedListener =
                    object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                            voices.getOrNull(pos)?.let {
                                prefs.edit().putString(KEY_VOICE_NAME, it.name).apply()
                            }
                        }

                        override fun onNothingSelected(p: AdapterView<*>?) {}
                    }
            }
        }
    }

    private fun renderAlarmList() {
        alarmsBox.removeAllViews()
        val masterOn = prefs.getBoolean(KEY_MASTER_ON, true)
        val alarms = AlarmStorage.loadAlarms(this)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()

        if (alarms.isEmpty()) {
            alarmsBox.addView(
                TextView(this).apply {
                    text = "No alarms yet. Tap '+ ADD'."
                    setPadding(0, pad, 0, pad)
                }
            )
            return
        }

        for (alarm in alarms) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#F2F4F7"))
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
            val toggle = Switch(this).apply {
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
            card.addView(toggle)

            val now = System.currentTimeMillis()
            val nextMs = AlarmScheduler.computeNextTriggerMillis(alarm, now)
            val fmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
            val nextStr = fmt.format(Date(nextMs))
            val mode = if (alarm.clockAligned) "Clock-Aligned" else "Relative"

            val line1 = "Every ${alarm.intervalMinutes}m ($mode)"
            val line2 = "Active Window: ${alarm.formatWindow()}"
            val line3 = "Next Fire: $nextStr"

            card.addView(
                TextView(this).apply {
                    text = listOf(line1, line2, line3).joinToString(separator = "\n")
                    setPadding(0, 6, 0, 6)
                }
            )

            card.addView(
                Button(this).apply {
                    text = "Delete Alarm"
                    setOnClickListener {
                        AlarmScheduler.cancel(this@MainActivity, alarm.id)
                        val left = AlarmStorage.loadAlarms(this@MainActivity)
                            .filter { it.id != alarm.id }
                        AlarmStorage.saveAlarms(this@MainActivity, left)
                        renderAlarmList()
                    }
                }
            )

            alarmsBox.addView(card)
        }
    }

    private fun showAddAlarmDialog() {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val labelInput = EditText(this).apply {
            hint = "Label (e.g., Trading, Study)"
        }
        box.addView(labelInput)

        val intervalSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                intervals.map { "Every $it minute(s)" }
            )
            setSelection(3)
        }
        box.addView(intervalSpinner)

        val alignedCheck = CheckBox(this).apply {
            text = "Clock-aligned (:00, :15, :30, :45)"
            isChecked = true
        }
        box.addView(alignedCheck)

        var startH = 9
        var startM = 0
        var endH = 18
        var endM = 0

        val startBtn = Button(this).apply {
            text = "Start Time: 09:00"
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
        box.addView(startBtn)

        val endBtn = Button(this).apply {
            text = "End Time: 18:00"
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
        box.addView(endBtn)

        AlertDialog.Builder(this)
            .setTitle("New Repeating Voice Alarm")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val list = AlarmStorage.loadAlarms(this)
                val maxId = list.maxOfOrNull { it.id }
                val nextId = (maxId ?: 100) + 1
                val rawLabel = labelInput.text.toString().trim()
                val name = rawLabel.ifEmpty { "Alarm ${list.size + 1}" }
                val pos = intervalSpinner.selectedItemPosition
                val newAlarm = VoiceAlarm(
                    id = nextId,
                    label = name,
                    intervalMinutes = intervals[pos],
                    startHour = startH,
                    startMinute = startM,
                    endHour = endH,
                    endMinute = endM,
                    clockAligned = alignedCheck.isChecked,
                    enabled = true
                )
                list.add(newAlarm)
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
