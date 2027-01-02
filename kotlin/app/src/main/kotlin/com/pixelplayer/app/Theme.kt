package com.pixelplayer.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.io.File

// M3 tonal surface roles (dark fallback scheme, no dynamic matugen in Step 1).
// Surfaces are the only depth mechanism (no borders / no decorative shadows).
private val PixelColorScheme = darkColorScheme(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFFCCC2DC),
    onSecondary = Color(0xFF332D41),
    secondaryContainer = Color(0xFF4A4458),
    onSecondaryContainer = Color(0xFFE8DEF8),
    background = Color(0xFF141218),
    onBackground = Color(0xFFE6E0E9),
    surface = Color(0xFF141218),
    onSurface = Color(0xFFE6E0E9),
    surfaceVariant = Color(0xFF49454F),
    onSurfaceVariant = Color(0xFFCAC4D0),
    surfaceDim = Color(0xFF141218),
    surfaceBright = Color(0xFF3B383E),
    surfaceContainerLowest = Color(0xFF0F0D13),
    surfaceContainerLow = Color(0xFF1D1B20),
    surfaceContainer = Color(0xFF211F26),
    surfaceContainerHigh = Color(0xFF2B2930),
    surfaceContainerHighest = Color(0xFF36343B),
    outline = Color(0xFF938F99),
    outlineVariant = Color(0xFF49454F),
)

fun resolveAssetPath(vararg candidates: String): File? {
    val roots = listOf(
        File(System.getProperty("user.dir")),
        File("."),
        File(".."),
        File("../.."),
    )
    for (root in roots) {
        for (candidate in candidates) {
            val f = File(root, candidate).normalize()
            if (f.isFile) return f
        }
    }
    return null
}

private fun loadFontFamily(
    candidates: List<String>,
    fallback: FontFamily = FontFamily.SansSerif,
): FontFamily {
    val file = candidates.firstNotNullOfOrNull { path ->
        resolveAssetPath(path)
    } ?: return fallback
    return runCatching {
        // Compose Desktop can load a TTF as a single-file FontFamily.
        // Variable font is used when available; this keeps a safe fallback.
        FontFamily(androidx.compose.ui.text.platform.Font(file))
    }.getOrElse { fallback }
}

private fun loadGoogleSansFlexFamily(): FontFamily {
    // Weighted static family for predictable Compose/Desktop weight mapping.
    // Uses 24pt optical-size statics (UI-appropriate) with safe fallback.
    val weights = listOf(
        FontWeight.Normal to "GoogleSansFlex_24pt-Regular.ttf",
        FontWeight.Medium to "GoogleSansFlex_24pt-Medium.ttf",
        FontWeight.SemiBold to "GoogleSansFlex_24pt-SemiBold.ttf",
        FontWeight.Bold to "GoogleSansFlex_24pt-Bold.ttf",
    )
    val fonts = weights.mapNotNull { (weight, name) ->
        val file = resolveAssetPath(
            "../assets/fonts/Google_Sans_Flex/static/$name",
            "assets/fonts/Google_Sans_Flex/static/$name",
        ) ?: return@mapNotNull null
        runCatching {
            androidx.compose.ui.text.platform.Font(file, weight = weight)
        }.getOrNull()
    }
    if (fonts.size == weights.size) return FontFamily(fonts)

    // Safe fallback when statics are missing: variable font, then SansSerif.
    val variable = resolveAssetPath(
        "../assets/fonts/Google_Sans_Flex/GoogleSansFlex-VariableFont_GRAD,ROND,opsz,slnt,wdth,wght.ttf",
        "assets/fonts/Google_Sans_Flex/GoogleSansFlex-VariableFont_GRAD,ROND,opsz,slnt,wdth,wght.ttf",
        "../assets/fonts/Google_Sans_Flex/GoogleSansFlex-VariableFont_ROND,opsz,slnt,wdth,wght.ttf",
        "assets/fonts/Google_Sans_Flex/GoogleSansFlex-VariableFont_ROND,opsz,slnt,wdth,wght.ttf",
    )
    if (variable != null) {
        return runCatching { FontFamily(androidx.compose.ui.text.platform.Font(variable)) }
            .getOrElse { FontFamily.SansSerif }
    }
    return FontFamily.SansSerif
}

data class PixelAssets(
    val uiFont: FontFamily,
    val iconFont: FontFamily?,
    val iconFilledFont: FontFamily?,
)

fun loadPixelAssets(): PixelAssets {
    val uiFont = loadGoogleSansFlexFamily()
    val iconFont = loadFontFamily(
        candidates = listOf(
            "../assets/icons/m3/MaterialSymbolsRounded-VariableFont_FILL,GRAD,opsz,wght.ttf",
            "assets/icons/m3/MaterialSymbolsRounded-VariableFont_FILL,GRAD,opsz,wght.ttf",
            "../assets/fonts/MaterialSymbolsRounded-Regular.ttf",
            "assets/fonts/MaterialSymbolsRounded-Regular.ttf",
        ),
        fallback = FontFamily.Default,
    ).let { if (it == FontFamily.Default) null else it }

    // Static filled font gives a reliable filled glyph (pause/play) even when
    // variable-font axis control is unavailable in the Compose Desktop runtime.
    val iconFilledFont = loadFontFamily(
        candidates = listOf(
            "../assets/fonts/MaterialSymbolsRounded_Filled-Regular.ttf",
            "assets/fonts/MaterialSymbolsRounded_Filled-Regular.ttf",
            "../assets/icons/m3/MaterialSymbolsRounded-VariableFont_FILL,GRAD,opsz,wght.ttf",
            "assets/icons/m3/MaterialSymbolsRounded-VariableFont_FILL,GRAD,opsz,wght.ttf",
        ),
        fallback = FontFamily.Default,
    ).let { if (it == FontFamily.Default) null else it }

    return PixelAssets(uiFont = uiFont, iconFont = iconFont, iconFilledFont = iconFilledFont)
}

private fun pixelTypography(font: FontFamily): Typography {
    val base = Typography()
    fun TextStyle.withFont() = copy(fontFamily = font)
    // Tabular numbers keep timecodes/durations from jittering during playback.
    val tabular = "tnum"
    return Typography(
        displayLarge = base.displayLarge.withFont(),
        displayMedium = base.displayMedium.withFont(),
        displaySmall = base.displaySmall.withFont(),
        headlineLarge = base.headlineLarge.withFont().copy(fontWeight = FontWeight.Bold),
        headlineMedium = base.headlineMedium.withFont().copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp,
        ),
        headlineSmall = base.headlineSmall.withFont().copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.withFont().copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.withFont().copy(fontWeight = FontWeight.Medium),
        titleSmall = base.titleSmall.withFont().copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.withFont(),
        bodyMedium = base.bodyMedium.withFont(),
        bodySmall = base.bodySmall.withFont(),
        labelLarge = base.labelLarge.withFont().copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.withFont().copy(
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = tabular,
        ),
        labelSmall = base.labelSmall.withFont().copy(fontFeatureSettings = tabular),
    )
}

@Composable
fun PixelPlayerTheme(
    assets: PixelAssets,
    content: @Composable () -> Unit,
) {
    val typography = remember(assets.uiFont) { pixelTypography(assets.uiFont) }
    MaterialTheme(
        colorScheme = PixelColorScheme,
        typography = typography,
        content = content,
    )
}
