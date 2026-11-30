package app.interpreter

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 回答案のようす */
sealed class Suggest {
    data object Loading : Suggest()
    data class Done(val replies: List<Reply>) : Suggest()
    data class Failed(val message: String) : Suggest()
}

/**
 * 会話の流れ：聞く → 文字にする（必要なら聞き直す）→ 訳す → 読み上げる。
 * 💡 を押したら回答案を作る。
 */
object Talk {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 聞いている人（自分なら true、相手なら false、聞いていなければ null） */
    val listening = MutableStateFlow<Boolean?>(null)
    /** その場の文字 */
    val live = MutableStateFlow("")
    val level = MutableStateFlow(0f)
    /** 画面の上に出す知らせ（エラーなど） */
    val notice = MutableStateFlow("")
    /** 発言 id ごとの回答案 */
    val suggestions = MutableStateFlow<Map<Long, Suggest>>(emptyMap())

    private var listener: Listener? = null

    private fun langs(st: Settings, mine: Boolean): Pair<Lang, Lang> {
        val me = Langs.of(st.myLang)
        val them = Langs.of(st.partnerLang)
        return if (mine) me to them else them to me
    }

    // ── 聞く ──

    fun startListening(ctx: Context, mine: Boolean) {
        val st = Settings(ctx)
        if (listening.value != null) {
            stopListening(ctx)
            return
        }
        Speaker.stop()
        val (from, _) = langs(st, mine)
        live.value = ""
        notice.value = ""
        val l = Listener(
            ctx, from, st.autoStop,
            onText = { live.value = it },
            onLevel = { level.value = it },
            onSilence = { stopListening(ctx) },
            onError = { notice.value = it },
        )
        if (l.start()) {
            listener = l
            listening.value = mine
        }
    }

    fun stopListening(ctx: Context) {
        val l = listener ?: return
        val mine = listening.value ?: return
        listener = null
        l.stop { r ->
            listening.value = null
            level.value = 0f
            live.value = ""
            heard(ctx, mine, r)
        }
    }

    fun cancelListening() {
        listener?.cancel()
        listener = null
        listening.value = null
        level.value = 0f
        live.value = ""
    }

    private fun heard(ctx: Context, mine: Boolean, r: Listener.Result) {
        val st = Settings(ctx)
        val (from, to) = langs(st, mine)
        val wantRelisten = st.relisten && r.wav != null && r.seconds > 0.4 && Net.online(ctx)
        if (r.text.isBlank() && !wantRelisten) {
            notice.value = "聞き取れませんでした"
            return
        }
        val t = Turn(Store.newId(), mine, r.text, from.code, dstLang = to.code, busy = true)
        Store.put(t)
        scope.launch {
            var text = r.text
            if (wantRelisten) {
                try {
                    val better = withContext(Dispatchers.IO) { Ai.transcribe(ctx, st, r.wav!!, from) }
                    if (better.isNotBlank()) text = better
                } catch (e: Exception) {
                    // 聞き直せなくても、端末で聞き取った文字で続ける
                    if (text.isBlank()) notice.value = "聞き直せませんでした: ${e.message?.lines()?.firstOrNull()}"
                }
            }
            if (text.isBlank()) {
                Store.remove(t.id)
                if (notice.value.isEmpty()) notice.value = "聞き取れませんでした"
                return@launch
            }
            Store.put(t.copy(source = text))
            translate(ctx, t.id)
        }
    }

    // ── 文字で入れる ──

    fun submit(ctx: Context, text: String, mine: Boolean) {
        if (text.isBlank()) return
        val st = Settings(ctx)
        val (from, to) = langs(st, mine)
        val t = Turn(Store.newId(), mine, text.trim(), from.code, dstLang = to.code, busy = true)
        Store.put(t)
        scope.launch { translate(ctx, t.id) }
    }

    /** 発言の元の文を直して、訳し直す */
    fun edit(ctx: Context, id: Long, text: String) {
        val t = Store.get(id) ?: return
        if (text.isBlank()) return
        Store.put(t.copy(source = text.trim(), translation = "", error = "", busy = true))
        scope.launch { translate(ctx, id) }
    }

    fun retranslate(ctx: Context, id: Long) {
        val t = Store.get(id) ?: return
        Store.put(t.copy(error = "", busy = true))
        scope.launch { translate(ctx, id) }
    }

    private suspend fun translate(ctx: Context, id: Long) {
        val st = Settings(ctx)
        val t = Store.get(id) ?: return
        val before = Store.turns.value.takeWhile { it.id != id }.filter { !it.busy }
        try {
            val out = withContext(Dispatchers.IO) {
                Ai.translate(ctx, st, t.source, Langs.of(t.srcLang), Langs.of(t.dstLang), before)
            }
            val done = (Store.get(id) ?: return).copy(translation = out, error = "", busy = false)
            Store.put(done)
            if ((done.mine && st.speakMine) || (!done.mine && st.speakPartner)) speak(ctx, done)
        } catch (e: Exception) {
            val cur = Store.get(id) ?: return
            Store.put(cur.copy(error = e.message ?: "訳せませんでした", busy = false))
        }
    }

    // ── 読み上げ ──

    fun speak(ctx: Context, t: Turn) {
        if (t.translation.isBlank()) return
        if (Speaker.speaking.value == t.id) {
            Speaker.stop()
            return
        }
        Speaker.speak(Settings(ctx), t.translation, Langs.of(t.dstLang), t.id)
    }

    // ── 回答案 ──

    fun suggest(ctx: Context, id: Long) {
        val st = Settings(ctx)
        val styles = st.styles
        if (styles.isEmpty()) {
            notice.value = "設定で回答案の調子を1つ以上 ON にしてください"
            return
        }
        val upto = Store.turns.value.let { list ->
            val i = list.indexOfFirst { it.id == id }
            if (i < 0) return
            list.subList(0, i + 1).filter { !it.busy }
        }
        suggestions.value = suggestions.value + (id to Suggest.Loading)
        scope.launch {
            val s = try {
                Suggest.Done(withContext(Dispatchers.IO) { Ai.suggest(ctx, st, upto, styles) })
            } catch (e: Exception) {
                Suggest.Failed(e.message ?: "作れませんでした")
            }
            if (suggestions.value.containsKey(id)) suggestions.value = suggestions.value + (id to s)
        }
    }

    fun closeSuggestions(id: Long) {
        suggestions.value = suggestions.value - id
    }

    /** 回答案をそのまま自分の発言にする（訳はもうあるので、すぐ読み上げる） */
    fun useReply(ctx: Context, forId: Long, r: Reply) {
        val st = Settings(ctx)
        val (from, to) = langs(st, true)
        val t = Turn(Store.newId(), true, r.mine, from.code, r.theirs, to.code)
        Store.put(t)
        closeSuggestions(forId)
        if (st.speakMine) speak(ctx, t)
    }
}
