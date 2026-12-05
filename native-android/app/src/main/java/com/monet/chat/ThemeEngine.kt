package com.monet.chat

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Palette model shared by the theme picker and the wallpaper list.
 *
 * Values mirror the Web 1.4.3 client (`src/theme.js`): nine wallpaper presets, eight
 * colour styles. The Web client derives full Material You schemes with
 * material-color-utilities; this client approximates the same roles from the seed hue with
 * a chroma factor per style, so the look stays close without pulling in another library.
 */
data class Wallpaper(val id: String, val name: String, val seed: String, val colors: List<Long>)

val WALLPAPERS = listOf(
    Wallpaper("linen", "暖石", "#A97C6B", listOf(0xFFF7F1E8, 0xFFEAD9CC, 0xFFD8B9AB)),
    Wallpaper("aurora", "极光", "#7C6BFF", listOf(0xFF14102B, 0xFF4B3B8F, 0xFF0C2A3D)),
    Wallpaper("peach", "蜜桃", "#F26B5B", listOf(0xFFFFF3E6, 0xFFFFC7A8, 0xFFFFA0B4)),
    Wallpaper("forest", "苔原", "#3E8E6E", listOf(0xFF0B2B23, 0xFF1D5A45, 0xFF0B3A3F)),
    Wallpaper("ocean", "海盐", "#2E7CD6", listOf(0xFFEFF8FF, 0xFFBBDDFF, 0xFF9CBBFF)),
    Wallpaper("dusk", "暮色", "#E0607E", listOf(0xFF2A1633, 0xFF7A2F5C, 0xFF241B4D)),
    Wallpaper("lilac", "薰衣草", "#8B7AD6", listOf(0xFFFAF5FF, 0xFFE4DAFE, 0xFFCBBFFA)),
    Wallpaper("sakura", "樱花", "#E36A8A", listOf(0xFFFFF7F8, 0xFFFFD6DE, 0xFFFBCFE8)),
    Wallpaper("graphite", "石墨", "#6B7280", listOf(0xFF111827, 0xFF2B3444, 0xFF0B1220)),
    Wallpaper("citrus", "青柠", "#7BAA2E", listOf(0xFFF7FEE7, 0xFFE2F5A9, 0xFFC4EA8C)),
)

data class StyleSpec(val id: String, val label: String, val chroma: Float, val hueShift: Float)

val THEME_STYLES = listOf(
    StyleSpec("tonal", "标准", 1.0f, 0f),
    StyleSpec("vibrant", "鲜艳", 1.55f, -8f),
    StyleSpec("expressive", "表现力", 1.35f, 22f),
    StyleSpec("content", "内容", 1.1f, -18f),
    StyleSpec("fidelity", "保真", 1.2f, 0f),
    StyleSpec("neutral", "柔和", 0.45f, 0f),
    StyleSpec("monochrome", "单色", 0.0f, 0f),
    StyleSpec("fruit", "水果硬糖", 1.7f, 48f),
)

fun wallpaperById(id: String?): Wallpaper = WALLPAPERS.firstOrNull { it.id == id } ?: WALLPAPERS[0]

fun styleById(id: String?): StyleSpec = THEME_STYLES.firstOrNull { it.id == id } ?: THEME_STYLES[0]

fun seedOf(seed: String, fallback: Long = 0xFFA97C6B): Long =
    runCatching { seed.removePrefix("#").toLong(16) or 0xFF000000L }.getOrDefault(fallback)

/** HSL -> ARGB. */
fun hsl(h: Float, s: Float, l: Float): Color {
    val hue = ((h % 360f) + 360f) % 360f
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs(((hue / 60f) % 2f) - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        hue < 60f -> Triple(c, x, 0f)
        hue < 120f -> Triple(x, c, 0f)
        hue < 180f -> Triple(0f, c, x)
        hue < 240f -> Triple(0f, x, c)
        hue < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = ((r + m) * 255f).roundToInt().coerceIn(0, 255),
        green = ((g + m) * 255f).roundToInt().coerceIn(0, 255),
        blue = ((b + m) * 255f).roundToInt().coerceIn(0, 255)
    )
}

