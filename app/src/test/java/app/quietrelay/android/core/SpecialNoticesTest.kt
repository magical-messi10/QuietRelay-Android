package app.quietrelay.android.core

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpecialNoticesTest {
    @Test fun profile_policy_allows_clone_and_blocks_xspace_and_work_profiles() {
        assertEquals(ProfileKind.PRIMARY, ProfilePolicy.classify(0, 0))
        assertEquals(ProfileKind.PRIMARY, ProfilePolicy.classify(-1, 0))
        assertEquals(ProfileKind.CLONE, ProfilePolicy.classify(999, 0))
        assertEquals(ProfileKind.CLONE, ProfilePolicy.classify(95, 0))
        assertEquals(ProfileKind.CLONE, ProfilePolicy.classify(128, 0))
        assertEquals(ProfileKind.EXCLUDED, ProfilePolicy.classify(666, 0))
        assertEquals(ProfileKind.EXCLUDED, ProfilePolicy.classify(10, 0))
        assertEquals(ProfileKind.EXCLUDED, ProfilePolicy.classify(500, 0))
        assertEquals(ProfileKind.EXCLUDED, ProfilePolicy.classify(999, 0, isExcludedType = true))
        assertEquals(ProfileKind.CLONE, ProfilePolicy.classify(777, 0, isCloneType = true))
    }

    @Test fun incoming_call_detector_distinguishes_ringing_from_ongoing_and_missed() {
        assertTrue(IncomingCallDetector.isRinging("call", 1, false, false, false, true))
        assertTrue(IncomingCallDetector.isRinging("call", 3, false, false, false, true))
        assertFalse(IncomingCallDetector.isRinging("call", 2, true, true, true, true))
        assertTrue(IncomingCallDetector.isRinging("call", null, true, false, false, false))
        assertTrue(IncomingCallDetector.isRinging("call", null, false, true, false, false))
        assertTrue(IncomingCallDetector.isRinging(null, null, false, false, true, true))
        assertFalse(IncomingCallDetector.isRinging("missed_call", null, true, false, true, true))
        assertFalse(IncomingCallDetector.isRinging(null, null, false, false, false, true))
        assertFalse(IncomingCallDetector.isRinging("call", null, false, false, false, true))

        assertTrue(IncomingCallDetector.isSystemCallPackage("com.android.incallui", "com.android.contacts", "com.android.contacts"))
        assertTrue(IncomingCallDetector.isSystemCallPackage("com.android.contacts", "com.android.contacts", "com.android.contacts"))
        assertFalse(IncomingCallDetector.isSystemCallPackage("com.tencent.mm", "com.android.contacts", "com.android.contacts"))
    }

    @Test fun incoming_call_message_and_safe_header_behave_properly() {
        val full = IncomingCallDetector.message(Mode.FULL, "", "", "测试联系人")
        assertEquals("测试联系人", full.title)
        assertEquals("正在来电", full.body)
        assertEquals("来电提醒", full.subtitle)
        assertEquals("timeSensitive", full.level)

        val unknown = IncomingCallDetector.message(Mode.FULL, "", "测试地区 测试运营商", null)
        assertEquals("未知来电", unknown.title)
        assertEquals("测试地区 测试运营商", unknown.body)

        val reminder = IncomingCallDetector.message(Mode.REMINDER, "测试联系人", "TEST-CALLER-001", "测试联系人")
        assertEquals("Quiet Relay", reminder.title)
        assertEquals("有一通来电", reminder.body)
        assertEquals("timeSensitive", reminder.level)

        val callHeader = NoticeHeader("k", "com.android.incallui", false, true, "call", incomingCall = true)
        assertTrue(RelayRules.safeHeader(callHeader, skipOngoing = true, allowIncomingCall = true))
        assertFalse(RelayRules.safeHeader(callHeader, skipOngoing = true, allowIncomingCall = false))
        assertFalse(RelayRules.safeHeader(callHeader.copy(currentProfile = false), true, true))
        assertFalse(RelayRules.safeHeader(callHeader.copy(summary = true), true, true))
    }

    @Test fun bark_codec_encrypts_optional_level_and_subtitle() {
        val key = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".take(32)
        val nonce = "A12345670001"
        val wire = BarkCodec.encode(
            "fake_route_key_1234", key, nonce,
            DisplayMessage("测试联系人", "正在来电", subtitle = "来电提醒", level = "timeSensitive")
        )
        assertFalse(wire.contains("timeSensitive"))
        assertFalse(wire.contains("来电提醒"))
        val out = JSONObject(wire)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(Charsets.US_ASCII), "AES"), GCMParameterSpec(128, nonce.toByteArray()))
        val decoded = JSONObject(String(cipher.doFinal(Base64.getDecoder().decode(out.getString("ciphertext"))), Charsets.UTF_8))
        assertEquals("timeSensitive", decoded.getString("level"))
        assertEquals("来电提醒", decoded.getString("subtitle"))

        val badWire = BarkCodec.encode(
            "fake_route_key_1234", key, nonce,
            DisplayMessage("测试联系人", "你好", level = "invalid")
        )
        val badOut = JSONObject(badWire)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(Charsets.US_ASCII), "AES"), GCMParameterSpec(128, nonce.toByteArray()))
        val badDecoded = JSONObject(String(cipher.doFinal(Base64.getDecoder().decode(badOut.getString("ciphertext"))), Charsets.UTF_8))
        assertFalse(badDecoded.has("level"))
    }

    @Test fun source_key_custom_name_and_icon_override_work_for_clones() {
        val cloneKey = SourceKey.key("com.tencent.mm", true)
        assertEquals("com.tencent.mm@clone", cloneKey)
        assertTrue(SourceKey.isClone(cloneKey))
        assertEquals("com.tencent.mm", SourceKey.basePackage(cloneKey))
        assertTrue(SourceKey.validKey(cloneKey))
        assertFalse(SourceKey.validKey("bad pkg@clone"))
        assertTrue(AppIconPolicy.canConfigure(cloneKey))
        assertTrue(AppIconPolicy.canConfigure("com.android.mms@clone"))
        assertTrue(RelayRules.blocked("com.android.mms@clone"))
        assertEquals(Mode.REMINDER, RelayRules.defaultModeFor("com.unionpay@clone"))

        val normal = DisplayMessage("测试联系人", "晚上吃什么")
        val renamed = AppAliases.applyCustomName(normal, "工作号", protectedSource = false)
        assertEquals("测试联系人", renamed.title)
        assertEquals("晚上吃什么", renamed.body)
        assertEquals("工作号", renamed.subtitle)

        val disguised = AppAliases.applyCustomName(RelayRules.generic, "备忘录", protectedSource = false)
        assertEquals("备忘录", disguised.title)
        assertEquals(RelayRules.generic.body, disguised.body)
        assertEquals(RelayRules.generic, AppAliases.applyCustomName(RelayRules.generic, "备忘录", protectedSource = true))

        val overrideIconPkg = "tv.danmaku.bili"
        val attached = AppIconPolicy.attach(
            normal, "com.tencent.mm@clone", false, true, AppIconChoice.APP_ICON, overrideIconPkg
        )
        assertEquals(AppLogos.urlFor(overrideIconPkg, true), attached.appLogo)
    }
}
