package com.edipro.videoeditor.fonts

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import java.util.concurrent.ConcurrentHashMap

/**
 * Android Typeface & Compose FontFamily loader backed by the shared 90-font catalog in `:shared-core`.
 */
object FontCatalog {
    val categories: List<String> get() = SharedFontRegistry.categories
    val allFonts: List<EditorFont> get() = SharedFontRegistry.allFonts

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val fontFamilyCache = ConcurrentHashMap<String, FontFamily>()

    fun findById(id: String): EditorFont = SharedFontRegistry.findById(id)

    fun getTypeface(context: Context, fontId: String): Typeface {
        return typefaceCache.getOrPut(fontId) {
            val entry = findById(fontId)
            runCatching { Typeface.createFromAsset(context.assets, entry.assetPath) }
                .getOrElse { Typeface.DEFAULT_BOLD }
        }
    }

    fun getFontFamily(context: Context, fontId: String): FontFamily {
        return fontFamilyCache.getOrPut(fontId) {
            FontFamily(getTypeface(context, fontId))
        }
    }
}
