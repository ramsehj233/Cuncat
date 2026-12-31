// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

package app.concat.editor.ui.editor

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Four top-level asset categories supported by the Online Asset Browser. */
enum class OnlineCategory { Sfx, GreenScreen, GifSticker, NcsMusic }

/** How a downloaded online asset is placed onto the timeline. */
enum class OnlineMediaKind { Audio, VideoOverlay, AnimatedOverlay }

/** One searchable/previewable/downloadable online asset item. */
data class OnlineAssetItem(
    val id: String,
    val title: String,
    val author: String,
    val durationSec: Double?,
    val previewUrl: String,
    val downloadUrl: String,
    val thumbnailUrl: String? = null,
    val fileExtension: String,
    val category: OnlineCategory,
    val mediaKind: OnlineMediaKind,
    val providerName: String,
    val attributionText: String? = null,
)

/** Search response returned by any [OnlineAssetProvider]. */
data class OnlineSearchResult(
    val items: List<OnlineAssetItem>,
    val notice: String? = null,
    val missingKeyProvider: String? = null,
)

/** User-configured API keys and optional custom catalog JSON URL. */
data class OnlineSourceConfig(
    val freesoundKey: String = "",
    val pixabayKey: String = "",
    val pexelsKey: String = "",
    val giphyKey: String = "",
    val tenorKey: String = "",
    val customCatalogUrl: String = "",
)

/** Persists online provider API keys and custom JSON catalog URL cleanly in SharedPreferences. */
object OnlineSourcePrefs {
    private const val PREFS = "cuncat_online_sources"
    private const val K_FREESOUND = "freesound_key"
    private const val K_PIXABAY = "pixabay_key"
    private const val K_PEXELS = "pexels_key"
    private const val K_GIPHY = "giphy_key"
    private const val K_TENOR = "tenor_key"
    private const val K_CUSTOM = "custom_catalog_url"

    fun load(context: Context): OnlineSourceConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return OnlineSourceConfig(
            freesoundKey = p.getString(K_FREESOUND, "").orEmpty(),
            pixabayKey = p.getString(K_PIXABAY, "").orEmpty(),
            pexelsKey = p.getString(K_PEXELS, "").orEmpty(),
            giphyKey = p.getString(K_GIPHY, "").orEmpty(),
            tenorKey = p.getString(K_TENOR, "").orEmpty(),
            customCatalogUrl = p.getString(K_CUSTOM, "").orEmpty(),
        )
    }

    fun save(context: Context, cfg: OnlineSourceConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_FREESOUND, cfg.freesoundKey.trim())
            .putString(K_PIXABAY, cfg.pixabayKey.trim())
            .putString(K_PEXELS, cfg.pexelsKey.trim())
            .putString(K_GIPHY, cfg.giphyKey.trim())
            .putString(K_TENOR, cfg.tenorKey.trim())
            .putString(K_CUSTOM, cfg.customCatalogUrl.trim())
            .apply()
    }
}

/** Modular provider abstraction so any web catalog can be swapped or added cleanly. */
interface OnlineAssetProvider {
    val id: String
    val displayName: String
    val category: OnlineCategory
    suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult
}

/** Registry of all providers per category in exact UI switcher order. */
object OnlineProviderRegistry {
    val sfxProviders: List<OnlineAssetProvider> = listOf(
        FreesoundSfxProvider,
        MyInstantsProvider,
        MixkitSfxProvider,
        PixabaySfxProvider,
        CustomCatalogProvider(OnlineCategory.Sfx),
    )

    val greenScreenProviders: List<OnlineAssetProvider> = listOf(
        PixabayVideoProvider,
        PexelsVideoProvider,
        CustomCatalogProvider(OnlineCategory.GreenScreen),
    )

    val gifStickerProviders: List<OnlineAssetProvider> = listOf(
        GiphyProvider,
        TenorProvider,
        CustomCatalogProvider(OnlineCategory.GifSticker),
    )

    val musicProviders: List<OnlineAssetProvider> = listOf(
        NcsMusicProvider,
        PixabayMusicProvider,
        FreeMusicArchiveProvider,
        CustomCatalogProvider(OnlineCategory.NcsMusic),
    )

    fun providersFor(category: OnlineCategory): List<OnlineAssetProvider> = when (category) {
        OnlineCategory.Sfx -> sfxProviders
        OnlineCategory.GreenScreen -> greenScreenProviders
        OnlineCategory.GifSticker -> gifStickerProviders
        OnlineCategory.NcsMusic -> musicProviders
    }
}

/** Shared lightweight HTTP client helpers running strictly on [Dispatchers.IO]. */
internal object OnlineHttp {
    const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val CONNECT_MS = 10_000
    private const val READ_MS = 14_000

    fun encode(q: String): String = URLEncoder.encode(q.trim(), "UTF-8")

