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
 * マイクで1回分の発言を聞く。
 *  - 録った音を WAV に書く（あとで Whisper の聞き直しに使う）
 *  - Android 13 以上なら、同じ音を端末内の聞き取りに渡して、その場の文字を出す
 *  - autoStop なら、話し終わって少し黙ったら自動で止める
 * コールバックはメインスレッドで呼ばれる。
 */
class Listener(
    private val context: Context,
    private val lang: Lang,
    private val autoStop: Boolean,
    /** その場の文字（確定した分＋途中の分） */
    private val onText: (String) -> Unit,
    /** 声の大きさ（0〜1） */
    private val onLevel: (Float) -> Unit,
    /** 話し終わった（自動で止めてほしい） */
    private val onSilence: () -> Unit,
    private val onError: (String) -> Unit,
) {
    data class Result(val text: String, val wav: File?, val seconds: Double)

    private companion object {
        /** これより大きい音を声とみなす */
        const val VOICE_RMS = 600.0
        /** 話したあと、これだけ黙ったら終わり */
        const val END_SILENCE_MS = 1_500L
        /** 何も話さないまま、これだけたったら終わり */
        const val NO_VOICE_MS = 10_000L
        /** 1回の長さの上限 */
        const val MAX_MS = 90_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private var thread: Thread? = null
    @Volatile private var running = false
    private var wav: WavWriter? = null
    private var local: LocalRecognizer? = null
    private val finals = mutableListOf<String>()
    private var partial = ""

    val text: String get() = (finals + partial).filter { it.isNotBlank() }.joinToString(if (lang.code in listOf("ja", "zh")) "" else " ")

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        var rec: AudioRecord? = null
        for (src in listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val r = try {
                AudioRecord(src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE * 2))
            } catch (e: Exception) {
                null
            }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                rec = r
                break
            }
            r?.release()
        }
        if (rec == null) {
            onError("マイクを開けませんでした")
            return false
        }
        val file = File(context.cacheDir, "utterance.wav")
        val w = WavWriter(file)
        wav = w
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            local = LocalRecognizer(
                context, lang.tag,
                onFinal = { t -> finals += t; partial = ""; onText(text) },
                onPartial = { t -> partial = t; onText(text) },
                onError = { msg -> onError(msg) },
            ).also { it.start() }
        }
        running = true
        val r = rec
        thread = Thread({
            val buf = ShortArray(SAMPLE_RATE / 10)
            val t0 = System.currentTimeMillis()
            var lastVoice = 0L
            var told = false
            try {
                r.startRecording()
                while (running) {
                    val n = r.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    w.write(buf, n)
                    local?.feed(buf, n)
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                    val rms = sqrt(sum / n)
                    val now = System.currentTimeMillis()
                    if (rms > VOICE_RMS) lastVoice = now
                    main.post { onLevel((rms / 4000.0).coerceIn(0.0, 1.0).toFloat()) }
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
            } catch (e: Exception) {
                main.post { onError("録音できませんでした: ${e.message}") }
            } finally {
                runCatching { r.stop() }
                r.release()
            }
        }, "listener").apply { start() }
        return true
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
                    done(Result(text, w?.file, w?.seconds ?: 0.0))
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
