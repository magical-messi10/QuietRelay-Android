package app.quietrelay.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.*
import org.junit.Rule
import org.junit.Test
import ui.feice.mochi.nothing.MochiNothingTheme
import ui.feice.mochi.chart.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.toPersistentList

class ChartMotionUiTest {
    @get:Rule val ui = createComposeRule()
    @Test fun officialChartAcceptsHorizontalInput() {
        val points = (0..6).map { MochiChartPoint(it.toString(), it.toFloat()) }.toPersistentList()
        val seen = mutableListOf<Int>()
        ui.setContent { MochiNothingTheme {
            MochiLineChart(points, Modifier.fillMaxWidth().height(200.dp).testTag("chart"), onSelectionChange = { if (it != null) seen.add(it) })
        } }
        ui.onNodeWithTag("chart").performTouchInput { click(center); swipeRight() }
        ui.runOnIdle { check(seen.isNotEmpty() && seen.all { it in points.indices }) }
    }
}
