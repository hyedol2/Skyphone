package com.example.skyphone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 화면 읽기 -> AI에게 질문 -> 탭/스크롤/입력 실행을 반복하는 에이전트.
 * 접근성 서비스라서 다른 앱 위에서도 동작하고, 플로팅 버튼도 여기서 그린다.
 */
class AgentService : AccessibilityService() {

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private val nodes = HashMap<Int, AccessibilityNodeInfo>()
    private var overlay: OverlayController? = null
    private var tts: TextToSpeech? = null
    private var lastDump = ""

    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    override fun onServiceConnected() {
        instance = this
        overlay = OverlayController(this)
        overlay?.applyBubble()
        log("접근성 서비스 연결됨. 플로팅 버튼 S를 눌러 명령하세요.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { running = false }

    override fun onUnbind(intent: Intent?): Boolean {
        running = false
        overlay?.destroy()
        overlay = null
        tts?.shutdown()
        tts = null
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun applyBubble() { overlay?.applyBubble() }

    fun notifyBubble(message: String) { overlay?.showMessage(message) }

    fun updateVoiceState(listening: Boolean, level: Float = 0f) {
        overlay?.setListening(listening, level)
    }

    // ---------- 작업 제어 ----------

    private fun updateRunning(b: Boolean) {
        running = b
        overlay?.setRunning(b)
    }

    fun startTask(task: String) {
        if (running) { log("이미 실행 중입니다. 먼저 중지하세요."); return }
        updateRunning(true)
        overlay?.showMessage("작업을 시작했어요")
        worker.execute {
            try {
                Thread.sleep(140) // 패널이 닫히고 화면이 돌아올 최소 시간만 대기
                val local = tryLocal(task)
                if (local != null) {
                    log("명령: $task -> $local")
                    overlay?.showMessage(local)
                } else runAgent(task)
            } catch (e: Exception) {
                log("오류: ${e.message}")
                overlay?.showMessage("오류: ${e.message?.take(55) ?: "실행 실패"}")
            } finally {
                updateRunning(false)
                log("종료")
            }
        }
    }

    fun stop() {
        running = false
        overlay?.showMessage("작업을 중지하고 있어요")
    }

    /** AI 없이 바로 처리하는 짧은 명령들 */
    private fun tryLocal(cmd: String): String? {
        val c = cmd.trim().lowercase().removeSuffix(".")
        return when {
            c in setOf("뒤로", "뒤로가기", "뒤로 가기", "back", "go back") -> press("back")
            c in setOf("홈", "홈으로", "홈 화면", "home", "go home") -> press("home")
            c in setOf("최근 앱", "최근앱", "recents", "recent apps") -> press("recents")
            c in setOf("알림", "알림창", "알림 보여줘", "notifications") -> press("notifications")
            c in setOf("아래로", "아래로 스크롤", "스크롤 내려", "스크롤 다운", "내려", "scroll down") -> scroll("down")
            c in setOf("위로", "위로 스크롤", "스크롤 올려", "스크롤 업", "올려", "scroll up") -> scroll("up")
            else -> openLocal(c)
        }
    }

    private fun openLocal(c: String): String? {
        val m = Regex("^open\\s+(.+)$").find(c)
            ?: Regex("^(.+?)\\s*(?:열어줘|열어|켜줘|켜|실행해줘|실행해|실행)$").find(c)
            ?: return null
        val r = openApp(m.groupValues[1])
        return if (r.startsWith("ok")) r else null
    }

    private fun decideWithRetry(prefs: Prefs, prompt: String, shot: String?): LlmClient.Action {
        var last: Exception? = null
        for (i in 1..2) {
            try {
                return LlmClient.decide(prefs, SYSTEM_PROMPT, prompt, shot)
            } catch (e: Exception) {
                last = e
                if (i == 1) Thread.sleep(350)
            }
        }
        throw last ?: RuntimeException("알 수 없는 오류")
    }

    private fun runAgent(task: String) {
        val prefs = Prefs(this)
        if (prefs.apiKey.isBlank() && !prefs.baseUrl.startsWith("http://")) {
            log("API 키를 먼저 저장하세요. (SkyPhone 앱 > 설정)")
            toast("API 키를 먼저 저장하세요")
            return
        }
        log("작업: $task")
        lastDump = ""
        val history = ArrayList<String>()

        for (step in 1..prefs.maxSteps) {
            if (!running) { log("중지됨"); return }
            val screen = dumpScreen()
            val unchanged = screen == lastDump
            lastDump = screen
            val shot = if (prefs.useVision) {
                overlay?.setHidden(true)
                Thread.sleep(80)
                val s = screenshotBase64()
                overlay?.setHidden(false)
                s
            } else null

            val prompt = buildString {
                append("작업: $task\n\n지금까지 한 행동:\n")
                if (history.isEmpty()) append("(없음)\n")
                else history.takeLast(6).forEach { append("- $it\n") }
                if (unchanged && history.isNotEmpty())
                    append("\n(주의: 직전 행동 후 화면이 바뀌지 않았습니다. 다른 방법을 시도하세요.)\n")
                append("\n현재 화면 (${screenW}x${screenH}):\n$screen")
            }

            val call = decideWithRetry(prefs, prompt, shot)
            val a = call.args
            if (!running) { log("중지됨"); return }

            if (prefs.confirmEach && call.name != "finish" && call.name != "wait") {
                val ok = overlay?.confirm(describe(call)) ?: true
                if (!ok) { log("사용자가 거부해서 중단했습니다."); return }
            }

            val result: String = when (call.name) {
                "click" -> click(a.optInt("id", -1), prefs)
                "tap_xy" -> {
                    val x = a.optDouble("x").toFloat()
                    val y = a.optDouble("y").toFloat()
                    point(x.toInt(), y.toInt(), prefs)
                    if (tap(x, y)) "ok" else "실패"
                }
                "scroll" -> scroll(a.optString("direction", "down"))
                "type_text" -> typeText(a.optString("text"), a.optInt("id", -1))
                "press" -> press(a.optString("key"))
                "open_app" -> openApp(a.optString("name"))
                "wait" -> {
                    Thread.sleep((a.optDouble("seconds", 1.0).coerceIn(0.0, 10.0) * 1000).toLong())
                    "ok"
                }
                "finish" -> {
                    val m = a.optString("message")
                    log("완료: $m")
                    overlay?.showMessage(m, 4000L)
                    toast(m)
                    speak(m)
                    return
                }
                else -> "알 수 없는 도구: ${call.name}"
            }
            history.add("${call.name}($a) -> $result")
            log("[$step] ${describe(call)} -> $result")
            overlay?.showMessage(describe(call))
            Thread.sleep(if (call.name == "scroll") 220 else 90)
        }
        log("최대 단계(${prefs.maxSteps})에 도달해 멈춤")
    }

    private fun describe(c: LlmClient.Action): String {
        val a = c.args
        return when (c.name) {
            "click" -> "탭: ${labelOf(a.optInt("id", -1))}"
            "tap_xy" -> "좌표 탭 (${a.optInt("x")}, ${a.optInt("y")})"
            "scroll" -> "스크롤: ${a.optString("direction")}"
            "type_text" -> "입력: ${a.optString("text")}"
            "press" -> "버튼: ${a.optString("key")}"
            "open_app" -> "앱 열기: ${a.optString("name")}"
            else -> c.name
        }
    }

    private fun labelOf(id: Int): String {
        val n = nodes[id] ?: return "#$id"
        val t = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").take(30)
        return if (t.isBlank()) "#$id" else "'$t'"
    }

    // ---------- 화면 읽기 ----------

    private fun targetRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && active.window?.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
            return active
        }
        val ws = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val w = ws.firstOrNull { it.isActive } ?: ws.firstOrNull()
        return w?.root ?: active
    }

    private fun dumpScreen(): String {
        nodes.clear()
        val root = targetRoot() ?: return "(화면을 읽을 수 없음)"
        val sb = StringBuilder()
        var counter = 0

        fun walk(n: AccessibilityNodeInfo) {
            if (counter >= 100 || !n.isVisibleToUser) return
            val text = n.text?.toString()?.take(48) ?: ""
            val desc = n.contentDescription?.toString()?.take(48) ?: ""
            val interesting = n.isClickable || n.isEditable || n.isScrollable ||
                n.isCheckable || text.isNotBlank() || desc.isNotBlank()
            if (interesting) {
                counter++
                nodes[counter] = n
                val r = Rect()
                n.getBoundsInScreen(r)
                val flags = listOfNotNull(
                    if (n.isClickable) "click" else null,
                    if (n.isEditable) "edit" else null,
                    if (n.isScrollable) "scroll" else null,
                    if (n.isChecked) "checked" else null
                ).joinToString(",")
                val cls = n.className?.toString()?.substringAfterLast('.') ?: ""
                sb.append("[").append(counter).append("] ").append(cls)
                    .append(" text=\"").append(if (n.isPassword) "(비밀번호)" else text).append("\"")
                if (desc.isNotBlank()) sb.append(" desc=\"").append(desc).append("\"")
                sb.append(" (").append(flags).append(") @")
                    .append(r.centerX()).append(",").append(r.centerY()).append("\n")
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c)
            }
        }
        walk(root)
        return sb.toString().ifBlank { "(보이는 요소 없음)" }
    }

