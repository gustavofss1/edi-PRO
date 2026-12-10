package com.edipro.desktop.fonts

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font as ComposePlatformFont
import com.edipro.videoeditor.fonts.EditorFont
import com.edipro.videoeditor.fonts.SharedFontRegistry
import java.awt.Font
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads all 90 open-source Google Fonts bundled in classpath resources (`fonts/<id>.ttf`)
 * for both Compose Desktop preview and Java2D MP4 export rendering on Zorin OS.
 */
object DesktopFontCatalog {
    val categories: List<String> get() = SharedFontRegistry.categories
    val allFonts: List<EditorFont> get() = SharedFontRegistry.allFonts

    private val awtFontCache = ConcurrentHashMap<String, Font>()
    private val composeFamilyCache = ConcurrentHashMap<String, FontFamily>()

    fun findById(id: String): EditorFont = SharedFontRegistry.findById(id)

    fun getAwtFont(fontId: String, sizePx: Float, isBold: Boolean, isItalic: Boolean): Font {
        val base = awtFontCache.computeIfAbsent(fontId) { id ->
            val entry = findById(id)
            runCatching {
                val stream = DesktopFontCatalog::class.java.classLoader.getResourceAsStream(entry.assetPath)
                if (stream != null) {
                    stream.use { Font.createFont(Font.TRUETYPE_FONT, it) }
                } else {
                    Font("SansSerif", Font.BOLD, 24)
                }
            }.getOrElse { Font("SansSerif", Font.BOLD, 24) }
        }
        val style = when {
            isBold && isItalic -> Font.BOLD or Font.ITALIC
            isBold -> Font.BOLD
            isItalic -> Font.ITALIC
            else -> Font.PLAIN
        }
        return base.deriveFont(style, sizePx.coerceAtLeast(8f))
    }

    fun getComposeFontFamily(fontId: String): FontFamily {
        return composeFamilyCache.computeIfAbsent(fontId) { id ->
            val entry = findById(id)
            runCatching {
                val bytes = DesktopFontCatalog::class.java.classLoader
                    .getResourceAsStream(entry.assetPath)
                    ?.use { it.readBytes() }
                if (bytes != null) {
                    FontFamily(
                        ComposePlatformFont(
                            identity = entry.id,
                            data = bytes,
                            weight = FontWeight.Normal,
                            style = FontStyle.Normal
                        ),
                        ComposePlatformFont(
                            identity = "${entry.id}_bold",
                            data = bytes,
                            weight = FontWeight.Bold,
                            style = FontStyle.Normal
                        ),
                        ComposePlatformFont(
                            identity = "${entry.id}_italic",
                            data = bytes,
                            weight = FontWeight.Normal,
                            style = FontStyle.Italic
                        ),
                        ComposePlatformFont(
                            identity = "${entry.id}_bold_italic",
                            data = bytes,
                            weight = FontWeight.Bold,
                            style = FontStyle.Italic
                        )
                    )
                } else {
                    FontFamily.SansSerif
                }
            }.getOrElse { FontFamily.SansSerif }
        }
    }
}
