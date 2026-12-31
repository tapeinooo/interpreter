package app.interpreter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 使うモデル1つ（provider は groq・gemini・openrouter・cloudflare） */
data class Cand(val provider: String, val model: String) {
    val key: String get() = if (model.isEmpty()) provider else "$provider:$model"

    companion object {
        fun parse(lines: String): List<Cand> = lines.lines().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
            val i = line.indexOf(':')
            if (i < 0) Cand(line.lowercase(), "") else Cand(line.substring(0, i).trim().lowercase(), line.substring(i + 1).trim())
        }
    }
}

/** 回答案1つ：自分の言語の文と、相手の言語の文 */
data class Reply(val style: ReplyStyle, val mine: String, val theirs: String)

/**
 * 訳・回答案・聞き直し。
 * 上のモデルから使い、制限にかかったら（RateLimited）しばらく休ませて次へ。
 * 遅いモデル（いつも 6 秒以上）は後ろに回す。
 */
object Ai {
    private const val SLOW_MS = 6_000L

    class NoKey : Exception("設定で AI のキーを入れてください")

    // ── 速さの記録（遅いモデルを後ろに回す） ──
    private fun lat(ctx: Context) = ctx.getSharedPreferences("latency", Context.MODE_PRIVATE)

    private fun recordMs(ctx: Context, c: Cand, ms: Long) {
        val p = lat(ctx)
        val old = p.getLong(c.key, -1)
        val avg = if (old < 0) ms else (old * 0.7 + ms * 0.3).toLong()
        p.edit().putLong(c.key, avg).apply()
    }

    fun avgMs(ctx: Context, c: Cand): Long? = lat(ctx).getLong(c.key, -1).takeIf { it >= 0 }

    /** 設定に出す名前：auto なら、いま選ばれているモデル */
    fun shown(ctx: Context, st: Settings, c: Cand): Cand = resolve(ctx, st, c, fetch = false)

    private fun ordered(ctx: Context, list: List<Cand>): List<Cand> {
        val (slow, fast) = list.partition { (avgMs(ctx, it) ?: 0) > SLOW_MS }
        return fast + slow
    }

    /** OpenAI と同じ形の API の入り口（キーは設定の「最初の設定」で、それぞれ入れる） */
    val COMPAT = linkedMapOf<String, String>(
    )

    private fun cfBase(st: Settings) = "https://api.cloudflare.com/client/v4/accounts/${st.cfAccountId.trim()}/ai/v1"

    private fun hasKey(st: Settings, c: Cand) = when (c.provider) {
        "groq" -> st.groqKey.isNotBlank()
        "gemini" -> st.geminiKey.isNotBlank()
        "openrouter" -> st.openRouterKey.isNotBlank()
        "cloudflare" -> st.cfAccountId.isNotBlank() && st.cfToken.isNotBlank()
        else -> st.key(c.provider).isNotBlank()
    }

    /** 順に試す。全部だめなら、それぞれの理由をまとめて投げる */
    // ── Gemini のモデルを自動で選ぶ（auto-lite・auto-flash） ──

    private const val MODELS_MS = 24 * 3600_000L

    /** 使える Gemini のモデルの一覧（1 日に 1 回取り直す） */
    private fun geminiModels(ctx: Context, st: Settings, fetch: Boolean): List<String> {
        val p = ctx.getSharedPreferences("gemini_models", Context.MODE_PRIVATE)
        val cached = p.getString("list", "").orEmpty().split(",").filter { it.isNotBlank() }
        if (!fetch || (cached.isNotEmpty() && System.currentTimeMillis() - p.getLong("at", 0) < MODELS_MS)) return cached
        return try {
            Gemini.listModels(st.geminiKey).also {
                p.edit().putString("list", it.joinToString(",")).putLong("at", System.currentTimeMillis()).apply()
            }
        } catch (e: Exception) {
            cached
        }
    }

