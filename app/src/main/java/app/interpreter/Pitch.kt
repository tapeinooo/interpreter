package app.interpreter

/**
 * 声の高さ（基本周波数）を測る。声のある 0.1 秒ごとに自己相関で高さを求め、まん中の値（中央値）を返す。
 * 男女の見分けの目安に使う（だいたい男性 85〜155Hz、女性 165〜255Hz）。
 */
class PitchMeter {
    private val values = mutableListOf<Float>()

    /** 声のあるところの音を渡す（16kHz） */
    fun add(buf: ShortArray, n: Int) {
        if (n < 800) return
        // 70〜350Hz の範囲で、いちばんよく重なるずれ（ラグ）を探す
        val minLag = SAMPLE_RATE / 350
        val maxLag = SAMPLE_RATE / 70
        var energy = 0.0
        for (i in 0 until n) energy += buf[i].toDouble() * buf[i]
        if (energy <= 0) return
        var bestLag = 0
        var best = 0.0
        val len = n - maxLag
        if (len <= 0) return
        for (lag in minLag..maxLag) {
            var sum = 0.0
            var e1 = 0.0
            var e2 = 0.0
            var i = 0
            while (i < len) {
                val a = buf[i].toDouble()
                val b = buf[i + lag].toDouble()
                sum += a * b
                e1 += a * a
                e2 += b * b
                i += 2 // 半分だけ見て軽くする
            }
            val r = if (e1 > 0 && e2 > 0) sum / Math.sqrt(e1 * e2) else 0.0
            if (r > best) {
                best = r
                bestLag = lag
            }
        }
        // はっきりした周期があるときだけ数える
        if (best > 0.6 && bestLag > 0) synchronized(values) { values += SAMPLE_RATE.toFloat() / bestLag }
    }

    /** 声の高さ（Hz）。分からなければ 0 */
    fun hz(): Float = synchronized(values) {
        if (values.size < 3) 0f else values.sorted()[values.size / 2]
    }

    fun reset() = synchronized(values) { values.clear() }

    companion object {
        /** これより低ければ男性の声とみなす */
        const val MALE_BELOW = 165f
    }
}
