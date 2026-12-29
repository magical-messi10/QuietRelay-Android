package app.quietrelay.android

import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily as ComposeFamily
import ui.feice.mochi.theme.MochiTextStyles
import ui.feice.mochi.theme.defaultTextStyles
import ui.feice.mochi.nothing.R as NothingResources

// Android expands compressed font resources into direct buffers. Share each buffer across
// all weights and keep the resulting styles across Activity recreation. No Context is retained.
private var cached: MochiTextStyles? = null

@Synchronized internal fun relayTextStyles(resources: Resources): MochiTextStyles =
    cached ?: buildStyles(resources).also { cached = it }

private fun buildStyles(resources: Resources) = with(defaultTextStyles()) {
    val latin = Font.Builder(resources, NothingResources.font.nothing_inter).build()
    val chinese = Font.Builder(resources, R.font.source_han_sans_cn).build()
    val families = mutableMapOf<Int, ComposeFamily>()
    fun TextStyle.relay(): TextStyle {
        val weight = fontWeight?.weight ?: 400
        return copy(fontFamily = families.getOrPut(weight) {
            fun family(base: Font): FontFamily {
                val font = Font.Builder(base.buffer.duplicate()).setWeight(weight)
                    .setFontVariationSettings("'wght' $weight").build()
                return FontFamily.Builder(font).build()
            }
            val face = Typeface.CustomFallbackBuilder(family(latin))
                .addCustomFallback(family(chinese)).setSystemFallback("sans-serif").build()
            ComposeFamily(face)
        })
    }
    copy(
        displayLarge = displayLarge.relay(),
        displayMedium = displayMedium.relay(),
        displaySmall = displaySmall.relay(),
        headlineLarge = headlineLarge.relay(),
        headlineMedium = headlineMedium.relay(),
        headlineSmall = headlineSmall.relay(),
        titleLarge = titleLarge.relay(),
        titleMedium = titleMedium.relay(),
        titleSmall = titleSmall.relay(),
        bodyLarge = bodyLarge.relay(),
        bodyMedium = bodyMedium.relay(),
        bodySmall = bodySmall.relay(),
        labelLarge = labelLarge.relay(),
        labelMedium = labelMedium.relay(),
        labelSmall = labelSmall.relay(),
        largeTitle = largeTitle.relay(),
        navTitle = navTitle.relay(),
        body = body.relay(),
        subhead = subhead.relay(),
        footnote = footnote.relay()
    )
}