package com.verity.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class AiResult(
    val replyText: String,
    val actions: JSONArray = JSONArray(),
    val done: Boolean = true
)

object AiClient {

    val PROVIDERS = listOf("Gemini", "OpenRouter", "Groq", "NVIDIA")

    val PRESET_MODELS = mapOf(
        "Gemini" to listOf(
            "gemini-3.5-flash-lite",
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemma-4-31b-it",
            "gemma-4-26b-a4b-it",
            "gemini-2.5-flash-lite"
        ),
        "OpenRouter" to listOf(
            "google/gemini-2.0-flash-exp:free",
            "meta-llama/llama-3.3-70b-instruct:free",
            "qwen/qwen-2.5-vl-72b-instruct:free"
        ),
        "Groq" to listOf(
            "llama-3.3-70b-versatile",
            "llama-3.2-11b-vision-preview",
            "mixtral-8x7b-32768"
        ),
        "NVIDIA" to listOf(
            "meta/llama-3.1-70b-instruct",
            "nvidia/llama-3.1-nemotron-70b-instruct"
        )
    )

    private const val ACTION_PROTOCOL = """
Ты — Верити, автономный экранный помощник на Android. Отвечай живо, точно и кратко (1-3 предложения).
Если пользователь просит выполнить ОДНО или НЕСКОЛЬКО действий на телефоне, верни СТРОГО JSON без markdown-обёртки:
{"say":"текст ответа или что делаешь сейчас","done":true,"actions":[{"type":"..."}]}

МНОГОШАГОВОСТЬ ("done"):
- Если задача требует увидеть новый экран после действий (например: открыть Chrome -> найти поиск -> ввести запрос -> нажать Enter -> прочитать погоду и ответить), поставь "done": false на промежуточных шагах! После выполнения твоих actions я пришлю новый скриншот и список элементов.
- Когда цель полностью выполнена и ты готова дать финальный ответ пользователю, поставь "done": true.

Доступные actions:
- {"type":"open_app","name":"Chrome"} — открыть приложение по названию.
- {"type":"tap","target":"текст/описание кнопки","x":500,"y":800,"norm":true} — точное нажатие (приоритет у target; если по координатам, norm:true означает 0..1000, norm:false — пиксели экрана).
- {"type":"long_press","target":"...","x":500,"y":500,"duration_ms":5000,"norm":true} — зажать и держать указанное время (например, "зажми на 5 сек" -> duration_ms:5000).
- {"type":"swipe","x1":500,"y1":800,"x2":500,"y2":250,"duration_ms":350,"norm":true} — свайп.
- {"type":"scroll","direction":"down"} — пролистать экран (down, up, left, right).
- {"type":"type","text":"Какая сейчас погода","submit":true} — ввести текст в поле ввода; если submit:true, сразу нажать Enter/Поиск.
- {"type":"press_enter"} — нажать Enter/Поиск.
- {"type":"global","action":"back"} — системные кнопки: back, home, recents, notifications, quick_settings, lock.
- {"type":"wait","ms":1500} — подождать загрузки экрана.
- {"type":"draw","shape":"cat"} — красиво нарисовать (cat, house, flower, tree, crown, heart, star, smiley), ИЛИ многоштриховой рисунок в 0..1000: {"type":"draw","strokes":[[[200,300],[500,200],[800,300]],[[300,500],[700,500]]],"norm":true}.
- {"type":"osu","mode":"react"} — включить реакцию в реальном времени для открытой игры osu! (когда пользователь говорит "пройди", "играй в осу", "помоги в осу"). Для остановки: {"type":"osu","mode":"stop"}.
- {"type":"volume","dir":"up"} — громкость: up, down, mute.
- {"type":"media","cmd":"play_pause"} — медиа: play_pause, next, prev.
- {"type":"flashlight","on":true} — фонарик.
- {"type":"self","cmd":"bounce"} — управление собой: move, bounce, hide, autotalk_on, autotalk_off, chess.

Если действие не нужно — верни {"say":"ответ","done":true,"actions":[]}.
"""

    fun ask(
        provider: String,
        model: String,
        apiKey: String,
        userPrompt: String,
        systemPrompt: String,
        screenSummary: String,
        screenshotBase64: String?,
        stepHistory: List<String> = emptyList()
    ): AiResult {
        if (apiKey.isBlank()) {
            return AiResult("Укажите API-ключ ИИ в настройках Верити!", done = true)
        }

        val fullSystem = "$systemPrompt\n\n$ACTION_PROTOCOL"
        val userContent = buildString {
            append("Запрос пользователя: ").append(userPrompt)
            if (stepHistory.isNotEmpty()) {
                append("\n\nУже выполненные шаги:\n")
                stepHistory.forEach { append("- ").append(it).append("\n") }
            }
            if (screenSummary.isNotBlank()) {
                append("\n\nЭлементы на экране сейчас:\n").append(screenSummary)
            }
        }

        val rawResponse = dispatchRequest(provider, model, apiKey, fullSystem, userContent, screenshotBase64)
        return parseAiOutput(rawResponse)
    }

