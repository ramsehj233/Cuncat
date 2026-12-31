// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray

/**
 * Loads the 110+ bundled open-source fonts from `assets/fonts/manifest.json`
 * and caches Android Typefaces / Compose FontFamilies so the Android Font Picker
 * renders every font in its genuine typeface, matching the Rust title painter.
 */
object FontCatalog {
    data class Entry(val family: String, val assetFile: String)

    @Volatile private var cachedEntries: List<Entry>? = null
    private val typefaces = ConcurrentHashMap<String, Typeface>()
    private val composeFamilies = ConcurrentHashMap<String, FontFamily>()

    fun entries(context: Context): List<Entry> {
        cachedEntries?.let { return it }
        val loaded = try {
            val raw = context.assets.open("fonts/manifest.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val family = obj.optString("family")
                    val file = obj.optString("file")
                    if (family.isNotBlank() && file.isNotBlank()) add(Entry(family, file))
                }
            }
        } catch (_: Exception) {
            listOf(Entry("Hanken Grotesk", "HankenGrotesk-Regular.ttf"))
        }
        cachedEntries = loaded
        return loaded
    }

    fun familyNames(context: Context): List<String> = entries(context).map { it.family }

    fun typeface(context: Context, family: String): Typeface? {
        val key = family.trim().lowercase()
        typefaces[key]?.let { return it }
        val match = entries(context).firstOrNull { it.family.equals(family.trim(), ignoreCase = true) } ?: return null
        return try {
            val tf = Typeface.createFromAsset(context.assets, "fonts/${match.assetFile}")
            typefaces[key] = tf
            tf
        } catch (_: Exception) {
            null
        }
    }

    fun fontFamily(context: Context, family: String): FontFamily {
        val key = family.trim().lowercase()
        composeFamilies[key]?.let { return it }
        val tf = typeface(context, family) ?: return FontFamily.SansSerif
        return FontFamily(androidx.compose.ui.text.font.Typeface(tf)).also { composeFamilies[key] = it }
    }
}

/** One ready-to-apply CapCut-style text template. */
data class TextTemplate(
    val id: String,
    val name: String,
    val sample: String,
    val fontFamily: String,
    val fontWeight: Double = 700.0,
    val fontSize: Double = 0.09,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val textCase: String = "original",
    val align: String = "center",
    val color: String = "#ffffff",
    val opacity: Double = 1.0,
    val shadow: Boolean = true,
    val strokeWidth: Double = 0.0,
    val strokeColor: String = "#000000",
    val background: String = "",
    val backgroundRadius: Double = 0.015,
)

