package app.quietrelay.android

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpandedMessageTest {
    @Test fun expandedChatUsesLongBody() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notification = Notification.Builder(context, "fixture")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setCategory(Notification.CATEGORY_MESSAGE).setContentText("short")
            .setStyle(Notification.BigTextStyle().bigText("long body fixture")).build()
        assertEquals("long body fixture", RelayNotificationListener().latestMessage(notification).text)
    }
}
