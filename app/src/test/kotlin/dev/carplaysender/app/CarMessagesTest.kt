package dev.carplaysender.app

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarMessagesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val me = Person.Builder().setName("Me").build()
    private val anna = Person.Builder().setName("Anna").build()
    private val now = 1_000_000L

    private fun notification(
        vararg messages: Triple<String, Long, Person?>, group: String? = null, reply: PendingIntent? = null
    ): Notification {
        val style = NotificationCompat.MessagingStyle(me).setConversationTitle(group).setGroupConversation(group != null)
        messages.forEach { (text, time, person) -> style.addMessage(text, time, person) }
        val builder = NotificationCompat.Builder(context, "c").setSmallIcon(android.R.drawable.ic_dialog_email).setStyle(style)
        if (reply != null) {
            val input = androidx.core.app.RemoteInput.Builder("text").build()
            builder.addAction(NotificationCompat.Action.Builder(0, "Mark as read", reply).build())
            builder.addAction(NotificationCompat.Action.Builder(0, "Reply", reply).addRemoteInput(input).build())
        }
        return builder.build()
    }

    private fun read(notification: Notification, seenUntil: Long = 0, groups: Boolean = true) =
        CarMessages.read("key", "app", notification, seenUntil, groups, now)

    @Test
    fun readsOnlyTheNewMessages() {
        val n = notification(Triple("old", now - 120_000, anna), Triple("seen", now - 3_000, anna), Triple("one", now - 2_000, anna), Triple("two", now - 1_000, anna))
        val message = read(n, seenUntil = now - 3_000)!!
        assertEquals("Anna", message.sender)
        assertNull(message.group)
        assertEquals(listOf("one", "two"), message.texts)
        assertEquals(now - 1_000, message.timeMs)
        assertFalse(message.canReply)
        assertNull("nothing new", read(n, seenUntil = now - 1_000))
    }

    @Test
    fun namesTheGroupAndCanLeaveGroupsOut() {
        val n = notification(Triple("hi", now, anna), group = "Family")
        assertEquals("Family", read(n)!!.group)
        assertNull(read(n, groups = false))
    }

    @Test
    fun ignoresOwnMessagesSummariesAndOtherNotifications() {
        assertNull(read(notification(Triple("question", now - 1, anna), Triple("my answer", now, null))))
        assertNull(read(notification(Triple("question", now - 1, anna), Triple("my answer", now, me))))
        assertNull(read(notification(Triple("hi", now, anna)).apply { flags = flags or Notification.FLAG_GROUP_SUMMARY }))
        assertNull(read(NotificationCompat.Builder(context, "c").setSmallIcon(android.R.drawable.ic_dialog_email).setContentText("50% off").build()))
    }

    @Test
    fun readsMessagesOfAppsThatNameNeitherTheSenderNorTheUser() {
        val nobody = Person.Builder().build()
        val n = notification(Triple("hi", now, nobody), group = "Family")
        n.extras.putBundle(NotificationCompat.EXTRA_MESSAGING_STYLE_USER, nobody.toBundle())
        n.extras.remove(NotificationCompat.EXTRA_SELF_DISPLAY_NAME)
        n.extras.remove(Notification.EXTRA_MESSAGING_PERSON)
        assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)!!.user.name)
        val message = read(n)!!
        assertEquals("Family", message.sender)
        assertEquals(listOf("hi"), message.texts)
    }

    @Test
    fun repliesThroughTheAppsOwnAction() {
        val intent = PendingIntent.getBroadcast(context, 0, Intent("reply"), PendingIntent.FLAG_MUTABLE)
        val message = read(notification(Triple("hi", now, anna), reply = intent))!!
        assertTrue(message.canReply)
        assertTrue(message.send(context, "On my way"))
        val sent = shadowOf(context).broadcastIntents.last { it.action == "reply" }
        assertNotNull(RemoteInput.getResultsFromIntent(sent))
        assertEquals("On my way", RemoteInput.getResultsFromIntent(sent).getCharSequence("text").toString())
    }
}
