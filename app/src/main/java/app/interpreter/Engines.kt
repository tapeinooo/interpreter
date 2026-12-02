package app.interpreter

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** 制限にかかった（しばらく待てば使える） */
class RateLimited(val waitMs: Long, message: String) : Exception(message)

class HttpError(val code: Int, message: String) : Exception("HTTP $code: $message")

object Http {
    private const val UA = "interpreter-app"

    fun post(url: String, headers: Map<String, String>, body: ByteArray, contentType: String, timeoutMs: Int = 120_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 20_000
            c.readTimeout = timeoutMs
            c.setRequestProperty("Content-Type", contentType)
            c.setRequestProperty("User-Agent", UA)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(body) }
            return read(c)
        } finally {
            c.disconnect()
        }
    }

    fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", UA)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            return read(c)
        } finally {
            c.disconnect()
        }
    }

    /** いまの通信の相手が教えてくれた、今日あと何回使えるか（なければ null） */
    val lastRemaining = ThreadLocal<Int?>()

    private fun read(c: HttpURLConnection): String {
        val code = c.responseCode
        lastRemaining.set(c.getHeaderField("x-ratelimit-remaining-requests")?.trim()?.toIntOrNull())
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code == 429 || code == 503 || code == 502 || code == 500) {
            throw RateLimited(waitFrom(c, text, code), "HTTP $code ${text.take(200)}")
        }
        if (code !in 200..299) throw HttpError(code, text.take(300))
        return text
    }

    private fun waitFrom(c: HttpURLConnection, body: String, code: Int): Long {
        if (code != 429) return 30_000
        c.getHeaderField("retry-after")?.trim()?.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceAtLeast(5_000) }
        // 無料枠では使えないモデル
        if (Regex("limit:\\s*0\\b").containsMatchIn(body)) return 24 * 3600_000L
        // 1日の上限：Gemini は太平洋時間の0時に戻る
        // Cloudflare：1日の無料分（ニューロン）を使い切った → 世界時の0時（日本の朝9時）に戻る
        if (body.contains("neuron", ignoreCase = true) || body.contains("daily free allocation", ignoreCase = true)) return msUntilUtcMidnight()
        // OpenRouter：1日の回数（free-models-per-day）。戻る時刻を教えてくれればそれを使う
        if (body.contains("per-day", ignoreCase = true)) {
            c.getHeaderField("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.let { reset ->
                val ms = (if (reset < 10_000_000_000L) reset * 1000 else reset) - System.currentTimeMillis()
                if (ms > 0) return ms + 60_000
            }
            return msUntilUtcMidnight()
        }
        if (body.contains("PerDay", ignoreCase = true) || body.contains("per day", ignoreCase = true)) return msUntilPacificMidnight()
        // Gemini: "retryDelay": "36s"
        Regex("\"retryDelay\"\\s*:\\s*\"(\\d+)").find(body)?.let { return it.groupValues[1].toLong() * 1000 + 1000 }
        return 60_000
    }

    private fun msUntilUtcMidnight(): Long {
        val now = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
        val next = now.toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC)
        return java.time.Duration.between(now, next).toMillis() + 60_000
    }

    private fun msUntilPacificMidnight(): Long {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        val now = java.time.ZonedDateTime.now(zone)
        val next = now.toLocalDate().plusDays(1).atStartOfDay(zone)
        return java.time.Duration.between(now, next).toMillis() + 60_000
    }
}

/** 制限にかかったサービス・モデルを、しばらく使わないようにする */
object Cooldown {
    private val until = ConcurrentHashMap<String, Long>()
    val reasons = ConcurrentHashMap<String, String>()

    fun ok(key: String) = (until[key] ?: 0L) <= System.currentTimeMillis()
    fun set(key: String, ms: Long, reason: String) {
        until[key] = System.currentTimeMillis() + ms
        reasons[key] = reason
    }

    fun clear() {
        until.clear()
        reasons.clear()
    }

    fun remainingMs(key: String) = ((until[key] ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0)
}

object Net {
    fun online(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}

object Groq {
    private const val BASE = "https://api.groq.com/openai/v1"

    fun sttKey(model: String) = "groq-stt:$model"
    fun chatKey(model: String) = "groq-chat:$model"

