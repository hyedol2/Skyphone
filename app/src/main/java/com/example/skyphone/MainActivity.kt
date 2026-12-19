package com.example.skyphone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var etCommand: EditText
    private lateinit var etUrl: EditText
    private lateinit var etKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etSteps: EditText
    private lateinit var spProvider: Spinner
    private lateinit var spLang: Spinner
    private lateinit var cbVision: CheckBox
    private lateinit var cbBubble: CheckBox
    private lateinit var cbAlwaysListen: CheckBox
    private lateinit var cbAutoVoice: CheckBox
    private lateinit var cbTts: CheckBox
    private lateinit var cbPointer: CheckBox
    private lateinit var cbConfirm: CheckBox

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == RESULT_OK && text != null) {
            etCommand.setText(text)
            runCommand()
        }
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Toast.makeText(this, if (granted) "마이크 허용됨" else "마이크 권한이 거부됨", Toast.LENGTH_SHORT).show()
        updateStatus()
        if (granted && prefs.alwaysListen) requestNotificationPermissionAndStart()
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Android 13+: start even when notifications are denied; the system still exposes the active FGS.
        startAlwaysListenService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        tvStatus = findViewById(R.id.tvStatus)
        tvLog = findViewById(R.id.tvLog)
        etCommand = findViewById(R.id.etCommand)
        etUrl = findViewById(R.id.etUrl)
        etKey = findViewById(R.id.etKey)
        etModel = findViewById(R.id.etModel)
        etSteps = findViewById(R.id.etSteps)
        spProvider = findViewById(R.id.spProvider)
        spLang = findViewById(R.id.spLang)
        cbVision = findViewById(R.id.cbVision)
        cbBubble = findViewById(R.id.cbBubble)
        cbAlwaysListen = findViewById(R.id.cbAlwaysListen)
        cbAutoVoice = findViewById(R.id.cbAutoVoice)
        cbTts = findViewById(R.id.cbTts)
        cbPointer = findViewById(R.id.cbPointer)
        cbConfirm = findViewById(R.id.cbConfirm)

        etUrl.setText(prefs.baseUrl)
        etKey.setText(prefs.apiKey)
        etModel.setText(prefs.model)
        etSteps.setText(prefs.maxSteps.toString())
        cbVision.isChecked = prefs.useVision
        cbBubble.isChecked = prefs.showBubble
        cbAlwaysListen.isChecked = prefs.alwaysListen
        cbAutoVoice.isChecked = prefs.autoRunVoice
        cbTts.isChecked = prefs.tts
        cbPointer.isChecked = prefs.showPointer
        cbConfirm.isChecked = prefs.confirmEach

        // 프로바이더 프리셋
        spProvider.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, Prefs.PRESETS.map { it.first }
        )
        spProvider.setSelection(prefs.provider.coerceIn(0, Prefs.PRESETS.size - 1), false)
        spProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val preset = Prefs.PRESETS[pos]
                if (preset.second.isNotEmpty()) {
                    etUrl.setText(preset.second)
                    etModel.setText(preset.third)
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        // 언어
        spLang.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, Prefs.LANGS.map { it.first }
        )
        val langIdx = Prefs.LANGS.indexOfFirst { it.second == prefs.language }.coerceAtLeast(0)
        spLang.setSelection(langIdx, false)

        findViewById<Button>(R.id.btnAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnMicPerm).setOnClickListener {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            saveSettings()
            Toast.makeText(this, "저장됨", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnRun).setOnClickListener { runCommand() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { AgentService.instance?.stop() }
        findViewById<Button>(R.id.btnMic).setOnClickListener {
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "명령을 말하세요")
            if (prefs.language.isNotBlank()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.language)
            try { speech.launch(i) }
            catch (e: Exception) { Toast.makeText(this, "이 기기에서 음성 인식을 쓸 수 없어요", Toast.LENGTH_LONG).show() }
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        tvLog.text = AgentService.logBuffer()
        AgentService.logSink = { line -> runOnUiThread { tvLog.append(line + "\n") } }
    }

    override fun onPause() {
        super.onPause()
        AgentService.logSink = null
    }

    private fun updateStatus() {
        val acc = if (AgentService.instance != null) "켜짐" else "꺼짐"
        val mic = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            "허용됨" else "필요"
        val listening = if (AlwaysListenService.active) "켜짐" else "꺼짐"
        tvStatus.text = "접근성 서비스: $acc  ·  마이크 권한: $mic\n항상 듣기: $listening" +
            (if (AgentService.instance == null) "\n→ 접근성 설정에서 SkyPhone을 켜면 플로팅 버튼이 나타나요." else "")
    }

    private fun saveSettings() {
        prefs.provider = spProvider.selectedItemPosition
        prefs.baseUrl = etUrl.text.toString().trim()
        prefs.apiKey = etKey.text.toString().trim()
        prefs.model = etModel.text.toString().trim()
        prefs.useVision = cbVision.isChecked
        prefs.language = Prefs.LANGS[spLang.selectedItemPosition].second
        prefs.showBubble = cbBubble.isChecked
        prefs.alwaysListen = cbAlwaysListen.isChecked
        prefs.autoRunVoice = cbAutoVoice.isChecked
        prefs.tts = cbTts.isChecked
        prefs.showPointer = cbPointer.isChecked
        prefs.confirmEach = cbConfirm.isChecked
        prefs.maxSteps = (etSteps.text.toString().toIntOrNull() ?: 25).coerceIn(3, 60)
        AgentService.instance?.applyBubble()
        syncAlwaysListen()
    }

    private fun syncAlwaysListen() {
        if (!prefs.alwaysListen) {
            stopService(Intent(this, AlwaysListenService::class.java))
            AgentService.instance?.updateVoiceState(false, 0f)
            updateStatus()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        requestNotificationPermissionAndStart()
    }

    private fun requestNotificationPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startAlwaysListenService()
        }
    }

    private fun startAlwaysListenService() {
        if (!prefs.alwaysListen) return
        try {
            val intent = Intent(this, AlwaysListenService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            Toast.makeText(this, "항상 듣기 켜짐 · ‘스카이폰’이라고 불러 보세요", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "항상 듣기를 시작하지 못했어요: ${e.message}", Toast.LENGTH_LONG).show()
        }
        updateStatus()
    }

    private fun runCommand() {
        saveSettings()
        val cmd = etCommand.text.toString().trim()
        if (cmd.isEmpty()) return
        val svc = AgentService.instance
        if (svc == null) {
            Toast.makeText(this, "먼저 접근성 서비스를 켜세요", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        svc.startTask(cmd)
        moveTaskToBack(true)
    }
}