    /** OpenRouter の無料のモデル（:free）の一覧（1 日に 1 回取り直す） */
    private fun openRouterFree(ctx: Context, st: Settings, fetch: Boolean): List<String> {
        val p = ctx.getSharedPreferences("openrouter_models", Context.MODE_PRIVATE)
        val cached = p.getString("list", "").orEmpty().split(",").filter { it.isNotBlank() }
        if (!fetch || (cached.isNotEmpty() && System.currentTimeMillis() - p.getLong("at", 0) < MODELS_MS)) return cached
        return try {
            OpenRouter.listFreeModels(st.openRouterKey).also {
                p.edit().putString("list", it.joinToString(",")).putLong("at", System.currentTimeMillis()).apply()
            }
        } catch (e: Exception) {
            cached
        }
    }

    /** 訳に向く無料のモデルを、この順で探す（名前の一部） */
    private val OPENROUTER_PREF = listOf("gpt-oss-120b", "llama-3.3-70b", "deepseek", "qwen3", "gemma-3-27b", "mistral-small", "llama")

    /**
     * auto-lite → いちばん新しい Flash-Lite、auto-flash → いちばん新しい Flash（試しの版は後回し）。
     * openrouter:auto-free → その日に使える無料のモデルから、訳に向くものを選ぶ（無料のモデルはよく入れ替わるため）。
     */
    private fun resolve(ctx: Context, st: Settings, c: Cand, fetch: Boolean = true): Cand {
        if (c.provider == "openrouter" && c.model == "auto-free") {
            val free = openRouterFree(ctx, st, fetch)
            val best = OPENROUTER_PREF.firstNotNullOfOrNull { k -> free.firstOrNull { it.contains(k, ignoreCase = true) } } ?: free.firstOrNull()
            return if (best != null) Cand("openrouter", best) else c
        }
        if (c.provider != "gemini" || !c.model.startsWith("auto")) return c
        // auto-lite・auto-lite2・auto-lite3 …：新しい順に 1 番目・2 番目・3 番目（Gemini の無料の回数はモデルごとなので、並べるほど多く使える）
        val m = Regex("^auto-(lite|flash|gemma)(\\d*)$").find(c.model) ?: return c
        val kind = m.groupValues[1]
        val nth = (m.groupValues[2].toIntOrNull() ?: 1) - 1
        val bad = listOf("tts", "image", "live", "audio", "embedding", "thinking", "learnlm")
        fun version(n: String) = Regex("^(?:gemini|gemma)-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        fun sizeB(n: String) = Regex("(\\d+)b").find(n.lowercase().substringAfter("gemma-"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val all = geminiModels(ctx, st, fetch).filter { n -> bad.none { n.lowercase().contains(it) } }
        val ranked = when (kind) {
            // Gemma：訳に足りる大きさ（12B 以上）を、大きい順・新しい順に
            "gemma" -> all.filter { it.lowercase().startsWith("gemma-") && sizeB(it) >= 12 }
                .sortedWith(compareByDescending<String> { sizeB(it) }.thenByDescending { version(it) })
            else -> all.filter { n ->
                val l = n.lowercase()
                l.startsWith("gemini-") && (if (kind == "lite") l.contains("flash-lite") else l.contains("flash") && !l.contains("lite"))
            }.sortedByDescending { n -> version(n) - (if (n.contains("preview") || n.contains("exp")) 0.5 else 0.0) }
        }
        val pick = ranked.getOrNull(nth)
        if (pick != null) return Cand("gemini", pick)
        // 一覧がまだ取れていないときの予備（1 番目だけ）。2 番目以降がなければ使わない（空の名前）
        return if (nth == 0 && ranked.isEmpty()) {
            Cand("gemini", when (kind) { "lite" -> "gemini-2.5-flash-lite"; "flash" -> "gemini-2.5-flash"; else -> "gemma-3-27b-it" })
        } else Cand("gemini", "")
    }

    // ── 使った回数（今日の分） ──

    private fun usage(ctx: Context) = ctx.getSharedPreferences("usage", Context.MODE_PRIVATE)
    private fun today() = java.time.LocalDate.now().toString()

    private fun recordUse(ctx: Context, c: Cand, audioSec: Double = 0.0) {
        val p = usage(ctx)
        val d = today()
        val e = p.edit()
        if (p.getString("day", "") != d) {
            e.clear().putString("day", d)
        }
        val n = if (p.getString("day", "") == d) p.getInt("n|${c.key}", 0) else 0
        val a = if (p.getString("day", "") == d) p.getFloat("a|${c.key}", 0f) else 0f
        e.putInt("n|${c.key}", n + 1).putFloat("a|${c.key}", a + audioSec.toFloat())
        Http.lastRemaining.get()?.let { e.putInt("r|${c.key}", it) }
        e.apply()
    }

    /** 設定に出す：今日使った回数（あと何回か分かれば、それも）と、聞いた音声の長さ */
    fun usageText(ctx: Context, st: Settings, c: Cand): String {
        val p = usage(ctx)
        val key = resolve(ctx, st, c, fetch = false).key
        if (p.getString("day", "") != today()) return ""
        val n = p.getInt("n|$key", 0)
        if (n == 0) return ""
        val r = if (p.contains("r|$key")) "・あと ${p.getInt("r|$key", 0)} 回" else ""
        val a = p.getFloat("a|$key", 0f)
        val audio = if (a > 0f) "・音声 ${"%.0f".format(a / 60)} 分" else ""
        return "今日 $n 回$r$audio"
    }

    private fun <T> firstOk(ctx: Context, st: Settings, list: List<Cand>, what: String = "AI", call: (Cand) -> T): Pair<T, Cand> {
        val usable = ordered(ctx, list.filter { hasKey(st, it) }.map { resolve(ctx, st, it) }.filter { it.model.isNotEmpty() || it.provider == "cloudflare" }.distinct())
        if (usable.isEmpty()) {
            AppLog.add(what, "使える AI がない（キーなし）")
            throw NoKey()
        }
        val errors = mutableListOf<String>()
        // つながらない（電波が悪いなど）が続いたら、ほかの AI も同じなので早めにあきらめる（待たせないため）
        var netFails = 0
        for (c in usable) {
            if (netFails >= 2) {
                errors += "ネットにつながりません"
                break
            }
            if (!Cooldown.ok(c.key)) {
                errors += "${c.key}: 休み中（あと${Cooldown.remainingMs(c.key) / 60_000 + 1}分）"
                continue
            }
            val t0 = System.currentTimeMillis()
            try {
                Http.lastRemaining.remove()
                val r = call(c)
                recordMs(ctx, c, System.currentTimeMillis() - t0)
                recordUse(ctx, c, audioSec.get() ?: 0.0)
                AppLog.add(what, "OK ${c.key}（${System.currentTimeMillis() - t0}ms）")
                return r to c
            } catch (e: RateLimited) {
                Cooldown.set(c.key, e.waitMs, e.message ?: "")
                errors += "${c.key}: 制限"
            } catch (e: HttpError) {
                // キーの間違い・モデルがないなど。しばらく使わない
                // 支払いの設定が要る（402）：今日はもう使わない
                if (e.code == 402) Cooldown.set(c.key, 24 * 3600_000L, e.message ?: "")
                else if (e.code in listOf(401, 403, 404)) Cooldown.set(c.key, 10 * 60_000L, e.message ?: "")
                // 400 はその1回の頼み方の問題のことが多い（JSON がうまく作れなかったなど）ので、短く休ませるだけ
                else if (e.code == 400) Cooldown.set(c.key, 60_000L, e.message ?: "")
                errors += "${c.key}: ${why(e)}"
            } catch (e: java.io.IOException) {
                // つながらない（名前が引けない・つなげない・つなぐ途中で時間切れ）だけを数える。返事が遅いだけのときは数えない
                val noNet = e is java.net.UnknownHostException || e is java.net.ConnectException ||
                    e is java.net.NoRouteToHostException || (e is java.net.SocketTimeoutException && e.message?.contains("connect", true) == true)
                if (noNet) netFails++ else recordMs(ctx, c, System.currentTimeMillis() - t0)
                errors += "${c.key}: ${if (noNet) "つながらない" else "時間切れ・とぎれた"}（${e.javaClass.simpleName}）"
            } catch (e: Exception) {
                recordMs(ctx, c, System.currentTimeMillis() - t0)
                errors += "${c.key}: ${e.message?.take(80)}"
            }
        }
        errors.forEach { AppLog.add(what, "だめ $it") }
        AppLog.add(what, "全部だめ（${usable.size} 個）")
        throw Exception("AI が使えませんでした\n" + errors.joinToString("\n"))
    }

    private fun chatOnce(st: Settings, c: Cand, system: String, user: String): String = when (c.provider) {
        "groq" -> Groq.chat(st.groqKey, c.model, system, user, fast = true, timeoutMs = 30_000)
        "gemini" -> Gemini.text(st.geminiKey, c.model, system, user, fast = true, timeoutMs = 30_000)
        "openrouter" -> OpenRouter.chat(st.openRouterKey, c.model, system, user, timeoutMs = 40_000)
        "cloudflare" -> OpenAiCompat.chat(cfBase(st), st.cfToken, c.model, system, user, 40_000)
        in COMPAT -> OpenAiCompat.chat(COMPAT.getValue(c.provider), st.key(c.provider), c.model, system, user, 40_000)
        else -> throw IllegalArgumentException("知らない AI: ${c.provider}")
    }

    /** 文の中の JSON を取り出す（```json で囲まれていても読む） */
    private fun json(text: String): JSONObject {
        val a = text.indexOf('{')
        val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) throw Exception("答えの形が違います: ${text.take(80)}")
        return JSONObject(text.substring(a, b + 1))
    }

