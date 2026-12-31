package app.interpreter

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** 会話の1つの発言 */
data class Turn(
    val id: Long,
    /** 自分の発言なら true、相手なら false */
    val mine: Boolean,
    val source: String,
    val srcLang: String,
    val translation: String = "",
    val dstLang: String,
    val time: Long = System.currentTimeMillis(),
    /** 訳せなかったときの理由 */
    val error: String = "",
    /** 訳している途中 */
    val busy: Boolean = false,
    /** 話した人の声の高さ（Hz。分からなければ 0）。読み上げの声を合わせるのに使う */
    val pitch: Float = 0f,
    /** 訳し戻し：自分の言葉の訳を、もう一度自分の言語に戻したもの（伝わったかの確かめ。設定で ON のときだけ） */
    val back: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("mine", mine).put("source", source).put("srcLang", srcLang)
        .put("translation", translation).put("dstLang", dstLang).put("time", time).put("error", error).put("pitch", pitch.toDouble()).put("back", back)

    companion object {
        fun of(o: JSONObject) = Turn(
            id = o.getLong("id"), mine = o.getBoolean("mine"), source = o.optString("source"),
            srcLang = o.optString("srcLang"), translation = o.optString("translation"),
            dstLang = o.optString("dstLang"), time = o.optLong("time"), error = o.optString("error"),
            pitch = o.optDouble("pitch", 0.0).toFloat(), back = o.optString("back"),
        )
    }
}

/** ゴミ箱に入れた会話 */
data class Trashed(val turns: List<Turn>, val trashedAt: Long, val title: String = "")

/** 会話の一覧に残した会話 */
data class Saved(val id: Long, val title: String, val turns: List<Turn>, val savedAt: Long)

private fun turnsJson(list: List<Turn>) = JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }

/**
 * 会話を端末の中に保存する（いまの会話＝files/conversation.json、名前＝files/meta.json）。
 * 「新しい会話」にすると、いまの会話は会話の一覧（files/history.json）に名前と日付つきで残る。
 * 一覧から消した会話はゴミ箱（files/trash.json）に 30 日置き、戻せる。
 */
object Store {
    private const val KEEP_MS = 30L * 24 * 3600_000

    val turns = MutableStateFlow<List<Turn>>(emptyList())
    val trash = MutableStateFlow<List<Trashed>>(emptyList())
    /** 会話の一覧（新しいものが先） */
    val history = MutableStateFlow<List<Saved>>(emptyList())
    /** 「新しい会話」にしたとき、一覧に残した会話（会話の画面で「元に戻す」を出すため。出したら null に戻す） */
    val justSaved = MutableStateFlow<Saved?>(null)
    /** いまの会話の名前（空なら、日付と相手の言語から付ける） */
    val title = MutableStateFlow("")

    private lateinit var dir: File
    private val io = Executors.newSingleThreadExecutor()
    private var nextId = System.currentTimeMillis()

    fun init(ctx: Context) {
        dir = ctx.filesDir
        // 訳している途中でアプリが閉じた発言は、🔄 で訳し直せるようにしておく
        turns.value = runCatching { readTurns(JSONArray(File(dir, "conversation.json").readText())) }.getOrDefault(emptyList())
            .map { if (it.translation.isBlank() && it.error.isBlank()) it.copy(error = "Not translated / 訳せていません") else it }
        trash.value = runCatching {
            val a = JSONArray(File(dir, "trash.json").readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Trashed(readTurns(o.getJSONArray("turns")), o.getLong("at"), o.optString("title"))
            }
        }.getOrDefault(emptyList()).filter { System.currentTimeMillis() - it.trashedAt < KEEP_MS }
        history.value = runCatching {
            val a = JSONArray(File(dir, "history.json").readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Saved(o.getLong("id"), o.optString("title"), readTurns(o.getJSONArray("turns")), o.getLong("at"))
            }
        }.getOrDefault(emptyList())
        title.value = runCatching { JSONObject(File(dir, "meta.json").readText()).optString("title") }.getOrDefault("")
    }

    private fun readTurns(a: JSONArray) = (0 until a.length()).map { Turn.of(a.getJSONObject(it)) }

    @Synchronized
    fun newId(): Long = ++nextId