    /** 文字と、聞き取った言語（lang が空なら Whisper が言語を当てる）を返す */
    fun transcribe(key: String, model: String, wav: File, lang: String, prompt: String, timeoutMs: Int): Pair<String, String> {
        val boundary = "----interpreter${System.nanoTime()}"
        val out = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("model", model)
        if (lang.isNotBlank()) field("language", lang)
        field("response_format", "verbose_json")
        field("temperature", "0")
        if (prompt.isNotBlank()) field("prompt", prompt)
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${wav.name}\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        out.write(wav.readBytes())
        out.write("\r\n--$boundary--\r\n".toByteArray())
        val resp = Http.post(
            "$BASE/audio/transcriptions",
            mapOf("Authorization" to "Bearer $key"),
            out.toByteArray(),
            "multipart/form-data; boundary=$boundary",
            timeoutMs,
        )
        val j = JSONObject(resp)
        return j.optString("text").trim() to j.optString("language", lang)
    }

    fun chat(key: String, model: String, system: String, user: String, fast: Boolean, timeoutMs: Int, json: Boolean = true): String {
        val body = JSONObject().apply {
            put("model", model)
            if (fast && model.contains("gpt-oss")) put("reasoning_effort", "low")
            put("temperature", 0.2)
            if (json) put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
        }
        val resp = Http.post(
            "$BASE/chat/completions",
            mapOf("Authorization" to "Bearer $key"),
            body.toString().toByteArray(),
            "application/json",
            timeoutMs,
        )
        return JSONObject(resp).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    fun listModels(key: String): List<String> {
        val resp = Http.get("$BASE/models", mapOf("Authorization" to "Bearer $key"))
        val arr = JSONObject(resp).optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it).optString("id") }.sorted()
    }
}

object Gemini {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    fun cooldownKey(model: String) = "gemini:$model"

    /** 考える時間の指定を受け付けなかったモデル・minimal を受け付けなかったモデル */
    private val noThinkingCfg = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val noMinimal = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /**
     * 速さ優先のとき、考える時間をできるだけ短くする。
     *  - 2.5 系：thinkingBudget 0（考えない）
     *  - 3 以降：thinkingLevel "minimal"（受け付けないモデル、例 3.8 Flash は "low"）
     */
    private fun thinkingConfig(model: String, fast: Boolean): JSONObject? {
        if (!fast || model in noThinkingCfg) return null
        val m = model.lowercase()
        return when {
            m.startsWith("gemma") -> null
            m.startsWith("gemini-2.5") -> if (m.contains("pro")) null else JSONObject().put("thinkingBudget", 0)
            Regex("^gemini-([3-9]|\\d{2})").containsMatchIn(m) ->
                JSONObject().put("thinkingLevel", if (model in noMinimal || m.contains("pro")) "low" else "minimal")
            else -> null
        }
    }

    fun generate(
        key: String, model: String, system: String?, parts: JSONArray, json: Boolean,
        fast: Boolean = false, timeoutMs: Int = 180_000,
    ): String {
        var tries = 0
        while (true) {
            val cfg = thinkingConfig(model, fast)
            try {
                return generateOnce(key, model, system, parts, json, cfg, timeoutMs)
            } catch (e: HttpError) {
                val msg = e.message ?: ""
                val aboutThinking = msg.contains("thinking", ignoreCase = true) || msg.contains("minimal", ignoreCase = true)
                if (e.code != 400 || cfg == null || !aboutThinking || ++tries > 2) throw e
                if (cfg.optString("thinkingLevel") == "minimal") noMinimal.add(model) else noThinkingCfg.add(model)
            }
        }
    }

