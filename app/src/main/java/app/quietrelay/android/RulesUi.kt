package app.quietrelay.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quietrelay.android.core.*
import kotlinx.collections.immutable.*
import kotlinx.coroutines.*
import ui.feice.mochi.basic.*
import ui.feice.mochi.chart.*
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.privacy.MochiPrivacyScreen
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.list.*
import ui.feice.mochi.navigation.*
import ui.feice.mochi.nothing.*
import ui.feice.mochi.theme.MochiTheme

import androidx.compose.ui.platform.LocalDensity

internal val LocalDisplayConfig = compositionLocalOf { RelayConfig() }

@Composable internal fun PackageIcon(pkg: String, original: Boolean = false, sizeDp: Int = 34) {
    val ctx = LocalContext.current.applicationContext
    val fallback = SourceKey.basePackage(pkg)
    val requested = if (original) fallback else LocalDisplayConfig.current.localIcon(pkg)
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx().coerceIn(72, 160) }
    val key = AppVisualCache.iconKey(requested, fallback, isSystemInDarkTheme(), px) + "|" + pkg
    val icon by produceState(AppVisualCache.peekIcon(key), key, AppVisualCache.version) {
        value = withContext(Dispatchers.IO) { AppVisualCache.loadIcon(ctx, key, requested, fallback, px, 0, 0f) }
    }
    val bitmap = icon?.image
    if (bitmap != null) Image(bitmap, null, Modifier.size(sizeDp.dp))
    else MochiLucideIcon(if (fallback in SourcePolicy.knownSms) "message-square" else "bell", size = 22.dp)
}
