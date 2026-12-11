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
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("mine", mine).put("source", source).put("srcLang", srcLang)
        .put("translation", translation).put("dstLang", dstLang).put("time", time).put("error", error).put("pitch", pitch.toDouble())

    companion object {
        fun of(o: JSONObject) = Turn(
            id = o.getLong("id"), mine = o.getBoolean("mine"), source = o.optString("source"),
            srcLang = o.optString("srcLang"), translation = o.optString("translation"),
            dstLang = o.optString("dstLang"), time = o.optLong("time"), error = o.optString("error"),
            pitch = o.optDouble("pitch", 0.0).toFloat(),
        )
    }
}

/** ゴミ箱に入れた会話 */
data class Trashed(val turns: List<Turn>, val trashedAt: Long)

/**
 * 会話を端末の中に保存する（files/conversation.json）。
 * 片づけた会話はゴミ箱（files/trash.json）に 30 日置き、戻せる。
 */
object Store {
    private const val KEEP_MS = 30L * 24 * 3600_000

    val turns = MutableStateFlow<List<Turn>>(emptyList())
    val trash = MutableStateFlow<List<Trashed>>(emptyList())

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
                Trashed(readTurns(o.getJSONArray("turns")), o.getLong("at"))
            }
        }.getOrDefault(emptyList()).filter { System.currentTimeMillis() - it.trashedAt < KEEP_MS }
    }

    private fun readTurns(a: JSONArray) = (0 until a.length()).map { Turn.of(a.getJSONObject(it)) }

    @Synchronized
    fun newId(): Long = ++nextId

    private fun save() {
        val t = JSONArray().also { a -> turns.value.filter { !it.busy || it.source.isNotBlank() }.forEach { a.put(it.toJson()) } }.toString()
        val tr = JSONArray().also { a ->
            trash.value.forEach { c ->
                a.put(JSONObject().put("at", c.trashedAt).put("turns", JSONArray().also { x -> c.turns.forEach { x.put(it.toJson()) } }))
            }
        }.toString()
        io.execute {
            writeSafely(File(dir, "conversation.json"), t)
            writeSafely(File(dir, "trash.json"), tr)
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

    /** 今の会話をゴミ箱に入れて、新しい会話にする */
    @Synchronized
    fun clearToTrash() {
        val cur = turns.value.filter { !it.busy }
        if (cur.isEmpty()) return
        trash.value = listOf(Trashed(cur, System.currentTimeMillis())) + trash.value
        turns.value = emptyList()
        save()
    }

    /** ゴミ箱から戻す（今の会話があれば、それはゴミ箱へ入れ替える） */
    @Synchronized
    fun restore(c: Trashed) {
        val cur = turns.value.filter { !it.busy }
        val rest = trash.value.filter { it !== c }
        trash.value = (if (cur.isNotEmpty()) listOf(Trashed(cur, System.currentTimeMillis())) else emptyList()) + rest
        turns.value = c.turns
        save()
    }

    @Synchronized
    fun deleteForever(c: Trashed) {
        trash.value = trash.value.filter { it !== c }
        save()
    }
}