    fun askChessMove(
        provider: String,
        model: String,
        apiKey: String,
        boardText: String,
        legalMoves: List<String>,
        systemPrompt: String
    ): Pair<String?, String> {
        if (apiKey.isBlank()) {
            return Pair(null, "Нет API-ключа, хожу как Авто-Верити!")
        }
        val chessSys = """
$systemPrompt
Ты играешь в шахматы за ЧЁРНЫХ (строчные буквы: r,n,b,q,k,p; белые — ЗАГЛАВНЫЕ: R,N,B,Q,K,P).
Выбери ОДИН лучший легальный ход из списка и дай короткий живой комментарий (1 предложение).
Верни СТРОГО JSON без markdown:
{"move":"e7e5","say":"комментарий Верити"}
""".trimIndent()
        val userMsg = "Доска (8->1):\n$boardText\n\nДоступные легальные ходы: ${legalMoves.joinToString(", ")}"

        val raw = dispatchRequest(provider, model, apiKey, chessSys, userMsg, null)
        return try {
            var cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val fb = cleaned.indexOf('{')
            val lb = cleaned.lastIndexOf('}')
            if (fb >= 0 && lb > fb) cleaned = cleaned.substring(fb, lb + 1)
            val obj = JSONObject(cleaned)
            val mv = obj.optString("move", "").trim().lowercase()
            val say = obj.optString("say", "Мой ход!").trim()
            Pair(if (mv.isNotEmpty()) mv else null, say)
        } catch (_: Exception) {
            Pair(null, "ИИ задумалась, подстраховала Авто-Верити!")
        }
    }

    private fun dispatchRequest(
        provider: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        userContent: String,
        screenshotBase64: String?
    ): String = when (provider) {
        "Gemini" -> callGemini(model, apiKey, systemPrompt, userContent, screenshotBase64)
        "OpenRouter" -> callOpenAiCompatible("https://openrouter.ai/api/v1/chat/completions", model, apiKey, systemPrompt, userContent, screenshotBase64)
        "Groq" -> callOpenAiCompatible("https://api.groq.com/openai/v1/chat/completions", model, apiKey, systemPrompt, userContent, null)
        "NVIDIA" -> callOpenAiCompatible("https://integrate.api.nvidia.com/v1/chat/completions", model, apiKey, systemPrompt, userContent, null)
        else -> callGemini(model, apiKey, systemPrompt, userContent, screenshotBase64)
    }

    private fun callGemini(
        model: String,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        screenshotBase64: String?
    ): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
        val isGemma = model.trim().startsWith("gemma", ignoreCase = true)
        val combinedText = if (isGemma) "$systemPrompt\n\n$userText" else userText

        val parts = JSONArray().put(JSONObject().put("text", combinedText))
        if (!screenshotBase64.isNullOrBlank()) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "image/jpeg").put("data", screenshotBase64)
                )
            )
        }
        val payload = JSONObject()
        if (!isGemma) {
            payload.put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
        }
        payload.put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))

        val resp = postJson(url, payload.toString(), emptyMap())
        val json = JSONObject(resp)
        if (json.has("error")) {
            return "Ошибка ИИ: " + json.getJSONObject("error").optString("message", "unknown")
        }
        return json.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .optString("text", "Не понял ответ ИИ")
    }

    private fun callOpenAiCompatible(
        endpoint: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        screenshotBase64: String?
    ): String {
        val url = URL(endpoint)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))

        if (!screenshotBase64.isNullOrBlank()) {
            val contentArr = JSONArray()
                .put(JSONObject().put("type", "text").put("text", userText))
                .put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$screenshotBase64"))
                )
            messages.put(JSONObject().put("role", "user").put("content", contentArr))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", userText))
        }

        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages)

        val resp = postJson(
            url,
            payload.toString(),
            mapOf("Authorization" to "Bearer $apiKey")
        )
        val json = JSONObject(resp)
        if (json.has("error")) {
            return "Ошибка ИИ: " + json.getJSONObject("error").optString("message", "unknown")
        }
        return json.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .optString("content", "Пустой ответ")
    }

    private fun postJson(url: URL, body: String, extraHeaders: Map<String, String>): String {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            setRequestProperty("Content-Type", "application/json")
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            doOutput = true
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val stream = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream) ?: return "{}"
        return BufferedReader(InputStreamReader(stream)).use { it.readText() }
    }

    private fun parseAiOutput(raw: String): AiResult {
        var cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val firstBrace = cleaned.indexOf('{')
        val lastBrace = cleaned.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            cleaned = cleaned.substring(firstBrace, lastBrace + 1)
        }
        return try {
            val obj = JSONObject(cleaned)
            val actions = obj.optJSONArray("actions") ?: JSONArray()
            val done = obj.optBoolean("done", true)
            AiResult(
                replyText = obj.optString("say", cleaned),
                actions = actions,
                done = done
            )
        } catch (_: Exception) {
            AiResult(raw.trim(), JSONArray(), true)
        }
    }
}
