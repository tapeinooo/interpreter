package app.interpreter

import java.util.Locale

/**
 * 使える言語の一覧。言語を足すときは、ここに1行足すだけ。
 *  - code：Whisper に渡す言語（ISO 639-1）
 *  - tag：端末の音声認識・読み上げに使う言語（BCP 47）
 *  - name：画面に出す名前（日本語）
 *  - self：その言語での名前（相手に見せるボタン用）
 *  - english：AI に渡す言語の名前
 * 並びは、組（よく使う・東アジア・東南アジア・南アジア・中央アジア・ヨーロッパなど）ごとに五十音順。
 */
data class Lang(
    val code: String,
    val tag: String,
    val name: String,
    val self: String,
    val english: String,
    /** Whisper に渡す言語（ふつうは code と同じ。繁体字の中国語は "zh"） */
    val whisper: String = code,
    /** Whisper が返すことのある別の名前（例：ビルマ語は "myanmar"） */
    val aliases: List<String> = emptyList(),
) {
    /** 一覧での組（0＝よく使う、1＝アジア、2＝そのほか） */
    val group: Int get() = Langs.groupOf(code)
    val locale: Locale get() = Locale.forLanguageTag(tag)
}

object Langs {
    val all = listOf(
        Lang("ja", "ja-JP", "日本語", "日本語", "Japanese"),
        Lang("en", "en-US", "英語", "English", "English"),
        // ── 東アジア（五十音順） ──
        Lang("ko", "ko-KR", "韓国語", "한국어", "Korean"),
        Lang("zh", "zh-CN", "中国語（簡体字）", "简体中文", "Chinese (Simplified, Mainland China)", aliases = listOf("mandarin")),
        Lang("zht", "zh-TW", "中国語（繁体字）", "繁體中文", "Chinese (Traditional, Taiwan / Hong Kong)", whisper = "zh"),
        Lang("mn", "mn-MN", "モンゴル語", "Монгол", "Mongolian"),
        // ── 東南アジア（五十音順） ──
        Lang("id", "id-ID", "インドネシア語", "Bahasa Indonesia", "Indonesian"),
        Lang("th", "th-TH", "タイ語", "ไทย", "Thai"),
        Lang("tl", "fil-PH", "タガログ語", "Tagalog", "Tagalog (Filipino)", aliases = listOf("filipino")),
        Lang("vi", "vi-VN", "ベトナム語", "Tiếng Việt", "Vietnamese"),
        Lang("my", "my-MM", "ミャンマー語", "မြန်မာ", "Burmese (Myanmar)", aliases = listOf("myanmar", "burmese")),
        // ── 南アジア（五十音順） ──
        Lang("si", "si-LK", "シンハラ語", "සිංහල", "Sinhala (Sri Lanka)", aliases = listOf("sinhalese")),
        Lang("ne", "ne-NP", "ネパール語", "नेपाली", "Nepali"),
        Lang("hi", "hi-IN", "ヒンディー語", "हिन्दी", "Hindi"),
        Lang("bn", "bn-BD", "ベンガル語", "বাংলা", "Bengali (Bangladesh)", aliases = listOf("bangla")),
        // ── 中央アジア（五十音順） ──
        Lang("uz", "uz-UZ", "ウズベク語", "Oʻzbekcha", "Uzbek"),
        // ── ヨーロッパなど（五十音順） ──
        Lang("es", "es-ES", "スペイン語", "Español", "Spanish"),
        Lang("da", "da-DK", "デンマーク語", "Dansk", "Danish"),
        Lang("de", "de-DE", "ドイツ語", "Deutsch", "German"),
        Lang("fr", "fr-FR", "フランス語", "Français", "French"),
        Lang("pt", "pt-BR", "ポルトガル語", "Português", "Portuguese"),
    )

    /** 一覧の組の見出し */
    val GROUPS = listOf("よく使う", "東アジア", "東南アジア", "南アジア", "中央アジア", "ヨーロッパなど")

    fun groupOf(code: String): Int = when (code) {
        "ko", "zh", "zht", "mn" -> 1
        "id", "th", "tl", "vi", "my" -> 2
        "si", "ne", "hi", "bn" -> 3
        "uz" -> 4
        "es", "da", "de", "fr", "pt" -> 5
        else -> 0
    }

    fun of(code: String): Lang = all.firstOrNull { it.code == code } ?: all[1]

    /**
     * Whisper が返した言語（"ja" や "japanese"）を、一覧のコードにする。
     * 分からなければ文字の種類で見る（かながあれば日本語、ハングルなら韓国語）。どれでもなければ ""
     */
    fun find(whisper: String, text: String): String {
        val w = whisper.trim().lowercase()
        if (w.isNotEmpty()) {
            all.firstOrNull { it.code == w || it.whisper == w || it.english.lowercase().startsWith(w) || w in it.aliases }?.let { return it.code }
        }
        return when {
            text.any { it in '\u3040'..'\u30ff' } -> "ja"
            text.any { it in '\uac00'..'\ud7af' } -> "ko"
            text.any { it in '\u4e00'..'\u9fff' } -> "zh"
            text.any { it in '\u0e00'..'\u0e7f' } -> "th"
            text.any { it in '\u1000'..'\u109f' } -> "my"
            text.any { it in '\u0d80'..'\u0dff' } -> "si"
            text.any { it in '\u0980'..'\u09ff' } -> "bn"
            else -> ""
        }
    }

    /** 日本語・中国語は区切りに空白を入れない */
    fun joiner(code: String): String = if (code in listOf("ja", "zh", "zht", "th", "my")) "" else " "
}
