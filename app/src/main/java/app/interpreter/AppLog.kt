package app.interpreter

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 不具合の記録（端末の中だけ。最近の 300 行）。
 * 何が起きたか（どの AI を使った・断られた理由・マイクや聞き取りのエラー・知らせ・アプリが落ちた）だけを残す。
 * 会話の中身（話した文・訳）と AI のキーは残さない。
 * 設定「最初の設定」→「記録を写す」で写して、直す人に貼ってもらう。
 */
object AppLog {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private val io = Executors.newSingleThreadExecutor()
    private val fmt = SimpleDateFormat("MM/dd HH:mm:ss", Locale.JAPAN)

    fun init(ctx: Context) {
        val f = File(ctx.filesDir, "log.txt")
        file = f
        runCatching { f.readLines().takeLast(MAX).forEach { lines.addLast(it) } }
        // アプリが落ちたときも、その理由を残す
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val trace = e.stackTraceToString().lines().take(25).joinToString(" | ")
            val line = "${fmt.format(Date())} 落ちた [${t.name}] $trace"
            runCatching { f.appendText(line + "\n") }
            prev?.uncaughtException(t, e)
        }
    }

    fun add(tag: String, msg: String) {
        val line = "${fmt.format(Date())} $tag: ${msg.replace('\n', ' ').take(300)}"
        val snapshot: List<String>?
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX) lines.removeFirst()
            // ときどき、ファイルを最近の分だけに切り詰める
            snapshot = if (lines.size == MAX) lines.toList() else null
        }
        val f = file ?: return
        io.execute {
            runCatching {
                if (snapshot != null && f.length() > 120_000) f.writeText(snapshot.joinToString("\n") + "\n")
                else f.appendText(line + "\n")
            }
        }
    }

    fun count(): Int = synchronized(lines) { lines.size }

    fun recent(n: Int): List<String> = synchronized(lines) { lines.toList().takeLast(n) }

    fun clear() {
        synchronized(lines) { lines.clear() }
        val f = file ?: return
        io.execute { runCatching { f.writeText("") } }
    }

    /** 写すための文：アプリと端末のようす（キーは「あり／なし」だけ）と、記録 */
    fun report(ctx: Context): String {
        val st = Settings(ctx)
        val keys = listOf(
            "Gemini" to st.geminiKey.isNotBlank(),
            "Groq" to st.groqKey.isNotBlank(),
            "Cloudflare" to (st.cfAccountId.isNotBlank() && st.cfToken.isNotBlank()),
            "OpenRouter" to st.openRouterKey.isNotBlank(),
        ).joinToString(" ") { (n, ok) -> "$n:${if (ok) "あり" else "なし"}" }
        val head = listOf(
            "たぺいの通訳 v${BuildConfig.VERSION_NAME}",
            "端末：${Build.MANUFACTURER} ${Build.MODEL}・Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
            "キー：$keys",
            "言語：自分 ${st.myLang}・相手 ${st.partnerLang}${if (st.partnerAuto) "（おまかせ）" else ""}・全自動 ${st.autoLangs.joinToString(",")}",
            "マイク：${st.micSource.label}・感度 ${st.micThreshold.toInt()}・読み上げ中も聞く ${st.listenWhileSpeaking}・押している間 ${st.holdToTalk}",
            "ネット：${if (Net.online(ctx)) "あり" else "なし"}",
            "── 記録（新しいものが下）──",
        )
        return (head + recent(MAX)).joinToString("\n")
    }
}