    private fun subtreeText(n: AccessibilityNodeInfo, depth: Int = 0): String {
        val sb = StringBuilder()
        sb.append(n.text ?: "").append(' ').append(n.contentDescription ?: "")
        if (depth < 3) {
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { sb.append(' ').append(subtreeText(it, depth + 1)) }
            }
        }
        return sb.toString()
    }

    private fun screenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = CountDownLatch(1)
        var out: String? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                try {
                    val hb = r.hardwareBuffer
                    val hw = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)
                    val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hb.close()
                    if (soft != null) {
                        val w = 768
                        val h = (soft.height * (w.toFloat() / soft.width)).toInt()
                        val scaled = Bitmap.createScaledBitmap(soft, w, h, true)
                        val bos = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                        out = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }

            override fun onFailure(errorCode: Int) { latch.countDown() }
        })
        latch.await(5, TimeUnit.SECONDS)
        return out
    }

    // ---------- 행동 ----------

    private fun gesture(path: Path, durationMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val dispatched = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, null)
        if (!dispatched) return false
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    private fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        return gesture(p, 60)
    }

    private fun point(x: Int, y: Int, prefs: Prefs) {
        if (!prefs.showPointer) return
        overlay?.pointAt(x, y)
    }

    private fun click(id: Int, prefs: Prefs): String {
        val n = nodes[id] ?: return "없는 id"
        if (!prefs.confirmEach) {
            val label = subtreeText(n).trim()
            if (RISKY.containsMatchIn(label)) {
                val ok = overlay?.confirm("민감할 수 있는 버튼을 누릅니다: ${label.take(40)}") ?: true
                if (!ok) return "사용자가 거부함"
            }
        }
        val r = Rect()
        n.getBoundsInScreen(r)
        point(r.centerX(), r.centerY(), prefs)
        var cur: AccessibilityNodeInfo? = n
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "ok"
            cur = cur.parent
            depth++
        }
        return if (tap(r.centerX().toFloat(), r.centerY().toFloat())) "ok(좌표 탭)" else "실패"
    }

    private fun scroll(dir: String): String {
        val w = screenW.toFloat()
        val h = screenH.toFloat()
        val p = Path()
        when (dir) {
            "down" -> { p.moveTo(w / 2, h * 0.7f); p.lineTo(w / 2, h * 0.3f) }
            "up" -> { p.moveTo(w / 2, h * 0.3f); p.lineTo(w / 2, h * 0.7f) }
            "right" -> { p.moveTo(w * 0.7f, h / 2); p.lineTo(w * 0.3f, h / 2) }
            "left" -> { p.moveTo(w * 0.3f, h / 2); p.lineTo(w * 0.7f, h / 2) }
            else -> return "잘못된 방향"
        }
        return if (gesture(p, 350)) "ok" else "실패"
    }

    private fun typeText(text: String, id: Int): String {
        val picked: AccessibilityNodeInfo? = if (id >= 0) nodes[id] else null
        if (picked != null) {
            if (picked.isPassword) return "비밀번호 입력창은 건드리지 않음"
            picked.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            picked.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            Thread.sleep(90)
        }
        val focused = targetRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = focused ?: picked ?: return "입력창이 없음"
        if (target.isPassword) return "비밀번호 입력창은 건드리지 않음"
        val b = Bundle()
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) "ok" else "실패"
    }

    private fun press(key: String): String {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return "잘못된 키"
        }
        return if (performGlobalAction(action)) "ok" else "실패"
    }

    private fun openApp(name: String): String {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(intent, 0)
        val q = name.trim().lowercase()
        val match = list.firstOrNull { it.loadLabel(pm).toString().lowercase() == q }
            ?: list.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) }
            ?: return "앱을 찾지 못함"
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return "실행 불가"
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        Thread.sleep(280)
        return "ok: ${match.loadLabel(pm)}"
    }

    // ---------- 로그 / 토스트 / 음성 안내 ----------

    private fun toast(msg: String) {
        if (msg.isBlank()) return
        ui.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun speak(msg: String) {
        val prefs = Prefs(this)
        if (!prefs.tts || msg.isBlank()) return
        ui.post {
            val loc = if (prefs.language.isBlank()) Locale.getDefault() else Locale.forLanguageTag(prefs.language)
            val existing = tts
            if (existing == null) {
                tts = TextToSpeech(applicationContext) { st ->
                    if (st == TextToSpeech.SUCCESS) {
                        tts?.language = loc
                        tts?.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "skyphone")
                    }
                }
            } else {
                existing.language = loc
                existing.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "skyphone")
            }
        }
    }

    fun log(line: String) {
        synchronized(buf) {
            buf.append(line).append('\n')
            if (buf.length > 8000) buf.delete(0, buf.length - 6000)
        }
        overlay?.setStatus(line)
        val sink = logSink
        if (sink != null) ui.post { sink(line) }
    }

    companion object {
        @Volatile var instance: AgentService? = null
        @Volatile var logSink: ((String) -> Unit)? = null
        private val buf = StringBuilder()
        fun logBuffer(): String = synchronized(buf) { buf.toString() }

        private val RISKY = Regex(
            "결제|구매|송금|이체|삭제|탈퇴|전송|보내기|주문|pay|purchase|buy|send|delete|remove|transfer|order|submit",
            RegexOption.IGNORE_CASE
        )

        const val SYSTEM_PROMPT = """You are an agent that controls an Android phone for the user.
Each turn you receive the task, the actions already taken, and a numbered list of on-screen elements.
Call exactly one tool per turn. Prefer click(id) using the element numbers; use tap_xy only if needed.
To type, call type_text (pass the input field id if it is not focused). Use open_app to launch apps.
The floating SkyPhone button is not part of the screen list; ignore it.
If the screen did not change after an action, try a different approach instead of repeating it.
When the task is done, or cannot be completed, call finish with a short message in the user's language.
Safety: never enter passwords or payment details, never make purchases or payments, and never send messages or delete data unless the user explicitly asked. If unsure, call finish and ask the user."""
    }
}
