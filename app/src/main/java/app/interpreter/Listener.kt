package app.interpreter

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

const val SAMPLE_RATE = 16000

/** 書きながら作る WAV（16kHz・1ch・16bit）。close で大きさを書き込む */
class WavWriter(val file: File) {
    private val raf = RandomAccessFile(file, "rw").apply {
        setLength(0)
        write(header(0))
    }
    var dataLen = 0L
        private set

    fun write(pcm: ShortArray, n: Int) {
        val bytes = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = pcm[i].toInt()
            bytes[i * 2] = (v and 0xff).toByte()
            bytes[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        raf.write(bytes)
        dataLen += bytes.size
    }

    fun close() {
        raf.seek(0)
        raf.write(header(dataLen))
        raf.close()
    }

    val seconds: Double get() = dataLen / 2.0 / SAMPLE_RATE

    private fun header(dataLen: Long): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray())
        b.putInt((36 + dataLen).toInt())
        b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray())
        b.putInt(16)
        b.putShort(1)
        b.putShort(1)
        b.putInt(SAMPLE_RATE)
        b.putInt(SAMPLE_RATE * 2)
        b.putShort(2)
        b.putShort(16)
        b.put("data".toByteArray())
        b.putInt(dataLen.toInt())
        return b.array()
    }
}

/**
 * マイクで聞く。2つのやり方がある。
 *
 * 1回分（lang あり。🎤 のボタン）：
 *  - 録った音を WAV に書く（あとで Whisper の聞き直しに使う）
 *  - Android 13 以上なら、同じ音を端末内の聞き取りに渡し、その場の文字（onText）と
 *    区切りごとの確定した文字（onSegment）を出す。区切りごとにすぐ訳せる
 *  - autoStop なら、話し終わって少し黙ったら onSilence
 *
 * 全自動（lang なし）：
 *  - 止めるまで聞き続け、声のかたまり（黙ったら区切る）ごとに WAV を onUtterance で渡す
 *  - paused() が true の間（読み上げ中）は聞かない（自分の読み上げを拾わないため）
 *
 * コールバックはメインスレッドで呼ばれる。
 */
