package app.interpreter

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 端末内の聞き取り（Android 13 以上。たぺいノートの部品をもとに）。
 * マイクは Listener が持っているので、録った音をパイプで音声認識に渡す（EXTRA_AUDIO_SOURCE）。
 * こうすると、同じ音を Whisper の聞き直しにも使える。
 * コールバックはすべてメインスレッドで呼ばれる。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class LocalRecognizer(
    private val context: Context,
    /** 聞き取る言語（例 ja-JP） */
    private val langTag: String,
    /** 確定した文字（区切りごと） */
    private val onFinal: (String) -> Unit,
    /** 途中の文字 */
    private val onPartial: (String) -> Unit,
    private val onError: (String) -> Unit,
    /** 全自動：ほかにも聞くかもしれない言語（Android 14 以上なら、話された言語に切り替えて聞く。できない機種では無視される） */
    private val switchTags: List<String> = emptyList(),
    /** Android 14 以上：スマホの聞き取りが当てた言語（例 en-US） */
    private val onLanguage: (String) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var active = false
    @Volatile private var closing = false
    private var onDone: (() -> Unit)? = null

    private val queue = LinkedBlockingQueue<ByteArray>(600)
    private var writer: Thread? = null
    private val recentErrors = ArrayDeque<Long>()

    /** ようすを見るための数（全自動のくわしい表示） */
    @Volatile var lastError = 0
    @Volatile var partials = 0
    @Volatile var finals = 0
    @Volatile var starts = 0
    @Volatile var gaveUp = false

    fun start() {
        if (active) return
        active = true
        writer = Thread({ writeLoop() }, "local-stt-writer").apply { start() }
        main.post { begin() }
    }

    /** 録った音を渡す（Listener の録音スレッドから）。詰まっていたら捨てる */
    fun feed(pcm: ShortArray, n: Int) {
        if (!active || closing) return
        val bytes = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = pcm[i].toInt()
            bytes[i * 2] = (v and 0xff).toByte()
            bytes[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        queue.offer(bytes)
    }

    /**
     * 音の終わりを伝え、最後の文字が出るのを待ってから done を呼ぶ（長くても 2.5 秒）。
     * メインスレッドから呼ぶ。
     */
    fun finish(done: () -> Unit) {
        if (!active) {
            done()
            return
        }
        onDone = done
        closing = true
        main.postDelayed({ complete() }, 2_500)
    }

    /** すぐやめる（文字はいらない） */
    fun cancel() {
        onDone = null
        active = false
        closing = true
        writer?.interrupt()
        main.post { end() }
    }

    private fun complete() {
        val d = onDone ?: return
        onDone = null
        active = false
        writer?.interrupt()
        end()
        d()
    }

    private fun writeLoop() {
        try {
            while (true) {
                val b = queue.poll(100, TimeUnit.MILLISECONDS)
                if (b == null) {
                    if (closing) break
                    continue
                }
                val o = out ?: continue
                try {
                    o.write(b)
                } catch (e: IOException) {
                    // 認識が一区切りしてパイプが閉じた。次のパイプを待つ
                    out = null
                }
            }
            // 残りを書き終えた → パイプを閉じて「音はここまで」と伝える
            runCatching { out?.close() }
        } catch (_: InterruptedException) {
        }
    }

    private fun begin() {
        if (!active || closing) return
        end()
        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])

        val r = if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
            // 音が続く限り区切りながら認識し続ける
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (switchTags.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val all = ArrayList((listOf(langTag) + switchTags).distinct())
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, all)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_QUICK_RESPONSE)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, all)
            }
        }
        recognizer = r
        starts++
        r.startListening(intent)
    }

    private fun end() {
        runCatching { out?.close() }
        out = null
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
    }

    private fun restartSoon(delayMs: Long = 300) {
        if (closing) {
            complete()
            return
        }
        if (!active) return
        main.postDelayed({ begin() }, delayMs)
    }

    private fun texts(b: Bundle?): String =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onLanguageDetection(results: Bundle) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                results.getString(SpeechRecognizer.DETECTED_LANGUAGE)?.let { if (it.isNotBlank()) onLanguage(it) }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            partials++
            onPartial(texts(partialResults))
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            finals++
            val t = texts(segmentResults)
            if (t.isNotEmpty()) onFinal(t)
            onPartial("")
        }

        override fun onEndOfSegmentedSession() {
            restartSoon()
        }

        override fun onResults(results: Bundle?) {
            val t = texts(results)
            if (t.isNotEmpty()) onFinal(t)
            onPartial("")
            restartSoon()
        }

        override fun onError(error: Int) {
            lastError = error
            if (closing) {
                complete()
                return
            }
            val now = System.currentTimeMillis()
            // 黙っていただけ（NO_MATCH・SPEECH_TIMEOUT）は数えない（全自動で長く黙っていても止まらないように）
            val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            if (!quiet) {
                recentErrors.addLast(now)
                AppLog.add("端末の聞き取り", "エラー $error（$langTag）")
            }
            while (recentErrors.isNotEmpty() && now - recentErrors.first() > 60_000) recentErrors.removeFirst()
            val fatal = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
            if (fatal || recentErrors.size >= 8) {
                gaveUp = true
                onError(
                    if (fatal) "この言語はスマホの聞き取りに入っていません。話し終わったら AI で文字にします"
                    else "スマホの聞き取りが止まりました（コード $error）。話し終わったら AI で文字にします",
                )
                active = false
                end()
                return
            }
            // 無音で終わった（NO_MATCH・SPEECH_TIMEOUT）などは、すぐやり直す
            restartSoon(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1500 else 300)
        }
    }

    companion object {
        /** 端末内の音声モデルのダウンロードを促す */
        fun prepareModel(context: Context, lang: Lang): String {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return "Android 13 以上が必要です"
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return "この端末では端末内の音声認識が使えません"
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            r.triggerModelDownload(intent)
            Handler(Looper.getMainLooper()).postDelayed({ r.destroy() }, 5000)
            return "${lang.name}のモデルの準備を頼みました（通知や画面が出たら従ってください）"
        }
    }
}