    private fun history(turns: List<Turn>, st: Settings, max: Int = 8): String {
        val me = Langs.of(st.myLang)
        val them = Langs.of(st.partnerLang)
        return turns.takeLast(max).joinToString("\n") { t ->
            val who = if (t.mine) "User (${me.english})" else "Partner (${them.english})"
            "$who: ${t.source}" + if (t.translation.isNotBlank()) "  [translation: ${t.translation}]" else ""
        }
    }

    /** text を from から to に訳す。recent は前後の流れ（言葉の選び方の手がかり） */
    fun translate(ctx: Context, st: Settings, text: String, from: Lang, to: Lang, recent: List<Turn>): String =
        translateFull(ctx, st, text, from, to, recent, withBack = false).first

    /**
     * 訳と、訳し戻し（withBack のとき）を 1 回の頼みごとで作る。
     * 訳し戻しは、訳した文をもう一度 from の言語に直訳したもの。意味が変わっていないか、話した人が確かめるため。
     * 返すのは（訳, 訳し戻し）。訳し戻しを頼まないときや、返ってこなかったときは ""。
     */
    fun translateFull(ctx: Context, st: Settings, text: String, from: Lang, to: Lang, recent: List<Turn>, withBack: Boolean): Pair<String, String> {
        val back = if (withBack) {
            "\n- Also give \"back\": a literal translation of your ${to.english} translation back into ${from.english}, so the speaker can check that the meaning was kept."
        } else ""
        val shape = if (withBack) "{\"translation\": \"...\", \"back\": \"...\"}" else "{\"translation\": \"...\"}"
        val system = """
You are a skilled live interpreter between ${from.english} and ${to.english}.
Translate the given utterance from ${from.english} into ${to.english}.
- Keep the meaning, tone and level of politeness. Use natural spoken language.
- The text may come from speech recognition and contain mistakes; infer what was meant.
- Do not add explanations.$back
Answer only with JSON: $shape
""".trim()
        val ctxText = history(recent, st)
        val user = buildString {
            if (ctxText.isNotBlank()) append("Conversation so far (for context only):\n").append(ctxText).append("\n\n")
            append("Translate this from ${from.english} into ${to.english}:\n").append(text)
        }
        val (out, _) = firstOk(ctx, st, Cand.parse(st.chatModels), "訳") { c ->
            val j = json(chatOnce(st, c, system, user))
            val r = j.optString("translation").trim()
            if (r.isEmpty()) throw Exception("訳が空でした")
            r to j.optString("back").trim()
        }
        return out
    }

