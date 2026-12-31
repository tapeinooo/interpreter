package app.interpreter

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 回答案のようす */
sealed class Suggest {
    data object Loading : Suggest()
    data class Done(val replies: List<Reply>) : Suggest()
    data class Failed(val message: String) : Suggest()
}

/**
 * 会話の流れ。
 *  🎤：聞きながら、区切りごとにすぐ訳して書いていく → 話し終わったら聞き直して全体を訳し直す（修正）→ 読み上げる。
 *  全自動：聞き続け、声のかたまりごとに Whisper で文字にして言語から話し手を決め → 訳す → 読み上げる。
 *  💡 を押したら回答案を作る。
 */
object Talk {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 聞いている人（自分なら true、相手なら false、聞いていなければ null） */
    val listening = MutableStateFlow<Boolean?>(null)
    /** 全自動で聞いている */
    val auto = MutableStateFlow(false)
    /** 全自動：いまのようす（""＝聞いている、"hearing"＝声がした、"working"＝文字にしている、"skipped"＝捨てた）。画面ではアイコンで出す */
    val autoStatus = MutableStateFlow("")
    /** 全自動で、文字にしている途中のかたまりの数 */
    val autoWorking = MutableStateFlow(0)
    /** その場の文字（まだ確定していない分） */
    val live = MutableStateFlow("")
    /** 向かい合わせ用：言語ごとのその場の文字（自分の言語の行・相手の言語の行） */
    val liveMe = MutableStateFlow("")
    val liveThem = MutableStateFlow("")

    private fun setLive(mine: Boolean?, text: String) {
        live.value = text
        when (mine) {
            true -> liveMe.value = text
            false -> liveThem.value = text
            null -> { liveMe.value = text; liveThem.value = text }
        }
    }
    val level = MutableStateFlow(0f)
    /** 画面の上に出す知らせ（エラーなど） */
    val notice = MutableStateFlow("")
    /** 相手の言語を「おまかせ」で当てたとき、当てた言語（画面の札を切り替えるため。受け取ったら null に戻す） */
    val detectedPartner = MutableStateFlow<String?>(null)
    /** 発言 id ごとの回答案 */
    val suggestions = MutableStateFlow<Map<Long, Suggest>>(emptyMap())

    init {
        // 知らせ（エラーなど）は記録にも残す
        scope.launch { notice.collect { if (it.isNotEmpty()) AppLog.add("知らせ", it) } }
        Speaker.onMuted = { notice.value = "音量が 0 なので、読み上げが聞こえません（スマホの音量を上げてください）" }
        Speaker.onNoVoice = { l -> notice.value = "${l.name}の読み上げの声がスマホにありません（設定の「端末の読み上げの設定を開く」で足せます）。訳は画面で見せてください" }
    }

    private var listener: Listener? = null
    /** 🎤 で聞いている間に書いていく発言 */
    private var liveTurnId: Long? = null
    /** 区切りごとの訳を順に並べるため */
    private val segLock = Mutex()
    /** 全体の訳し直しが始まった発言（区切りの訳はもう書かない） */
    private val finalized = mutableSetOf<Long>()
    /** 全自動のかたまりを順に片づけるため */
    private val autoLock = Mutex()

    private fun langs(st: Settings, mine: Boolean): Pair<Lang, Lang> {
        val me = Langs.of(st.myLang)
        val them = Langs.of(st.partnerLang)
        return if (mine) me to them else them to me
    }

    // ── 🎤 で聞く ──

    /** hold：押している間だけ聞く（黙っても止めない。離したら stopListening） */
    fun startListening(ctx: Context, mine: Boolean, hold: Boolean = false) {
        val st = Settings(ctx)
        if (auto.value) stopAuto()
        if (listening.value != null) {
            stopListening(ctx)
            return
        }
        // 読み上げ中も聞く設定なら、読み上げは止めない
        if (!st.listenWhileSpeaking) Speaker.stop()
        val (from, to) = langs(st, mine)
        setLive(null, "")
        notice.value = ""
        liveTurnId = null
        val l = Listener(
            ctx, from, st.autoStop && !hold,
            onText = { setLive(mine, it) },
            onSegment = { seg -> segment(ctx, mine, from, to, seg) },
            onLevel = { level.value = it },
            onSilence = { stopListening(ctx) },
            onError = { notice.value = it },
            echoCancel = st.listenWhileSpeaking,
            source = st.micSource,
            voiceRms = st.micThreshold.toDouble(),
            localStt = mine || !st.partnerAuto,
        )
        if (l.start()) {
            listener = l
            listening.value = mine
            AppLog.add("🎤", "開始 ${if (mine) "自分" else "相手"} ${from.code}${if (!mine && st.partnerAuto) "（おまかせ）" else ""}")
        }
    }