    private fun generateOnce(key: String, model: String, system: String?, parts: JSONArray, json: Boolean, thinking: JSONObject?, timeoutMs: Int): String {
        // Gemma は systemInstruction と JSON 指定を受け付けないので、本文の先頭に入れる
        val gemma = model.startsWith("gemma")
        val body = JSONObject().apply {
            if (system != null && !gemma) put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            val ps = if (system != null && gemma) {
                JSONArray().put(JSONObject().put("text", system)).also { a -> for (i in 0 until parts.length()) a.put(parts.get(i)) }
            } else parts
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", ps)))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.2)
                if (json && !gemma) put("responseMimeType", "application/json")
                if (thinking != null) put("thinkingConfig", thinking)
            })
        }
        val resp = Http.post(
            "$BASE/models/${URLEncoder.encode(model, "UTF-8")}:generateContent",
            mapOf("x-goog-api-key" to key),
            body.toString().toByteArray(),
            "application/json",
            timeoutMs = timeoutMs,
        )
        val j = JSONObject(resp)
        val cands = j.optJSONArray("candidates") ?: throw HttpError(200, "応答が空です: ${resp.take(200)}")
        if (cands.length() == 0) return ""
        val ps = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return (0 until ps.length()).joinToString("") {
            val p = ps.getJSONObject(it)
            if (p.optBoolean("thought")) "" else p.optString("text")
        }
    }

    /** 声を文字にする（Gemini は音声も聞ける）。文字と言語のコードを返す */
    fun transcribe(key: String, model: String, wav: File, lang: String, timeoutMs: Int): Pair<String, String> {
        val ask = if (lang.isNotBlank()) {
            "Transcribe this audio exactly as spoken (language code: $lang). Do not translate. If there is no speech, return an empty text. Answer only with JSON: {\"text\": \"...\", \"language\": \"$lang\"}"
        } else {
            "Transcribe this audio exactly as spoken, in its original language. Do not translate. If there is no speech, return an empty text. Answer only with JSON: {\"text\": \"...\", \"language\": \"<ISO 639-1 code>\"}"
        }
        val parts = JSONArray()
            .put(JSONObject().put("text", ask))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", Base64.encodeToString(wav.readBytes(), Base64.NO_WRAP))))
        val out = generate(key, model, null, parts, json = true, fast = true, timeoutMs = timeoutMs)
        val a = out.indexOf('{')
        val b = out.lastIndexOf('}')
        if (a < 0 || b <= a) return out.trim() to lang
        val j = JSONObject(out.substring(a, b + 1))
        return j.optString("text").trim() to j.optString("language", lang)
    }

    fun text(key: String, model: String, system: String, user: String, fast: Boolean, timeoutMs: Int): String =
        generate(key, model, system, JSONArray().put(JSONObject().put("text", user)), json = true, fast = fast, timeoutMs = timeoutMs)

    fun listModels(key: String): List<String> {
        val resp = Http.get("$BASE/models?pageSize=200", mapOf("x-goog-api-key" to key))
        val arr = JSONObject(resp).optJSONArray("models") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { m ->
                val methods = m.optJSONArray("supportedGenerationMethods")
                methods != null && (0 until methods.length()).any { methods.getString(it) == "generateContent" }
            }
            .map { it.optString("name").removePrefix("models/") }
            .filter { it.startsWith("gemini") || it.startsWith("gemma") }
    }
}

/** Cloudflare Workers AI（聞き直しの予備）。無料：1日1万ニューロン ≒ whisper-large-v3-turbo で約3.5時間 */
object Cloudflare {
    const val WHISPER = "@cf/openai/whisper-large-v3-turbo"

    /** 1日に文字起こしできる音声の長さの目安（秒） */
    const val DAILY_SEC = 12_800.0

    /** 文字と、聞き取った言語（lang が空なら Whisper が言語を当てる）を返す */
    fun transcribe(account: String, token: String, wav: File, lang: String, prompt: String, timeoutMs: Int): Pair<String, String> {
        val body = JSONObject()
            .put("audio", Base64.encodeToString(wav.readBytes(), Base64.NO_WRAP))
            .put("task", "transcribe")
        if (lang.isNotBlank()) body.put("language", lang)
        if (prompt.isNotBlank()) body.put("initial_prompt", prompt)
        val resp = Http.post(
            "https://api.cloudflare.com/client/v4/accounts/${account.trim()}/ai/run/$WHISPER",
            mapOf("Authorization" to "Bearer ${token.trim()}"),
            body.toString().toByteArray(),
            "application/json",
            timeoutMs,
        )
        val j = JSONObject(resp)
        if (!j.optBoolean("success", true)) throw HttpError(200, j.optJSONArray("errors")?.toString()?.take(200) ?: "失敗")
        val r = j.optJSONObject("result") ?: return "" to lang
        return r.optString("text").trim() to (r.optJSONObject("transcription_info")?.optString("language")?.takeIf { it.isNotBlank() } ?: lang)
    }

    /** つながるか確かめる（トークンの確認） */
    fun verify(token: String): String {
        val j = JSONObject(Http.get("https://api.cloudflare.com/client/v4/user/tokens/verify", mapOf("Authorization" to "Bearer ${token.trim()}")))
        return if (j.optBoolean("success")) "OK" else j.optJSONArray("errors")?.toString()?.take(150) ?: "失敗"
    }
}

