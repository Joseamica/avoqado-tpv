package com.jaac.avoqado_tpv.core.presentation.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.jaac.avoqado_tpv.R

/**
 * Avoqado TPV Typography System
 *
 * Material 3 typography scale using DM Sans (Square-like geometric sans)
 * Optimized for readability on PAX terminals (800x1280 @ 160dpi)
 *
 * **IMPORTANT:**
 * - NEVER hardcode text styles in composables
 * - ALWAYS use MaterialTheme.typography.* instead
 * - These styles are ONLY for theme definition
 *
 * Type Scale:
 * - Display: Large, decorative text (rare in TPV)
 * - Headline: Section titles, emphasis
 * - Title: Card headers, dialog titles
 * - Body: Primary content text
 * - Label: Buttons, tabs, form labels
 *
 * Font Sizes (optimized for terminals):
 * - Display: 57sp, 45sp, 36sp
 * - Headline: 32sp, 28sp, 24sp
 * - Title: 22sp, 16sp, 14sp
 * - Body: 16sp, 14sp
 * - Label: 14sp, 12sp, 11sp
 */

// ========== Font Families ==========

/**
 * Primary font family - DM Sans
 * A geometric sans-serif that closely resembles Square Market / ARS Maquette.
 *
 * One STATIC file per weight, on every terminal. The variable font broke both: the Nexgo N86 (old FreeType) overlapped its
 * letters ("Total" looked like "Tbtal", CHANGELOG 2026-05-28), and the PAX painted every weight as Regular, because the family
 * loaded it without variation settings: no text was ever bold there (hz:9a3fa1e1:D4).
 */
private val AvoqadoFontFamily = FontFamily(
    Font(R.font.dmsans_light, FontWeight.Light),
    Font(R.font.dmsans_regular, FontWeight.Normal),
    Font(R.font.dmsans_medium, FontWeight.Medium),
    Font(R.font.dmsans_semibold, FontWeight.SemiBold),
    Font(R.font.dmsans_bold, FontWeight.Bold)
)

// ========== Typography Scale ==========

val AvoqadoTypography = Typography(
    // ========== Display Styles (Decorative) ==========
    displayLarge = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 57.sp,
        lineHeight = 64.sp,
        letterSpacing = (-0.25).sp
    ),
    displayMedium = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 45.sp,
        lineHeight = 52.sp,
        letterSpacing = 0.sp
    ),
    displaySmall = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = 0.sp
    ),

    // ========== Headline Styles (Section Titles) ==========
    headlineLarge = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp
    ),

    // ========== Title Styles (Card Headers, Dialog Titles) ==========
    titleLarge = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp
    ),
    titleMedium = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp
    ),
    titleSmall = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),

    // ========== Body Styles (Content Text) ==========
    bodyLarge = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp
    ),
    bodySmall = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp
    ),

    // ========== Label Styles (Buttons, Form Labels) ==========
    labelLarge = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    ),
    labelSmall = TextStyle(
        fontFamily = AvoqadoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    )
)

/**
 * Usage examples:
 *
 * ```kotlin
 * // ✅ CORRECT - Using theme typography
 * Text(
 *     text = "Order #1234",
 *     style = MaterialTheme.typography.headlineSmall
 * )
 *
 * Text(
 *     text = "Total: $50.00",
 *     style = MaterialTheme.typography.bodyLarge
 * )
 *
 * // ❌ WRONG - Hardcoded text style
 * Text(
 *     text = "Total: $50.00",
 *     fontSize = 16.sp,  // BAD!
 *     fontWeight = FontWeight.Bold  // BAD!
 * )
 * ```
 */
