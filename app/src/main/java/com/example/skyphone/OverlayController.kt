package com.example.skyphone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)로 그리는 플로팅 버튼/명령 패널/확인창/포인터.
 * 이 창 종류는 "다른 앱 위에 표시" 권한이 필요 없다.
 */
class OverlayController(private val svc: AgentService) {

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val prefs = Prefs(svc)
    private val dm = svc.resources.displayMetrics

    private var bubble: SkyOrbView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var messageBubble: TextView? = null
    private var panel: LinearLayout? = null
    private var input: EditText? = null
    private var status: TextView? = null
    private var micBtn: TextView? = null
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var running = false
    private var alwaysListening = false
    private var lastStatus = ""

    private val blue = 0xFF1A73E8.toInt()
    private val red = 0xFFD93025.toInt()
    private val dark = 0xF2202124.toInt()

    private fun dp(v: Int) = (v * dm.density).toInt()

    private fun shape(color: Int, radius: Int, oval: Boolean = false): GradientDrawable {
        val d = GradientDrawable()
        if (oval) d.setShape(GradientDrawable.OVAL) else d.setCornerRadius(radius.toFloat())
        d.setColor(color)
        return d
    }

    private fun lp(w: Int, h: Int, focusable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val p = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        return p
    }

    private fun chip(label: String, bg: Int, onClick: () -> Unit): TextView {
        val t = TextView(svc)
        t.text = label
        t.setTextColor(Color.WHITE)
        t.textSize = 15f
        t.gravity = Gravity.CENTER
        t.setPadding(dp(14), dp(8), dp(14), dp(8))
        t.background = shape(bg, dp(14))
        val m = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        m.leftMargin = dp(8)
        t.layoutParams = m
        t.setOnClickListener { onClick() }
        return t
    }

    // ---------- 공개 API (어느 스레드에서든 호출 가능) ----------

    fun applyBubble() {
        ui.post {
            if (panel != null) return@post
            if (prefs.showBubble) createBubble() else removeBubble()
        }
    }

    fun setStatus(text: String) {
        ui.post { setStatusNow(text) }
    }

    fun setRunning(b: Boolean) {
        ui.post {
            running = b
            bubble?.setState(running, alwaysListening)
        }
    }

    fun setListening(enabled: Boolean, voiceLevel: Float = 0f) {
        ui.post {
            alwaysListening = enabled
            bubble?.setState(running, alwaysListening)
            bubble?.setVoiceLevel(voiceLevel)
        }
    }

    /** Small floating status caption near the orb. */
    fun showMessage(message: String, durationMs: Long = 2200L) {
        if (message.isBlank()) return
        ui.post { showMessageNow(message, durationMs) }
    }

    private fun showMessageNow(message: String, durationMs: Long) {
        messageBubble?.let { old ->
            old.animate().cancel()
            try { wm.removeView(old) } catch (_: Exception) {}
        }
        val tv = TextView(svc)
        tv.text = message.take(100)
        tv.setTextColor(Color.WHITE)
        tv.textSize = 12.5f
        tv.maxLines = 3
        tv.setPadding(dp(13), dp(9), dp(13), dp(9))
        tv.background = shape(0xEE17243B.toInt(), dp(16))
        tv.elevation = dp(12).toFloat()
        val width = minOf(dp(236), dm.widthPixels - dp(24))
        val p = lp(width, WindowManager.LayoutParams.WRAP_CONTENT, false)
        val bx = bubbleParams?.x ?: (dm.widthPixels - dp(58))
        val by = bubbleParams?.y ?: (dm.heightPixels * 0.4f).toInt()
        p.x = if (bx < dm.widthPixels / 2) (bx + dp(62)).coerceAtMost(dm.widthPixels - width)
            else (bx - width - dp(8)).coerceAtLeast(0)
        p.y = (by + dp(4)).coerceIn(dp(32), (dm.heightPixels - dp(88)).coerceAtLeast(dp(32)))
        try {
            wm.addView(tv, p)
            messageBubble = tv
            tv.alpha = 0f
            tv.animate().alpha(1f).setDuration(150L).start()
            ui.postDelayed({
                if (messageBubble === tv) {
                    tv.animate().alpha(0f).setDuration(180L).withEndAction {
                        try { wm.removeView(tv) } catch (_: Exception) {}
                        if (messageBubble === tv) messageBubble = null
                    }.start()
                }
            }, durationMs)
        } catch (_: Exception) { messageBubble = null }
    }

