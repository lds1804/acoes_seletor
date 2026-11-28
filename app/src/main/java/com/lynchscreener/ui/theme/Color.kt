package com.lynchscreener.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------
// Dark Mode — Obsidian & Slate institutional fintech palette
// ---------------------------------------------------------------------------
val BackgroundDark = Color(0xFF090C10)
val SurfaceCardDark = Color(0xFF11161E)
val SurfaceElevatedDark = Color(0xFF171E29)
val BorderSubtleDark = Color(0xFF212B3A)
val TextPrimaryDark = Color(0xFFF8FAFC)
val TextSecondaryDark = Color(0xFF94A3B8)
val TextMutedDark = Color(0xFF64748B)

// ---------------------------------------------------------------------------
// Light Mode — Crisp editorial light palette
// ---------------------------------------------------------------------------
val BackgroundLight = Color(0xFFF3F6FA)
val SurfaceCardLight = Color(0xFFFFFFFF)
val SurfaceElevatedLight = Color(0xFFEFF3F8)
val BorderSubtleLight = Color(0xFFDCE3EE)
val TextPrimaryLight = Color(0xFF0F172A)
val TextSecondaryLight = Color(0xFF475569)
val TextMutedLight = Color(0xFF64748B)

// ---------------------------------------------------------------------------
// Semantic — Peter Lynch score & indicators
// ---------------------------------------------------------------------------
val ScoreExcellent = Color(0xFF10B981) // 80..100 — emerald
val ScoreGood = Color(0xFF38BDF8)      // 60..79  — sky cyan
val ScoreNeutral = Color(0xFFF59E0B)   // 40..59  — amber
val ScorePoor = Color(0xFFEF4444)      // 0..39   — coral

val AccentPrimary = Color(0xFF10B981)
val MarketBR = Color(0xFF22C55E)
val MarketUS = Color(0xFF3B82F6)

val InfoBannerBlue = Color(0xFF172B46)
val OnInfoBannerBlue = Color(0xFFBAE6FD)

@Immutable
data class LynchColors(
    val background: Color,
    val surfaceCard: Color,
    val surfaceElevated: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accentPrimary: Color,
    val onAccent: Color,
    val scoreExcellent: Color,
    val scoreGood: Color,
    val scoreNeutral: Color,
    val scorePoor: Color,
    val marketBr: Color,
    val marketUs: Color,
    val positive: Color,
    val negative: Color,
    val infoBanner: Color,
    val onInfoBanner: Color,
)

val DarkLynchColors = LynchColors(
    background = BackgroundDark,
    surfaceCard = SurfaceCardDark,
    surfaceElevated = SurfaceElevatedDark,
    borderSubtle = BorderSubtleDark,
    textPrimary = TextPrimaryDark,
    textSecondary = TextSecondaryDark,
    textMuted = TextMutedDark,
    accentPrimary = AccentPrimary,
    onAccent = Color(0xFF042617),
    scoreExcellent = ScoreExcellent,
    scoreGood = ScoreGood,
    scoreNeutral = ScoreNeutral,
    scorePoor = ScorePoor,
    marketBr = MarketBR,
    marketUs = MarketUS,
    positive = ScoreExcellent,
    negative = ScorePoor,
    infoBanner = InfoBannerBlue,
    onInfoBanner = OnInfoBannerBlue,
)

val LightLynchColors = LynchColors(
    background = BackgroundLight,
    surfaceCard = SurfaceCardLight,
    surfaceElevated = SurfaceElevatedLight,
    borderSubtle = BorderSubtleLight,
    textPrimary = TextPrimaryLight,
    textSecondary = TextSecondaryLight,
    textMuted = TextMutedLight,
    accentPrimary = Color(0xFF059669),
    onAccent = Color(0xFFFFFFFF),
    scoreExcellent = Color(0xFF059669),
    scoreGood = Color(0xFF0284C7),
    scoreNeutral = Color(0xFFD97706),
    scorePoor = Color(0xFFDC2626),
    marketBr = Color(0xFF16A34A),
    marketUs = Color(0xFF2563EB),
    positive = Color(0xFF059669),
    negative = Color(0xFFDC2626),
    infoBanner = Color(0xFFE0F2FE),
    onInfoBanner = Color(0xFF075985),
)

val LocalLynchColors = staticCompositionLocalOf { DarkLynchColors }

/** Maps a 0..100 Lynch score to its semantic color. */
fun scoreColor(score: Int, colors: LynchColors): Color = when {
    score >= 80 -> colors.scoreExcellent
    score >= 60 -> colors.scoreGood
    score >= 40 -> colors.scoreNeutral
    else -> colors.scorePoor
}

/** Human label for a 0..100 Lynch score. */
fun scoreLabel(score: Int): String = when {
    score >= 80 -> "Pechincha"
    score >= 60 -> "Bom preço"
    score >= 40 -> "Atenção"
    else -> "Alerta"
}

/** Semantic tint for each Peter Lynch category badge. */
fun categoryColor(category: String, colors: LynchColors): Color = when (category) {
    "Fast Grower" -> colors.scoreExcellent
    "Stalwart" -> colors.scoreGood
    "Asset Play" -> Color(0xFFA78BFA)
    "Turnaround" -> colors.scoreNeutral
    "Cyclical" -> Color(0xFFFB923C)
    "Value Trap" -> colors.negative
    else -> colors.textSecondary
}
