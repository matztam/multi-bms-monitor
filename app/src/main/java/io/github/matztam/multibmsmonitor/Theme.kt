@file:OptIn(ExperimentalTextApi::class)

package io.github.matztam.multibmsmonitor

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Colors taken from the subject: aluminium, cobalt blue cell wrap, copper busbar. */
data class Palette(
    val ground: Color,
    val panel: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val cell: Color,
    val cellEmpty: Color,
    val copper: Color,
    val alert: Color,
    val onAlert: Color,
)

private val Light = Palette(
    ground = Color(0xFFE4E8EB), panel = Color(0xFFF4F6F7), ink = Color(0xFF111A33), muted = Color(0xFF515C73),
    line = Color(0xFFC6CDD4), cell = Color(0xFF1F49D6), cellEmpty = Color(0xFFC3CCDF), copper = Color(0xFFB4561F),
    alert = Color(0xFFB3182B), onAlert = Color.White,
)

private val Dark = Palette(
    ground = Color(0xFF0D1533), panel = Color(0xFF17214A), ink = Color(0xFFEDF1FA), muted = Color(0xFFA3AECB),
    line = Color(0xFF2B376A), cell = Color(0xFF4F7BFF), cellEmpty = Color(0xFF263263), copper = Color(0xFFD9773F),
    alert = Color(0xFFFF8A8F), onAlert = Color(0xFF3A0710),
)

val LocalPalette = staticCompositionLocalOf { Light }

private fun archivo(weight: Int, width: Float) = FontFamily(
    Font(
        R.font.archivo, FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
    ),
)

private const val TABULAR = "tnum"

object Type {
    val headline = TextStyle(fontFamily = archivo(620, 112f), fontWeight = FontWeight(620), fontSize = 30.sp, lineHeight = 35.sp, letterSpacing = (-0.4).sp)
    val current = TextStyle(fontFamily = archivo(700, 122f), fontWeight = FontWeight(700), fontSize = 40.sp, lineHeight = 46.sp, letterSpacing = (-1).sp, fontFeatureSettings = TABULAR)
    val soc = TextStyle(fontFamily = archivo(650, 108f), fontWeight = FontWeight(650), fontSize = 22.sp, lineHeight = 27.sp, fontFeatureSettings = TABULAR)
    val section = TextStyle(fontFamily = archivo(650, 108f), fontWeight = FontWeight(650), fontSize = 18.sp, lineHeight = 24.sp)
    val value = TextStyle(fontFamily = archivo(560, 100f), fontWeight = FontWeight(560), fontSize = 17.sp, lineHeight = 22.sp, fontFeatureSettings = TABULAR)
    val body = TextStyle(fontFamily = archivo(420, 100f), fontWeight = FontWeight(420), fontSize = 15.sp, lineHeight = 21.sp)
    val bodyStrong = TextStyle(fontFamily = archivo(600, 100f), fontWeight = FontWeight(600), fontSize = 15.sp, lineHeight = 21.sp)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.cell, onPrimary = if (dark) Color(0xFF07102E) else Color.White,
        background = p.ground, onBackground = p.ink, surface = p.ground, onSurface = p.ink,
        onSurfaceVariant = p.muted, surfaceContainerHigh = p.panel, outline = p.muted, error = p.alert,
    )
    MaterialTheme(colorScheme = scheme) { CompositionLocalProvider(LocalPalette provides p, content = content) }
}
