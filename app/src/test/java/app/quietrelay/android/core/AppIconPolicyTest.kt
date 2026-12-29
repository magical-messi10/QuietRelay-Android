package app.quietrelay.android.core

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppIconPolicyTest {
    private val wechat = "com.tencent.mm"
    private val message = DisplayMessage("测试标题", "合成测试正文", subtitle = "转发来源 · 测试应用")
    @Test fun inheritedSelectionKeepsTheGlobalDefaultAndSmsBehavior() {
        assertTrue(AppIconPolicy.read(null).isEmpty())
        assertNull(AppIconPolicy.attach(message, wechat, false, false, AppIconChoice.FOLLOW_GLOBAL).appLogo)
        assertNotNull(AppIconPolicy.attach(message, wechat, false, true, AppIconChoice.FOLLOW_GLOBAL).appLogo)
        val sms = AppIconPolicy.attach(message, "com.android.mms", true, true, AppIconChoice.FOLLOW_GLOBAL)
        assertEquals(AppLogos.urlFor("com.android.mms", true, true), sms.appLogo)
        assertNull(AppIconPolicy.attach(message, "com.android.mms", true, true, AppIconChoice.RECEIVER_DEFAULT).appLogo)
        val custom = AppIconPolicy.attach(message, "com.android.mms", true, false, AppIconChoice.APP_ICON, wechat)
        assertEquals(AppLogos.urlFor(wechat, true), custom.appLogo)
    }

    @Test fun appIconOverrideCanBeEnabledIndependentlyAndUnsupportedPackagesFallBack() {
        val shown = AppIconPolicy.attach(message, wechat, false, false, AppIconChoice.APP_ICON, null)
        assertEquals(AppLogos.urlFor(wechat, true), shown.appLogo)
        assertNull(AppIconPolicy.attach(message, "fixture.no.icon", false, false, AppIconChoice.APP_ICON).appLogo)
    }

    @Test fun receiverDefaultOmitsIconFromBarkButPreservesTextAndSubtitle() {
        val key = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
        val iv = "A12345670000"
        val noIcon = AppIconPolicy.attach(message, wechat, false, true, AppIconChoice.RECEIVER_DEFAULT)
        val preserved = AppIconPolicy.attach(message, wechat, false, true, AppIconChoice.FOLLOW_GLOBAL)

        fun payload(display: DisplayMessage): JSONObject {
            val wire = JSONObject(BarkCodec.encode("example_device_valid", key, iv, display))
            assertFalse(wire.has("icon"))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), GCMParameterSpec(128, iv.toByteArray()))
            return JSONObject(cipher.doFinal(Base64.getDecoder().decode(wire.getString("ciphertext"))).decodeToString())
        }

        val decoded = payload(noIcon)
        assertFalse(decoded.has("icon"))
        assertFalse(decoded.has("badge"))
        assertEquals(message.title, decoded.getString("title"))
        assertEquals(message.body, decoded.getString("body"))
        assertEquals(message.subtitle, decoded.getString("subtitle"))
        assertEquals(AppLogos.urlFor(wechat, true), payload(preserved).getString("icon"))
    }

    @Test fun persistedChoicesRemainPerPackageAndRejectProtectedOrMalformedEntries() {
        val expected = mapOf(wechat to AppIconChoice.RECEIVER_DEFAULT, "com.tencent.mobileqq" to AppIconChoice.APP_ICON)
        assertEquals(expected, AppIconPolicy.read(AppIconPolicy.write(expected)))
        assertEquals(setOf("android", "com.android.mms"), AppIconPolicy.read("""{"android":"APP_ICON","com.android.mms":"APP_ICON","bad pkg":"APP_ICON","fixture.app":"INVALID","fixture.other":"FOLLOW_GLOBAL"}""").keys)
    }

    @Test fun missingLegacyOverrideNeverExposesSource() {
        val previous = AppIconPolicy.readOverrides(
            """{"com.tencent.mm@clone":"fixture.missing","fixture.bad":"https://example.com/icon.png","bad pkg":"fixture.icon"}"""
        )
        assertEquals(mapOf("com.tencent.mm@clone" to "fixture.missing"), previous)
        val target = previous.getValue("com.tencent.mm@clone")
        val result = AppIconPolicy.attach(message, "com.tencent.mm@clone", false, true,
            AppIconChoice.APP_ICON, target)
        assertNull(result.appLogo)
        assertEquals(message, result)
        assertTrue(AppIconPolicy.readOverrides("not-json").isEmpty())
    }

    @Test fun publicIndexMatchesLocallyAndRejectsUnlistedOrModifiedUrls() {
        val url = requireNotNull(AppLogos.urlFor(wechat, true))
        assertEquals(url, AppIconPolicy.attach(message, "$wechat@clone", false, true,
            AppIconChoice.FOLLOW_GLOBAL).appLogo)
        assertFalse(url.contains(wechat))
        assertTrue(AppLogos.accepts(url))
        for (suffix in listOf("missing_fixture.png", "../we__chat.png", "we__chat.png?q=1",
            "we__chat.png#test", "we__chat.svg", "we__chat.png.png")) {
            assertFalse(AppLogos.accepts(url.substringBeforeLast('/') + "/" + suffix))
        }
        assertFalse(AppLogos.accepts(url.replace("https:", "http:")))
        assertFalse(AppLogos.accepts(url.replace(Regex("/[a-f0-9]{40}/"), "/master/")))
        assertTrue(requireNotNull(AppLogos.urlFor("com.android.messaging", true)).endsWith("/sms_alt_3.png"))
        assertTrue(requireNotNull(AppLogos.urlFor("tv.danmaku.bili", true)).endsWith("/bilibili.png"))
        assertTrue(requireNotNull(AppLogos.urlFor("com.android.dialer", true)).endsWith("/phone.png"))
        assertTrue(AppIconPolicy.hasLogo("com.eg.android.AlipayGphone"))
        assertFalse(AppIconPolicy.hasLogo("com.eg.android.alipaygphone"))
    }
}
