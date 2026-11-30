package app.interpreter

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlin.math.sqrt

/** マイクの取り方（機種によって、拾いやすいものが違う） */
enum class MicSource(val label: String, val help: String, val android: Int) {
    AUTO("おまかせ", "ふだんは「声向け」。読み上げ中も聞くときは「電話用」", -1),
    VOICE("声向け", "音声認識用。雑音を抑えることが多い", MediaRecorder.AudioSource.VOICE_RECOGNITION),
    MIC("標準", "ふつうの録音", MediaRecorder.AudioSource.MIC),
    CAMCORDER("遠くの音向け", "ビデオ撮影用。離れた人の声を拾いやすい機種が多い", MediaRecorder.AudioSource.CAMCORDER),
    CALL("電話用", "エコー消し付き。スピーカーの声を消すが、遠くの声は弱くなりがち", MediaRecorder.AudioSource.VOICE_COMMUNICATION),
    UNPROCESSED("加工なし", "機種の加工をせずそのまま（使えない機種もある）", MediaRecorder.AudioSource.UNPROCESSED);

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name == name } ?: AUTO

        fun available(context: Context): List<MicSource> {
            val am = context.getSystemService(AudioManager::class.java)
            val unprocessed = am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            return entries.filter { it != UNPROCESSED || unprocessed }
        }
    }
}

/** 開いたマイク（エコー消しなどの効果もいっしょに持つ） */
class OpenMic(val record: AudioRecord, private val effects: List<android.media.audiofx.AudioEffect>) {
    fun release() {
        runCatching { record.stop() }
        effects.forEach { runCatching { it.release() } }
        record.release()
    }
}

object Mic {
    /**
     * 設定の取り方でマイクを開く。開けなければ「声向け」「標準」で開き直す。だめなら null。
     * echo（読み上げ中も聞く）で「おまかせ」なら電話用にしてエコー消しを付ける。
     */
    @SuppressLint("MissingPermission")
    fun open(source: MicSource, echo: Boolean): OpenMic? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val first = when (source) {
            MicSource.AUTO -> if (echo) MicSource.CALL else MicSource.VOICE
            else -> source
        }
        for (s in listOf(first, MicSource.VOICE, MicSource.MIC).distinct()) {
            val r = try {
                AudioRecord(s.android, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE * 2))
            } catch (e: Exception) {
                null
            }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                val fx = mutableListOf<android.media.audiofx.AudioEffect>()
                if (s == MicSource.CALL) {
                    if (AcousticEchoCanceler.isAvailable()) {
                        runCatching { AcousticEchoCanceler.create(r.audioSessionId)?.apply { enabled = true } }.getOrNull()?.let { fx += it }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        runCatching { NoiseSuppressor.create(r.audioSessionId)?.apply { enabled = true } }.getOrNull()?.let { fx += it }
                    }
                }
                return OpenMic(r, fx)
            }
            r?.release()
        }
        return null
    }

    fun rms(buf: ShortArray, n: Int): Double {
        if (n <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
        return sqrt(sum / n)
    }

    /** 声の大きさを画面の棒の長さ（0〜1）にする。小さい声も見えるよう、対数でならす（10→0、8000→1） */
    fun meter(rms: Double): Float {
        if (rms <= 10.0) return 0f
        return ((kotlin.math.log10(rms) - 1.0) / (kotlin.math.log10(8000.0) - 1.0)).coerceIn(0.0, 1.0).toFloat()
    }
}
