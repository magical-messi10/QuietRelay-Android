package app.quietrelay.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.FilterMode
import app.quietrelay.android.core.AppIconChoice
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class AppearanceStoreTest {
    @Test fun oldIconOutsidePublicIndexSurvivesEditingOtherApps() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedName = "icon_upgrade_" + UUID.randomUUID()
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(key: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(isolatedName, mode)
        }
        try {
            val prefs = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE)
            assertTrue(prefs.edit().putString("app_icon_overrides_v1",
                """{"fixture.chat@clone":"fixture.legacyicon"}""").commit())
            val store = RelayStore(context)
            assertEquals("fixture.legacyicon", store.read().localIcon("fixture.chat@clone"))
            assertFalse(store.saveRemote("fixture.other", "新名称", AppIconChoice.FOLLOW_GLOBAL, "fixture.legacyicon",store.read().revision))
            assertNull(RelayStore(context).read().appAliases["fixture.other"])
            val revision = store.read().revision
            assertTrue(store.saveRemote("fixture.other", "新名称", AppIconChoice.RECEIVER_DEFAULT, "com.android.messaging",revision))
            assertFalse(store.saveRemote("fixture.other", "过期名称", AppIconChoice.FOLLOW_GLOBAL,null,revision))
            assertEquals("新名称", RelayStore(context).read().appAliases["fixture.other"])
            assertEquals(AppIconChoice.APP_ICON, RelayStore(context).read().appIcons["fixture.other"])
            val restored = RelayStore(context).read().appIconOverrides
            assertEquals("fixture.legacyicon", restored["fixture.chat@clone"])
            assertEquals("com.android.messaging", restored["fixture.other"])
        } finally { base.deleteSharedPreferences(isolatedName) }
    }

    @Test fun independentAppearanceSurvivesRestartWithoutChangingDelivery() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "appearance_" + UUID.randomUUID()
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(key: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(name, mode)
        }
        try {
            val store = RelayStore(context)
            assertTrue(store.setLocalAppearance("com.android.mms", LocalAppearance("消息", "com.android.dialer")))
            assertTrue(store.saveRemote("com.android.mms", "", AppIconChoice.APP_ICON, "com.tencent.mm",store.read().revision))
            assertEquals("com.android.dialer", RelayStore(context).read().localIcon("com.android.mms"))
            val pkg = "example.chat"
            assertTrue(store.saveRemote(pkg, "工作号", AppIconChoice.APP_ICON, "tv.danmaku.bili", store.read().revision))
            val revision = store.read().revision
            assertEquals("工作号", store.read().localName(pkg))
            assertTrue(store.setLocalAppearance(pkg, LocalAppearance("个人号", "example.icon")))
            val fresh = RelayStore(context)
            val config = fresh.read()
            assertEquals(revision, config.revision)
            assertEquals("个人号", config.localName(pkg))
            assertEquals("example.icon", config.localIcon(pkg))
            assertEquals("工作号", config.appAliases[pkg])
            assertEquals("tv.danmaku.bili", config.appIconOverrides[pkg])
            assertTrue(fresh.setLocalAppearance(pkg, null))
            assertEquals("工作号", RelayStore(context).read().localName(pkg))
            val apps = (1..300).map { "example.pkg$it" }.toSet()
            assertTrue(fresh.changeSources(apps, false, fresh.read().revision))
            assertEquals(apps, RelayStore(context).read().blockedApps)
            assertTrue(fresh.setFilterMode(FilterMode.ALLOWLIST))
            assertTrue(fresh.changeSources(apps, true, fresh.read().revision))
            assertEquals(apps, RelayStore(context).read().rules.keys)
        } finally { base.deleteSharedPreferences(name) }
    }
}
