package com.example.skyphone

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** OpenAI 호환 Chat Completions + 함수 호출(tool calling) 클라이언트 */
object LlmClient {

    class Action(val name: String, val args: JSONObject)

    private fun prop(type: String, desc: String): JSONObject =
        JSONObject().put("type", type).put("description", desc)

    private fun tool(
        name: String,
        desc: String,
        props: JSONObject = JSONObject(),
        required: List<String> = emptyList()
    ): JSONObject = JSONObject()
        .put("type", "function")
        .put(
            "function", JSONObject()
                .put("name", name)
                .put("description", desc)
                .put(
                    "parameters", JSONObject()
                        .put("type", "object")
                        .put("properties", props)
                        .put("required", JSONArray(required))
                )
        )

    private val TOOLS: JSONArray = JSONArray()
        .put(tool("click", "화면 목록의 번호로 요소를 탭한다.",
            JSONObject().put("id", prop("integer", "요소 번호")), listOf("id")))
        .put(tool("tap_xy", "좌표를 직접 탭한다. 목록에 없는 요소일 때만 사용.",
            JSONObject().put("x", prop("number", "x 픽셀")).put("y", prop("number", "y 픽셀")),
            listOf("x", "y")))
        .put(tool("scroll", "화면을 스크롤한다. down은 아래쪽 내용을 보는 방향.",
            JSONObject().put("direction", prop("string", "up, down, left, right 중 하나")),
            listOf("direction")))
        .put(tool("type_text", "입력창에 텍스트를 넣는다(기존 내용을 대체). id를 주면 그 입력창을 먼저 선택한다.",
            JSONObject().put("text", prop("string", "입력할 텍스트")).put("id", prop("integer", "입력창 요소 번호(선택)")),
            listOf("text")))
        .put(tool("press", "시스템 버튼을 누른다.",
            JSONObject().put("key", prop("string", "back, home, recents, notifications 중 하나")),
            listOf("key")))
        .put(tool("open_app", "설치된 앱을 이름으로 연다.",
            JSONObject().put("name", prop("string", "앱 이름")), listOf("name")))
        .put(tool("wait", "화면이 바뀌길 잠시 기다린다.",
            JSONObject().put("seconds", prop("number", "1~10초")), listOf("seconds")))
        .put(tool("finish", "작업이 끝났거나 더 진행할 수 없을 때 호출한다.",
            JSONObject().put("message", prop("string", "사용자에게 보여줄 짧은 결과")), listOf("message")))

    fun decide(p: Prefs, system: String, user: String, imageB64: String?): Action {
        val content: Any = if (imageB64 == null) {
            user
        } else {
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", user))
                .put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageB64"))
                )
        }
        val body = JSONObject()
            .put("model", p.model)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", content))
            )
            .put("tools", TOOLS)
            .put("tool_choice", "auto")
            .put("temperature", 0.1)
            .put("max_tokens", 220)

        val conn = URL(p.baseUrl.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 8000
        conn.readTimeout = 30000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer ${p.apiKey}")
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw RuntimeException("HTTP $code: ${text.take(300)}")

        val msg = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val calls = msg.optJSONArray("tool_calls")
        if (calls != null && calls.length() > 0) {
            val f = calls.getJSONObject(0).getJSONObject("function")
            val argStr = f.optString("arguments", "{}")
            return Action(f.getString("name"), JSONObject(if (argStr.isBlank()) "{}" else argStr))
        }
        return Action("finish", JSONObject().put("message", msg.optString("content", "")))
    }
}
