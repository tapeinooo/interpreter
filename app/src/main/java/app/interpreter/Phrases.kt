package app.interpreter

import android.content.Context

/**
 * よく使うひとこと（💬）の訳を、相手の言語ごとに覚えておく。
 * 一度訳せば、ネットがなくても、AI の回数を使わずに出せる。
 */
object Phrases {
    private fun p(ctx: Context) = ctx.getSharedPreferences("phrase_cache", Context.MODE_PRIVATE)
    private fun key(to: String, text: String) = "$to|$text"

    fun cached(ctx: Context, to: String, text: String): String? = p(ctx).getString(key(to, text), null)

    fun put(ctx: Context, to: String, text: String, translation: String) {
        if (translation.isNotBlank()) p(ctx).edit().putString(key(to, text), translation).apply()
    }

    /** まだ訳していないひとことを、まとめて 1 回で訳して覚える（IO スレッドで呼ぶ）。失敗しても何もしない */
    fun prepare(ctx: Context, st: Settings, to: Lang) {
        val from = Langs.of(st.myLang)
        if (to.code == from.code) return
        val missing = st.phrases.filter { cached(ctx, to.code, it) == null }
        if (missing.isEmpty() || !Net.online(ctx) || !Ai.hasAnyKey(st)) return
        runCatching {
            val out = Ai.translateMany(ctx, st, missing, from, to)
            missing.zip(out).forEach { (a, b) -> put(ctx, to.code, a, b) }
        }
    }
}
