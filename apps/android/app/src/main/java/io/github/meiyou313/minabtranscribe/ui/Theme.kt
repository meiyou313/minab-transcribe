package io.github.meiyou313.minabtranscribe.ui

import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

@Immutable
data class MinabPalette(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceMuted: Color,
    val navBg: Color,
    val navIndicator: Color,
    val border: Color,
    val sectionLabel: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val orbGreen: Color,
    val orbRed: Color,
    val mintBg: Color,
    val mintFg: Color,
    val lavenderBg: Color,
    val lavenderFg: Color,
)

fun accentColorFor(name: String): Color = when (name) {
    "teal" -> Color(0xFF14B8A6)
    "emerald" -> Color(0xFF10B981)
    "rose" -> Color(0xFFF43F5E)
    "amber" -> Color(0xFFF59E0B)
    else -> Color(0xFF5358CC)
}

fun buildMinabPalette(isDark: Boolean, accentName: String): MinabPalette {
    val accent = accentColorFor(accentName)
    return if (isDark) {
        MinabPalette(
            isDark = true,
            bg = Color(0xFF0E1118),
            surface = Color(0xFF171B26),
            surfaceMuted = Color(0xFF1E2433),
            navBg = Color(0xFF131722),
            navIndicator = Color(0xFF262C47),
            border = Color(0xFF272D3F),
            sectionLabel = Color(0xFFA2A8FF),
            textPrimary = Color(0xFFF1F4FA),
            textMuted = Color(0xFF94A0B8),
            accent = accent,
            orbGreen = Color(0xFF22B57B),
            orbRed = Color(0xFFEF4444),
            mintBg = Color(0xFF113328),
            mintFg = Color(0xFF4ADE80),
            lavenderBg = Color(0xFF252A44),
            lavenderFg = Color(0xFFA7B0FF),
        )
    } else {
        MinabPalette(
            isDark = false,
            bg = Color(0xFFF6F7FC),
            surface = Color(0xFFFFFFFF),
            surfaceMuted = Color(0xFFF0F2F9),
            navBg = Color(0xFFF0F1F7),
            navIndicator = Color(0xFFE1E3F8),
            border = Color(0xFFE5E7F0),
            sectionLabel = Color(0xFF4E5291),
            textPrimary = Color(0xFF181A24),
            textMuted = Color(0xFF6B7280),
            accent = accent,
            orbGreen = Color(0xFF25BE81),
            orbRed = Color(0xFFE53935),
            mintBg = Color(0xFFDDF5EB),
            mintFg = Color(0xFF148A5A),
            lavenderBg = Color(0xFFE8E9FA),
            lavenderFg = Color(0xFF4E5291),
        )
    }
}

fun buildColorScheme(p: MinabPalette) = if (p.isDark) {
    darkColorScheme(
        primary = p.accent,
        background = p.bg,
        surface = p.surface,
        surfaceVariant = p.surfaceMuted,
        onBackground = p.textPrimary,
        onSurface = p.textPrimary,
        outline = p.border
    )
} else {
    lightColorScheme(
        primary = p.accent,
        background = p.bg,
        surface = p.surface,
        surfaceVariant = p.surfaceMuted,
        onBackground = p.textPrimary,
        onSurface = p.textPrimary,
        outline = p.border
    )
}

fun buildTypography(family: FontFamily?): Typography {
    val base = Typography()
    if (family == null) return base
    return base.copy(
        headlineSmall = base.headlineSmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family),
        titleMedium = base.titleMedium.copy(fontFamily = family),
        bodyLarge = base.bodyLarge.copy(fontFamily = family),
        bodyMedium = base.bodyMedium.copy(fontFamily = family),
        bodySmall = base.bodySmall.copy(fontFamily = family),
        labelLarge = base.labelLarge.copy(fontFamily = family),
        labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family),
    )
}