    /** 話している間の訳は、この間をあけて間引く */
    private const val SEG_GAP_MS = 3_000L
    private val segAt = mutableMapOf<Long, Long>()
    private val segPending = mutableSetOf<Long>()

    /** 発言ごとに、最後に訳した元の文（同じなら訳し直さない） */
    private val segDone = mutableMapOf<Long, String>()

    /**
     * 確定した区切りを、今の発言に足す。訳は区切りごとの細切れにせず、
     * それまでの文全体をまとめて訳し直す（訳している間に来た区切りは、次にまとめて訳す）。
     */
    private fun segment(ctx: Context, mine: Boolean, from: Lang, to: Lang, seg: String) {
        val l = listener ?: return
        val id = liveTurnId ?: Store.newId().also {
            liveTurnId = it
            Store.put(Turn(it, mine, "", from.code, dstLang = to.code, busy = true))
        }
        Store.get(id)?.let { Store.put(it.copy(source = l.text)) }
        // その場の文字は、確定した分を発言に移したので空にする
        setLive(null, "")
        val st = Settings(ctx)
        // 訳は間引く：前に訳してから SEG_GAP_MS たつまで待ち、その間に来た区切りはまとめて訳す（無料枠の節約）
        if (segPending.contains(id)) return
        segPending += id
        val wait = (segAt[id] ?: 0L) + SEG_GAP_MS - System.currentTimeMillis()
        scope.launch {
            if (wait > 0) kotlinx.coroutines.delay(wait)
            segPending -= id
            segLock.withLock {
                if (id in finalized) return@withLock
                val cur = Store.get(id) ?: return@withLock
                val src = cur.source
                if (src.isBlank() || segDone[id] == src) return@withLock
                segAt[id] = System.currentTimeMillis()
                val before = Store.turns.value.takeWhile { it.id != id }.filter { !it.busy }
                val tr = try {
                    withContext(Dispatchers.IO) { Ai.translate(ctx, st, src, from, to, before) }
                } catch (e: Exception) {
                    return@withLock
                }
                segDone[id] = src
                if (id in finalized) return@withLock
                val now = Store.get(id) ?: return@withLock
                Store.put(now.copy(translation = tr))
            }
        }
    }

    fun stopListening(ctx: Context) {
        val l = listener ?: return
        val mine = listening.value ?: return
        l.stop { r ->
            listener = null
            listening.value = null
            level.value = 0f
            setLive(null, "")
            val id = liveTurnId
            liveTurnId = null
            heard(ctx, mine, r, id)
        }
    }

    fun cancelListening() {
        listener?.cancel()
        listener = null
        listening.value = null
        level.value = 0f
        setLive(null, "")
        liveTurnId?.let { id -> if (Store.get(id)?.busy == true) Store.remove(id) }
        liveTurnId = null
        stopAuto()
    }

