package app.interpreter

import java.util.Locale

/**
 * 使える言語の一覧。言語を足すときは、ここに1行足すだけ。
 *  - code：Whisper に渡す言語（ISO 639-1）
 *  - tag：端末の音声認識・読み上げに使う言語（BCP 47）
 *  - name：画面に出す名前（日本語）
 *  - self：その言語での名前（相手に見せるボタン用）
 *  - english：AI に渡す言語の名前
 */
data class Lang(val code: String, val tag: String, val name: String, val self: String, val english: String) {
    val locale: Locale get() = Locale.forLanguageTag(tag)
}

object Langs {
    val all = listOf(
        Lang("ja", "ja-JP", "日本語", "日本語", "Japanese"),
        Lang("en", "en-US", "英語", "English", "English"),
        Lang("zh", "zh-CN", "中国語", "中文", "Chinese (Simplified)"),
        Lang("ko", "ko-KR", "韓国語", "한국어", "Korean"),
        Lang("es", "es-ES", "スペイン語", "Español", "Spanish"),
        Lang("pt", "pt-BR", "ポルトガル語", "Português", "Portuguese"),
        Lang("fr", "fr-FR", "フランス語", "Français", "French"),
        Lang("de", "de-DE", "ドイツ語", "Deutsch", "German"),
        Lang("da", "da-DK", "デンマーク語", "Dansk", "Danish"),
        Lang("vi", "vi-VN", "ベトナム語", "Tiếng Việt", "Vietnamese"),
        Lang("tl", "fil-PH", "タガログ語", "Tagalog", "Tagalog (Filipino)"),
    )

    fun of(code: String): Lang = all.firstOrNull { it.code == code } ?: all[1]

    /**
     * Whisper が返した言語（"ja" や "japanese"）を、一覧のコードにする。
     * 分からなければ文字の種類で見る（かながあれば日本語、ハングルなら韓国語）。どれでもなければ ""
     */
    fun find(whisper: String, text: String): String {
        val w = whisper.trim().lowercase()
        if (w.isNotEmpty()) {
            all.firstOrNull { it.code == w || it.english.lowercase().startsWith(w) }?.let { return it.code }
        }
        return when {
            text.any { it in '\u3040'..'\u30ff' } -> "ja"
            text.any { it in '\uac00'..'\ud7af' } -> "ko"
            text.any { it in '\u4e00'..'\u9fff' } -> "zh"
            else -> ""
        }
    }

    /** 日本語・中国語は区切りに空白を入れない */
    fun joiner(code: String): String = if (code in listOf("ja", "zh")) "" else " "
}