    fun setHidden(h: Boolean) {
        ui.post {
            val v = if (h) View.INVISIBLE else View.VISIBLE
            bubble?.visibility = v
            panel?.visibility = v
            messageBubble?.visibility = v
        }
    }

    /** 탭할 위치에 붉은 원을 잠깐 보여준다 */
    fun pointAt(px: Int, py: Int) {
        ui.post {
            val r = dp(28)
            val v = View(svc)
            val d = GradientDrawable()
            d.setShape(GradientDrawable.OVAL)
            d.setStroke(dp(4), 0xFFFF3B30.toInt())
            d.setColor(0x33FF3B30)
            v.background = d
            val p = WindowManager.LayoutParams(
                r * 2, r * 2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            p.gravity = Gravity.TOP or Gravity.START
            p.x = px - r
            p.y = py - r
            try {
                wm.addView(v, p)
                ui.postDelayed({ try { wm.removeView(v) } catch (_: Exception) {} }, 700)
            } catch (_: Exception) {}
        }
    }

    /** 허용/취소 창을 띄우고 답을 기다린다 (작업 스레드에서 호출) */
    fun confirm(msg: String): Boolean {
        val latch = CountDownLatch(1)
        var allowed = false
        var shown: View? = null
        ui.post {
            val box = LinearLayout(svc)
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(18), dp(16), dp(18), dp(12))
            box.background = shape(dark, dp(18))
            val tv = TextView(svc)
            tv.text = "SkyPhone이 하려는 행동\n$msg"
            tv.setTextColor(Color.WHITE)
            tv.textSize = 16f
            box.addView(tv)
            val row = LinearLayout(svc)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.END
            row.setPadding(0, dp(12), 0, 0)
            row.addView(chip("취소", 0xFF5F6368.toInt()) { latch.countDown() })
            row.addView(chip("허용", blue) { allowed = true; latch.countDown() })
            box.addView(row)
            val w = minOf(dm.widthPixels - dp(32), dp(420))
            val p = lp(w, WindowManager.LayoutParams.WRAP_CONTENT, false)
            p.gravity = Gravity.CENTER
            try {
                wm.addView(box, p)
                shown = box
            } catch (_: Exception) {
                latch.countDown()
            }
        }
        latch.await(30, TimeUnit.SECONDS)
        ui.post { shown?.let { try { wm.removeView(it) } catch (_: Exception) {} } }
        return allowed
    }

    fun destroy() {
        ui.post {
            stopListening()
            removeBubble()
            removeMessageBubble()
            removePanel()
        }
    }

    // ---------- 내부 구현 (메인 스레드) ----------

    private fun setStatusNow(text: String) {
        lastStatus = text
        status?.text = text
    }