    /** 話し終わった：聞き直して、全体を訳し直す（区切りごとの訳の修正） */
    private fun heard(ctx: Context, mine: Boolean, r: Listener.Result, liveId: Long?) {
        val st = Settings(ctx)
        AppLog.add("🎤", "終わり ${"%.1f".format(r.seconds)}秒・端末の文字 ${r.text.length}字・声の高さ ${r.pitch.toInt()}Hz")
        val (from, to) = langs(st, mine)
        // 相手の言語が「おまかせ」：AI に言語ごと当ててもらう
        val detect = !mine && st.partnerAuto
        // スマホの聞き取りが何も出さなかったとき（その言語がスマホにないなど）は、聞き直しが OFF でも Whisper に頼む
        val wantRelisten = (st.relisten || r.text.isBlank() || detect) && r.wav != null && r.seconds > 0.4 && Net.online(ctx) && Ai.canTranscribe(st)
        if (r.text.isBlank() && !wantRelisten) {
            liveId?.let { Store.remove(it) }
            notice.value = if (detect) "相手の言語を当てるには、ネットと AI のキーが要ります。左の言語の札で選んでください" else "聞き取れませんでした"
            return
        }
        val id = liveId ?: Store.newId().also { Store.put(Turn(it, mine, r.text, from.code, dstLang = to.code, busy = true)) }
        Store.get(id)?.let { Store.put(it.copy(source = r.text, busy = true, pitch = r.pitch)) }
        scope.launch {
            var text = r.text
            var detected = ""
            if (wantRelisten) {
                try {
                    val (better, code) = withContext(Dispatchers.IO) { Ai.transcribe(ctx, st, r.wav!!, if (detect) null else from) }
                    if (better.isNotBlank()) text = better
                    if (detect) detected = code
                } catch (e: Exception) {
                    // 聞き直せなくても、端末で聞き取った文字で続ける
                    if (text.isBlank()) notice.value = "聞き直せませんでした: ${e.message?.lines()?.firstOrNull()}"
                }
            }
            // 「おまかせ」：物音を文にしたものは捨てる
            if (detect && ghost(text, r.seconds)) text = ""
            if (detect && text.isNotBlank()) {
                val me = Langs.of(st.myLang)
                when {
                    // 自分の言語で話していた：訳さずにそのまま出す（おまかせは続ける）
                    detected == me.code -> {
                        Store.get(id)?.let { Store.put(it.copy(source = text, srcLang = me.code, dstLang = me.code, translation = text, busy = false)) }
                        return@launch
                    }
                    // 当たった：相手の言語をその言語にして、札も切り替える
                    detected.isNotEmpty() && Langs.all.any { it.code == detected } -> {
                        st.partnerLang = detected
                        st.partnerAuto = false
                        detectedPartner.value = detected
                        notice.value = "相手の言語を「${Langs.of(detected).name}」と当てました（違うときは左の札で選び直せます）"
                        Store.get(id)?.let { Store.put(it.copy(srcLang = detected, dstLang = me.code)) }
                    }
                    // 当たらなかった：いまの相手の言語のまま
                    else -> notice.value = "相手の言語が分かりませんでした。左の札で選んでください"
                }
            }
            if (text.isBlank()) {
                Store.remove(id)
                if (notice.value.isEmpty()) notice.value = "聞き取れませんでした"
                return@launch
            }
            // 拾ってしまった自分の読み上げなら捨てる
            if (st.listenWhileSpeaking && Speaker.isEcho(text)) {
                Store.remove(id)
                return@launch
            }
            finalized += id
            Store.get(id)?.let { Store.put(it.copy(source = text)) }
            translate(ctx, id)
        }
    }

    // ── 全自動 ──

    fun toggleAuto(ctx: Context) {
        if (auto.value) stopAuto() else startAuto(ctx)
    }

    private fun startAuto(ctx: Context) {
        val st = Settings(ctx)
        if (listening.value != null) cancelListening()
        if (!Ai.canTranscribe(st)) {
            notice.value = "全自動には、聞き取りの AI（Groq か Cloudflare）のキーが要ります"
            return
        }
        if (!Net.online(ctx)) {
            notice.value = "全自動はネットが要ります"
            return
        }
        notice.value = ""
        lastPartner = st.partnerLang
        val l = Listener(
            ctx, null,
            onLevel = { level.value = it },
            onUtterance = { f, secs, hz -> utterance(ctx, f, secs, hz) },
            onSpeech = { autoStatus.value = "hearing" },
            onAutoText = { t, code ->
                // 言語が分からなければ、自分の言語でなさそうなら相手の行へ
                val mineLang = code.isNotEmpty() && code == st.myLang
                setLive(mineLang, t)
                // もう片方の行は空に（いま話している人の行だけ見せる）
                if (mineLang) liveThem.value = "" else liveMe.value = ""
            },
            autoTags = st.autoLangs.filter { it != st.myLang }.map { Langs.of(it).tag },
            // 読み上げ中も聞く設定でなければ、読み上げの間は聞かない
            paused = { !st.listenWhileSpeaking && Speaker.busy() },
            onError = { notice.value = it },
            echoCancel = st.listenWhileSpeaking,
            source = st.micSource,
            voiceRms = st.micThreshold.toDouble(),
        )
        if (l.start()) {
            listener = l
            auto.value = true
            autoStatus.value = ""
            AppLog.add("全自動", "開始 ${st.autoLangs.joinToString(",")}")
        }
    }