    private fun save() {
        val t = JSONArray().also { a -> turns.value.filter { !it.busy || it.source.isNotBlank() }.forEach { a.put(it.toJson()) } }.toString()
        val tr = JSONArray().also { a ->
            trash.value.forEach { c -> a.put(JSONObject().put("at", c.trashedAt).put("title", c.title).put("turns", turnsJson(c.turns))) }
        }.toString()
        val h = JSONArray().also { a ->
            history.value.forEach { c -> a.put(JSONObject().put("id", c.id).put("title", c.title).put("at", c.savedAt).put("turns", turnsJson(c.turns))) }
        }.toString()
        val m = JSONObject().put("title", title.value).toString()
        io.execute {
            writeSafely(File(dir, "conversation.json"), t)
            writeSafely(File(dir, "trash.json"), tr)
            writeSafely(File(dir, "history.json"), h)
            writeSafely(File(dir, "meta.json"), m)
        }
    }

    /** 書きかけで壊れないよう、別のファイルに書いてから置き換える */
    private fun writeSafely(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }

    @Synchronized
    fun put(t: Turn) {
        val list = turns.value
        val i = list.indexOfFirst { it.id == t.id }
        turns.value = if (i < 0) list + t else list.toMutableList().also { it[i] = t }
        save()
    }

    fun get(id: Long): Turn? = turns.value.firstOrNull { it.id == id }

    /** 1つ消す。戻すための (位置, 発言) を返す */
    @Synchronized
    fun remove(id: Long): Pair<Int, Turn>? {
        val list = turns.value
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return null
        val t = list[i]
        turns.value = list.toMutableList().also { it.removeAt(i) }
        save()
        return i to t
    }

    @Synchronized
    fun undoRemove(pos: Int, t: Turn) {
        val list = turns.value.toMutableList()
        list.add(pos.coerceIn(0, list.size), t)
        turns.value = list
        save()
    }

    /** 会話につける名前（自分で付けていなければ、はじめの日時と相手の言語） */
    fun autoTitle(list: List<Turn>): String {
        val first = list.firstOrNull() ?: return ""
        val date = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.JAPAN).format(java.util.Date(first.time))
        val partner = list.filter { !it.mine }.groupingBy { it.srcLang }.eachCount().maxByOrNull { it.value }?.key
            ?: list.firstOrNull { it.mine }?.dstLang
        return if (partner != null) "$date ${Langs.of(partner).name}" else date
    }

    fun titleOf(s: Saved) = s.title.ifBlank { autoTitle(s.turns) }

    fun renameCurrent(name: String) {
        title.value = name
        save()
    }

    /**
     * いまの会話を一覧に残して、新しい会話にする。残したもの（元に戻す用）を返す。
     * いまの会話が空なら何もしない。
     */
    @Synchronized
    fun newConversation(): Saved? {
        val cur = turns.value.filter { !it.busy }
        if (cur.isEmpty()) return null
        val s = Saved(newId(), title.value.ifBlank { autoTitle(cur) }, cur, System.currentTimeMillis())
        history.value = listOf(s) + history.value
        turns.value = emptyList()
        title.value = ""
        save()
        justSaved.value = s
        return s
    }

    /** 一覧の会話を開いて、続きを話す（いまの会話は一覧に残す） */
    @Synchronized
    fun open(s: Saved) {
        val cur = turns.value.filter { !it.busy }
        val rest = history.value.filter { it.id != s.id }
        history.value = (if (cur.isNotEmpty()) listOf(Saved(newId(), title.value.ifBlank { autoTitle(cur) }, cur, System.currentTimeMillis())) else emptyList()) + rest
        turns.value = s.turns
        title.value = s.title
        save()
    }

    fun rename(s: Saved, name: String) {
        history.value = history.value.map { if (it.id == s.id) it.copy(title = name) else it }
        save()
    }

    /** 一覧から消す（ゴミ箱へ。30 日は戻せる） */
    @Synchronized
    fun deleteSaved(s: Saved) {
        history.value = history.value.filter { it.id != s.id }
        trash.value = listOf(Trashed(s.turns, System.currentTimeMillis(), titleOf(s))) + trash.value
        save()
    }

    /** ゴミ箱から戻す（会話の一覧へ） */
    @Synchronized
    fun restore(c: Trashed) {
        trash.value = trash.value.filter { it !== c }
        history.value = listOf(Saved(newId(), c.title, c.turns, c.trashedAt)) + history.value
        save()
    }

    @Synchronized
    fun deleteForever(c: Trashed) {
        trash.value = trash.value.filter { it !== c }
        save()
    }

    /** 会話を文にする（写す・共有する用） */
    fun asText(name: String, list: List<Turn>): String = buildString {
        append(name).append("\n\n")
        list.forEach { t ->
            append(if (t.mine) "【自分】" else "【相手】").append(t.source).append("\n")
            if (t.translation.isNotBlank()) append("　→ ").append(t.translation).append("\n")
        }
    }
}