class Listener(
    private val context: Context,
    private val lang: Lang?,
    private val autoStop: Boolean = true,
    /** その場の文字（確定した分＋途中の分） */
    private val onText: (String) -> Unit = {},
    /** 確定した区切り1つ */
    private val onSegment: (String) -> Unit = {},
    /** 声の大きさ（0〜1） */
    private val onLevel: (Float) -> Unit = {},
    /** 話し終わった（自動で止めてほしい） */
    private val onSilence: () -> Unit = {},
    /** 全自動：声のかたまり1つ（WAV と、声のあった長さ） */
    private val onUtterance: (File, Double, Float) -> Unit = { _, _, _ -> },
    /** 全自動：スマホの聞き取りが言葉を聞きはじめた */
    private val onSpeech: () -> Unit = {},
    /** 全自動：ほかに聞く言語（スマホの聞き取りで切り替えを試す） */
    private val autoTags: List<String> = emptyList(),
    /** 全自動：その場の文字と、その言語のコード（分からなければ ""） */
    private val onAutoText: (String, String) -> Unit = { _, _ -> },
    private val paused: () -> Boolean = { false },
    /** 読み上げ中も聞く（「おまかせ」なら電話用のマイク＋エコー消しで開く） */
    private val echoCancel: Boolean = false,
    /** マイクの取り方 */
    private val source: MicSource = MicSource.AUTO,
    /** これより大きい音を声とみなす（設定の「感度」） */
    private val voiceRms: Double = 600.0,
    /** 🎤：スマホの聞き取りを使う（相手の言語が分からない「おまかせ」のときは使わない。違う言語で聞くと変な文字になるため） */
    private val localStt: Boolean = true,
    private val onError: (String) -> Unit = {},
) {
    /** pitch は声の高さ（Hz。分からなければ 0） */
    data class Result(val text: String, val wav: File?, val seconds: Double, val pitch: Float)

    private companion object {
        /** 🎤：話したあと、これだけ黙ったら終わり */
        const val END_SILENCE_MS = 1_200L
        /** 全自動：これだけ黙ったら、かたまりを区切る */
        const val AUTO_GAP_MS = 800L
        /** 全自動：これより声が短いかたまりは捨てる（物音など） */
        const val AUTO_MIN_VOICE_MS = 400L
        /** 全自動：1つのかたまりの長さの上限 */
        const val AUTO_MAX_MS = 25_000L
        /** これより小さい音は、まわりが静かでも声とみなさない（小さな声のマイクの機種に合わせて低め） */
        const val MIN_VOICE_RMS = 40.0
        /** 何も話さないまま、これだけたったら終わり */
        const val NO_VOICE_MS = 10_000L
        /** 1回の長さの上限 */
        const val MAX_MS = 90_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private var thread: Thread? = null
    @Volatile private var running = false
    private var wav: WavWriter? = null
    @Volatile private var local: LocalRecognizer? = null
    private val finals = mutableListOf<String>()
    private var partial = ""
    private val pitch = PitchMeter()

    /** まわりの音の大きさ（ゆっくり追う）。静かな所では、設定より小さな声も声とみなす */
    private var noise = 0.0

    /** level が声か。設定の大きさを超えるか、まわりの音の 2.5 倍を超えれば声 */
    private fun isVoice(level: Double): Boolean {
        noise = when {
            noise == 0.0 -> level
            level < noise -> noise * 0.8 + level * 0.2
            else -> noise * 0.995 + level * 0.005
        }
        return level > minOf(voiceRms, maxOf(noise * 2.5, MIN_VOICE_RMS))
    }

    val text: String get() = (finals + partial).filter { it.isNotBlank() }.joinToString(Langs.joiner(lang?.code ?: ""))

    fun start(): Boolean {
        val mic = Mic.open(source, echoCancel)
        if (mic == null) {
            onError("マイクを開けませんでした")
            return false
        }
        if (lang != null && localStt && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            local = LocalRecognizer(
                context, lang.tag,
                onFinal = { t -> finals += t; partial = ""; onSegment(t); onText(text) },
                onPartial = { t -> partial = t; onText(text) },
                onError = { msg -> onError(msg) },
            ).also { it.start() }
        }
        running = true
        thread = Thread({
            try {
                mic.record.startRecording()
                if (lang != null) turnLoop(mic.record, lang) else autoLoop(mic.record)
            } catch (e: Throwable) {
                dError = " ERR ${e.javaClass.simpleName}: ${e.message}"
                main.post { onError("マイクが止まりました（${e.message}）。もう一度 🎤 を押してください") }
            } finally {
                mic.release()
            }
        }, "listener").apply { start() }
        return true
    }

    /** 🎤：1回分 */
    private fun turnLoop(r: AudioRecord, lang: Lang) {
        val w = WavWriter(File(context.cacheDir, "utterance.wav"))
        wav = w
        val buf = ShortArray(SAMPLE_RATE / 10)
        val t0 = System.currentTimeMillis()
        var lastVoice = 0L
        var told = false
        while (running) {
            val n = r.read(buf, 0, buf.size)
            // マイクが使えなくなった（ほかのアプリに取られたなど）：空回りしないよう止める
            if (n < 0) throw IllegalStateException("マイクから読めません（$n）")
            if (n == 0) continue
            w.write(buf, n)
            local?.feed(buf, n)
            val level = Mic.rms(buf, n)
            val now = System.currentTimeMillis()
            if (isVoice(level)) {
                lastVoice = now
                pitch.add(buf, n)
            }
            main.post { onLevel(Mic.meter(level)) }
            val ended = when {
                now - t0 > MAX_MS -> true
                !autoStop -> false
                lastVoice == 0L -> now - t0 > NO_VOICE_MS
                else -> now - lastVoice > END_SILENCE_MS
            }
            if (ended && !told) {
                told = true
                main.post { onSilence() }
            }
        }
    }

    // ── ようすを見るための数 ──
    @Volatile private var dFrames = 0
    @Volatile private var dPaused = 0
    @Volatile private var dLevel = 0
    @Volatile private var dVoice = 0
    @Volatile private var dSent = 0
    @Volatile private var dDropped = 0
    @Volatile private var dError = ""

    /** 全自動のくわしい表示（マイクの読めた回数・音の大きさ・スマホの聞き取りの反応・送った数） */
    fun debug(): String {
        val l = local
        val rec = if (l == null) "rec:none" else "rec:${l.starts}/${l.partials}/${l.finals} err${l.lastError}${if (l.gaveUp) " STOP" else ""}"
        return "mic:$dFrames lv:$dLevel voice:$dVoice pause:$dPaused · $rec · sent:$dSent drop:$dDropped$dError"
    }

    /** 全自動：スマホの聞き取りが当てた言語（Android 14 以上。できない機種では空） */
    @Volatile private var detectedTag = ""

    /** その場の文字の言語：スマホが当てた言語 → 文字の種類（かななら日本語）の順で見る */
    private fun guessLang(t: String): String {
        val d = detectedTag.substringBefore('-').lowercase()
        if (d.isNotEmpty() && Langs.all.any { it.code == d }) return d
        return Langs.find("", t)
    }

    /** 全自動：スマホの聞き取りが「ひと区切り」と言った（メインスレッドから） */
    @Volatile private var cutRequested = false
    /** 全自動：スマホの聞き取りが最後に言葉を出した時刻 */
    @Volatile private var lastWordsAt = 0L

    /**
     * 全自動：声のかたまりごとに渡す。
     * 区切りは、🎤 と同じスマホの聞き取り（Android 13 以上）が「ひと区切り」と言ったところ。
     * それに加えて、音の大きさで「話して、黙った」と分かったところでも区切る（予備）。
     * スマホの聞き取りは自分の言語で聞くので、文字は使わず区切りにだけ使う（文字は Whisper で作る）。
     */
    private fun autoLoop(r: AudioRecord) {
        val lr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val l = Langs.of(context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("myLang", "ja") ?: "ja")
            var made: LocalRecognizer? = null
            val ready = java.util.concurrent.CountDownLatch(1)
            main.post {
                made = LocalRecognizer(
                    context, l.tag,
                    onFinal = { t ->
                        cutRequested = true
                        lastWordsAt = System.currentTimeMillis()
                        if (t.isNotBlank()) onAutoText(t, guessLang(t))
                    },
                    onPartial = { t ->
                        if (t.isNotBlank()) {
                            lastWordsAt = System.currentTimeMillis()
                            onSpeech()
                            // その場の文字（1行で見せる。英語などは、切り替えのできる機種でだけ正しく出る）
                            onAutoText(t, guessLang(t))
                        }
                    },
                    onError = { },
                    switchTags = autoTags,
                    onLanguage = { tag -> detectedTag = tag },
                ).also { it.start() }
                ready.countDown()
            }
            ready.await(2, java.util.concurrent.TimeUnit.SECONDS)
            made
        } else null
        local = lr

        val buf = ShortArray(SAMPLE_RATE / 10)
        var cur: WavWriter? = null
        var started = 0L
        var lastVoice = 0L
        var voicedMs = 0L
        var count = 0
        // 声の出はじめを切らないよう、少し前（0.3 秒）の音も残しておく
        val pre = ArrayDeque<ShortArray>()

        fun close(keep: Boolean, minMs: Long) {
            val w = cur ?: return
            cur = null
            runCatching { w.close() }
            val hz = pitch.hz()
            pitch.reset()
            val lenMs = (w.seconds * 1000).toLong()
            if (keep && lenMs >= minMs) {
                dSent++
                val secs = maxOf(voicedMs, lenMs) / 1000.0
                main.post { onUtterance(w.file, secs, hz) }
            } else {
                dDropped++
                w.file.delete()
            }
            voicedMs = 0
        }

        while (running) {
            val n = r.read(buf, 0, buf.size)
            if (n < 0) throw IllegalStateException("マイクから読めません（$n）")
            if (n == 0) continue
            dFrames++
            if (paused()) {
                dPaused++
                // 読み上げ中は聞かない（かたまりの途中なら、そこまでで区切る）
                close(voicedMs >= AUTO_MIN_VOICE_MS || lastWordsAt > started, 500)
                pre.clear()
                cutRequested = false
                main.post { onLevel(0f) }
                continue
            }
            lr?.feed(buf, n)
            val level = Mic.rms(buf, n)
            val now = System.currentTimeMillis()
            main.post { onLevel(Mic.meter(level)) }
            val voice = isVoice(level)
            dLevel = level.toInt()
            if (voice) {
                dVoice++
                lastVoice = now
                voicedMs += 100
                pitch.add(buf, n)
            }

            // スマホの聞き取りか音の大きさで「話している」と分かったら、かたまりを始める
            val talking = voice || now - lastWordsAt < 1_000
            if (cur == null) {
                pre.addLast(buf.copyOf(n))
                while (pre.size > 4) pre.removeFirst()
                if (talking) {
                    val nw = WavWriter(File(context.cacheDir, "auto-${count++ % 50}.wav"))
                    pre.forEach { nw.write(it, it.size) }
                    pre.clear()
                    cur = nw
                    started = now
                    if (!voice) lastVoice = now
                }
                continue
            }
            cur!!.write(buf, n)
            when {
                // スマホの聞き取りが「ひと区切り」：送る
                cutRequested -> {
                    cutRequested = false
                    close(true, 500)
                }
                // 長すぎる：送る
                now - started > AUTO_MAX_MS -> close(true, 500)
                // 音の大きさで「話して、黙った」：送る（スマホの聞き取りが言葉を出していればそれを待つ）
                now - lastVoice > AUTO_GAP_MS && now - lastWordsAt > 1_500 && voicedMs >= AUTO_MIN_VOICE_MS -> close(true, 500)
                // どちらも声と思わないまま長くたった：捨てる
                now - lastVoice > 6_000 && now - lastWordsAt > 6_000 -> close(false, 0)
            }
        }
        close(false, 0)
    }

    /** 止めて、聞き取った文字と録った音を返す（メインスレッドから呼ぶ） */
    fun stop(done: (Result) -> Unit) {
        if (!running) return
        running = false
        Thread {
            thread?.join(2_000)
            val w = wav
            runCatching { w?.close() }
            main.post {
                val finish = {
                    done(Result(text, w?.file, w?.seconds ?: 0.0, pitch.hz()))
                }
                val l = local
                if (l != null) l.finish { finish() } else finish()
            }
        }.start()
    }

    /** やめる（何も残さない） */
    fun cancel() {
        running = false
        local?.cancel()
    }
}