    suspend fun getText(urlStr: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_MS
            readTimeout = READ_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Accept", "application/json, text/html;q=0.9, */*;q=0.8")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9,id;q=0.8")
            for ((k, v) in headers) setRequestProperty(k, v)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                // Cap page reads at 1.5 MiB so huge HTML pages never spike mobile RAM.
                val sb = StringBuilder()
                val buf = CharArray(8192)
                var total = 0
                while (total < 1_500_000) {
                    val read = reader.read(buf)
                    if (read <= 0) break
                    sb.append(buf, 0, read)
                    total += read
                }
                sb.toString()
            }
        } finally {
            conn.disconnect()
        }
    }

    fun unescapeHtml(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

// ── 1. Sound Effect (SFX) Providers ───────────────────────────────────────────────────────────────

private object FreesoundSfxProvider : OnlineAssetProvider {
    override val id = "freesound"
    override val displayName = "Freesound"
    override val category = OnlineCategory.Sfx

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.freesoundKey.isBlank()) {
            val fallback = CustomCatalogProvider(OnlineCategory.Sfx).search(query, subTab, config)
            return fallback.copy(
                missingKeyProvider = displayName,
                notice = "Masukkan API Key Freesound di ikon Pengaturan (⚙) untuk mencari ribuan SFX, atau gunakan MyInstants / Katalog Kustom.",
            )
        }
        val q = query.trim().ifBlank { "whoosh" }
        val url = "https://freesound.org/apiv2/search/text/?query=${OnlineHttp.encode(q)}" +
            "&fields=id,name,username,duration,previews&page_size=24&token=${OnlineHttp.encode(config.freesoundKey)}"
        return runCatching {
            val root = JSONObject(OnlineHttp.getText(url))
            val results = root.optJSONArray("results") ?: JSONArray()
            val items = buildList {
                for (i in 0 until results.length()) {
                    val obj = results.optJSONObject(i) ?: continue
                    val previews = obj.optJSONObject("previews")
                    val mp3 = previews?.optString("preview-hq-mp3").orEmpty()
                        .ifBlank { previews?.optString("preview-lq-mp3").orEmpty() }
                    if (mp3.isBlank()) continue
                    val fid = obj.optString("id", "$i")
                    add(
                        OnlineAssetItem(
                            id = "fs_$fid",
                            title = obj.optString("name", "SFX #$fid").trim(),
                            author = obj.optString("username", "Freesound"),
                            durationSec = obj.optDouble("duration", -1.0).takeIf { it > 0.0 },
                            previewUrl = mp3,
                            downloadUrl = mp3,
                            fileExtension = "mp3",
                            category = OnlineCategory.Sfx,
                            mediaKind = OnlineMediaKind.Audio,
                            providerName = displayName,
                        ),
                    )
                }
            }
            OnlineSearchResult(items = items)
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Freesound tidak dapat diakses (${err.message ?: "error jaringan"}). Periksa API Key atau coba MyInstants.",
            )
        }
    }
}

/**
 * MyInstants SFX provider: queries MyInstants search/trending pages off the UI thread
 * with a standard browser User-Agent and safely extracts sound titles + direct `.mp3` links.
 */
private object MyInstantsProvider : OnlineAssetProvider {
    override val id = "myinstants"
    override val displayName = "MyInstants"
    override val category = OnlineCategory.Sfx

    private val INSTANT_BLOCK = Regex(
        """class=["']instant["'][\s\S]{0,1800}?play\(\s*['"]([^'"]+\.mp3)['"]""",
        RegexOption.IGNORE_CASE,
    )
    private val PLAY_LINK_PAIR = Regex(
        """play\(\s*['"]([^'"]+\.mp3)['"][\s\S]{0,900}?class=["'][^"']*instant-link[^"']*["'][^>]*>([\s\S]{1,140}?)</a>""",
        RegexOption.IGNORE_CASE,
    )
    private val ANY_MP3_PLAY = Regex(
        """play\(\s*['"]([^'"]+\.mp3)['"]""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = query.trim()
        val url = if (q.isEmpty()) {
            "https://www.myinstants.com/en/index/id/"
        } else {
            "https://www.myinstants.com/en/search/?name=${OnlineHttp.encode(q)}"
        }
        return runCatching {
            val html = OnlineHttp.getText(
                url,
                headers = mapOf("Referer" to "https://www.myinstants.com/"),
            )
            val parsed = parseMyInstantsHtml(html)
            if (parsed.isEmpty()) {
                OnlineSearchResult(
                    items = emptyList(),
                    notice = "Tidak ada tombol suara ditemukan di MyInstants untuk \"$q\". Coba kata kunci lain (Meme, Vine Boom, Bruh) atau ganti sumber.",
                )
            } else {
                OnlineSearchResult(items = parsed)
            }
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "MyInstants sedang tidak terjangkau (${err.message ?: "koneksi terputus"}). Coba lagi atau beralih ke Mixkit / Katalog Kustom.",
            )
        }
    }

    private fun parseMyInstantsHtml(html: String): List<OnlineAssetItem> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<OnlineAssetItem>(32)

        fun normalizeUrl(raw: String): String {
            val clean = raw.trim()
            return when {
                clean.startsWith("http://") || clean.startsWith("https://") -> clean
                clean.startsWith("//") -> "https:$clean"
                clean.startsWith("/") -> "https://www.myinstants.com$clean"
                else -> "https://www.myinstants.com/$clean"
            }
        }

        fun titleFromMp3(mp3Url: String): String {
            val base = mp3Url.substringAfterLast('/').substringBeforeLast('.')
            return base.replace('-', ' ').replace('_', ' ').replace(Regex("\\s+"), " ").trim()
                .replaceFirstChar { it.uppercase() }
                .ifBlank { "MyInstants SFX" }
        }

        // Primary extraction: pair play('...mp3') with its sibling <a class="instant-link">Title</a>
        for (m in PLAY_LINK_PAIR.findAll(html)) {
            val fullUrl = normalizeUrl(m.groupValues[1])
            if (!seen.add(fullUrl)) continue
            val title = OnlineHttp.unescapeHtml(m.groupValues[2]).ifBlank { titleFromMp3(fullUrl) }
            val slug = fullUrl.substringAfterLast('/').substringBeforeLast('.').take(40)
            out += OnlineAssetItem(
                id = "mi_${slug}_${out.size}",
                title = title,
                author = "MyInstants",
                durationSec = null,
                previewUrl = fullUrl,
                downloadUrl = fullUrl,
                fileExtension = "mp3",
                category = OnlineCategory.Sfx,
                mediaKind = OnlineMediaKind.Audio,
                providerName = displayName,
            )
            if (out.size >= 30) return out
        }

        // Fallback extraction if MyInstants changes link CSS class names
        if (out.isEmpty()) {
            val matches = INSTANT_BLOCK.findAll(html).map { it.groupValues[1] }.ifEmpty {
                ANY_MP3_PLAY.findAll(html).map { it.groupValues[1] }
            }
            for (raw in matches) {
                val fullUrl = normalizeUrl(raw)
                if (!seen.add(fullUrl)) continue
                val title = titleFromMp3(fullUrl)
                val slug = fullUrl.substringAfterLast('/').substringBeforeLast('.').take(40)
                out += OnlineAssetItem(
                    id = "mi_${slug}_${out.size}",
                    title = title,
                    author = "MyInstants",
                    durationSec = null,
                    previewUrl = fullUrl,
                    downloadUrl = fullUrl,
                    fileExtension = "mp3",
                    category = OnlineCategory.Sfx,
                    mediaKind = OnlineMediaKind.Audio,
                    providerName = displayName,
                )
                if (out.size >= 30) break
            }
        }
        return out
    }
}

private object MixkitSfxProvider : OnlineAssetProvider {
    override val id = "mixkit"
    override val displayName = "Mixkit"
    override val category = OnlineCategory.Sfx

    private val MIXKIT_AUDIO = Regex(
        """https://assets\.mixkit\.co/active_storage/sfx/\d+/[^"'\\s]+\.(?:wav|mp3)""",
        RegexOption.IGNORE_CASE,
    )
    private val MIXKIT_ITEM_TITLE = Regex(
        """data-audio-player-preview-url-value=["'](https://assets\.mixkit\.co/[^"']+\.(?:wav|mp3))["'][\s\S]{0,600}?<h2[^>]*>([\s\S]{1,120}?)</h2>""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val slug = query.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val url = if (slug.isEmpty()) {
            "https://mixkit.co/free-sound-effects/"
        } else {
            "https://mixkit.co/free-sound-effects/$slug/"
        }
        return runCatching {
            val html = OnlineHttp.getText(url)
            val seen = LinkedHashSet<String>()
            val items = ArrayList<OnlineAssetItem>()
            for (m in MIXKIT_ITEM_TITLE.findAll(html)) {
                val audioUrl = m.groupValues[1]
                if (!seen.add(audioUrl)) continue
                val title = OnlineHttp.unescapeHtml(m.groupValues[2]).ifBlank { "Mixkit SFX" }
                val ext = if (audioUrl.endsWith(".mp3", ignoreCase = true)) "mp3" else "wav"
                items += OnlineAssetItem(
                    id = "mk_${items.size}_${audioUrl.hashCode()}",
                    title = title,
                    author = "Mixkit",
                    durationSec = null,
                    previewUrl = audioUrl,
                    downloadUrl = audioUrl,
                    fileExtension = ext,
                    category = OnlineCategory.Sfx,
                    mediaKind = OnlineMediaKind.Audio,
                    providerName = displayName,
                )
                if (items.size >= 24) break
            }
            if (items.isEmpty()) {
                for (m in MIXKIT_AUDIO.findAll(html)) {
                    val audioUrl = m.value
                    if (!seen.add(audioUrl)) continue
                    val ext = if (audioUrl.endsWith(".mp3", ignoreCase = true)) "mp3" else "wav"
                    val base = audioUrl.substringAfterLast('/').substringBeforeLast('.')
                        .replace('-', ' ').replaceFirstChar { it.uppercase() }
                    items += OnlineAssetItem(
                        id = "mk_${items.size}_${audioUrl.hashCode()}",
                        title = base.ifBlank { "Mixkit SFX ${items.size + 1}" },
                        author = "Mixkit",
                        durationSec = null,
                        previewUrl = audioUrl,
                        downloadUrl = audioUrl,
                        fileExtension = ext,
                        category = OnlineCategory.Sfx,
                        mediaKind = OnlineMediaKind.Audio,
                        providerName = displayName,
                    )
                    if (items.size >= 24) break
                }
            }
            if (items.isEmpty()) {
                OnlineSearchResult(
                    items = emptyList(),
                    notice = "Tidak ada hasil Mixkit untuk \"$query\". Coba MyInstants atau Freesound.",
                )
            } else {
                OnlineSearchResult(items = items)
            }
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Mixkit tidak dapat diakses (${err.message ?: "error jaringan"}). Coba MyInstants atau Katalog Kustom.",
            )
        }
    }
}

private object PixabaySfxProvider : OnlineAssetProvider {
    override val id = "pixabay_sfx"
    override val displayName = "Pixabay SFX"
    override val category = OnlineCategory.Sfx

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val fallback = CustomCatalogProvider(OnlineCategory.Sfx).search(query, subTab, config)
        return fallback.copy(
            missingKeyProvider = if (config.pixabayKey.isBlank()) displayName else null,
            notice = if (config.pixabayKey.isBlank()) {
                "API publik Pixabay hanya mencakup Video & Gambar. Masukkan URL Katalog JSON Kustom di Pengaturan (⚙) atau gunakan MyInstants / Freesound untuk SFX."
            } else {
                "Endpoint SFX Pixabay tidak dibuka di API publik. Menampilkan hasil dari Katalog Kustom — coba MyInstants / Freesound."
            },
        )
    }
}

// ── 2. Green Screen (Overlay Video) Providers ─────────────────────────────────────────────────────

private fun ensureGreenScreenQuery(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "green screen"
    val lower = trimmed.lowercase()
    return if ("green screen" in lower || "greenscreen" in lower || "chroma" in lower) {
        trimmed
    } else {
        "$trimmed green screen"
    }
}

private object PixabayVideoProvider : OnlineAssetProvider {
    override val id = "pixabay_video"
    override val displayName = "Pixabay Video"
    override val category = OnlineCategory.GreenScreen

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = ensureGreenScreenQuery(query)
        if (config.pixabayKey.isBlank()) {
            val fallback = CustomCatalogProvider(OnlineCategory.GreenScreen).search(q, subTab, config)
            return fallback.copy(
                missingKeyProvider = displayName,
                notice = "Isi Pixabay API Key (gratis di pixabay.com/api/docs) pada ikon Pengaturan (⚙) untuk mencari video Green Screen, atau gunakan Katalog Kustom.",
            )
        }
        val url = "https://pixabay.com/api/videos/?key=${OnlineHttp.encode(config.pixabayKey)}" +
            "&q=${OnlineHttp.encode(q)}&per_page=20&safesearch=true"
        return runCatching {
            val root = JSONObject(OnlineHttp.getText(url))
            val hits = root.optJSONArray("hits") ?: JSONArray()
            val items = buildList {
                for (i in 0 until hits.length()) {
                    val h = hits.optJSONObject(i) ?: continue
                    val videos = h.optJSONObject("videos") ?: continue
                    // Prefer lightweight 720p/540p (`small` or `medium`) for smooth mobile editing.
                    val chosen = videos.optJSONObject("small")?.takeIf { it.optString("url").isNotBlank() }
                        ?: videos.optJSONObject("medium")?.takeIf { it.optString("url").isNotBlank() }
                        ?: videos.optJSONObject("tiny")?.takeIf { it.optString("url").isNotBlank() }
                        ?: continue
                    val mp4 = chosen.optString("url")
                    val thumb = chosen.optString("thumbnail").ifBlank { null }
                    val tags = h.optString("tags", "Green Screen").split(',').firstOrNull()?.trim().orEmpty()
                    val vid = h.optString("id", "$i")
                    add(
                        OnlineAssetItem(
                            id = "pbv_$vid",
                            title = tags.replaceFirstChar { it.uppercase() }.ifBlank { "Green Screen #$vid" },
                            author = h.optString("user", "Pixabay"),
                            durationSec = h.optDouble("duration", -1.0).takeIf { it > 0.0 },
                            previewUrl = mp4,
                            downloadUrl = mp4,
                            thumbnailUrl = thumb,
                            fileExtension = "mp4",
                            category = OnlineCategory.GreenScreen,
                            mediaKind = OnlineMediaKind.VideoOverlay,
                            providerName = displayName,
                        ),
                    )
                }
            }
            OnlineSearchResult(items = items)
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Pixabay Video gagal dimuat (${err.message ?: "error jaringan"}). Periksa API Key di Pengaturan.",
            )
        }
    }
}

private object PexelsVideoProvider : OnlineAssetProvider {
    override val id = "pexels_video"
    override val displayName = "Pexels Video"
    override val category = OnlineCategory.GreenScreen

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = ensureGreenScreenQuery(query)
        if (config.pexelsKey.isBlank()) {
            val fallback = CustomCatalogProvider(OnlineCategory.GreenScreen).search(q, subTab, config)
            return fallback.copy(
                missingKeyProvider = displayName,
                notice = "Isi Pexels API Key (gratis di pexels.com/api) pada ikon Pengaturan (⚙) untuk mencari Green Screen Pexels, atau gunakan Katalog Kustom.",
            )
        }
        val url = "https://api.pexels.com/videos/search?query=${OnlineHttp.encode(q)}&per_page=20"
        return runCatching {
            val root = JSONObject(OnlineHttp.getText(url, headers = mapOf("Authorization" to config.pexelsKey)))
            val videos = root.optJSONArray("videos") ?: JSONArray()
            val items = buildList {
                for (i in 0 until videos.length()) {
                    val v = videos.optJSONObject(i) ?: continue
                    val files = v.optJSONArray("video_files") ?: continue
                    var bestUrl = ""
                    var bestDiff = Int.MAX_VALUE
                    for (j in 0 until files.length()) {
                        val f = files.optJSONObject(j) ?: continue
                        if (!f.optString("file_type").contains("mp4", ignoreCase = true)) continue
                        val link = f.optString("link")
                        if (link.isBlank()) continue
                        val h = f.optInt("height", 720)
                        val diff = kotlin.math.abs(h - 720)
                        if (diff < bestDiff) {
                            bestDiff = diff
                            bestUrl = link
                        }
                    }
                    if (bestUrl.isBlank()) continue
                    val vid = v.optString("id", "$i")
                    val user = v.optJSONObject("user")?.optString("name").orEmpty().ifBlank { "Pexels" }
                    add(
                        OnlineAssetItem(
                            id = "pxv_$vid",
                            title = "$q #$vid",
                            author = user,
                            durationSec = v.optDouble("duration", -1.0).takeIf { it > 0.0 },
                            previewUrl = bestUrl,
                            downloadUrl = bestUrl,
                            thumbnailUrl = v.optString("image").ifBlank { null },
                            fileExtension = "mp4",
                            category = OnlineCategory.GreenScreen,
                            mediaKind = OnlineMediaKind.VideoOverlay,
                            providerName = displayName,
                        ),
                    )
                }
            }
            OnlineSearchResult(items = items)
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Pexels Video gagal dimuat (${err.message ?: "error jaringan"}). Periksa API Key di Pengaturan.",
            )
        }
    }
}

// ── 3. GIF & Stiker Animasi Providers ─────────────────────────────────────────────────────────────

private object GiphyProvider : OnlineAssetProvider {
    override val id = "giphy"
    override val displayName = "GIPHY"
    override val category = OnlineCategory.GifSticker

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.giphyKey.isBlank()) {
            val fallback = CustomCatalogProvider(OnlineCategory.GifSticker).search(query, subTab, config)
            return fallback.copy(
                missingKeyProvider = displayName,
                notice = "Isi GIPHY API Key (gratis di developers.giphy.com) pada ikon Pengaturan (⚙) untuk memuat GIF & Stiker GIPHY, atau gunakan Katalog Kustom.",
            )
        }
        val kind = if (subTab == "sticker") "stickers" else "gifs"
        val q = query.trim()
        val url = if (q.isEmpty() || q.equals("trending", ignoreCase = true)) {
            "https://api.giphy.com/v1/$kind/trending?api_key=${OnlineHttp.encode(config.giphyKey)}&limit=24&rating=g"
        } else {
            "https://api.giphy.com/v1/$kind/search?api_key=${OnlineHttp.encode(config.giphyKey)}&q=${OnlineHttp.encode(q)}&limit=24&rating=g"
        }
        return runCatching {
            val root = JSONObject(OnlineHttp.getText(url))
            val data = root.optJSONArray("data") ?: JSONArray()
            val items = buildList {
                for (i in 0 until data.length()) {
                    val obj = data.optJSONObject(i) ?: continue
                    val images = obj.optJSONObject("images") ?: continue
                    val fixed = images.optJSONObject("fixed_height")
                    val orig = images.optJSONObject("original")
                    val mp4 = fixed?.optString("mp4").orEmpty().ifBlank { orig?.optString("mp4").orEmpty() }
                    val gif = fixed?.optString("url").orEmpty().ifBlank { orig?.optString("url").orEmpty() }
                    val chosen = mp4.ifBlank { gif }
                    if (chosen.isBlank()) continue
                    val ext = if (mp4.isNotBlank()) "mp4" else "gif"
                    val thumb = images.optJSONObject("fixed_height_still")?.optString("url").orEmpty()
                        .ifBlank { images.optJSONObject("480w_still")?.optString("url").orEmpty() }
                        .ifBlank { null }
                    val gid = obj.optString("id", "$i")
                    add(
                        OnlineAssetItem(
                            id = "gp_$gid",
                            title = obj.optString("title").ifBlank { "GIPHY ${if (kind == "stickers") "Stiker" else "GIF"}" },
                            author = obj.optString("username").ifBlank { "GIPHY" },
                            durationSec = null,
                            previewUrl = chosen,
                            downloadUrl = chosen,
                            thumbnailUrl = thumb,
                            fileExtension = ext,
                            category = OnlineCategory.GifSticker,
                            mediaKind = OnlineMediaKind.AnimatedOverlay,
                            providerName = displayName,
                        ),
                    )
                }
            }
            OnlineSearchResult(items = items)
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "GIPHY gagal dimuat (${err.message ?: "error jaringan"}). Periksa API Key di Pengaturan.",
            )
        }
    }
}

private object TenorProvider : OnlineAssetProvider {
    override val id = "tenor"
    override val displayName = "Tenor"
    override val category = OnlineCategory.GifSticker

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.tenorKey.isBlank()) {
            val fallback = CustomCatalogProvider(OnlineCategory.GifSticker).search(query, subTab, config)
            return fallback.copy(
                missingKeyProvider = displayName,
                notice = "Isi Tenor API Key (gratis di developers.google.com/tenor) pada ikon Pengaturan (⚙) untuk mencari GIF & Stiker Tenor, atau gunakan Katalog Kustom.",
            )
        }
        val q = query.trim()
        val filter = if (subTab == "sticker") "&searchfilter=sticker" else ""
        val url = if (q.isEmpty() || q.equals("trending", ignoreCase = true)) {
            "https://tenor.googleapis.com/v2/featured?key=${OnlineHttp.encode(config.tenorKey)}&limit=24$filter"
        } else {
            "https://tenor.googleapis.com/v2/search?key=${OnlineHttp.encode(config.tenorKey)}&q=${OnlineHttp.encode(q)}&limit=24$filter"
        }
        return runCatching {
            val root = JSONObject(OnlineHttp.getText(url))
            val results = root.optJSONArray("results") ?: JSONArray()
            val items = buildList {
                for (i in 0 until results.length()) {
                    val obj = results.optJSONObject(i) ?: continue
                    val formats = obj.optJSONObject("media_formats") ?: continue
                    val mp4 = formats.optJSONObject("mp4")?.optString("url").orEmpty()
                        .ifBlank { formats.optJSONObject("tinymp4")?.optString("url").orEmpty() }
                    val gif = formats.optJSONObject("gif")?.optString("url").orEmpty()
                        .ifBlank { formats.optJSONObject("tinygif")?.optString("url").orEmpty() }
                    val chosen = mp4.ifBlank { gif }
                    if (chosen.isBlank()) continue
                    val ext = if (mp4.isNotBlank()) "mp4" else "gif"
                    val thumb = formats.optJSONObject("tinygifpreview")?.optString("url").orEmpty()
                        .ifBlank { formats.optJSONObject("gifpreview")?.optString("url").orEmpty() }
                        .ifBlank { null }
                    val tid = obj.optString("id", "$i")
                    add(
                        OnlineAssetItem(
                            id = "tn_$tid",
                            title = obj.optString("content_description").ifBlank { "Tenor #$tid" },
                            author = "Tenor",
                            durationSec = null,
                            previewUrl = chosen,
                            downloadUrl = chosen,
                            thumbnailUrl = thumb,
                            fileExtension = ext,
                            category = OnlineCategory.GifSticker,
                            mediaKind = OnlineMediaKind.AnimatedOverlay,
                            providerName = displayName,
                        ),
                    )
                }
            }
            OnlineSearchResult(items = items)
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Tenor gagal dimuat (${err.message ?: "error jaringan"}). Periksa API Key di Pengaturan.",
            )
        }
    }
}

// ── 4. NCS Music / Musik Bebas Royalti Providers ──────────────────────────────────────────────────

private object NcsMusicProvider : OnlineAssetProvider {
    override val id = "ncs"
    override val displayName = "NCS"
    override val category = OnlineCategory.NcsMusic

    private val NCS_TRACK_BTN = Regex(
        """data-url=["'](https://[^"']+\.mp3[^"']*)["'][^>]*data-track=["']([^"']+)["'][^>]*data-artist=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val NCS_ALT_BTN = Regex(
        """data-track=["']([^"']+)["'][^>]*data-artist=["']([^"']+)["'][^>]*data-url=["'](https://[^"']+\.mp3[^"']*)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val NCS_GENERIC_MP3 = Regex(
        """https://ncsmusic\.s3\.eu-west-1\.amazonaws\.com/tracks/[^"'\\s]+\.mp3""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = query.trim()
        val url = if (q.isEmpty()) {
            "https://ncs.io/music"
        } else {
            "https://ncs.io/music-search?q=${OnlineHttp.encode(q)}"
        }
        return runCatching {
            val html = OnlineHttp.getText(url, headers = mapOf("Referer" to "https://ncs.io/"))
            val seen = LinkedHashSet<String>()
            val items = ArrayList<OnlineAssetItem>()

            fun addNcs(mp3: String, rawTitle: String, rawArtist: String) {
                if (!seen.add(mp3)) return
                val title = OnlineHttp.unescapeHtml(rawTitle).ifBlank { "NCS Track" }
                val artist = OnlineHttp.unescapeHtml(rawArtist).ifBlank { "NoCopyrightSounds" }
                val credit = "Track: $artist - $title [NCS Release]\nMusic provided by NoCopyrightSounds.\nFree Download / Stream: https://ncs.io/"
                items += OnlineAssetItem(
                    id = "ncs_${mp3.hashCode()}",
                    title = title,
                    author = artist,
                    durationSec = null,
                    previewUrl = mp3,
                    downloadUrl = mp3,
                    fileExtension = "mp3",
                    category = OnlineCategory.NcsMusic,
                    mediaKind = OnlineMediaKind.Audio,
                    providerName = "NCS",
                    attributionText = credit,
                )
            }

            for (m in NCS_TRACK_BTN.findAll(html)) {
                addNcs(m.groupValues[1], m.groupValues[2], m.groupValues[3])
                if (items.size >= 24) break
            }
            if (items.isEmpty()) {
                for (m in NCS_ALT_BTN.findAll(html)) {
                    addNcs(m.groupValues[3], m.groupValues[1], m.groupValues[2])
                    if (items.size >= 24) break
                }
            }
            if (items.isEmpty()) {
                for (m in NCS_GENERIC_MP3.findAll(html)) {
                    val mp3 = m.value
                    val base = mp3.substringAfterLast('/').substringBeforeLast('.')
                        .replace('-', ' ').replace('_', ' ')
                    addNcs(mp3, base, "NoCopyrightSounds")
                    if (items.size >= 24) break
                }
            }
            if (items.isEmpty()) {
                OnlineSearchResult(
                    items = emptyList(),
                    notice = "Tidak ditemukan lagu NCS untuk \"$q\". Coba mood Electronic, Phonk, House, atau gunakan Free Music Archive / Katalog Kustom.",
                )
            } else {
                OnlineSearchResult(items = items)
            }
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "NCS sedang tidak dapat diakses (${err.message ?: "error jaringan"}). Coba Free Music Archive atau Katalog Kustom.",
            )
        }
    }
}

