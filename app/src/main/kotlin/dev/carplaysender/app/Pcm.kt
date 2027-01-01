package dev.carplaysender.app

/** Arithmetic on 16-bit little-endian mono sound. */
internal object Pcm {
    /** Keeps one sample of [factor], averaged, which is enough for speech. */
    fun slowDown(pcm: ByteArray, factor: Int): ByteArray {
        if (factor <= 1) return pcm
        val out = ByteArray(pcm.size / 2 / factor * 2)
        for (i in 0 until out.size / 2) {
            var sum = 0
            for (k in 0 until factor) sum += sample(pcm, i * factor + k)
            put(out, i, sum / factor)
        }
        return out
    }

    /** Both at once, as loud as they fit. The result is as long as [a]. */
    fun mix(a: ByteArray, b: ByteArray): ByteArray {
        val out = a.copyOf()
        for (i in 0 until minOf(a.size, b.size) / 2) put(out, i, (sample(a, i) + sample(b, i)).coerceIn(-32768, 32767))
        return out
    }

    private fun sample(pcm: ByteArray, i: Int) = (pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)

    private fun put(pcm: ByteArray, i: Int, value: Int) {
        pcm[i * 2] = value.toByte()
        pcm[i * 2 + 1] = (value shr 8).toByte()
    }
}
