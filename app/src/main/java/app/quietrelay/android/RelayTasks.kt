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

import app.quietrelay.android.DestinationPage.*

@Composable internal fun RelaySession.Subpage(state: RelayView, page: DestinationPage, id: String, key: String) {
    when (page) {
        ADD, KEYS -> Credentials(state, id, key)
        PIN -> Pin(state, id, key)
        HELP -> Panel("配置说明") {
            group("1  复制推送链接", "在接收端打开 Bark，复制官方服务生成的推送链接。") {
                MochiListRow("链接示例", subtitle = "https://api.day.app/…")
            }
            group("2  配置加密", "在两端填写相同的 32 位加密密码。不要分享密钥或密码。") {
                MochiListRow("加密模式", value = "AES-256-GCM")
            }
            group("3  返回测试", "请在接收端核对测试内容。设备保存后仍需明确勾选。") {
                MochiListRow("返回配置", onClick = ::back, leading = { MochiLucideIcon("chevron-left", size = 16.dp) })
            }
        }
        else -> Maintenance(state, page, id, key)
    }
}