/** OpenRouter（訳・回答案の予備）。:free のモデルは1日50回まで（10ドル入れると1000回） */
object OpenRouter {
    private const val BASE = "https://openrouter.ai/api/v1"

    fun chat(key: String, model: String, system: String, user: String, timeoutMs: Int): String {
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
        }
        val resp = Http.post(
            "$BASE/chat/completions",
            mapOf("Authorization" to "Bearer ${key.trim()}", "X-Title" to "interpreter"),
            body.toString().toByteArray(),
            "application/json",
            timeoutMs,
        )
        val j = JSONObject(resp)
        j.optJSONObject("error")?.let { throw HttpError(it.optInt("code", 500), it.optString("message").take(200)) }
        return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    /** :free のモデルの一覧（文脈の長さが十分なもの） */
    fun listFreeModels(key: String): List<String> {
        val resp = Http.get("$BASE/models", mapOf("Authorization" to "Bearer ${key.trim()}"))
        val arr = JSONObject(resp).optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("id").endsWith(":free") && it.optInt("context_length", 0) >= 16_000 }
            .map { it.optString("id") }
    }
}

/**
 * OpenAI と同じ形の API（Cerebras・Mistral・SambaNova・GitHub Models・NVIDIA・Hugging Face・Cloudflare など）。
 * 答えを JSON にする指定は受け付けない所があるので送らない（指示文で JSON を頼み、読むときに取り出す）。
 */
object OpenAiCompat {
    fun chat(base: String, key: String, model: String, system: String, user: String, timeoutMs: Int): String {
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
        }
        val resp = Http.post(
            "$base/chat/completions",
            mapOf("Authorization" to "Bearer ${key.trim()}"),
            body.toString().toByteArray(),
            "application/json",
            timeoutMs,
        )
        val j = JSONObject(resp)
        j.optJSONObject("error")?.let { throw HttpError(it.optInt("code", 500), it.optString("message").take(200)) }
        return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    /** 文字と、聞き取った言語（返してくれれば）を返す */
    fun transcribe(base: String, key: String, model: String, wav: File, lang: String, timeoutMs: Int): Pair<String, String> {
        val boundary = "----interpreter${System.nanoTime()}"
        val out = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("model", model)
        if (lang.isNotBlank()) field("language", lang)
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${wav.name}\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        out.write(wav.readBytes())
        out.write("\r\n--$boundary--\r\n".toByteArray())
        val resp = Http.post(
            "$base/audio/transcriptions",
            mapOf("Authorization" to "Bearer ${key.trim()}"),
            out.toByteArray(),
            "multipart/form-data; boundary=$boundary",
            timeoutMs,
        )
        val j = JSONObject(resp)
        return j.optString("text").trim() to j.optString("language", lang)
    }

    fun listModels(url: String, key: String): Int {
        val resp = Http.get(url, mapOf("Authorization" to "Bearer ${key.trim()}"))
        val t = resp.trim()
        return if (t.startsWith("[")) JSONArray(t).length() else (JSONObject(t).optJSONArray("data")?.length() ?: 0)
    }
}

/** Deepgram（聞き取り。はじめに無料の分がある）。言語を当てることもできる */
object Deepgram {
    fun transcribe(key: String, model: String, wav: File, lang: String, timeoutMs: Int): Pair<String, String> {
        val q = if (lang.isNotBlank()) "language=$lang" else "detect_language=true"
        val resp = Http.post(
            "https://api.deepgram.com/v1/listen?model=${URLEncoder.encode(model, "UTF-8")}&smart_format=true&$q",
            mapOf("Authorization" to "Token ${key.trim()}"),
            wav.readBytes(),
            "audio/wav",
            timeoutMs,
        )
        val ch = JSONObject(resp).optJSONObject("results")?.optJSONArray("channels")?.optJSONObject(0) ?: return "" to lang
        val text = ch.optJSONArray("alternatives")?.optJSONObject(0)?.optString("transcript").orEmpty().trim()
        return text to ch.optString("detected_language", lang)
    }

    fun verify(key: String): String {
        val j = JSONObject(Http.get("https://api.deepgram.com/v1/projects", mapOf("Authorization" to "Token ${key.trim()}")))
        return "プロジェクト ${j.optJSONArray("projects")?.length() ?: 0} 個"
    }
}
