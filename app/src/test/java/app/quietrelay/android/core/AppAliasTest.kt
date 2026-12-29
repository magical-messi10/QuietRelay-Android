package app.quietrelay.android.core

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppAliasTest {
    @Test fun labels_are_optional_protected_and_reject_controls() {
        val original = DisplayMessage("原始标题", "原始正文")
        assertEquals("", AppAliases.normalize("  "))
        assertNull(AppAliases.normalize("系统设置"))
        assertNull(AppAliases.normalize("安全\u202E提醒"))
        assertNull(AppAliases.normalize("Team\nMail"))
        assertNull(AppAliases.normalize("a".repeat(25)))
        assertEquals(original, AppAliases.label(original, "项目群", protectedSource = true))
        assertEquals(original, AppAliases.label(original, null, protectedSource = false))
        val named = AppAliases.label(original, " 项目群 ", protectedSource = false)
        assertEquals(original.title, named.title)
        assertEquals(original.body, named.body)
        assertEquals("转发来源 · 项目群", named.subtitle)
    }

    @Test fun alias_is_in_ciphertext_and_does_not_expose_notification_body_in_reminder_mode() {
        val key = "01234567890123456789012345678901"
        val nonce = "A12345670001"
        val content = RelayRules.message(Mode.REMINDER, MessageInput("private title", "private body", null))
        val wire = BarkCodec.encode("syntheticRoute01", key, nonce, AppAliases.label(content, "工作消息", false))
        assertFalse(wire.contains("工作消息"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), GCMParameterSpec(128, nonce.toByteArray()))
        val decrypted = JSONObject(cipher.doFinal(Base64.getDecoder().decode(JSONObject(wire).getString("ciphertext"))).decodeToString())
        assertEquals("转发来源 · 工作消息", decrypted.getString("subtitle"))
        assertEquals("Quiet Relay", decrypted.getString("title"))
        assertEquals("有一条新通知", decrypted.getString("body"))
    }
}