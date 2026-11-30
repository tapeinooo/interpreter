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

    private fun ordered(ctx: Context, list: List<Cand>): List<Cand> {
        val (slow, fast) = list.partition { (avgMs(ctx, it) ?: 0) > SLOW_MS }
        return fast + slow
    }

    private fun hasKey(st: Settings, c: Cand) = when (c.provider) {
        "groq" -> st.groqKey.isNotBlank()
        "gemini" -> st.geminiKey.isNotBlank()
        "openrouter" -> st.openRouterKey.isNotBlank()
        "cloudflare" -> st.cfAccountId.isNotBlank() && st.cfToken.isNotBlank()
        else -> false
    }

    /** 順に試す。全部だめなら、それぞれの理由をまとめて投げる */
    private fun <T> firstOk(ctx: Context, st: Settings, list: List<Cand>, call: (Cand) -> T): Pair<T, Cand> {
        val usable = ordered(ctx, list.filter { hasKey(st, it) })
        if (usable.isEmpty()) throw NoKey()
        val errors = mutableListOf<String>()
        for (c in usable) {
            if (!Cooldown.ok(c.key)) {
                errors += "${c.key}: 休み中（あと${Cooldown.remainingMs(c.key) / 60_000 + 1}分）"
                continue
            }
            val t0 = System.currentTimeMillis()
            try {
                val r = call(c)
                recordMs(ctx, c, System.currentTimeMillis() - t0)
                return r to c
            } catch (e: RateLimited) {
                Cooldown.set(c.key, e.waitMs, e.message ?: "")
                errors += "${c.key}: 制限"
            } catch (e: HttpError) {
                // キーの間違い・モデルがないなど。しばらく使わない
                if (e.code in listOf(400, 401, 403, 404)) Cooldown.set(c.key, 10 * 60_000L, e.message ?: "")
                errors += "${c.key}: ${e.message?.take(80)}"
            } catch (e: Exception) {
                recordMs(ctx, c, System.currentTimeMillis() - t0)
                errors += "${c.key}: ${e.message?.take(80)}"
            }
        }
        throw Exception("AI が使えませんでした\n" + errors.joinToString("\n"))
    }

    private fun chatOnce(st: Settings, c: Cand, system: String, user: String): String = when (c.provider) {
        "groq" -> Groq.chat(st.groqKey, c.model, system, user, fast = true, timeoutMs = 30_000)
        "gemini" -> Gemini.text(st.geminiKey, c.model, system, user, fast = true, timeoutMs = 30_000)
        "openrouter" -> OpenRouter.chat(st.openRouterKey, c.model, system, user, timeoutMs = 40_000)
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
    fun translate(ctx: Context, st: Settings, text: String, from: Lang, to: Lang, recent: List<Turn>): String {
        val system = """
You are a skilled live interpreter between ${from.english} and ${to.english}.
Translate the given utterance from ${from.english} into ${to.english}.
- Keep the meaning, tone and level of politeness. Use natural spoken language.
- The text may come from speech recognition and contain mistakes; infer what was meant.
- Do not add explanations.
Answer only with JSON: {"translation": "..."}
""".trim()
        val ctxText = history(recent, st)
        val user = buildString {
            if (ctxText.isNotBlank()) append("Conversation so far (for context only):\n").append(ctxText).append("\n\n")
            append("Translate this from ${from.english} into ${to.english}:\n").append(text)
        }
        val (out, _) = firstOk(ctx, st, Cand.parse(st.chatModels)) { c ->
            val r = json(chatOnce(st, c, system, user)).optString("translation").trim()
            if (r.isEmpty()) throw Exception("訳が空でした")
            r
        }
        return out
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
        val (out, _) = firstOk(ctx, st, Cand.parse(st.chatModels)) { c ->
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
    fun transcribe(ctx: Context, st: Settings, wav: File, lang: Lang?): Pair<String, String> {
        val (out, _) = firstOk(ctx, st, Cand.parse(st.sttModels)) { c ->
            val code = lang?.code ?: ""
            when (c.provider) {
                "groq" -> Groq.transcribe(st.groqKey, c.model, wav, code, "", 30_000)
                "cloudflare" -> Cloudflare.transcribe(st.cfAccountId, st.cfToken, wav, code, "", 40_000)
                else -> throw IllegalArgumentException("聞き直しに使えない AI: ${c.provider}")
            }
        }
        val (text, detected) = out
        return text to (lang?.code ?: Langs.find(detected, text))
    }

    /** 聞き直しに使える AI のキーがあるか */
    fun canTranscribe(st: Settings): Boolean = Cand.parse(st.sttModels).any { hasKey(st, it) }

    /** 設定の「つながるか確かめる」 */
    fun test(st: Settings): String {
        fun run(name: String, ok: Boolean, f: () -> String): String =
            if (!ok) "・$name：キーなし" else try {
                "・$name：OK（${f()}）"
            } catch (e: Exception) {
                "・$name：だめ（${e.message?.take(100)}）"
            }
        return listOf(
            run("Groq", st.groqKey.isNotBlank()) { "モデル ${Groq.listModels(st.groqKey).size} 個" },
            run("Gemini", st.geminiKey.isNotBlank()) { "モデル ${Gemini.listModels(st.geminiKey).size} 個" },
            run("OpenRouter", st.openRouterKey.isNotBlank()) { "無料のモデル ${OpenRouter.listFreeModels(st.openRouterKey).size} 個" },
            run("Cloudflare", st.cfToken.isNotBlank() && st.cfAccountId.isNotBlank()) { Cloudflare.verify(st.cfToken) },
        ).joinToString("\n")
    }
}
