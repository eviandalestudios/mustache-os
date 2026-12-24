package com.eviandalestudios.mustache.parent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The Eviandale Studios design system (site.css): paper, ink, lake, square corners, ruled lines.
// Light or dark like the phone itself.
private class Palette(
    val paper: Color, val card: Color, val ink: Color, val inkSoft: Color, val rule: Color, val wash: Color,
    val lake: Color, val lakeText: Color, val star: Color,
)
private val Day = Palette(
    paper = Color.White, card = Color.White, ink = Color(0xFF0F1419), inkSoft = Color(0xFF56616B), rule = Color(0xFFD3DBE1),
    wash = Color(0xFFEAF5FB), lake = Color(0xFF41B6E6), lakeText = Color(0xFF0A6A96), star = Color(0xFFE4002B),
)
private val Night = Palette(
    paper = Color(0xFF0F1419), card = Color(0xFF1A2129), ink = Color(0xFFEEF2F5), inkSoft = Color(0xFFA3AFB9), rule = Color(0xFF2E3942),
    wash = Color(0xFF1D3442), lake = Color(0xFF41B6E6), lakeText = Color(0xFF74CBF0), star = Color(0xFFFF7A8C),
)
private val LocalPalette = staticCompositionLocalOf { Day }

/** Page background. [Card] is for dialogs, which need to stand out from it in the dark. */
val Paper: Color @Composable get() = LocalPalette.current.paper
val Card: Color @Composable get() = LocalPalette.current.card
val Ink: Color @Composable get() = LocalPalette.current.ink
val InkSoft: Color @Composable get() = LocalPalette.current.inkSoft
val Rule: Color @Composable get() = LocalPalette.current.rule
val Wash: Color @Composable get() = LocalPalette.current.wash
val Lake: Color @Composable get() = LocalPalette.current.lake
val LakeText: Color @Composable get() = LocalPalette.current.lakeText
val Star: Color @Composable get() = LocalPalette.current.star
private val Square = RoundedCornerShape(2.dp)

@OptIn(ExperimentalTextApi::class)
private fun face(res: Int, vararg weights: Int) = FontFamily(weights.map {
    Font(res, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})
val Display = face(R.font.rokkitt, 700, 800)
val Sans = face(R.font.libre_franklin, 400, 600)

private val body = TextStyle(fontFamily = Sans, fontSize = 16.sp, lineHeight = 24.sp)

@Composable
fun ParentTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalPalette provides if (dark) Night else Day) { Themed(dark, content) }
}

@Composable
private fun Themed(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = LakeText, onPrimary = Paper, secondary = LakeText, background = Paper, surface = Paper,
        onSurface = Ink, onSurfaceVariant = InkSoft, surfaceContainerHigh = Card, outline = InkSoft, error = Star,
    ),
    typography = Typography(
        displaySmall = TextStyle(fontFamily = Display, fontWeight = FontWeight(800), fontSize = 36.sp, lineHeight = 38.sp),
        headlineSmall = TextStyle(fontFamily = Display, fontWeight = FontWeight(700), fontSize = 24.sp, lineHeight = 28.sp),
        titleMedium = body.copy(fontWeight = FontWeight(600)),
        bodyLarge = body, bodyMedium = body.copy(fontSize = 14.sp, lineHeight = 21.sp),
        labelLarge = body.copy(fontWeight = FontWeight(600)),
        labelSmall = body.copy(fontWeight = FontWeight(600), fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.4.sp),
    ),
    // No colors in the text styles: they would win over a button's own.
) { CompositionLocalProvider(LocalContentColor provides Ink, content = content) }

@Composable
fun Label(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier, color = InkSoft, style = MaterialTheme.typography.labelSmall)

@Composable
fun Small(text: String, modifier: Modifier = Modifier, color: Color = InkSoft) =
    Text(text, modifier, color = color, style = MaterialTheme.typography.bodyMedium)

@Composable
fun DoubleRule() = Column(Modifier.fillMaxWidth()) {
    Box(Modifier.fillMaxWidth().height(4.dp).background(Lake))
    Box(Modifier.height(8.dp))
    Box(Modifier.fillMaxWidth().height(4.dp).background(Lake))
}

@Composable
fun Section(title: String, content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
    HorizontalDivider(thickness = 2.dp, color = Ink)
    Label(title, Modifier.padding(top = 10.dp, bottom = 4.dp))
    content()
}

@Composable
fun Line(title: String, detail: String? = null, onClick: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Row(
        (if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Small(detail)
        }
        end()
    }
    HorizontalDivider(color = Rule)
}

@Composable
fun MainButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, modifier.heightIn(min = 52.dp), enabled, Square, ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
) { Text(text) }

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = OutlinedButton(
    onClick, modifier.heightIn(min = 52.dp), enabled, Square, ButtonDefaults.outlinedButtonColors(contentColor = Ink),
    border = androidx.compose.foundation.BorderStroke(2.dp, if (enabled) Ink else Rule),
    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
) { Text(text) }

fun minutes(min: Long): String = when {
    min < 60 -> "$min min"
    min % 60 == 0L -> "${min / 60} h"
    else -> "${min / 60} h ${min % 60} min"
}