    /** 短い決まり文句をまとめて訳す（1 回の頼みごとで。よく使うひとこと用） */
    fun translateMany(ctx: Context, st: Settings, texts: List<String>, from: Lang, to: Lang): List<String> {
        if (texts.isEmpty()) return emptyList()
        val system = """
You translate short set phrases from ${from.english} into ${to.english} for a face-to-face conversation with a stranger.
- Natural, polite spoken ${to.english}. Keep each phrase short.
- Return exactly ${texts.size} translations, in the same order.
Answer only with JSON: {"translations": ["...", "..."]}
""".trim()
        val user = texts.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")
        val (out, _) = firstOk(ctx, st, Cand.parse(st.chatModels), "ひとこと") { c ->
            val arr = json(chatOnce(st, c, system, user)).optJSONArray("translations") ?: throw Exception("訳が空でした")
            val list = (0 until arr.length()).map { arr.optString(it).trim() }
            if (list.size != texts.size || list.any { it.isEmpty() }) throw Exception("訳の数が合いません")
            list
        }
        return out
    }

    /** AI の具合（会話の画面の色の点）。0＝使える、1＝残り少ない、2＝使えない、3＝ネットなし、-1＝キーなし */
    data class Health(val level: Int, val text: String)

    /**
     * いま使える訳・聞き取りの AI の数から、具合を見る（ネットには出ない。休み中かどうかとキーだけで見る）。
     * 訳が 3 つ以上・聞き取りが 1 つ以上なら「使える」、どちらかが少なければ「残り少ない」、訳が 0 なら「使えない」。
     */
    fun health(ctx: Context, st: Settings): Health {
        if (!hasAnyKey(st)) return Health(-1, "AI のキーが入っていません（⚙ →「最初の設定」）")
        if (!Net.online(ctx)) return Health(3, "ネットにつながっていません。訳と AI の聞き取りは使えません（覚えたひとことは出せます）")
        fun ready(list: List<Cand>) = list.filter { hasKey(st, it) }
            .map { resolve(ctx, st, it, fetch = false) }
            .filter { it.model.isNotEmpty() || it.provider == "cloudflare" }
            .distinct()
            .partition { Cooldown.ok(it.key) }
        val (chatOk, chatRest) = ready(Cand.parse(st.chatModels))
        val (sttOk, sttRest) = ready(Cand.parse(st.sttModels))
        val detail = "訳に使える AI ${chatOk.size} 個（休み中 ${chatRest.size}）・聞き取り ${sttOk.size} 個（休み中 ${sttRest.size}）"
        return when {
            chatOk.isEmpty() -> Health(2, "AI が使えません（どれも休み中）。$detail。しばらくすると戻ります")
            chatOk.size < 3 || sttOk.isEmpty() -> Health(1, "AI が残り少なくなっています。$detail")
            else -> Health(0, "AI は使えます。$detail")
        }
    }

