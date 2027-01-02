package dev.carplaysender.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Speaks with the phone's own voice, as a navigation prompt: those already go to the car's speakers,
 * and music gets quieter meanwhile.
 */
class MessageReader(private val context: Context) : AutoCloseable {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val mutex = Mutex()
    private var engine: TextToSpeech? = null

    /** Returns once everything was said or [stop] was called; false if the phone cannot speak. */
    suspend fun speak(text: String): Boolean = mutex.withLock {
        val tts = engine() ?: return false
        val said = text.take(MOST_CHARACTERS)
        withContext(Dispatchers.Default) { languageOf(said) }?.let { language ->
            if (tts.isLanguageAvailable(language) >= TextToSpeech.LANG_AVAILABLE) tts.language = language
        }
        val done = CompletableDeferred<Boolean>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { done.complete(true) }
            @Deprecated("Replaced by the one with a code, but still abstract")
            override fun onError(id: String?) { done.complete(false) }
            override fun onStop(id: String?, interrupted: Boolean) { done.complete(true) }
        })
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
        audio.requestAudioFocus(focus)
        try {
            if (tts.speak(said, TextToSpeech.QUEUE_FLUSH, Bundle(), "message") != TextToSpeech.SUCCESS) return false
            withTimeoutOrNull(LONGEST_MS) { done.await() } ?: false
        } finally {
            tts.stop()
            audio.abandonAudioFocusRequest(focus)
        }
    }

    fun stop() {
        engine?.stop()
    }

    private suspend fun engine(): TextToSpeech? {
        engine?.let { return it }
        val ready = CompletableDeferred<Int>()
        val created = withContext(Dispatchers.Main) { TextToSpeech(context) { ready.complete(it) } }
        var usable = false
        try {
            usable = withTimeoutOrNull(START_MS) { ready.await() } == TextToSpeech.SUCCESS
        } finally {
            if (!usable) created.shutdown() // also if nobody waits for it any more
        }
        if (!usable) return null
        created.setAudioAttributes(attributes)
        engine = created
        return created
    }

    /** The message's language; an Italian message read by an English voice is no use. */
    private fun languageOf(text: String): Locale? = runCatching {
        val result = context.getSystemService(TextClassificationManager::class.java).textClassifier.detectLanguage(TextLanguage.Request.Builder(text).build())
        if (result.localeHypothesisCount == 0) return null
        val best = result.getLocale(0)
        if (result.getConfidenceScore(best) >= SURE_ENOUGH) Locale.forLanguageTag(best.toLanguageTag()) else Locale.getDefault()
    }.getOrNull()

    override fun close() {
        engine?.shutdown()
        engine = null
    }

    private companion object {
        const val MOST_CHARACTERS = 800
        const val LONGEST_MS = 90_000L
        const val START_MS = 5_000L
        const val SURE_ENOUGH = .5f
    }
}