private fun hueOf(argb: Long): Float {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val d = max - min
    if (d == 0f) return 0f
    val h = when (max) {
        r -> 60f * (((g - b) / d) % 6f)
        g -> 60f * ((b - r) / d + 2f)
        else -> 60f * ((r - g) / d + 4f)
    }
    return ((h % 360f) + 360f) % 360f
}

/**
 * Builds a Material 3 colour scheme from a wallpaper seed.
 * Tone values follow the familiar M3 light/dark mapping.
 */
fun schemeFor(seed: Long, styleId: String?, dark: Boolean): ColorScheme {
    val style = styleById(styleId)
    val hue = hueOf(seed) + style.hueShift
    val chroma = style.chroma
    fun p(tone: Float, chromaScale: Float = 1f): Color {
        val s = (0.62f * chroma * chromaScale).coerceIn(0f, 0.9f)
        return hsl(hue + 22f * sin(tone * 7.3f) * 0.15f, s, tone)
    }
    fun n(tone: Float, warm: Float = 0.05f): Color = hsl(hue, warm * chroma, tone)

    return if (dark) {
        darkColorScheme(
            primary = p(0.86f),
            onPrimary = p(0.22f, 0.7f),
            primaryContainer = p(0.40f),
            onPrimaryContainer = p(0.92f),
            secondary = p(0.80f, 0.6f),
            onSecondary = p(0.22f, 0.5f),
            secondaryContainer = p(0.34f, 0.7f),
            onSecondaryContainer = p(0.90f, 0.5f),
            tertiary = hsl(hue + 60f, 0.42f * chroma, 0.78f),
            onTertiary = hsl(hue + 60f, 0.42f * chroma, 0.20f),
            tertiaryContainer = hsl(hue + 60f, 0.36f * chroma, 0.34f),
            onTertiaryContainer = hsl(hue + 60f, 0.36f * chroma, 0.92f),
            background = n(0.10f),
            onBackground = n(0.92f),
            surface = n(0.11f),
            onSurface = n(0.92f),
            surfaceVariant = n(0.28f, 0.10f),
            onSurfaceVariant = n(0.80f, 0.08f),
            surfaceContainerLowest = n(0.07f),
            surfaceContainerLow = n(0.14f),
            surfaceContainer = n(0.17f),
            surfaceContainerHigh = n(0.20f),
            surfaceContainerHighest = n(0.24f),
            outline = n(0.62f, 0.06f),
            outlineVariant = n(0.32f, 0.08f),
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005)
        )
    } else {
        lightColorScheme(
            primary = p(0.40f),
            onPrimary = Color.White,
            primaryContainer = p(0.90f, 0.7f),
            onPrimaryContainer = p(0.20f, 0.8f),
            secondary = p(0.46f, 0.6f),
            onSecondary = Color.White,
            secondaryContainer = p(0.92f, 0.5f),
            onSecondaryContainer = p(0.22f, 0.6f),
            tertiary = hsl(hue + 60f, 0.34f * chroma, 0.40f),
            onTertiary = Color.White,
            tertiaryContainer = hsl(hue + 60f, 0.38f * chroma, 0.90f),
            onTertiaryContainer = hsl(hue + 60f, 0.38f * chroma, 0.20f),
            background = n(0.98f, 0.10f),
            onBackground = n(0.14f),
            surface = n(0.98f, 0.10f),
            onSurface = n(0.14f),
            surfaceVariant = n(0.92f, 0.16f),
            onSurfaceVariant = n(0.34f, 0.10f),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = n(0.96f, 0.12f),
            surfaceContainer = n(0.94f, 0.14f),
            surfaceContainerHigh = n(0.91f, 0.16f),
            surfaceContainerHighest = n(0.88f, 0.18f),
            outline = n(0.52f, 0.08f),
            outlineVariant = n(0.84f, 0.16f),
            error = Color(0xFFBA1A1A),
            onError = Color.White
        )
    }
}
