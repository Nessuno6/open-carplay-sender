package dev.carplaysender.app

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import dev.carplaysender.launcher.CarPreferences
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

/** A message another app announced. Kept in memory only, and never logged. */
class IncomingMessage(
    val key: String,
    val packageName: String,
    val sender: String,
    val group: String?,
    /** New messages of this conversation, oldest first. */
    val texts: List<String>,
    val timeMs: Long,
    private val reply: Reply?
) {
    class Reply(val intent: PendingIntent, val inputs: Array<RemoteInput>, val input: RemoteInput)

    val canReply: Boolean get() = reply != null

    /** Answers through the app the message came from. */
    fun send(context: Context, text: String): Boolean {
        val reply = reply ?: return false
        val intent = Intent()
        RemoteInput.addResultsToIntent(reply.inputs, intent, Bundle().apply { putCharSequence(reply.input.resultKey, text) })
        return try {
            reply.intent.send(context, 0, intent)
            true
        } catch (e: PendingIntent.CanceledException) { // the notification changed or went away meanwhile
            false
        }
    }
}

/** Carries messages from Android's notifications to the car screen. Without a car screen nobody listens. */
object CarMessages {
    /** Older ones were there before; they are repeated when the listener starts or an app updates a conversation. */
    private const val FRESH_MS = 60_000L
    private const val MOST_TEXTS = 5

    val incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Keys of notifications that went away, for instance because the message was read on the phone. */
    val removed = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun isAllowed(context: Context): Boolean =
        context.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(context, MessageListener::class.java))

    /**
     * The new messages in a notification, or null if it announces none.
     *
     * @param seenUntil time of the newest message of this conversation already handled
     */
    fun read(key: String, packageName: String, notification: Notification, seenUntil: Long, groups: Boolean, now: Long = System.currentTimeMillis()): IncomingMessage? {
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        // Apps for messages have to use this style; anything else is not a conversation.
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) ?: return null
        val isGroup = style.isGroupConversation
        if (isGroup && !groups) return null
        // The user's own messages, such as a reply that was just sent, have no person or the user's.
        // Two missing names are no match: some apps name neither.
        fun isOwn(person: Person?) = person == null || (person.key != null && person.key == style.user.key) ||
            (person.name != null && person.name == style.user.name)
        val fresh = style.messages.filter { !isOwn(it.person) && it.timestamp > seenUntil && now - it.timestamp < FRESH_MS && !it.text.isNullOrBlank() }
        val newest = fresh.lastOrNull() ?: return null
        if (isOwn(style.messages.last().person)) return null
        return IncomingMessage(
            key = key,
            packageName = packageName,
            sender = newest.person?.name?.toString() ?: style.conversationTitle?.toString() ?: return null,
            group = if (isGroup) style.conversationTitle?.toString() else null,
            texts = fresh.takeLast(MOST_TEXTS).map { it.text.toString() },
            timeMs = newest.timestamp,
            reply = replyOf(notification)
        )
    }

    /** Apps put the action they mean for cars and watches in different places. */
    private fun replyOf(notification: Notification): IncomingMessage.Reply? {
        val actions = notification.actions.orEmpty().toList() + Notification.WearableExtender(notification).actions
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            val input = inputs.firstOrNull { it.allowFreeFormInput } ?: continue
            return IncomingMessage.Reply(action.actionIntent ?: continue, inputs, input)
        }
        return null
    }
}

/**
 * Sees the phone's notifications once the user has allowed it in Android's settings. Only messages
 * are looked at, and only while the user wants them in the car.
 */
class MessageListener : NotificationListenerService() {
    private val seen = HashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val settings = CarPreferences.get(this).settings.value
        if (!settings.messages || sbn.packageName == packageName) return
        val message = try {
            CarMessages.read(sbn.key, sbn.packageName, sbn.notification, seen[sbn.key] ?: 0L, settings.groupMessages)
        } catch (e: RuntimeException) { // other apps' data; a strange notification must not end the listener
            null
        } ?: return
        if (seen.size >= 200) seen.clear() // old messages are ignored anyway
        seen[sbn.key] = message.timeMs
        CarMessages.incoming.tryEmit(message)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        CarMessages.removed.tryEmit(sbn.key)
    }
}
