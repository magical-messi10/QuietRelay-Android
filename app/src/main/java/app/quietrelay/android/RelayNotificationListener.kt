package app.quietrelay.android

import android.app.Notification
import android.app.Person
import android.media.AudioManager
import android.os.Process
import android.os.UserHandle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import app.quietrelay.android.core.IncomingCallDetector
import app.quietrelay.android.core.MessageInput
import app.quietrelay.android.core.NoticeHeader
import app.quietrelay.android.core.ProfileKind
import app.quietrelay.android.core.ProfilePolicy

class RelayNotificationListener : NotificationListenerService() {
    private val relay get() = (application as QuietRelayApp).relay

    override fun onListenerConnected() {
        super.onListenerConnected()
        relay.listenerChanged(true)
    }

    override fun onListenerDisconnected() {
        relay.listenerChanged(false)
        super.onListenerDisconnected()
        relay.reconnectListener()
    }

    override fun onDestroy() {
        relay.listenerChanged(false)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        val profile = classifyUser(sbn.user)
        val ringing = profile != ProfileKind.EXCLUDED && isIncomingCallRinging(sbn.packageName, n)
        val header = NoticeHeader(
            sbn.key, sbn.packageName,
            summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            ongoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
            category = n.category,
            currentProfile = profile != ProfileKind.EXCLUDED,
            eventTime = n.`when`,
            isClone = profile == ProfileKind.CLONE,
            incomingCall = ringing,
            profileSerial = if (profile == ProfileKind.CLONE) runCatching {
                getSystemService(android.os.UserManager::class.java).getSerialNumberForUser(sbn.user)
            }.getOrNull()?.takeIf { it >= 0 } ?: return else null
        )
        val capture = relay.capture(header, sbn.postTime) ?: return
        // Do not inspect extras until permission, scope and package gates have been satisfied.
        val input = runCatching { latestMessage(n, ringing) }.getOrDefault(MessageInput("", "", null))
        relay.offer(
            capture, input,
            excludeFromHistory = ringing || n.visibility == Notification.VISIBILITY_SECRET
        )
    }

    private fun classifyUser(user: UserHandle?): ProfileKind {
        if (user == null) return ProfileKind.EXCLUDED
        val myId = userIdOf(Process.myUserHandle())
        val targetId = userIdOf(user)
        return ProfilePolicy.classify(targetId, myId)
    }

    private fun userIdOf(user: UserHandle): Int = runCatching {
        user.javaClass.getMethod("getIdentifier").invoke(user) as Int
    }.getOrElse { user.hashCode() }

    private fun isIncomingCallRinging(pkg: String, n: Notification): Boolean {
        val extras = n.extras
        val callType = if (extras != null && extras.containsKey(IncomingCallDetector.EXTRA_CALL_TYPE)) {
            runCatching { extras.getInt(IncomingCallDetector.EXTRA_CALL_TYPE) }.getOrNull()
        } else null
        val tm = getSystemService(TelecomManager::class.java)
        val defaultDialer = runCatching { tm?.defaultDialerPackage }.getOrNull()
        val systemDialer = runCatching { tm?.systemDialerPackage }.getOrNull()
        val isCallPkg = IncomingCallDetector.isSystemCallPackage(pkg, defaultDialer, systemDialer)
        val hasAnswer = extras?.containsKey(Notification.EXTRA_ANSWER_INTENT) == true
        val audioRinging = runCatching {
            getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_RINGTONE
        }.getOrDefault(false)
        return IncomingCallDetector.isRinging(
            category = n.category,
            callType = callType,
            hasFullScreenIntent = n.fullScreenIntent != null,
            hasAnswerIntent = hasAnswer,
            audioRinging = audioRinging || (isCallPkg && n.category == Notification.CATEGORY_CALL && relay.awaitingCaller()),
            isCallPackage = isCallPkg
        )
    }

    @Suppress("DEPRECATION")
    internal fun latestMessage(notification: Notification, incomingCall: Boolean = false): MessageInput {
        val e = notification.extras ?: return MessageInput("", "", null)
        val rawTitle = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(180).orEmpty()
        val callPerson = if (incomingCall) {
            runCatching { e.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.name?.toString()?.take(180) }.getOrNull()
        } else null
        val title = if (incomingCall && rawTitle.isBlank()) callPerson.orEmpty() else rawTitle
        val fallbackText = (e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotBlank() }
            ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.take(550).orEmpty()
        val messaging = e.getString(Notification.EXTRA_TEMPLATE)?.endsWith("MessagingStyle") == true ||
            e.containsKey(Notification.EXTRA_MESSAGES)
        if (messaging) {
            val msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES)?.let {
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(it)
            }.orEmpty()
            // Android lists messages in posting order. Stable tie-breaking uses the last valid list position.
            val latest = msgs.withIndex().filter { !it.value.text.isNullOrBlank() || it.value.dataUri != null }
                .maxWithOrNull(compareBy<IndexedValue<Notification.MessagingStyle.Message>> { it.value.timestamp }.thenBy { it.index })?.value
            val msgText = latest?.text?.toString()?.takeIf { it.isNotBlank() }?.take(550) ?: fallbackText
            return MessageInput(title, msgText, latest?.timestamp, latest?.senderPerson?.name?.toString()?.take(180))
        }
        return MessageInput(title, fallbackText, null, callPerson?.takeIf { it.isNotBlank() })
    }
}
