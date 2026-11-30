package app.interpreter

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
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
    private val paused: () -> Boolean = { false },
    /** 読み上げ中も聞く：電話用のマイク（エコー消し付き）で開く */
    private val echoCancel: Boolean = false,
    private val onError: (String) -> Unit = {},
) {
    /** pitch は声の高さ（Hz。分からなければ 0） */
    data class Result(val text: String, val wav: File?, val seconds: Double, val pitch: Float)

    private companion object {
        /** これより大きい音を声とみなす */
        const val VOICE_RMS = 600.0
        /** 🎤：話したあと、これだけ黙ったら終わり */
        const val END_SILENCE_MS = 1_200L
        /** 全自動：これだけ黙ったら、かたまりを区切る */
        const val AUTO_GAP_MS = 800L
        /** 全自動：これより声が短いかたまりは捨てる（物音など） */
        const val AUTO_MIN_VOICE_MS = 400L
        /** 全自動：1つのかたまりの長さの上限 */
        const val AUTO_MAX_MS = 25_000L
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

    val text: String get() = (finals + partial).filter { it.isNotBlank() }.joinToString(Langs.joiner(lang?.code ?: ""))

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    @SuppressLint("MissingPermission")
    private fun openMic(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val sources = if (echoCancel) {
            // 電話用：スピーカーから出た音（読み上げ）を消す仕組みが効きやすい
            listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        } else {
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        }
        for (src in sources) {
            val r = try {
                AudioRecord(src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE * 2))
            } catch (e: Exception) {
                null
            }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                if (echoCancel) {
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = runCatching { AcousticEchoCanceler.create(r.audioSessionId)?.apply { enabled = true } }.getOrNull()
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        ns = runCatching { NoiseSuppressor.create(r.audioSessionId)?.apply { enabled = true } }.getOrNull()
                    }
                }
                return r
            }
            r?.release()
        }
        return null
    }

    private fun releaseEffects() {
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        aec = null
        ns = null
    }

    private fun rms(buf: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
        return sqrt(sum / n)
    }

    fun start(): Boolean {
        val rec = openMic()
        if (rec == null) {
            onError("マイクを開けませんでした")
            return false
        }
        if (lang != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
                rec.startRecording()
                if (lang != null) turnLoop(rec, lang) else autoLoop(rec)
            } catch (e: Exception) {
                main.post { onError("録音できませんでした: ${e.message}") }
            } finally {
                runCatching { rec.stop() }
                releaseEffects()
                rec.release()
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
            if (n <= 0) continue
            w.write(buf, n)
            local?.feed(buf, n)
            val level = rms(buf, n)
            val now = System.currentTimeMillis()
            if (level > VOICE_RMS) {
                lastVoice = now
                pitch.add(buf, n)
            }
            main.post { onLevel((level / 4000.0).coerceIn(0.0, 1.0).toFloat()) }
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

    /** 全自動：声のかたまりごとに渡す */
    private fun autoLoop(r: AudioRecord) {
        val buf = ShortArray(SAMPLE_RATE / 10)
        // 声の出はじめを切らないよう、少し前（0.3 秒）の音も残しておく
        val pre = ArrayDeque<ShortArray>()
        var cur: WavWriter? = null
        var started = 0L
        var lastVoice = 0L
        var voicedMs = 0L
        var count = 0
        fun close(keep: Boolean) {
            val w = cur ?: return
            cur = null
            runCatching { w.close() }
            val hz = pitch.hz()
            pitch.reset()
            if (keep && voicedMs >= AUTO_MIN_VOICE_MS) {
                val secs = voicedMs / 1000.0
                main.post { onUtterance(w.file, secs, hz) }
            } else {
                w.file.delete()
            }
        }
        while (running) {
            val n = r.read(buf, 0, buf.size)
            if (n <= 0) continue
            if (paused()) {
                // 読み上げ中は聞かない（かたまりの途中なら、そこまでで区切る）
                close(true)
                pre.clear()
                main.post { onLevel(0f) }
                continue
            }
            val level = rms(buf, n)
            val now = System.currentTimeMillis()
            main.post { onLevel((level / 4000.0).coerceIn(0.0, 1.0).toFloat()) }
            val voice = level > VOICE_RMS
            val w = cur
            if (w == null) {
                pre.addLast(buf.copyOf(n))
                while (pre.size > 3) pre.removeFirst()
                if (voice) {
                    val nw = WavWriter(File(context.cacheDir, "auto-${count++ % 50}.wav"))
                    pre.forEach { nw.write(it, it.size) }
                    pre.clear()
                    cur = nw
                    started = now
                    lastVoice = now
                    voicedMs = 100
                    pitch.add(buf, n)
                }
            } else {
                w.write(buf, n)
                if (voice) {
                    lastVoice = now
                    voicedMs += 100
                    pitch.add(buf, n)
                }
                if (now - lastVoice > AUTO_GAP_MS || now - started > AUTO_MAX_MS) close(true)
            }
        }
        close(false)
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