    private fun createBubble() {
        if (bubble != null) return
        val size = dp(58)
        val orb = SkyOrbView(svc)
        orb.contentDescription = "SkyPhone 플로팅 버튼"
        orb.setState(running, alwaysListening)
        val p = lp(size, size, false)
        p.x = if (prefs.bubbleX < 0) dm.widthPixels - size else prefs.bubbleX
        p.y = if (prefs.bubbleY < 0) (dm.heightPixels * 0.4f).toInt() else prefs.bubbleY

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        orb.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        p.x = startX + dx
                        p.y = startY + dy
                        try { wm.updateViewLayout(orb, p) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        p.x = if (p.x + size / 2 < dm.widthPixels / 2) 0 else dm.widthPixels - size
                        p.y = p.y.coerceIn(dp(24), (dm.heightPixels - size - dp(24)).coerceAtLeast(dp(24)))
                        try { wm.updateViewLayout(orb, p) } catch (_: Exception) {}
                        prefs.bubbleX = p.x
                        prefs.bubbleY = p.y
                        bubbleParams = p
                    } else {
                        onBubbleTap()
                    }
                }
            }
            true
        }
        try {
            wm.addView(orb, p)
            bubble = orb
            bubbleParams = p
        } catch (_: Exception) {}
    }

    private fun removeBubble() {
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        bubbleParams = null
        removeMessageBubble()
    }

    private fun removeMessageBubble() {
        messageBubble?.let {
            it.animate().cancel()
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        messageBubble = null
    }

    private fun onBubbleTap() {
        if (running) svc.stop() else expand()
    }

    private fun expand() {
        removeBubble()
        try {
            createPanel()
        } catch (_: Exception) {
            createBubble()
        }
    }

    private fun collapse() {
        stopListening()
        hideIme()
        removePanel()
        if (prefs.showBubble) createBubble()
    }

    private fun removePanel() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
        input = null
        status = null
        micBtn = null
    }

    private fun createPanel() {
        val root = LinearLayout(svc)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(12), dp(10), dp(12), dp(10))
        root.background = shape(dark, dp(22))

        val row = LinearLayout(svc)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        val et = EditText(svc)
        et.hint = "명령을 말하거나 입력하세요"
        et.setTextColor(Color.WHITE)
        et.setHintTextColor(0x99FFFFFF.toInt())
        et.textSize = 15f
        et.setSingleLine(true)
        et.imeOptions = EditorInfo.IME_ACTION_SEND
        et.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { submit(); true } else false
        }

        val mic = chip("🎤", 0xFF34A853.toInt()) { toggleMic() }
        val send = chip("▶", blue) { submit() }
        row.addView(et)
        row.addView(mic)
        row.addView(send)

        val row2 = LinearLayout(svc)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.gravity = Gravity.CENTER_VERTICAL
        row2.setPadding(0, dp(6), 0, 0)
        val st = TextView(svc)
        st.text = lastStatus
        st.setTextColor(0xCCFFFFFF.toInt())
        st.textSize = 12f
        st.maxLines = 3
        st.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val close = chip("✕", 0xFF5F6368.toInt()) { collapse() }
        row2.addView(st)
        row2.addView(close)

        root.addView(row)
        root.addView(row2)

        val w = minOf(dm.widthPixels - dp(24), dp(420))
        val p = lp(w, WindowManager.LayoutParams.WRAP_CONTENT, true)
        p.x = (dm.widthPixels - w) / 2
        p.y = dp(72)
        wm.addView(root, p)

        panel = root
        input = et
        status = st
        micBtn = mic

        et.requestFocus()
        ui.postDelayed({
            val imm = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    private fun hideIme() {
        val et = input ?: return
        val imm = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(et.windowToken, 0)
    }

    private fun submit() {
        val t = input?.text?.toString()?.trim().orEmpty()
        if (t.isEmpty()) return
        collapse()
        svc.startTask(t)
    }

    // ---------- 음성 ----------

    private fun toggleMic() {
        if (listening) { stopListening(); return }
        if (svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(svc, "마이크 권한이 필요해요. SkyPhone 앱에서 허용해 주세요.", Toast.LENGTH_LONG).show()
            val i = Intent(svc, MainActivity::class.java)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            svc.startActivity(i)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(svc)) {
            setStatusNow("이 기기에는 음성 인식 서비스가 없어요 (Google 앱 필요)")
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(svc)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { setStatusNow("듣는 중…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                stopListening()
                setStatusNow(
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        "못 알아들었어요. 🎤를 다시 눌러 말해 주세요."
                    else "음성 인식 오류($error)"
                )
            }
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                stopListening()
                input?.setText(t)
                if (t.isNotBlank() && prefs.autoRunVoice) submit()
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (t.isNotBlank()) input?.setText(t)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if (prefs.language.isNotBlank()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.language)
        r.startListening(i)
        listening = true
        micBtn?.text = "⏺"
    }

    private fun stopListening() {
        val r = recognizer
        recognizer = null
        listening = false
        micBtn?.text = "🎤"
        if (r != null) ui.post { try { r.destroy() } catch (_: Exception) {} }
    }
}