/** 54 curated CapCut-style text templates (including 30 Pro signatures) using verified bundled fonts. */
val TEXT_TEMPLATES = listOf(
    TextTemplate("concat.pro-netflix-red", "Cinema Red", "CINEMA", "Bebas Neue", 700.0, 0.125, textCase = "upper", color = "#e50914", strokeWidth = 0.012, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.pro-tiktok-glow", "TikTok Glow", "TREND", "Bricolage Grotesque", 800.0, 0.10, color = "#ffffff", strokeWidth = 0.016, strokeColor = "#ff0050", shadow = true),
    TextTemplate("concat.pro-golden-script", "Golden Script", "Luxury", "Great Vibes", 400.0, 0.12, color = "#ffd76b", strokeWidth = 0.008, strokeColor = "#3a2200", shadow = true),
    TextTemplate("concat.pro-cyber-glitch", "Cyber Glitch", "CYBER", "Audiowide", 400.0, 0.095, textCase = "upper", color = "#00ffa6", strokeWidth = 0.010, strokeColor = "#140033", background = "#09061acc", backgroundRadius = 0.012, shadow = true),
    TextTemplate("concat.pro-kpop-pastel", "Pastel Dream", "Dream", "Comfortaa", 700.0, 0.088, color = "#ffd6f3", strokeWidth = 0.012, strokeColor = "#7a297b", shadow = true),
    TextTemplate("concat.pro-doc-clean", "Dokumenter", "STORY", "DM Sans", 700.0, 0.068, align = "left", color = "#f4f6fa", background = "#0b0e14d6", backgroundRadius = 0.014, shadow = false),
    TextTemplate("concat.pro-newspaper", "Headline Berita", "BREAKING", "Playfair Display SC", 700.0, 0.085, textCase = "upper", color = "#141414", background = "#f5efe0f2", backgroundRadius = 0.008, shadow = false),
    TextTemplate("concat.pro-typewriter", "Mesin Ketik", "Chapter 1", "Special Elite", 400.0, 0.082, color = "#f2ece1", background = "#1a1612cc", backgroundRadius = 0.012, shadow = true),
    TextTemplate("concat.pro-gothic-dark", "Gothic Dark", "Shadow", "UnifrakturMaguntia", 400.0, 0.115, color = "#e6e6eb", strokeWidth = 0.012, strokeColor = "#4a0018", shadow = true),
    TextTemplate("concat.pro-retro-arcade", "Pixel Retro", "GAME ON", "Silkscreen", 400.0, 0.078, textCase = "upper", color = "#ffe600", strokeWidth = 0.010, strokeColor = "#1b0b42", background = "#11062bd9", backgroundRadius = 0.010, shadow = true),
    TextTemplate("concat.pro-urban-graffiti", "Graffiti Pop", "STREET!", "Bungee", 400.0, 0.105, textCase = "upper", color = "#ff5500", strokeWidth = 0.015, strokeColor = "#ffffff", shadow = true),
    TextTemplate("concat.pro-brush-vlog", "Brush Vlog", "Holiday", "Kaushan Script", 400.0, 0.108, color = "#fff4d9", strokeWidth = 0.009, strokeColor = "#26180a", shadow = true),
    TextTemplate("concat.pro-handwrite", "Catatan Tangan", "My Notes", "Caveat Brush", 400.0, 0.105, color = "#ffffff", strokeWidth = 0.010, strokeColor = "#1e2a3a", shadow = true),
    TextTemplate("concat.pro-sport-pro", "Sport Arena", "CHAMPION", "Teko", 700.0, 0.125, textCase = "upper", color = "#c8ff00", strokeWidth = 0.012, strokeColor = "#0a0c10", background = "#0d1117d6", backgroundRadius = 0.010, shadow = true),
    TextTemplate("concat.pro-minimal-serif", "Elegan Serif", "Aesthetic", "Instrument Serif", 400.0, 0.11, italic = true, color = "#faf5eb", shadow = true),
    TextTemplate("concat.pro-bold-slab", "Poster Tebal", "BIG DEAL", "Alfa Slab One", 400.0, 0.105, textCase = "upper", color = "#ffdd00", strokeWidth = 0.015, strokeColor = "#1a0d00", shadow = true),
    TextTemplate("concat.pro-tokyo-neon", "Tokyo Neon", "TOKYO", "Zen Tokyo Zoo", 400.0, 0.115, textCase = "upper", color = "#ff36ab", strokeWidth = 0.010, strokeColor = "#0a0024", shadow = true),
    TextTemplate("concat.pro-gamer-hud", "Gamer HUD", "VICTORY", "Black Ops One", 400.0, 0.105, textCase = "upper", color = "#39ff14", strokeWidth = 0.010, strokeColor = "#061a06", background = "#040d06cc", backgroundRadius = 0.012, shadow = true),
    TextTemplate("concat.pro-comic-bubble", "Komik Lucu", "WHOA!", "Luckiest Guy", 400.0, 0.115, textCase = "upper", color = "#00e5ff", strokeWidth = 0.016, strokeColor = "#0a0a18", shadow = true),
    TextTemplate("concat.pro-editorial-mag", "Majalah Pro", "FEATURE", "Yeseva One", 400.0, 0.10, textCase = "upper", color = "#ffffff", background = "#1a1218cc", backgroundRadius = 0.016, shadow = true),
    TextTemplate("concat.capcut-viral-yellow", "Viral Kuning", "VIRAL", "Archivo Black", 900.0, 0.115, textCase = "upper", color = "#ffe600", strokeWidth = 0.018, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.capcut-gold-foil", "CapCut Gold", "ROYAL", "Cinzel Decorative", 700.0, 0.105, textCase = "upper", color = "#f6d365", strokeWidth = 0.008, strokeColor = "#5a3b00", shadow = true),
    TextTemplate("concat.capcut-podcast-pop", "Podcast Pop", "PODCAST", "Plus Jakarta Sans", 700.0, 0.072, textCase = "upper", color = "#0a0c10", background = "#c8ff2ee8", backgroundRadius = 0.022, shadow = false),
    TextTemplate("concat.capcut-vogue-lux", "Vogue Luxury", "ÉLITE", "Bodoni Moda", 700.0, 0.115, italic = true, color = "#fff8ee", shadow = true),
    TextTemplate("concat.capcut-esports-cyber", "Cyber Esports", "MVP", "Chakra Petch", 700.0, 0.105, textCase = "upper", color = "#00f0ff", strokeWidth = 0.012, strokeColor = "#0a1026", background = "#091024cc", backgroundRadius = 0.012, shadow = true),
    TextTemplate("concat.capcut-reel-clean", "Reels Clean", "Daily", "Urbanist", 700.0, 0.078, color = "#ffffff", background = "#12141ac8", backgroundRadius = 0.026, shadow = false),
    TextTemplate("concat.capcut-anime-shock", "Anime Impact", "BOOM!", "Passion One", 700.0, 0.135, textCase = "upper", color = "#ffffff", strokeWidth = 0.018, strokeColor = "#ff1744", shadow = true),
    TextTemplate("concat.capcut-horror-drip", "Horror Night", "SCARY", "Creepster", 400.0, 0.125, textCase = "upper", color = "#ff2438", strokeWidth = 0.012, strokeColor = "#120000", shadow = true),
    TextTemplate("concat.capcut-vintage-film", "Vintage Film", "1998", "Cormorant Garamond", 700.0, 0.095, italic = true, color = "#f5e6c8", shadow = true),
    TextTemplate("concat.capcut-street-hype", "Street Hype", "HYPE", "Unbounded", 700.0, 0.098, textCase = "upper", color = "#ff7b00", strokeWidth = 0.014, strokeColor = "#ffffff", shadow = true),
    TextTemplate("concat.youtube-bold", "YouTube Bold", "WATCH", "Montserrat", 900.0, 0.11, textCase = "upper", color = "#ffe01b", strokeWidth = 0.016, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.neon-cyan", "Neon Cyan", "NEON", "Orbitron", 700.0, 0.10, textCase = "upper", color = "#00f5ff", strokeWidth = 0.010, strokeColor = "#003866", shadow = true),
    TextTemplate("concat.cinematic-gold", "Cinematic Gold", "CINEMA", "Cinzel", 600.0, 0.10, textCase = "upper", color = "#f2cf7e", shadow = true),
    TextTemplate("concat.vlog-clean", "Vlog Clean", "Vlog", "Poppins", 700.0, 0.07, color = "#ffffff", background = "#0e1015b8", backgroundRadius = 0.022, shadow = false),
    TextTemplate("concat.news-ticker", "Breaking News", "NEWS", "Oswald", 700.0, 0.07, textCase = "upper", align = "left", color = "#ffffff", background = "#d91e2ae8", backgroundRadius = 0.008, shadow = false),
    TextTemplate("concat.luxury-serif", "Luxury Serif", "Vogue", "Playfair Display", 400.0, 0.115, color = "#faf6ee", shadow = true),
    TextTemplate("concat.aesthetic-script", "Aesthetic", "Golden", "Dancing Script", 400.0, 0.11, color = "#ffe6eb", shadow = true),
    TextTemplate("concat.gaming-arcade", "Arcade", "LVL UP", "Press Start 2P", 400.0, 0.07, textCase = "upper", color = "#6bff2b", strokeWidth = 0.012, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.pop-pink", "Pop Pink", "OMG!", "Lilita One", 400.0, 0.12, color = "#ff4da6", strokeWidth = 0.014, strokeColor = "#ffffff", shadow = true),
    TextTemplate("concat.minimal-quote", "Quote", "Minimal", "Lora", 400.0, 0.075, italic = true, color = "#f4f4f6", background = "#111318a8", backgroundRadius = 0.018, shadow = false),
    TextTemplate("concat.street-bold", "Street Bold", "STREET", "Russo One", 400.0, 0.105, textCase = "upper", color = "#ff6b1a", strokeWidth = 0.013, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.retro-neon", "Retro 80s", "RETRO", "Monoton", 400.0, 0.095, textCase = "upper", color = "#ff3df5", shadow = true),
    TextTemplate("concat.impact", "Impact", "IMPACT", "Anton", 400.0, 0.14, textCase = "upper", color = "#ffffff", strokeWidth = 0.012, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.bold-caption", "Bold Caption", "Caption", "Montserrat", 900.0, 0.075, color = "#ffffff", strokeWidth = 0.012, strokeColor = "#000000", shadow = true),
    TextTemplate("concat.lower-third", "Lower Third", "Name", "Hanken Grotesk", 600.0, 0.055, align = "left", color = "#10160a", background = "#c6f432", backgroundRadius = 0.012, shadow = false),
    TextTemplate("concat.comic", "Comic Pop", "BOOM!", "Bangers", 400.0, 0.13, textCase = "upper", color = "#ffe600", strokeWidth = 0.015, strokeColor = "#e60026", shadow = true),
    TextTemplate("concat.marker", "Marker", "Notes", "Permanent Marker", 400.0, 0.095, color = "#ffffff", shadow = true),
    TextTemplate("concat.poster", "Poster", "POSTER", "Bebas Neue", 400.0, 0.13, textCase = "upper", color = "#f7f7f7", shadow = true),
    TextTemplate("concat.editorial", "Editorial", "Story", "DM Serif Display", 400.0, 0.11, italic = true, color = "#fff4e0", shadow = true),
    TextTemplate("concat.fashion", "Fashion", "STYLE", "Abril Fatface", 400.0, 0.11, textCase = "upper", color = "#ffffff", shadow = true),
    TextTemplate("concat.diner", "Diner", "Classic", "Pacifico", 400.0, 0.10, color = "#ffcf70", strokeWidth = 0.008, strokeColor = "#4a1c00", shadow = true),
    TextTemplate("concat.tech", "Cyber Tech", "SYSTEM", "Space Grotesk", 700.0, 0.085, textCase = "upper", color = "#cbf53f", background = "#0a0d12d8", backgroundRadius = 0.010, shadow = false),
    TextTemplate("concat.code", "Terminal", "code()", "JetBrains Mono", 400.0, 0.068, color = "#50fa7b", background = "#181a24e0", backgroundRadius = 0.012, shadow = false),
    TextTemplate("concat.clean", "Clean Subtitle", "Subtitle", "Inter", 600.0, 0.06, color = "#ffffff", background = "#00000090", backgroundRadius = 0.014, shadow = false),
)
