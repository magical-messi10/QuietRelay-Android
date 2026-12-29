package app.quietrelay.android.core

import org.junit.Assert.*
import org.junit.Test

class SmsPrivacyTest {
    private val provider = "example.sms"
    private fun rules(ordinary: Boolean = false, local: Boolean = false, remote: Boolean = false) =
        SmsGuard.configuration(provider, "Fixture", ordinary, local, remote)!!
    private fun sample(body: String, sender: String? = "Fixture", title: String = "Fixture") =
        MessageInput(title, body, null, sender)
    @Test fun defaultsDropOrdinaryAndCodes() {
        assertNull(SmsGuard.decide(SmsPreferences(), sample("会议改到下午"), true).body)
        val code = SmsGuard.decide(SmsPreferences(), sample("验证码：123456"), true)
        assertNull(code.body)
        assertNull(code.transientCode)
    }
    @Test fun legacyOrdinaryScopeStillRequiresExactSender() {
        assertEquals("会议改到下午", SmsGuard.decide(rules(ordinary = true), sample("会议改到下午"), true).body?.body)
        assertNull(SmsGuard.decide(rules(ordinary = true), sample("会议改到下午", "Fixture Two"), true).body)
        assertNull(SmsGuard.decide(rules(ordinary = true), sample("会议改到下午"), false).body)
        assertNotNull(SmsGuard.decide(rules(ordinary = true), sample("会议改到下午，参考编号 202612"), true).body)
    }
    @Test fun localCodeDoesNotNeedTransportAndNeverMakesAnEnvelope() {
        val result = SmsGuard.decide(rules(local = true), sample("验证码：１２３４５６"), false)
        assertEquals("123456", result.transientCode)
        assertNull(result.body)
    }
    @Test fun ordinaryAndCodeSwitchesForwardVerificationCodesWithoutRiskFiltering() {
        val codeSms = sample("验证码：123456（合成通知）")
        assertEquals(codeSms.text, SmsGuard.decide(rules(ordinary = true), codeSms, true).body?.body)
        val out = SmsGuard.decide(rules(remote = true), codeSms, true)
        assertEquals(codeSms.text, out.body?.body)
        assertNull(out.transientCode)
    }
    @Test fun forwardsBankSignInAndMultipleNumberCodesWithoutRestriction() {
        val guarded = rules(ordinary = false, local = true, remote = true)
        for (text in listOf("登录验证码：123456", "银行验证码：123456", "验证码：123456；备用码：111111",
            "1-2-3-4-5-6", "Verification code: 123456 login", "验证码：123456；流水号 12345")) {
            assertEquals(text, SmsGuard.decide(guarded, sample(text), true).body?.body)
        }
        assertEquals("验证码：123456", SmsGuard.decide(guarded, sample("验证码：123456", "Fixture", "Bank"), true).body?.body)
    }
    @Test fun scopeDoesNotFollowDefaultSmsProviderAndMalformedConfigurationFailsClosed() {
        assertFalse(rules(remote = true).applies(provider, "example.other"))
        assertTrue(rules(remote = true).applies(provider, provider))
        assertTrue(SmsGuard.configuration(provider, "", false, false, true)!!.hasRemote)
        assertNull(SmsGuard.configuration(provider, "*", false, false, true))
        assertNotNull(SmsGuard.configuration(provider, "", false, true, false))
    }

    @Test fun companionIsNotAChangedDefaultOrAnotherRemoteSource() {
        val prefs = SmsPreferences(provider = "com.android.mms", ordinaryText = true)
        assertTrue(prefs.isCompanionOnly(SourcePolicy.MMS_SERVICE, prefs.provider))
        assertFalse(prefs.applies(SourcePolicy.MMS_SERVICE, prefs.provider))
        assertFalse(prefs.isCompanionOnly(SourcePolicy.MMS_SERVICE, null))
        assertFalse(prefs.isCompanionOnly(SourcePolicy.MMS_SERVICE, "example.other"))
        assertFalse(prefs.isCompanionOnly("example.other", prefs.provider))
        val direct = prefs.copy(provider = SourcePolicy.MMS_SERVICE)
        assertFalse(direct.isCompanionOnly(SourcePolicy.MMS_SERVICE, direct.provider))
        assertTrue(direct.applies(SourcePolicy.MMS_SERVICE, direct.provider))
    }

    @Test fun ordinaryForEveryoneIsIndependentOfCodes() {
        val p = SmsGuard.configuration(provider, "", true, false, false)!!
        assertFalse(p.limited)
        for (text in listOf("快递取件码 123456", "2026年账单", "银行尾号1234支付20元", "订单号123456789123456")) {
            val result = SmsGuard.decide(p, sample(text, "未保存的发件人【测试】"), true)
            assertEquals(text, result.body?.body)
            assertNull(result.transientCode)
        }
        for (text in listOf("验证码 123456", "OTP: 123456", "123456", "银行登录验证码 123456")) {
            assertEquals(text, SmsGuard.decide(p, sample(text), true).body?.body)
        }
        val remote = p.copy(ordinaryText = false, encryptedCode = true)
        assertEquals("验证码 123456", SmsGuard.decide(remote, sample("验证码 123456", "new"), true).body?.body)
        assertEquals("动态码：654321", SmsGuard.decide(remote, sample("动态码：654321", "new"), true).body?.body)
        assertNull(SmsGuard.decide(remote, sample("会议通知"), true).body)
    }

    @Test fun multiSmsCandidatesMatchEvenWhenNotificationPackageDiffersFromDefault() {
        val p = SmsGuard.configuration(provider, "", true, false, false)!!
        val candidates = setOf("com.android.mms", "com.android.mms.service")
        assertTrue(p.applies("com.android.mms.service", provider, candidates))
        assertFalse(p.applies("com.android.mms.service", "example.other", candidates))
        assertTrue(p.applies("com.android.mms", null, candidates))

        val iqoo = SmsGuard.configuration("com.android.mms", "", true, false, false)!!
        assertTrue(iqoo.applies("com.android.mms.service", "com.android.mms", SourcePolicy.knownSms))
    }
}
