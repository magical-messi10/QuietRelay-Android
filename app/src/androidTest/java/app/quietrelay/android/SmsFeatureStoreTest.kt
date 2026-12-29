package app.quietrelay.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.*
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmsFeatureStoreTest {
    private val senderOnly = "Synthetic Sender"
    private val packageOnly = "example.sms"
    private fun isolated(): Context {
        val namespace = "offline_sms_fixture_" + UUID.randomUUID()
        return object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(namespace, mode)
        }
    }

    @Test fun smsScopeIsSealedAndRestoredWithoutPersistingCodeOrEnablingDelivery() {
        val context = isolated()
        val store = RelayStore(context)
        assertFalse(store.read().sms.localCode)
        val settings = SmsGuard.configuration(packageOnly, senderOnly, false, true, false)!!
        assertTrue(store.setSms(settings))
        val stored = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE).getString("sms_scope_v1", null)
        assertNotNull(stored)
        val saved = stored!!
        assertFalse(saved.contains(senderOnly, ignoreCase = true))
        assertFalse(saved.contains(packageOnly))
        assertFalse(saved.contains("123456"))
        assertTrue(RelayStore(context).read().sms.localCode)
        assertFalse(RelayStore(context).read().enabled)
    }

    @Test fun syntheticCodeEnvelopeIsEncryptedAndStaleRevisionCannotSend() {
        val c = isolated()
        val store = RelayStore(c)
        val fixtureKey = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.PHONE, "iPhone", "fixture_device_route", fixtureKey))
        val target = store.read().book.devices.single()
        assertTrue(store.selectRecipients(setOf(target.id), store.read().revision, false))
        assertTrue(store.markVerified(target.id, target.keyVersion, PhoneState.LOCKED))
        assertTrue(store.markVerified(target.id, target.keyVersion, PhoneState.UNLOCKED))
        // Explicit ALLOWLIST with no ordinary app rules models the SMS-only configuration.
        assertTrue(store.setFilterMode(FilterMode.ALLOWLIST))
        val options = SmsGuard.configuration(packageOnly, senderOnly, false, false, true)!!
        assertTrue(store.setSms(options))
        assertTrue(store.enable(store.read().revision, true))
        val revision = store.read().revision
        val synthetic = SmsGuard.decide(options, MessageInput(senderOnly, "验证码：123456", null), true).body!!
        val wire = store.envelope(revision, synthetic)!!
        assertFalse(wire.contains(senderOnly))
        assertFalse(wire.contains("123456"))
        assertFalse(wire.contains("短信验证码"))
        val packed = JSONObject(wire)
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.DECRYPT_MODE, SecretKeySpec(fixtureKey.toByteArray(), "AES"),
            GCMParameterSpec(128, packed.getString("iv").toByteArray()))
        val open = JSONObject(String(aes.doFinal(Base64.getDecoder().decode(packed.getString("ciphertext"))), Charsets.UTF_8))
        assertEquals("验证码：123456", open.getString("body"))
        assertFalse(open.has("source"))
        assertTrue(store.setSms(options.copy(encryptedCode = false)))
        assertFalse(store.read().enabled)
        assertNull(store.envelope(revision, synthetic))
    }

    @Test fun disablingSmsWithActiveAppRuleKeepsMasterEnabledAndInvalidatesOldRevision() {
        val c = isolated()
        val store = RelayStore(c)
        val fixtureKey = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.PHONE, "iPhone", "fixture_device_route", fixtureKey))
        val target = store.read().book.devices.single()
        assertTrue(store.selectRecipients(setOf(target.id), store.read().revision, false))
        assertTrue(store.markVerified(target.id, target.keyVersion, PhoneState.LOCKED))
        assertTrue(store.markVerified(target.id, target.keyVersion, PhoneState.UNLOCKED))
        assertTrue(store.setFilterMode(FilterMode.ALLOWLIST))
        assertTrue(store.setRule("com.example.chat", Mode.FULL))
        val options = SmsGuard.configuration(packageOnly, senderOnly, false, false, true)!!
        assertTrue(store.setSms(options))
        assertTrue(store.enable(store.read().revision, true))
        val revision = store.read().revision
        val synthetic = SmsGuard.decide(options, MessageInput(senderOnly, "验证码：123456", null), true).body!!
        assertNotNull(store.envelope(revision, synthetic))

        assertTrue(store.setSms(options.copy(encryptedCode = false)))
        assertTrue(store.read().enabled)
        assertTrue(store.read().revision > revision)
        assertNull(store.envelope(revision, synthetic))
        assertNotNull(store.envelope(store.read().revision, DisplayMessage("Chat", "Hello")))
    }
}

@RunWith(AndroidJUnit4::class)
class SmsFeatureUiTest : RelayUiFixture() {
    @Test fun threeControlsAreSeparate() {
        launch()
        show(DestinationPage.APP, session.apps.first { it.defaultSms }.pkg)
        ui.onNodeWithText("普通短信").assertExists()
        ui.onNodeWithText("本机验证码").assertExists()
        ui.onNodeWithText("加密转发验证码").assertExists()
    }
}
