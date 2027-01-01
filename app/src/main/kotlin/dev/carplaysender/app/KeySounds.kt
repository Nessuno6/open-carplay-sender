package dev.carplaysender.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.annotation.RawRes
import dev.carplaysender.dashboard.style.AppStyle
import dev.carplaysender.display.LetterWheel
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * Clicks for the letters on the car screen. One UI has the phone's own key sounds, which are Samsung's on a
 * Galaxy, and Material has Android's. They play in a way that goes to the car's speakers, unlike other key sounds.
 */
internal class KeySounds(context: Context) : AutoCloseable {
    private enum class Key(val effect: String, @param:RawRes val android: Int) {
        LETTER("FX_KEYPRESS_STANDARD", R.raw.key_letter), SPACE("FX_KEYPRESS_SPACEBAR", R.raw.key_space),
        DELETE("FX_KEYPRESS_DELETE", R.raw.key_delete), DONE("FX_KEYPRESS_RETURN", R.raw.key_done)
    }

    private class Sounds(context: Context, usage: Int) {
        val pool: SoundPool = SoundPool.Builder().setMaxStreams(3)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        val android = Key.entries.associateWith { pool.load(context, it.android, 1) }
        val phone = Key.entries.associateWith { key -> ownFiles[key.effect]?.let { pool.load(it.path, 1) } ?: android.getValue(key) }
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    /** As a part of the music, which then does not get quieter for a click. */
    private val withMusic = Sounds(context, AudioAttributes.USAGE_GAME)
    /** Without music, as navigation speaks: that leaves the car's radio alone. */
    private val alone = Sounds(context, AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)

    fun play(key: String, style: AppStyle) {
        val which = when (key) {
            LetterWheel.SPACE -> Key.SPACE
            LetterWheel.DELETE -> Key.DELETE
            LetterWheel.DONE -> Key.DONE
            else -> Key.LETTER
        }
        val sounds = if (audio.isMusicActive) withMusic else alone
        sounds.pool.play((if (style == AppStyle.ONE_UI) sounds.phone else sounds.android).getValue(which), 1f, 1f, 1, 0, 1f)
    }

    override fun close() {
        withMusic.pool.release()
        alone.pool.release()
    }

    companion object {
        private val FOLDERS = listOf("/product/media/audio/ui", "/system/media/audio/ui", "/system_ext/media/audio/ui")

        /** Where the phone keeps the sound of each effect. Empty if it does not say. */
        private val ownFiles: Map<String, File> by lazy {
            fileNames().mapNotNull { (effect, name) -> FOLDERS.map { File(it, name) }.firstOrNull { it.canRead() }?.let { effect to it } }.toMap()
        }

        /** Android's own list of effects and their files. */
        @SuppressLint("DiscouragedApi") // it has no public name
        fun fileNames(): Map<String, String> = runCatching {
            val system = Resources.getSystem()
            val names = mutableMapOf<String, String>()
            system.getXml(system.getIdentifier("audio_assets", "xml", "android")).use { xml ->
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType != XmlPullParser.START_TAG || xml.name != "asset") continue
                    names[xml.getAttributeValue(null, "id") ?: continue] = xml.getAttributeValue(null, "file") ?: continue
                }
            }
            names
        }.getOrDefault(emptyMap())
    }
}
