package dev.carplaysender.transport

/**
 * Hands over one of the encoder's frames. Always gives its buffer back with [release], because an encoder
 * that runs out of buffers stops without a word, and reports any failure, unless the encoder [isClosed]:
 * then it was pulled away on purpose.
 *
 * After an idea from djulemidas' fork, https://github.com/djulemidas/open-carplay-sender (MIT).
 */
internal fun handOver(isClosed: () -> Boolean, onError: (Exception) -> Unit, release: () -> Unit, frame: () -> Unit) {
    try {
        frame()
    } catch (e: Exception) {
        if (!isClosed()) onError(e)
    } finally {
        runCatching(release) // fails only when the encoder is gone
    }
}
