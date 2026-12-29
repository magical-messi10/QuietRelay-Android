package app.quietrelay.android

import app.quietrelay.android.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DeliveryOptionsTest {
    @Test fun newerIdentityAndQueueRecovery() = runBlocking {
        val calls = SystemRings()
        val first = calls.claim(50, true)!!
        first.offer(MessageInput("5550101", "", null))
        val resolved = async { first.resolve(1200) }
        delay(30)
        assertFalse(first.offer(MessageInput("测试联系人", "", null)))
        assertEquals("测试联系人", resolved.await()?.title)
        calls.abandon(first)
        val next = calls.claim(200, true)!!
        calls.abandon(first)
        assertTrue(calls.current(next))
    }

    @Test fun outcomeIsOrderIndependent() {
        val results = listOf(SubmitKind.REJECTED, null, SubmitKind.UNCERTAIN)
        assertEquals(SubmitKind.UNCERTAIN, combineDeliveryResults(results))
        assertEquals(SubmitKind.UNCERTAIN, combineDeliveryResults(results.reversed()))
        assertEquals(SubmitKind.ACCEPTED, combineDeliveryResults(results + SubmitKind.ACCEPTED))
    }

    @Test fun phoneStateAndDialerProduceOneNamedAlert() = runBlocking {
        val calls = SystemRings()
        val ring = calls.claim(300L, true)!!
        assertTrue(ring.offer(MessageInput("", "", null)))
        val result = async { ring.resolve(1200) }
        yield()
        assertFalse(ring.offer(MessageInput("电话", "来电", null)))
        assertFalse(calls.pending(1050L)!!.offer(MessageInput("电话", "正在来电", null, "测试人")))
        assertEquals("测试人", result.await()?.title)
        calls.end(1200)
        assertFalse(calls.current(ring))
        assertNull(calls.pending(1210))
    }

    @Test fun numberOrTimeoutOrHangup() = runBlocking {
        val ring = SystemRings.Ring(0L, true)
        assertTrue(ring.offer(MessageInput("5550101", "", null)))
        assertEquals("5550101", ring.resolve(100)?.title)
        val second = SystemRings.Ring(1L, false)
        second.offer(MessageInput("来电", "5550102", null))
        assertEquals("5550102", second.resolve(100)?.title)
        assertNull(SystemRings.Ring(2L, true).resolve(5))
        val ended = SystemRings.Ring(3L, true)
        ended.finish()
        assertNull(ended.resolve(100))
    }

    @Test fun fanoutIsOptInAndNeverDuplicatesOrExpandsExplicitTargets() {
        val a = Destination("a", RelayTarget.WATCH, "A")
        val b = Destination("b", RelayTarget.PHONE, "B")
        val c = Destination("c", RelayTarget.PHONE, "C", available = false)
        val single = RelayConfig(book = DeviceBook(listOf(a,b,c), "a"))
        assertEquals(listOf("a"), single.deliveryIds("test.app", false))
        val many = single.copy(extraReceivers = setOf("a","b","c","missing"))
        assertEquals(listOf("a","b"), many.deliveryIds("test.app", false))
        assertEquals(listOf("a","b"), many.deliveryIds("test.sms", true))
        assertEquals(listOf("b"), many.copy(appTargets = mapOf("test.app" to "b")).deliveryIds("test.app", false))
        assertEquals(listOf("a"), many.copy(smsTargetId = "a").deliveryIds("test.sms", true))
    }
}
