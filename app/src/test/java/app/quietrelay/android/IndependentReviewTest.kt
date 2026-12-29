package app.quietrelay.android

import app.quietrelay.android.core.*
import org.junit.Test
import org.junit.Assert.*

class IndependentReviewTest {
    private val a = Destination("a", RelayTarget.PHONE, "A")
    private val b = Destination("b", RelayTarget.WATCH, "B")
    private val cfg = RelayConfig(book = DeviceBook(listOf(a, b), "a"),
        extraReceivers = setOf("b"), appTargets = mapOf("example.chat@clone" to "b"),
        smsTargetId = "a")

    @Test fun previewMatchesDestinationsAndExclusiveRoutes() {
        for (sms in listOf(true, false)) for (pkg in listOf("example.chat", "example.chat@clone")) {
            val preview = resolveRoutePreview(cfg, pkg, sms, emptySet())
            assertEquals(cfg.deliveryIds(pkg, sms), preview.targets.map { it.id })
            assertFalse(preview.alert)
        }
    }
    @Test fun invalidTargetNeverAppearsHealthy() {
        val inactive = cfg.copy(book = DeviceBook(listOf(a,b.copy(available = false)), "a"))
        assertTrue(resolveRoutePreview(inactive, "example.chat@clone", false, emptySet()).alert)
        assertTrue(resolveRoutePreview(cfg, "example.chat@clone", false, setOf("b")).alert)
        assertTrue(resolveRoutePreview(RelayConfig(), "example.other", false, emptySet()).alert)
        assertTrue(resolveRoutePreview(cfg, "example.sms", true, setOf("a")).alert)
    }
    @Test fun allInvalidAliasesExplainRejection() {
        for (name in listOf("验证码", "A".repeat(25), "新名字", "工作 2", "", "###", "。。。", " - ")) {
            assertEquals(AppAliases.normalize(name) == null, aliasValidationError(name) != null)
        }
    }
}