private object PixabayMusicProvider : OnlineAssetProvider {
    override val id = "pixabay_music"
    override val displayName = "Pixabay Music"
    override val category = OnlineCategory.NcsMusic

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val fallback = CustomCatalogProvider(OnlineCategory.NcsMusic).search(query, subTab, config)
        return fallback.copy(
            missingKeyProvider = if (config.pixabayKey.isBlank()) displayName else null,
            notice = "API publik Pixabay belum menyediakan endpoint Audio Music langsung. Gunakan NCS, Free Music Archive, atau tempel URL Katalog JSON Kustom di Pengaturan (⚙).",
        )
    }
}

private object FreeMusicArchiveProvider : OnlineAssetProvider {
    override val id = "fma"
    override val displayName = "Free Music Archive"
    override val category = OnlineCategory.NcsMusic

    private val FMA_DATA = Regex(
        """data-track-info=["'](\{[^"']+\})["']""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = query.trim().ifBlank { "electronic" }
        val url = "https://freemusicarchive.org/search?quicksearch=${OnlineHttp.encode(q)}"
        return runCatching {
            val html = OnlineHttp.getText(url)
            val seen = LinkedHashSet<String>()
            val items = ArrayList<OnlineAssetItem>()
            for (m in FMA_DATA.findAll(html)) {
                val rawJson = OnlineHttp.unescapeHtml(m.groupValues[1])
                val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: continue
                val mp3 = obj.optString("playbackUrl").ifBlank { obj.optString("fileUrl") }
                if (mp3.isBlank() || !seen.add(mp3)) continue
                val title = obj.optString("title", "FMA Track").trim()
                val artist = obj.optString("artistName", "Free Music Archive").trim()
                val durStr = obj.optString("duration")
                val durSec = parseDurationText(durStr)
                items += OnlineAssetItem(
                    id = "fma_${obj.optString("id", "${items.size}")}",
                    title = title,
                    author = artist,
                    durationSec = durSec,
                    previewUrl = mp3,
                    downloadUrl = mp3,
                    fileExtension = "mp3",
                    category = OnlineCategory.NcsMusic,
                    mediaKind = OnlineMediaKind.Audio,
                    providerName = displayName,
                    attributionText = "$title by $artist (Free Music Archive)",
                )
                if (items.size >= 24) break
            }
            if (items.isEmpty()) {
                OnlineSearchResult(
                    items = emptyList(),
                    notice = "Tidak ada lagu Free Music Archive untuk \"$q\". Coba NCS atau Katalog Kustom JSON.",
                )
            } else {
                OnlineSearchResult(items = items)
            }
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Free Music Archive tidak dapat diakses (${err.message ?: "error jaringan"}). Coba NCS atau Katalog Kustom.",
            )
        }
    }
}

private fun parseDurationText(text: String): Double? {
    val parts = text.trim().split(':')
    return when (parts.size) {
        2 -> {
            val m = parts[0].toIntOrNull() ?: return null
            val s = parts[1].toIntOrNull() ?: return null
            (m * 60 + s).toDouble()
        }
        3 -> {
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val s = parts[2].toIntOrNull() ?: return null
            (h * 3600 + m * 60 + s).toDouble()
        }
        else -> text.toDoubleOrNull()
    }
}

// ── 5. Custom JSON Catalog Provider (Works across ALL 4 Categories) ───────────────────────────────

private class CustomCatalogProvider(override val category: OnlineCategory) : OnlineAssetProvider {
    override val id = "custom_json"
    override val displayName = "Katalog Kustom (JSON)"

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val customUrl = config.customCatalogUrl.trim()
        if (customUrl.isBlank()) {
            return OnlineSearchResult(
                items = emptyList(),
                notice = "Belum ada URL Katalog JSON Kustom. Ketuk ikon Pengaturan (⚙) di pojok kanan atas untuk menempelkan URL JSON katalog milik Anda.",
            )
        }
        return runCatching {
            val body = OnlineHttp.getText(customUrl)
            val arr = if (body.trimStart().startsWith("[")) {
                JSONArray(body)
            } else {
                val root = JSONObject(body)
                root.optJSONArray("items") ?: root.optJSONArray("assets") ?: JSONArray()
            }
            val needle = query.trim().lowercase()
            val wantedCat = when (category) {
                OnlineCategory.Sfx -> setOf("sfx", "sound", "audio", "")
                OnlineCategory.GreenScreen -> setOf("green_screen", "greenscreen", "video", "overlay", "")
                OnlineCategory.GifSticker -> setOf("gif", "sticker", "animated", "")
                OnlineCategory.NcsMusic -> setOf("music", "ncs", "bgm", "audio", "")
            }
            val defaultKind = when (category) {
                OnlineCategory.Sfx, OnlineCategory.NcsMusic -> OnlineMediaKind.Audio
                OnlineCategory.GreenScreen -> OnlineMediaKind.VideoOverlay
                OnlineCategory.GifSticker -> OnlineMediaKind.AnimatedOverlay
            }
            val defaultExt = if (defaultKind == OnlineMediaKind.Audio) "mp3" else "mp4"

            val items = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val cat = obj.optString("category", "").lowercase().trim()
                    if (cat.isNotEmpty() && cat !in wantedCat) continue
                    val title = obj.optString("title", "Asset #${i + 1}").trim()
                    val author = obj.optString("author", "Katalog Kustom").trim()
                    val tags = obj.optString("tags", "")
                    if (needle.isNotEmpty() && needle !in title.lowercase() && needle !in author.lowercase() && needle !in tags.lowercase()) {
                        continue
                    }
                    val dl = obj.optString("downloadUrl").ifBlank { obj.optString("url") }
                    if (dl.isBlank()) continue
                    val pv = obj.optString("previewUrl").ifBlank { dl }
                    val ext = obj.optString("ext").ifBlank {
                        dl.substringBefore('?').substringAfterLast('.', defaultExt).lowercase()
                            .takeIf { it.length in 2..5 } ?: defaultExt
                    }
                    add(
                        OnlineAssetItem(
                            id = "cust_${obj.optString("id", "$i")}_${dl.hashCode()}",
                            title = title,
                            author = author,
                            durationSec = obj.optDouble("duration", -1.0).takeIf { it > 0.0 },
                            previewUrl = pv,
                            downloadUrl = dl,
                            thumbnailUrl = obj.optString("thumbnailUrl").ifBlank { obj.optString("thumbnail").ifBlank { null } },
                            fileExtension = ext,
                            category = category,
                            mediaKind = defaultKind,
                            providerName = displayName,
                            attributionText = obj.optString("credit").ifBlank { null },
                        ),
                    )
                }
            }
            OnlineSearchResult(items = items)
        }.getOrElse { err ->
            OnlineSearchResult(
                items = emptyList(),
                notice = "Katalog JSON Kustom gagal dibaca (${err.message ?: "format/jaringan error"}). Pastikan URL mengarah ke JSON array valid.",
            )
        }
    }
}

// ── Local Project Offline Cache & Streaming Downloader ────────────────────────────────────────────

object OnlineAssetCache {
    private const val STREAM_BUF = 32 * 1024

    fun cacheDir(projectPath: String): File =
        File(File(projectPath, "media"), "online").apply { mkdirs() }

    fun cachedFileFor(projectPath: String, item: OnlineAssetItem): File {
        val safeId = item.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(56).ifBlank { "asset" }
        val safeExt = item.fileExtension.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "mp3" }
        return File(cacheDir(projectPath), "${safeId}.$safeExt")
    }

    fun isCached(projectPath: String, item: OnlineAssetItem): Boolean {
        val f = cachedFileFor(projectPath, item)
        return f.isFile && f.length() > 128L
    }

    /**
     * Streams [item.downloadUrl] directly into `<project>/media/online/` on [Dispatchers.IO]
     * using an atomic `.part` file so downloads survive offline playback and `.cuncat` bundling.
     */
    suspend fun downloadToProjectCache(
        projectPath: String,
        item: OnlineAssetItem,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val target = cachedFileFor(projectPath, item)
        if (target.isFile && target.length() > 128L) {
            onProgress(1f)
            return@withContext target
        }
        val part = File(target.parentFile, "${target.name}.part")
        val conn = (URL(item.downloadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", OnlineHttp.BROWSER_UA)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val total = conn.contentLengthLong
            var copied = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(STREAM_BUF)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        copied += n
                        if (total > 0L) {
                            onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    out.flush()
                }
            }
            if (copied < 64L) throw IOException("File kosong")
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            onProgress(1f)
            target
        } catch (err: Exception) {
            part.delete()
            throw err
        } finally {
            conn.disconnect()
        }
    }
}

/** Lightweight streaming audio preview player using Android MediaPlayer safely off the UI thread. */
class OnlineAudioPreviewPlayer {
    private var player: MediaPlayer? = null
    @Volatile var currentId: String? = null
        private set

    fun stop() {
        currentId = null
        val old = player
        player = null
        if (old != null) {
            runCatching { if (old.isPlaying) old.stop() }
            runCatching { old.release() }
        }
    }

    fun play(
        id: String,
        url: String,
        onPrepared: () -> Unit,
        onEnded: () -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        currentId = id
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(url)
                setOnPreparedListener {
                    if (currentId == id) {
                        onPrepared()
                        runCatching { start() }
                    } else {
                        runCatching { release() }
                    }
                }
                setOnCompletionListener {
                    if (currentId == id) {
                        currentId = null
                        onEnded()
                    }
                }
                setOnErrorListener { _, what, _ ->
                    if (currentId == id) {
                        currentId = null
                        onError("Preview gagal diputar (kode $what)")
                    }
                    true
                }
                prepareAsync()
            }
            player = mp
        } catch (err: Exception) {
            currentId = null
            onError(err.message ?: "Preview gagal diputar")
        }
    }
}

internal fun formatAssetDuration(sec: Double?): String? {
    if (sec == null || sec <= 0.0 || !sec.isFinite()) return null
    val total = sec.roundToInt()
    val m = total / 60
    val s = total % 60
    return "%d:%02d".format(m, s)
}