    fun stopAuto() {
        if (!auto.value) return
        AppLog.add("全自動", "止めた")
        listener?.cancel()
        listener = null
        auto.value = false
        level.value = 0f
    }

    /** よくある聞き違い（物音や無音を Whisper が文にしてしまうもの） */
    private val ghosts = listOf(
        "ご視聴ありがとうございました", "ご清聴ありがとうございました", "チャンネル登録", "字幕",
        "thank you.", "thanks for watching", "thank you for watching", "bye.", "you",
    )

    private fun ghost(text: String, secs: Double): Boolean {
        val t = text.trim().lowercase()
        return t.isEmpty() || t.all { !it.isLetterOrDigit() } ||
            (secs < 1.5 && ghosts.any { t == it || t.removeSuffix(".") == it.removeSuffix(".") || (it.length > 4 && t.contains(it)) })
    }

    /** 全自動：同じ人がこの時間のうちに続けて話したら、前の吹き出しにまとめる */
    private const val MERGE_MS = 5_000L
    private var lastAutoId = 0L
    private var lastAutoAt = 0L

    /** 全自動：いちばん最近に相手が話した言語（自分の言葉はこの言語に訳す） */
    private var lastPartner = "en"

    private fun utterance(ctx: Context, wav: java.io.File, secs: Double, hz: Float) {
        autoWorking.value += 1
        autoStatus.value = "working"
        scope.launch {
            try {
                autoLock.withLock {
                    val st = Settings(ctx)
                    val allowed = st.autoLangs
                    var (text, code) = try {
                        withContext(Dispatchers.IO) { Ai.transcribe(ctx, st, wav, null) }
                    } catch (e: Exception) {
                        wav.delete()
                        notice.value = "聞き取れませんでした: ${e.message?.lines()?.firstOrNull()}"
                        return@withLock
                    }
                    // 繁体字と簡体字のように、Whisper では同じ言語のもの：選んである方にそろえる
                    if (code !in allowed) {
                        val w = Langs.all.firstOrNull { it.code == code }?.whisper
                        Langs.all.firstOrNull { it.whisper == w && it.code in allowed }?.let { code = it.code }
                    }
                    // 選んだ言語のどれでもなければ、いちばんありそうな言語に決めて聞き直す
                    if (code !in allowed && text.isNotBlank()) {
                        val bySight = Langs.find("", text)
                        val guess = when {
                            bySight in allowed -> bySight
                            allowed.size == 2 -> allowed.first { it != st.myLang }
                            lastPartner in allowed -> lastPartner
                            else -> allowed.first { it != st.myLang }
                        }
                        try {
                            val again = withContext(Dispatchers.IO) { Ai.transcribe(ctx, st, wav, Langs.of(guess)) }
                            text = again.first
                            code = guess
                        } catch (_: Exception) {
                            code = guess
                        }
                    }
                    wav.delete()
                    AppLog.add("全自動", "かたまり ${"%.1f".format(secs)}秒 → ${text.length}字・言語 ${code.ifEmpty { "?" }}")
                    if (ghost(text, secs)) {
                        autoStatus.value = "skipped"
                        return@withLock
                    }
                    autoStatus.value = ""
                    // 拾ってしまった自分の読み上げなら捨てる
                    if (st.listenWhileSpeaking && Speaker.isEcho(text)) return@withLock
                    // 言語で話し手を決める（自分の言語なら自分、それ以外は相手）
                    val mine = code == st.myLang
                    val me = Langs.of(st.myLang)
                    if (!mine) lastPartner = code
                    val from = if (mine) me else Langs.of(code)
                    val to = if (mine) Langs.of(if (lastPartner in allowed) lastPartner else st.partnerLang) else me
                    setLive(null, "")
                    val now = System.currentTimeMillis()
                    val last = Store.turns.value.lastOrNull()
                    val merge = last != null && last.id == lastAutoId && last.mine == mine && last.srcLang == from.code &&
                        !last.busy && last.error.isEmpty() && now - lastAutoAt < MERGE_MS && last.source.length < 400
                    lastAutoAt = now
                    if (merge && last != null) {
                        // 同じ人が続けて話した：前の吹き出しに足して、文全体をまとめて訳し直す。
                        // 読み上げは、足した分だけ（同じところを2回読まないため）
                        val joined = last.source + Langs.joiner(from.code) + text
                        Store.put(last.copy(source = joined, busy = true))
                        if (wantsSpeech(st, mine)) {
                            val before = Store.turns.value.filter { !it.busy } + last
                            val piece = runCatching {
                                withContext(Dispatchers.IO) { Ai.translate(ctx, st, text, from, to, before) }
                            }.getOrNull()
                            if (piece != null) Speaker.speak(st, piece, to, last.id, hz)
                        }
                        translate(ctx, last.id, speakIt = false)
                    } else {
                        val t = Turn(Store.newId(), mine, text, from.code, dstLang = to.code, busy = true, pitch = hz)
                        lastAutoId = t.id
                        Store.put(t)
                        translate(ctx, t.id)
                    }
                }
            } finally {
                autoWorking.value -= 1
            }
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

    /**
     * よく使うひとこと（💬）を、自分の発言として出す。
     * 前に訳して覚えていれば、AI を使わずにすぐ出して読み上げる（ネットがなくても使える）。
     */
    fun sayPhrase(ctx: Context, text: String) {
        val st = Settings(ctx)
        val (from, to) = langs(st, true)
        val cached = Phrases.cached(ctx, to.code, text)
        if (cached != null) {
            val t = Turn(Store.newId(), true, text, from.code, cached, to.code)
            Store.put(t)
            if (wantsSpeech(st, true)) speak(ctx, t)
            return
        }
        val t = Turn(Store.newId(), true, text, from.code, dstLang = to.code, busy = true)
        Store.put(t)
        scope.launch {
            translate(ctx, t.id)
            Store.get(t.id)?.let { if (it.error.isEmpty()) Phrases.put(ctx, to.code, text, it.translation) }
        }
    }

    /** よく使うひとことを、いまの相手の言語に前もって訳しておく（まだのものだけ） */
    fun preparePhrases(ctx: Context) {
        val st = Settings(ctx)
        val to = Langs.of(st.partnerLang)
        scope.launch { withContext(Dispatchers.IO) { Phrases.prepare(ctx, st, to) } }
    }

    /** 発言の元の文を直して、訳し直す */
    fun edit(ctx: Context, id: Long, text: String) {
        val t = Store.get(id) ?: return
        if (text.isBlank()) return
        Store.put(t.copy(source = text.trim(), translation = "", back = "", error = "", busy = true))
        scope.launch { translate(ctx, id) }
    }

    fun retranslate(ctx: Context, id: Long) {
        val t = Store.get(id) ?: return
        Store.put(t.copy(error = "", busy = true))
        scope.launch { translate(ctx, id) }
    }

    private suspend fun translate(ctx: Context, id: Long, speakIt: Boolean = true) {
        val st = Settings(ctx)
        val t = Store.get(id) ?: return
        val before = Store.turns.value.takeWhile { it.id != id }.filter { !it.busy }
        try {
            // 自分の言葉で、訳し戻しが ON なら、訳と一緒に訳し戻しも頼む（1 回の頼みごとで）
            val withBack = t.mine && st.backCheck && t.srcLang != t.dstLang
            val (out, back) = withContext(Dispatchers.IO) {
                Ai.translateFull(ctx, st, t.source, Langs.of(t.srcLang), Langs.of(t.dstLang), before, withBack)
            }
            val done = (Store.get(id) ?: return).copy(translation = out, back = back, error = "", busy = false)
            Store.put(done)
            if (speakIt && wantsSpeech(st, done.mine)) speak(ctx, done)
        } catch (e: Exception) {
            val cur = Store.get(id) ?: return
            val msg = if (!Net.online(ctx)) "No internet / ネットにつながっていません" else e.message ?: "訳せませんでした"
            Store.put(cur.copy(error = msg, busy = false))
        }
    }

    // ── 読み上げ ──

    private fun wantsSpeech(st: Settings, mine: Boolean) = st.speakAll && (if (mine) st.speakMine else st.speakPartner)

    fun speak(ctx: Context, t: Turn) {
        if (t.translation.isBlank()) return
        if (Speaker.speaking.value == t.id) {
            Speaker.stop()
            return
        }
        Speaker.speak(Settings(ctx), t.translation, Langs.of(t.dstLang), t.id, t.pitch)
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
        if (st.speakAll && st.speakMine) speak(ctx, t)
    }
}
