package app.quietrelay.android

import org.junit.Assert.*
import org.junit.Test

class LocalAppearanceTest {
    @Test fun followIndependentResetAndClone() {
        val pkg = "com.example.chat"
        val clone = "$pkg@clone"
        val config = RelayConfig(appAliases = mapOf(pkg to "工作号", clone to "副号"),
            appIconOverrides = mapOf(pkg to "test.logo"))
        assertEquals("工作号", config.localName(pkg))
        assertEquals("test.logo", config.localIcon(pkg))
        val separate = config.copy(localAppearance = mapOf(pkg to LocalAppearance("本机", "other.icon")))
        assertEquals("本机", separate.localName(pkg))
        assertEquals("other.icon", separate.localIcon(pkg))
        assertEquals("副号", separate.localName(clone))
        assertEquals(pkg, separate.localIcon(clone))
        assertEquals(config.appAliases, separate.appAliases)
        assertEquals(config.appIconOverrides, separate.appIconOverrides)
        val original = config.copy(localAppearance = mapOf(pkg to LocalAppearance()))
        assertNull(original.localName(pkg))
        assertEquals(pkg, original.localIcon(pkg))
    }
}
