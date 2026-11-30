package app.interpreter

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 読み上げ（Android にはじめから入っている読み上げ機能。無料・ネットなしでも使える）。
 */
object Speaker {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var pending: (() -> Unit)? = null

    /** いま読み上げている発言の id（なければ null） */
    val speaking = MutableStateFlow<Long?>(null)
    @Volatile private var lastEnd = 0L

    /** 読み上げ中か、読み終えたすぐあと（全自動で自分の声を拾わないため） */
    fun busy(): Boolean = speaking.value != null || System.currentTimeMillis() - lastEnd < 500

    fun init(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        lastEnd = System.currentTimeMillis()
                        speaking.value = null
                    }
                    @Deprecated("古い Android 用")
                    override fun onError(utteranceId: String?) {
                        lastEnd = System.currentTimeMillis()
                        speaking.value = null
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        lastEnd = System.currentTimeMillis()
                        speaking.value = null
                    }
                })
                pending?.invoke()
                pending = null
            }
        }
    }

    /**
     * text を lang の声で読む。id は画面で「読んでいる」を出すため。
     * pitch は話した人の声の高さ（Hz）。設定で「声に合わせる」なら、男女で声を選ぶ。
     * 男女の声を設定で選んでいなければ、ふだんの声の高さを上げ下げして近づける。
     */
    fun speak(st: Settings, text: String, lang: Lang, id: Long, pitch: Float = 0f) {
        val go = {
            val t = tts
            if (t != null) {
                val gender = when {
                    !st.matchVoice || pitch <= 0f -> ""
                    pitch < PitchMeter.MALE_BELOW -> "m"
                    else -> "f"
                }
                val all = voices(lang)
                val forGender = if (gender.isNotEmpty()) st.voice(st.voiceKey(lang.code, gender)) else ""
                val name = forGender.ifEmpty { st.voice(lang.code) }
                val v = if (name.isNotEmpty()) all.firstOrNull { it.name == name } else null
                if (v != null) t.setVoice(v) else t.setLanguage(lang.locale)
                // 男女の声を選んでいないときは、声の高さで近づける
                val p = when {
                    forGender.isNotEmpty() && v != null -> 1.0f
                    gender == "m" -> 0.8f
                    gender == "f" -> 1.15f
                    else -> 1.0f
                }
                t.setPitch(p)
                t.setSpeechRate(st.speechRate)
                speaking.value = id
                t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u$id")
            }
        }
        if (ready) go() else pending = go
    }

    fun stop() {
        tts?.stop()
        speaking.value = null
    }

    /** その言語の声の一覧（ネットがいらないものを先に） */
    fun voices(lang: Lang): List<Voice> {
        val t = tts ?: return emptyList()
        if (!ready) return emptyList()
        return runCatching { t.voices }.getOrNull().orEmpty()
            .filter { it.locale.language == lang.locale.language && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
    }

    /** その言語が読めるか */
    fun available(lang: Lang): Boolean {
        val t = tts ?: return false
        if (!ready) return false
        return t.isLanguageAvailable(lang.locale) >= TextToSpeech.LANG_AVAILABLE
    }
}
