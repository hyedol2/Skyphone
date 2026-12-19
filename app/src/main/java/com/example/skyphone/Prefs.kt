package com.example.skyphone

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("skyphone", Context.MODE_PRIVATE)

    private fun str(k: String, d: String) = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()
    private fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()

    var provider: Int
        get() = int("provider", 0)
        set(v) = put("provider", v)
    var baseUrl: String
        get() = str("baseUrl", PRESETS[0].second)
        set(v) = put("baseUrl", v)
    var apiKey: String
        get() = str("apiKey", "")
        set(v) = put("apiKey", v)
    var model: String
        get() = str("model", PRESETS[0].third).let {
            // Migrate the old preset to the current low-latency model.
            if (it == "gemini-2.5-flash") "gemini-3.5-flash-lite" else it
        }
        set(v) = put("model", v)
    var useVision: Boolean
        get() = bool("useVision", false)
        set(v) = put("useVision", v)
    var language: String
        get() = str("language", "")
        set(v) = put("language", v)
    var alwaysListen: Boolean
        get() = bool("alwaysListen", false)
        set(v) = put("alwaysListen", v)
    var showBubble: Boolean
        get() = bool("showBubble", true)
        set(v) = put("showBubble", v)
    var autoRunVoice: Boolean
        get() = bool("autoRunVoice", true)
        set(v) = put("autoRunVoice", v)
    var tts: Boolean
        get() = bool("tts", true)
        set(v) = put("tts", v)
    var confirmEach: Boolean
        get() = bool("confirmEach", false)
        set(v) = put("confirmEach", v)
    var showPointer: Boolean
        get() = bool("showPointer", true)
        set(v) = put("showPointer", v)
    var maxSteps: Int
        get() = int("maxSteps", 25)
        set(v) = put("maxSteps", v)
    var bubbleX: Int
        get() = int("bubbleX", -1)
        set(v) = put("bubbleX", v)
    var bubbleY: Int
        get() = int("bubbleY", -1)
        set(v) = put("bubbleY", v)

    companion object {
        // 이름, OpenAI 호환 주소, 기본 모델
        val PRESETS = listOf(
            Triple("Google Gemini · 빠른 응답", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.5-flash-lite"),
            Triple("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Triple("OpenRouter", "https://openrouter.ai/api/v1", "google/gemini-3.5-flash-lite"),
            Triple("Ollama (같은 와이파이의 PC)", "http://192.168.0.10:11434/v1", "qwen3-vl:2b-instruct"),
            Triple("직접 입력", "", "")
        )
        val LANGS = listOf(
            "자동 (기기 설정)" to "",
            "한국어" to "ko-KR",
            "English" to "en-US",
            "日本語" to "ja-JP",
            "中文(简体)" to "zh-CN"
        )
    }
}
