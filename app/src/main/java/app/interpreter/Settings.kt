package app.interpreter

import android.content.Context
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** 回答案の調子（ON/OFF できる） */
enum class ReplyStyle(val label: String, val ask: String) {
    SHORT("短く", "a short, simple reply"),
    POLITE("ていねい", "a polite, courteous reply"),
    QUESTION("質問で返す", "a reply that asks a natural follow-up question"),
}

class Settings(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init {
        // 訳の順をはじめのまま使っていたら、新しいはじめの順に入れ替える（自分で並べ替えていたら触らない）
        val chat = p.getString("chatModels", null)?.trim()
        if (chat == OLD_DEFAULT_CHAT || chat == PREV_DEFAULT_CHAT || chat == PREV2_DEFAULT_CHAT) p.edit().remove("chatModels").apply()
        if (p.getString("sttModels", null)?.trim() == OLD_DEFAULT_STT) p.edit().remove("sttModels").apply()
        // クレジットカードが要る・無料の分が少ないサービスはやめた。順の中に残っていたら消す
        for (k in listOf("chatModels", "sttModels")) {
            val v = p.getString(k, null) ?: continue
            val kept = v.lines().filter { line -> REMOVED.none { line.trim().startsWith("$it:") } }.joinToString("\n")
                // OpenRouter の無料のモデルはよく入れ替わるので、決め打ちの名前は自動で選ぶ形に
                .replace("openrouter:meta-llama/llama-3.3-70b-instruct:free", "openrouter:auto-free")
            if (kept != v) p.edit().putString(k, kept).apply()
        }
    }

    private fun str(key: String, def: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = p.getString(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            p.edit().putString(key, value).apply()
        }
    }

    private fun bool(key: String, def: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = p.getBoolean(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            p.edit().putBoolean(key, value).apply()
        }
    }

    private fun float(key: String, def: Float) = object : ReadWriteProperty<Any?, Float> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Float = p.getFloat(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Float) {
            p.edit().putFloat(key, value).apply()
        }
    }

    // ── 言語 ──
    var myLang by str("myLang", "ja")
    var partnerLang by str("partnerLang", "en")
    /** 相手の言語を「おまかせ」に：相手が 🎤 で話した最初の言葉から、AI が言語を当てて切り替える */
    var partnerAuto by bool("partnerAuto", false)

    // ── 画面 ──
    /** 吹き出しと 🎤 の色 */
    var myHue: Hue
        get() = Hue.of(p.getString("myHue", "") ?: "", Hue.BLUE)
        set(v) {
            p.edit().putString("myHue", v.name).apply()
            Hue.current.value = v to partnerHue
        }
    var partnerHue: Hue
        get() = Hue.of(p.getString("partnerHue", "") ?: "", Hue.ORANGE)
        set(v) {
            p.edit().putString("partnerHue", v.name).apply()
            Hue.current.value = myHue to v
        }
    /** 向かい合わせ（上半分を逆さにして相手に向ける） */
    var faceToFace by bool("faceToFace", false)
    /** 🎤 は押している間だけ聞く（離すと訳す） */
    var holdToTalk by bool("holdToTalk", false)
    /** 吹き出しに「大きく見せる」ボタンを出す */
    var bigButton by bool("bigButton", true)

    /** 会話の画面の文字の大きさ（1.0＝ふつう、1.2＝大きい、1.4＝とても大きい） */
    var textScale by float("textScale", 1.2f)

    /** 会話の画面を出している間は、画面を消さない（置いたまま全自動で聞いていても止まらないように） */
    var keepAwake by bool("keepAwake", true)

    /** よく使うひとこと（💬）の並びを出す */
    var showPhrases by bool("showPhrases", false)
    /** よく使うひとこと（1 行に 1 つ。自分の言語で） */
    var phrasesRaw by str("phrases", DEFAULT_PHRASES)
    val phrases: List<String> get() = phrasesRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** くわしい設定（AI モデルの順・今日使った回数のタブ）を出す */
    var showAdvanced by bool("showAdvanced", false)

    /** 文字の入力欄を出す（ふだんは隠す） */
    var showInput by bool("showInput", false)

    /** 訳し戻し：自分の言葉の訳を、もう一度自分の言語に戻して小さく出す（伝わったかの確かめ） */
    var backCheck by bool("backCheck", false)

    // ── 読み上げ ──
    /** 自動の読み上げ全体の ON/OFF（会話の画面の 🔊 で切り替える） */
    var speakAll by bool("speakAll", true)
    /** 自分の言葉の訳（相手の言語）を自動で読み上げる */
    var speakMine by bool("speakMine", true)
    /** 相手の言葉の訳（自分の言語）を自動で読み上げる */
    var speakPartner by bool("speakPartner", true)
    var speechRate by float("speechRate", 1.0f)
    /** 言語ごとの声の名前（空＝端末のおすすめ） */
    fun voice(lang: String): String = p.getString("voice_$lang", "") ?: ""
    fun setVoice(lang: String, name: String) = p.edit().putString("voice_$lang", name).apply()

    /** 話した人の声（男女）に合わせて読み上げの声を選ぶ */
    var matchVoice by bool("matchVoice", true)

    /** 声の名前を入れておく所。gender は ""（ふだん）・"m"（男性）・"f"（女性） */
    fun voiceKey(lang: String, gender: String) = if (gender.isEmpty()) lang else "${lang}_$gender"

    // ── 全自動 ──
    /** 全自動で聞く言語（自分と相手の言語はいつも入る） */
    var autoLangsRaw by str("autoLangs", "ja,en")
    val autoLangs: List<String>
        get() = (listOf(myLang, partnerLang) + autoLangsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            .distinct().filter { c -> Langs.all.any { it.code == c } }
    fun setAutoLang(code: String, on: Boolean) {
        val cur = autoLangsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        if (on) cur += code else cur -= code
        autoLangsRaw = cur.joinToString(",")
    }

    // ── 聞き取り ──
    /** マイクの取り方 */
    var micSource: MicSource
        get() = MicSource.of(p.getString("micSource", MicSource.AUTO.name) ?: "")
        set(v) {
            p.edit().putString("micSource", v.name).apply()
        }
    /** 声とみなす大きさ（小さいほど小さな声も拾う） */
    var micThreshold by float("micThreshold", 600f)

    /** 読み上げ中も聞く（エコー消し付きのマイク。拾った読み上げは捨てる） */
    var listenWhileSpeaking by bool("listenWhileSpeaking", false)

    /** 話し終わったら自動で止める */
    var autoStop by bool("autoStop", true)
    /** ネットがあれば、話し終わったあと Whisper で聞き直す */
    var relisten by bool("relisten", false)

    // ── 回答案 ──
    /** 相手の吹き出しに 💡（返事の案）を出す。ふだんは出さない */
    var showSuggest by bool("showSuggest", false)
    fun styleOn(s: ReplyStyle): Boolean = p.getBoolean("style_${s.name}", true)
    fun setStyle(s: ReplyStyle, on: Boolean) = p.edit().putBoolean("style_${s.name}", on).apply()
    val styles: List<ReplyStyle> get() = ReplyStyle.entries.filter { styleOn(it) }

    // ── AI のキー（端末の中だけに保存） ──
    var groqKey by str("groqKey", "")
    var geminiKey by str("geminiKey", "")
    var openRouterKey by str("openRouterKey", "")
    var cfAccountId by str("cfAccountId", "")
    var cfToken by str("cfToken", "")

    /** そのほかの AI のキー（いまは使っていない。足すときのため） */
    fun key(provider: String): String = p.getString("key_$provider", "") ?: ""
    fun setKey(provider: String, v: String) = p.edit().putString("key_$provider", v.trim()).apply()

    /** 訳と回答案に使うモデルの順番（1行に「groq:モデル名」「gemini:モデル名」「openrouter:モデル名」） */
    var chatModels by str("chatModels", DEFAULT_CHAT)
    /** 聞き直しに使うモデルの順番（「groq:モデル名」か「cloudflare」） */
    var sttModels by str("sttModels", DEFAULT_STT)

    companion object {
        /** よく使うひとことの、はじめの文（自分の言語＝日本語で。相手の言語にはその場で訳す） */
        val DEFAULT_PHRASES = """
翻訳アプリを使っています。あなたの言葉のボタンを押して、スマホに向かって話してください。
少しお待ちください。
もう一度、ゆっくり言ってください。
ありがとうございます。
すみません、分かりません。
はい、大丈夫です。
いいえ、結構です。
""".trim()

        /** 前のはじめの順（これのままなら新しい順に入れ替える） */
        val OLD_DEFAULT_CHAT = """
groq:openai/gpt-oss-120b
groq:moonshotai/kimi-k2-instruct
groq:llama-3.3-70b-versatile
gemini:gemini-2.5-flash-lite
gemini:gemini-2.5-flash
openrouter:meta-llama/llama-3.3-70b-instruct:free
""".trim()

        /**
         * 訳の順：Groq の無料枠が 1 日 100 回（モデルごと）に減るので、Gemini を先に。
         * gemini:auto-lite・auto-flash は、その日に使える新しい Flash-Lite・Flash を自動で選ぶ。
         * Gemma（1 日の回数がとても多い）は、いちばんの予備。
         */
        /** v1.0.37 までのはじめの順（これのままなら新しい順に入れ替える） */
        val PREV2_DEFAULT_CHAT = """
gemini:auto-lite
groq:openai/gpt-oss-120b
gemini:auto-flash
groq:moonshotai/kimi-k2-instruct
groq:llama-3.3-70b-versatile
cloudflare:@cf/meta/llama-3.3-70b-instruct-fp8-fast
gemini:gemma-3-27b-it
openrouter:auto-free
""".trim()

        /** 一つ前のはじめの順（これのままなら新しい順に入れ替える） */
        val PREV_DEFAULT_CHAT = """
gemini:auto-lite
gemini:auto-flash
groq:openai/gpt-oss-120b
groq:moonshotai/kimi-k2-instruct
groq:llama-3.3-70b-versatile
gemini:gemma-3-27b-it
openrouter:meta-llama/llama-3.3-70b-instruct:free
""".trim()

        /**
         * 訳の順：無料枠の多いもの・速いものを先に。キーを入れていないものは飛ばす。
         * gemini:auto-lite・auto-flash は、その日に使える新しい Flash-Lite・Flash を自動で選ぶ。
         */
        val DEFAULT_CHAT = """
gemini:auto-lite
gemini:auto-lite2
groq:openai/gpt-oss-120b
gemini:auto-flash
gemini:auto-lite3
groq:moonshotai/kimi-k2-instruct
gemini:auto-gemma
groq:llama-3.3-70b-versatile
gemini:auto-gemma2
gemini:auto-flash2
cloudflare:@cf/meta/llama-3.3-70b-instruct-fp8-fast
openrouter:auto-free
""".trim()

        val OLD_DEFAULT_STT = """
groq:whisper-large-v3-turbo
groq:whisper-large-v3
cloudflare
""".trim()

        /** 聞き取りの順（全自動の文字起こし・🎤 の聞き直し）。キーを入れていないものは飛ばす */
        val DEFAULT_STT = """
groq:whisper-large-v3-turbo
groq:whisper-large-v3
cloudflare
gemini:auto-lite
""".trim()

        /** やめたサービス（クレジットカードが要る・無料の分が少ない・一度きりのお試し分だけ・終わった＝GitHub Models は 2026/7/30 に終了。Mistral は 2026/11 から無料では API が使えない） */
        val REMOVED = listOf("sambanova", "nvidia", "huggingface", "deepgram", "github", "mistral", "cerebras")

        /** キーを作る（サインアップする）ページ */
        val SIGNUP = linkedMapOf(
            "groq" to "https://console.groq.com/keys",
            "gemini" to "https://aistudio.google.com/apikey",
            "openrouter" to "https://openrouter.ai/keys",
            "cloudflare" to "https://dash.cloudflare.com/profile/api-tokens",
        )

        /** 設定に出す名前 */
        val PROVIDER_LABELS = linkedMapOf<String, String>()
    }
}
