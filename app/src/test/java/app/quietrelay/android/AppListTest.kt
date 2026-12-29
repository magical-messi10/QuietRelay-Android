package app.quietrelay.android

import app.quietrelay.android.core.*
import org.junit.Assert.*
import org.junit.Test

class AppListTest {
    @Test fun aliasesDoNotExposeOriginalNameAndClonesRemainSearchable() {
        val primary = AppOption("原名", "example.chat")
        val clone = primary.copy(pkg = "example.chat@clone", isClone = true)
        val cfg = RelayConfig(appAliases = mapOf(primary.pkg to "工作", clone.pkg to "个人"))
        val apps = listOf(clone, primary)
        assertEquals("工作", primary.displayLabel(cfg))
        assertEquals("个人", clone.displayLabel(cfg))
        assertTrue(primary.matchesApp("原名", cfg))
        assertEquals(listOf(clone), apps.filter { it.matchesApp("双开", cfg) })
        assertEquals(listOf(clone), apps.filter { it.matchesApp("个人", cfg) })
    }

    @Test fun smsAndSystemIconsAreSearchableWithoutAHostedLogo() {
        val cfg = RelayConfig()
        val sms = AppOption("Messages", "vendor.messages", SourceLimit.SMS)
        for (q in listOf("短信", "信息", "sms", "vendor.messages")) assertTrue(sms.matchesApp(q, cfg))
        assertEquals("com.android.mms", sms.remoteIconPackage())
        val system = AppOption("电话", "vendor.phone", SourceLimit.SYSTEM)
        assertTrue(system.matchesApp("电话", cfg))
        assertNull(system.remoteIconPackage())
        assertTrue(AppIconPolicy.canConfigure("com.android.mms"))
        assertTrue(AppIconPolicy.canConfigure("com.android.dialer"))
    }
}
