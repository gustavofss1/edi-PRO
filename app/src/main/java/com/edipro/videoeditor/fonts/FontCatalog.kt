package com.edipro.videoeditor.fonts

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import java.util.concurrent.ConcurrentHashMap

data class EditorFont(
    val id: String,
    val displayName: String,
    val category: String,
    val assetPath: String
)

/**
 * Catalog of 90 public, free, open-source Google Fonts (SIL OFL / Apache-2.0)
 * bundled directly inside app/src/main/assets/fonts for instant offline preview and export.
 */
object FontCatalog {
    val categories: List<String> = listOf(
        "Todas", "Populares", "Impacto", "Elegantes", "Manuscritas", "Modernas", "Criativas", "Mono & Tech"
    )

    val allFonts: List<EditorFont> = listOf(
        EditorFont("montserrat", "Montserrat", "Populares", "fonts/montserrat.ttf"),
        EditorFont("poppins", "Poppins", "Populares", "fonts/poppins.ttf"),
        EditorFont("inter", "Inter", "Populares", "fonts/inter.ttf"),
        EditorFont("roboto", "Roboto", "Populares", "fonts/roboto.ttf"),
        EditorFont("open_sans", "Open Sans", "Populares", "fonts/open_sans.ttf"),
        EditorFont("lato", "Lato", "Populares", "fonts/lato.ttf"),
        EditorFont("nunito", "Nunito", "Populares", "fonts/nunito.ttf"),
        EditorFont("raleway", "Raleway", "Populares", "fonts/raleway.ttf"),
        EditorFont("ubuntu", "Ubuntu", "Populares", "fonts/ubuntu.ttf"),
        EditorFont("rubik", "Rubik", "Populares", "fonts/rubik.ttf"),
        EditorFont("work_sans", "Work Sans", "Populares", "fonts/work_sans.ttf"),
        EditorFont("dm_sans", "DM Sans", "Populares", "fonts/dm_sans.ttf"),
        EditorFont("plus_jakarta", "Plus Jakarta", "Populares", "fonts/plus_jakarta.ttf"),
        EditorFont("outfit", "Outfit", "Populares", "fonts/outfit.ttf"),
        EditorFont("anton", "Anton", "Impacto", "fonts/anton.ttf"),
        EditorFont("bebas_neue", "Bebas Neue", "Impacto", "fonts/bebas_neue.ttf"),
        EditorFont("oswald", "Oswald", "Impacto", "fonts/oswald.ttf"),
        EditorFont("bangers", "Bangers", "Impacto", "fonts/bangers.ttf"),
        EditorFont("black_ops_one", "Black Ops One", "Impacto", "fonts/black_ops_one.ttf"),
        EditorFont("bungee", "Bungee", "Impacto", "fonts/bungee.ttf"),
        EditorFont("righteous", "Righteous", "Impacto", "fonts/righteous.ttf"),
        EditorFont("russo_one", "Russo One", "Impacto", "fonts/russo_one.ttf"),
        EditorFont("archivo_black", "Archivo Black", "Impacto", "fonts/archivo_black.ttf"),
        EditorFont("titan_one", "Titan One", "Impacto", "fonts/titan_one.ttf"),
        EditorFont("alfa_slab_one", "Alfa Slab One", "Impacto", "fonts/alfa_slab_one.ttf"),
        EditorFont("passion_one", "Passion One", "Impacto", "fonts/passion_one.ttf"),
        EditorFont("fugaz_one", "Fugaz One", "Impacto", "fonts/fugaz_one.ttf"),
        EditorFont("staatliches", "Staatliches", "Impacto", "fonts/staatliches.ttf"),
        EditorFont("lilita_one", "Lilita One", "Impacto", "fonts/lilita_one.ttf"),
        EditorFont("luckiest_guy", "Luckiest Guy", "Impacto", "fonts/luckiest_guy.ttf"),
        EditorFont("playfair_display", "Playfair Display", "Elegantes", "fonts/playfair_display.ttf"),
        EditorFont("cinzel", "Cinzel", "Elegantes", "fonts/cinzel.ttf"),
        EditorFont("cormorant", "Cormorant", "Elegantes", "fonts/cormorant.ttf"),
        EditorFont("lora", "Lora", "Elegantes", "fonts/lora.ttf"),
        EditorFont("abril_fatface", "Abril Fatface", "Elegantes", "fonts/abril_fatface.ttf"),
        EditorFont("prata", "Prata", "Elegantes", "fonts/prata.ttf"),
        EditorFont("dm_serif", "DM Serif Display", "Elegantes", "fonts/dm_serif.ttf"),
        EditorFont("eb_garamond", "EB Garamond", "Elegantes", "fonts/eb_garamond.ttf"),
        EditorFont("bodoni_moda", "Bodoni Moda", "Elegantes", "fonts/bodoni_moda.ttf"),
        EditorFont("yeseva_one", "Yeseva One", "Elegantes", "fonts/yeseva_one.ttf"),
        EditorFont("crimson_pro", "Crimson Pro", "Elegantes", "fonts/crimson_pro.ttf"),
        EditorFont("bitter", "Bitter", "Elegantes", "fonts/bitter.ttf"),
        EditorFont("pacifico", "Pacifico", "Manuscritas", "fonts/pacifico.ttf"),
        EditorFont("dancing_script", "Dancing Script", "Manuscritas", "fonts/dancing_script.ttf"),
        EditorFont("caveat", "Caveat", "Manuscritas", "fonts/caveat.ttf"),
        EditorFont("lobster", "Lobster", "Manuscritas", "fonts/lobster.ttf"),
        EditorFont("great_vibes", "Great Vibes", "Manuscritas", "fonts/great_vibes.ttf"),
        EditorFont("satisfy", "Satisfy", "Manuscritas", "fonts/satisfy.ttf"),
        EditorFont("sacramento", "Sacramento", "Manuscritas", "fonts/sacramento.ttf"),
        EditorFont("indie_flower", "Indie Flower", "Manuscritas", "fonts/indie_flower.ttf"),
        EditorFont("permanent_marker", "Permanent Marker", "Manuscritas", "fonts/permanent_marker.ttf"),
        EditorFont("shadows_into_light", "Shadows Into Light", "Manuscritas", "fonts/shadows_into_light.ttf"),
        EditorFont("amatic_sc", "Amatic SC", "Manuscritas", "fonts/amatic_sc.ttf"),
        EditorFont("kaushan_script", "Kaushan Script", "Manuscritas", "fonts/kaushan_script.ttf"),
        EditorFont("courgette", "Courgette", "Manuscritas", "fonts/courgette.ttf"),
        EditorFont("yellowtail", "Yellowtail", "Manuscritas", "fonts/yellowtail.ttf"),
        EditorFont("patrick_hand", "Patrick Hand", "Manuscritas", "fonts/patrick_hand.ttf"),
        EditorFont("kalam", "Kalam", "Manuscritas", "fonts/kalam.ttf"),
        EditorFont("space_grotesk", "Space Grotesk", "Modernas", "fonts/space_grotesk.ttf"),
        EditorFont("syne", "Syne", "Modernas", "fonts/syne.ttf"),
        EditorFont("sora", "Sora", "Modernas", "fonts/sora.ttf"),
        EditorFont("manrope", "Manrope", "Modernas", "fonts/manrope.ttf"),
        EditorFont("josefin_sans", "Josefin Sans", "Modernas", "fonts/josefin_sans.ttf"),
        EditorFont("quicksand", "Quicksand", "Modernas", "fonts/quicksand.ttf"),
        EditorFont("comfortaa", "Comfortaa", "Modernas", "fonts/comfortaa.ttf"),
        EditorFont("exo_2", "Exo 2", "Modernas", "fonts/exo_2.ttf"),
        EditorFont("kanit", "Kanit", "Modernas", "fonts/kanit.ttf"),
        EditorFont("barlow_condensed", "Barlow Condensed", "Modernas", "fonts/barlow_condensed.ttf"),
        EditorFont("teko", "Teko", "Modernas", "fonts/teko.ttf"),
        EditorFont("chakra_petch", "Chakra Petch", "Modernas", "fonts/chakra_petch.ttf"),
        EditorFont("rajdhani", "Rajdhani", "Modernas", "fonts/rajdhani.ttf"),
        EditorFont("saira_condensed", "Saira Condensed", "Modernas", "fonts/saira_condensed.ttf"),
        EditorFont("fredoka", "Fredoka", "Criativas", "fonts/fredoka.ttf"),
        EditorFont("press_start_2p", "Press Start 2P", "Criativas", "fonts/press_start_2p.ttf"),
        EditorFont("silkscreen", "Silkscreen", "Criativas", "fonts/silkscreen.ttf"),
        EditorFont("creepster", "Creepster", "Criativas", "fonts/creepster.ttf"),
        EditorFont("monoton", "Monoton", "Criativas", "fonts/monoton.ttf"),
        EditorFont("audiowide", "Audiowide", "Criativas", "fonts/audiowide.ttf"),
        EditorFont("orbitron", "Orbitron", "Criativas", "fonts/orbitron.ttf"),
        EditorFont("special_elite", "Special Elite", "Criativas", "fonts/special_elite.ttf"),
        EditorFont("vt323", "VT323", "Criativas", "fonts/vt323.ttf"),
        EditorFont("chewy", "Chewy", "Criativas", "fonts/chewy.ttf"),
        EditorFont("shrikhand", "Shrikhand", "Criativas", "fonts/shrikhand.ttf"),
        EditorFont("boogaloo", "Boogaloo", "Criativas", "fonts/boogaloo.ttf"),
        EditorFont("jetbrains_mono", "JetBrains Mono", "Mono & Tech", "fonts/jetbrains_mono.ttf"),
        EditorFont("fira_code", "Fira Code", "Mono & Tech", "fonts/fira_code.ttf"),
        EditorFont("space_mono", "Space Mono", "Mono & Tech", "fonts/space_mono.ttf"),
        EditorFont("roboto_mono", "Roboto Mono", "Mono & Tech", "fonts/roboto_mono.ttf"),
        EditorFont("ibm_plex_mono", "IBM Plex Mono", "Mono & Tech", "fonts/ibm_plex_mono.ttf"),
        EditorFont("source_code_pro", "Source Code Pro", "Mono & Tech", "fonts/source_code_pro.ttf"),
    )

    private val byId: Map<String, EditorFont> = allFonts.associateBy { it.id }
    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val fontFamilyCache = ConcurrentHashMap<String, FontFamily>()

    fun findById(id: String): EditorFont = byId[id] ?: allFonts.first()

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