    /** キーが 1 つでも入っているか */
    fun hasAnyKey(st: Settings): Boolean =
        st.geminiKey.isNotBlank() || st.groqKey.isNotBlank() || st.openRouterKey.isNotBlank() ||
            (st.cfAccountId.isNotBlank() && st.cfToken.isNotBlank())

    /** はじめての設定の案内で使う：そのサービスで、実際に短い頼みごとを 1 回してみる（つながれば true） */
    fun quickCheck(ctx: Context, st: Settings, provider: String): Pair<Boolean, String> = try {
        val c = Cand.parse(st.chatModels).firstOrNull { it.provider == provider } ?: Cand(provider, if (provider == "gemini") "auto-lite" else "")
        val r = resolve(ctx, st, c)
        chatOnce(st, r, "Answer only with JSON: {\"ok\": true}", "ping")
        true to "つながりました（${r.model}）。これで使えます"
    } catch (e: Exception) {
        false to why(e)
    }

    /** 相手の言葉 partner に、自分がどう返すかの案 */
    fun suggest(ctx: Context, st: Settings, recent: List<Turn>, styles: List<ReplyStyle>): List<Reply> {
        if (styles.isEmpty()) return emptyList()
        val me = Langs.of(st.myLang)
        val them = Langs.of(st.partnerLang)
        val list = styles.mapIndexed { i, s -> "${i + 1}. ${s.ask}" }.joinToString("\n")
        val system = """
You help the user (who speaks ${me.english}) talk with a partner (who speaks ${them.english}).
Read the conversation and write what the user could say next, in reply to the partner's last words.
Write exactly ${styles.size} replies, in this order:
$list
Each reply is natural spoken language, one or two sentences, fitting the situation.
For each, give the reply in ${me.english} ("mine") and the same meaning in ${them.english} ("theirs").
Answer only with JSON: {"replies": [{"mine": "...", "theirs": "..."}]}
""".trim()
        val user = "Conversation:\n" + history(recent, st, 12)
        val (out, _) = firstOk(ctx, st, Cand.parse(st.chatModels), "返事の案") { c ->
            val arr: JSONArray = json(chatOnce(st, c, system, user)).optJSONArray("replies") ?: throw Exception("案が空でした")
            val rs = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val mine = o.optString("mine").trim()
                val theirs = o.optString("theirs").trim()
                if (mine.isEmpty() || theirs.isEmpty()) null else Reply(styles.getOrElse(i) { styles.last() }, mine, theirs)
            }
            if (rs.isEmpty()) throw Exception("案が空でした")
            rs
        }
        return out
    }

    /**
     * 録った声を Whisper で文字にする。lang が null なら言語も当てる（全自動のとき）。
     * 返すのは（文字, 言語のコード）。言語が分からなければコードは ""
     */
    /** 聞き直しで送る音声の長さ（使った量の記録用。Groq は 1 回 10 秒から数える） */
    private val audioSec = ThreadLocal<Double?>()

    fun transcribe(ctx: Context, st: Settings, wav: File, lang: Lang?): Pair<String, String> {
        audioSec.set(maxOf(10.0, (wav.length() - 44) / 2.0 / SAMPLE_RATE))
        val out = try {
            firstOk(ctx, st, Cand.parse(st.sttModels), "聞き取り") { c ->
                val code = lang?.whisper ?: ""
                when (c.provider) {
                    "groq" -> Groq.transcribe(st.groqKey, c.model, wav, code, "", 30_000)
                    "cloudflare" -> Cloudflare.transcribe(st.cfAccountId, st.cfToken, wav, code, "", 40_000)
                    "gemini" -> Gemini.transcribe(st.geminiKey, c.model, wav, code, 40_000)
                    in COMPAT -> OpenAiCompat.transcribe(COMPAT.getValue(c.provider), st.key(c.provider), c.model, wav, code, 40_000)
                    else -> throw IllegalArgumentException("聞き取りに使えない AI: ${c.provider}")
                }
            }.first
        } finally {
            audioSec.remove()
        }
        val (text, detected) = out
        return text to (lang?.code ?: Langs.find(detected, text))
    }

    /** 聞き直しに使える AI のキーがあるか */
    fun canTranscribe(st: Settings): Boolean = Cand.parse(st.sttModels).any { hasKey(st, it) }

    /** 設定の「つながるか確かめる」 */
    /** 断られた理由を、分かる言葉にする */
    fun why(e: Exception): String = when (e) {
        is RateLimited -> "いまは制限中（キーは使えます。しばらくすると戻ります）"
        is HttpError -> when (e.code) {
            402 -> "使えません（無料では使えない状態。支払いの設定が要ります）"
            401, 403 -> "キーが違うか、使う権限がありません"
            404 -> "モデルが見つかりません（名前が変わったかも）"
            else -> "だめ（${e.message?.take(80)}）"
        }
        else -> "だめ（${e.message?.take(80)}）"
    }

    /** 1 秒の無音の WAV（聞き取りを試す用） */
    private fun silentWav(ctx: Context): File {
        val f = File(ctx.cacheDir, "test-silence.wav")
        val w = WavWriter(f)
        w.write(ShortArray(SAMPLE_RATE), SAMPLE_RATE)
        w.close()
        return f
    }

    /**
     * 設定の「つながるか確かめる」：一覧を見るだけでなく、実際に短い頼みごとを 1 回して確かめる
     * （一覧は返すのに、頼みごとは支払いがないと断るサービスがあるため）。
     * 訳は順の中のそのサービスの最初のモデルで、聞き取りは 1 秒の無音で試す。
     */
    fun test(ctx: Context, st: Settings): String {
        val chat = Cand.parse(st.chatModels)
        val stt = Cand.parse(st.sttModels)
        // Groq の JSON 指定は、文の中に「json」がないと断られるので入れる
        val sys = "Answer only with JSON: {\"ok\": true}"
        fun chatTry(provider: String): String {
            val c = chat.firstOrNull { it.provider == provider } ?: return "訳の順に入っていない"
            val r = resolve(ctx, st, c)
            val out = chatOnce(st, r, sys, "ping")
            return "訳 OK（${r.model}${if (out.isBlank()) "・返事が空" else ""}）"
        }
        fun sttTry(provider: String): String? {
            val c = stt.firstOrNull { it.provider == provider } ?: return null
            val r = resolve(ctx, st, c)
            val wav = silentWav(ctx)
            when (provider) {
                "groq" -> Groq.transcribe(st.groqKey, r.model, wav, "ja", "", 30_000)
                "cloudflare" -> Cloudflare.transcribe(st.cfAccountId, st.cfToken, wav, "ja", "", 40_000)
                "gemini" -> Gemini.transcribe(st.geminiKey, r.model, wav, "ja", 40_000)
                else -> return null
            }
            return "聞き取り OK"
        }
        fun run(name: String, provider: String, ok: Boolean): String {
            if (!ok) return "・$name：キーなし"
            val parts = mutableListOf<String>()
            try {
                parts += chatTry(provider)
            } catch (e: Exception) {
                parts += "訳：" + why(e)
            }
            try {
                sttTry(provider)?.let { parts += it }
            } catch (e: Exception) {
                parts += "聞き取り：" + why(e)
            }
            return "・$name：" + parts.joinToString("／")
        }
        return listOf(
            run("Groq", "groq", st.groqKey.isNotBlank()),
            run("Gemini", "gemini", st.geminiKey.isNotBlank()),
            run("Cloudflare", "cloudflare", st.cfToken.isNotBlank() && st.cfAccountId.isNotBlank()),
            run("OpenRouter", "openrouter", st.openRouterKey.isNotBlank()),
        ).plus(COMPAT.keys.map { id -> run(Settings.PROVIDER_LABELS[id] ?: id, id, st.key(id).isNotBlank()) })
            .joinToString("\n")
    }
}
