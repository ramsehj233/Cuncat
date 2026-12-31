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
    val tags: String = "",
)

/** Search response returned by any [OnlineAssetProvider]. */
data class OnlineSearchResult(
    val items: List<OnlineAssetItem>,
    val notice: String? = null,
    val missingKeyProvider: String? = null,
)

/** User-configured optional API keys and custom catalog JSON URL. */
data class OnlineSourceConfig(
    val freesoundKey: String = "",
    val pixabayKey: String = "",
    val pexelsKey: String = "",
    val giphyKey: String = "",
    val tenorKey: String = "",
    val customCatalogUrl: String = "",
)

/** Persists optional online provider API keys and custom JSON catalog URL cleanly in SharedPreferences. */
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

// ── Built-in Zero-API-Key Verified Royalty-Free Catalogs (Always Ready Out-of-the-Box) ───────────

private object BuiltInOnlineCatalogs {
    private fun ncsCredit(artist: String, title: String): String =
        "Track: $artist - $title [NCS Release]\nMusic provided by NoCopyrightSounds.\nFree Download / Stream: https://ncs.io/"

    val sfx: List<OnlineAssetItem> = listOf(
        sfxItem("bi_sfx_whoosh1", "Fast Cinema Whoosh", "Mixkit", 1.5, "https://assets.mixkit.co/active_storage/sfx/1489/1489-preview.mp3", "whoosh transition swish fast"),
        sfxItem("bi_sfx_whoosh2", "Air Swish Transition", "Mixkit", 1.8, "https://assets.mixkit.co/active_storage/sfx/1490/1490-preview.mp3", "whoosh transition wind swish"),
        sfxItem("bi_sfx_whoosh3", "Deep Trailer Whoosh", "Mixkit", 2.2, "https://assets.mixkit.co/active_storage/sfx/1491/1491-preview.mp3", "whoosh cinematic trailer deep"),
        sfxItem("bi_sfx_whoosh4", "Cinematic Epic Whoosh", "Mixkit", 2.4, "https://assets.mixkit.co/active_storage/sfx/1492/1492-preview.mp3", "whoosh cinematic epic riser"),
        sfxItem("bi_sfx_click1", "Modern UI Click", "Mixkit", 0.5, "https://assets.mixkit.co/active_storage/sfx/1133/1133-preview.mp3", "click button ui tap"),
        sfxItem("bi_sfx_click2", "Crisp Camera Click", "Mixkit", 0.8, "https://assets.mixkit.co/active_storage/sfx/2568/2568-preview.mp3", "click snap tap notification"),
        sfxItem("bi_sfx_pop1", "Bubble Pop", "Mixkit", 0.6, "https://assets.mixkit.co/active_storage/sfx/2358/2358-preview.mp3", "pop bubble notification cartoon"),
        sfxItem("bi_sfx_riser1", "Cinematic Tension Riser", "Mixkit", 4.0, "https://assets.mixkit.co/active_storage/sfx/790/790-preview.mp3", "riser build tension drop"),
        sfxItem("bi_sfx_hit1", "Epic Impact Hit", "Mixkit", 2.0, "https://assets.mixkit.co/active_storage/sfx/788/788-preview.mp3", "hit impact boom punch bass"),
        sfxItem("bi_sfx_comedy1", "Funny Meme Boing", "Mixkit", 1.2, "https://assets.mixkit.co/active_storage/sfx/616/616-preview.mp3", "meme funny comedy cartoon bruh"),
        sfxItem("bi_sfx_amb1", "Light Rain Ambience", "Mixkit", 10.0, "https://assets.mixkit.co/active_storage/sfx/2393/2393-preview.mp3", "ambience rain weather chill nature"),
        sfxItem("bi_sfx_whoosh5", "Short Whip Whoosh", "Mixkit", 1.0, "https://assets.mixkit.co/active_storage/sfx/1714/1714-preview.mp3", "whoosh whip fast hit"),
    )

    val greenScreen: List<OnlineAssetItem> = listOf(
        gsItem("bi_gs_sub1", "Subscribe & Bell Animation", "Mixkit", 6.0, "https://assets.mixkit.co/videos/15911/15911-720.mp4", "https://assets.mixkit.co/videos/15911/15911-thumb-360-0.jpg", "subscribe youtube button bell green screen"),
        gsItem("bi_gs_screen1", "Green Screen Studio Backdrop", "Mixkit", 10.0, "https://assets.mixkit.co/videos/28293/28293-360.mp4", "https://assets.mixkit.co/videos/28293/28293-thumb-360-0.jpg", "green screen chroma overlay template"),
        gsItem("bi_gs_screen2", "Green Screen Action Overlay", "Mixkit", 9.0, "https://assets.mixkit.co/videos/28292/28292-360.mp4", "https://assets.mixkit.co/videos/28292/28292-thumb-360-0.jpg", "green screen chroma meme cartoon"),
        gsItem("bi_gs_exp1", "Cinematic Explosion Blast", "Mixkit", 5.0, "https://assets.mixkit.co/videos/48288/48288-720.mp4", "https://assets.mixkit.co/videos/48288/48288-thumb-360-2.jpg", "ledakan explosion blast boom transition green screen"),
        gsItem("bi_gs_fire1", "Blazing Fire & Smoke Overlay", "Mixkit", 8.0, "https://assets.mixkit.co/videos/45676/45676-720.mp4", "https://assets.mixkit.co/videos/45676/45676-thumb-360-0.jpg", "api asap fire smoke flame green screen"),
        gsItem("bi_gs_fire2", "Glowing Embers & Flames", "Mixkit", 7.0, "https://assets.mixkit.co/videos/52284/52284-360.mp4", "https://assets.mixkit.co/videos/52284/52284-thumb-360-0.jpg", "api asap fire spark flame green screen"),
        gsItem("bi_gs_part1", "Magic Sparkling Particles", "Mixkit", 10.0, "https://assets.mixkit.co/videos/47285/47285-720.mp4", "https://assets.mixkit.co/videos/47285/47285-thumb-360-0.jpg", "partikel particles sparkle bokeh magic green screen"),
        gsItem("bi_gs_trans1", "Dynamic Light Sweep Transition", "Mixkit", 4.0, "https://assets.mixkit.co/videos/487/487-360.mp4", "https://assets.mixkit.co/videos/487/487-thumb-360-3.jpg", "transisi transition wipe flash green screen"),
        gsItem("bi_gs_green3", "Green Screen Presenter Loop", "Mixkit", 10.0, "https://assets.mixkit.co/videos/45488/45488-720.mp4", "https://assets.mixkit.co/videos/45488/45488-thumb-360-0.jpg", "green screen kartun meme presenter chroma"),
    )

    val gifs: List<OnlineAssetItem> = listOf(
        gifItem("bi_gif_clap", "Cat Clapping Reaction", "Tenor", "https://media.tenor.com/3Dp_CACW64oAAAPo/cat-clapping-ai-cat-clapping.mp4", "https://media.tenor.com/3Dp_CACW64oAAAAM/cat-clapping-ai-cat-clapping.gif", "trending lucu funny reaksi reaction cat clap"),
        gifItem("bi_gif_rock", "Live Reaction Shock", "Tenor", "https://media.tenor.com/tGjpcymf7msAAAPo/live-reaction-rock.mp4", "https://media.tenor.com/tGjpcymf7msAAAAM/live-reaction-rock.gif", "trending reaksi reaction meme shock"),
        gifItem("bi_gif_woody", "Funny Meme Laugh", "Tenor", "https://media.tenor.com/nsQ57a43PG0AAAP1/funny-memes-woody.mp4", "https://media.tenor.com/nsQ57a43PG0AAAAM/funny-memes-woody.gif", "lucu funny meme reaction trending"),
        gifItem("bi_gif_coco", "Funny Dance Vibe", "Tenor", "https://media.tenor.com/FKFE9PbIRi8AAAP1/coco.mp4", "https://media.tenor.com/FKFE9PbIRi8AAAAM/coco.gif", "lucu funny trending dance vibe"),
        gifItem("bi_gif_lips", "Silly Reaction Face", "Tenor", "https://media.tenor.com/WL-9DstYqm8AAAP1/funny-lips-silly.mp4", "https://media.tenor.com/WL-9DstYqm8AAAAM/funny-lips-silly.gif", "reaksi reaction lucu funny"),
        gifItem("bi_gif_sparkle", "Sparkle Glitters Effect", "Tenor", "https://media.tenor.com/wOAN1G80MCIAAAPo/sparkle-glitters.mp4", "https://media.tenor.com/wOAN1G80MCIAAAAM/sparkle-glitters.gif", "efek effect sparkle glitter sticker panah teks"),
        gifItem("bi_gif_arrow", "Animated Pointer Sticker", "Tenor", "https://media.tenor.com/Q_Bn1uA_1gAAAAPo/holy-ball.mp4", null, "panah teks arrow text sticker efek"),
        gifItem("bi_gif_sub", "Subscribe Pop Animation", "Tenor", "https://media.tenor.com/k8z1O5245I8AAAPo/gif-hello-neighbour.mp4", "https://media.tenor.com/k8z1O5245I8AAAAM/gif-hello-neighbour.gif", "panah teks subscribe trending sticker"),
    )

    val ncsMusic: List<OnlineAssetItem> = listOf(
        ncsItem("bi_ncs_1", "Got My Heart On Sale", "sensacya", 176.0, "https://audio.ncs.io/gotmyheartonsale/original-8564db89.mp3", "https://audio.ncs.io/gotmyheartonsale/cover-325-3f9dd032.jpg", "electronic house phonk dark energetic"),
        ncsItem("bi_ncs_2", "Bad Decisions Create The Best Stories", "aak3", 192.0, "https://audio.ncs.io/baddecisionscreatethebeststories/original-04ee6c37.mp3", "https://audio.ncs.io/baddecisionscreatethebeststories/cover-325-00709d64.jpg", "chill lo-fi dreamy electronic jungle"),
        ncsItem("bi_ncs_3", "Run It Back", "August Kind, Hanne B", 184.0, "https://audio.ncs.io/runitback/original-99f91355.mp3", "https://audio.ncs.io/runitback/cover-325-ceeeca4c.jpg", "energetic gaming electronic trance"),
        ncsItem("bi_ncs_4", "As U Are", "Whos Fault", 168.0, "https://audio.ncs.io/asuare/original-bb5b954e.mp3", "https://audio.ncs.io/asuare/cover-325-ac09cb6d.jpg", "phonk dark garage electronic"),
        ncsItem("bi_ncs_5", "Liar", "SAY3AM, CXSMPX", 174.0, "https://audio.ncs.io/liar/original-d4bb013a.mp3", "https://audio.ncs.io/liar/cover-325-8905a6bf.jpg", "house electro electronic chill"),
        ncsItem("bi_ncs_6", "GIVE ME A SIGN", "tonytonychopper999", 186.0, "https://audio.ncs.io/givemeasign/original-431aec10.mp3", "https://audio.ncs.io/givemeasign/cover-325-37d412ca.jpg", "energetic gaming electronic epic"),
        ncsItem("bi_ncs_7", "The Fall", "ROY KNOX, Ellen Louise", 214.0, "https://audio.ncs.io/thefall/original-2716e380.mp3", "https://audio.ncs.io/thefall/cover-325-18d5567f.jpg", "gaming energetic electronic dubstep"),
        ncsItem("bi_ncs_8", "Six Stars", "Amilo", 180.0, "https://audio.ncs.io/sixstars/original-915d714a.mp3", "https://audio.ncs.io/sixstars/cover-325-b9f6c14c.jpg", "electronic chill synthpop"),
        ncsItem("bi_ncs_9", "Why Couldn't You Stay", "vinter", 195.0, "https://audio.ncs.io/whycouldntyoustay/original-062904e8.mp3", "https://audio.ncs.io/whycouldntyoustay/cover-325-59d2f288.jpg", "house chill electronic dreamy"),
        ncsItem("bi_ncs_10", "Burn", "Diamond Eyes", 218.0, "https://audio.ncs.io/burn/original-4a4588ab.mp3", "https://audio.ncs.io/burn/cover-325-5fa0f995.jpg", "gaming energetic phonk drum bass"),
        ncsItem("bi_ncs_11", "Wasting Days", "c8o", 172.0, "https://audio.ncs.io/wastingdays/original-7fbafea7.mp3", "https://audio.ncs.io/wastingdays/cover-325-64aeac06.jpg", "phonk wave dark electronic"),
        ncsItem("bi_ncs_12", "UNDERGROUND", "Julian", 190.0, "https://audio.ncs.io/underground/original-fc348b95.mp3", "https://audio.ncs.io/underground/cover-325-28c7c0bc.jpg", "house chill melodic electronic"),
        ncsItem("bi_ncs_13", "Control", "CXSMPX", 165.0, "https://audio.ncs.io/controlcxsmpx/original-40b1be45.mp3", "https://audio.ncs.io/controlcxsmpx/cover-325-12501e1b.jpg", "lo-fi lofi chill house dreamy"),
        ncsItem("bi_ncs_14", "Heaven's Gate", "Whos Fault", 178.0, "https://audio.ncs.io/heavensgatewhosfault/original-df28e4e2.mp3", "https://audio.ncs.io/heavensgatewhosfault/cover-325-ffad4bcd.jpg", "energetic gaming electronic garage"),
    )

    fun filterBuiltIn(list: List<OnlineAssetItem>, query: String): List<OnlineAssetItem> {
        val tokens = query.trim().lowercase()
            .replace("green screen", "")
            .split(Regex("[\\s,/&-]+"))
            .filter { it.length >= 2 && it != "trending" }
        if (tokens.isEmpty()) return list
        val matched = list.filter { item ->
            val hay = "${item.title} ${item.author} ${item.tags}".lowercase()
            tokens.any { it in hay }
        }
        return if (matched.isNotEmpty()) matched else list
    }

    private fun sfxItem(id: String, title: String, author: String, dur: Double, url: String, tags: String) =
        OnlineAssetItem(
            id = id,
            title = title,
            author = author,
            durationSec = dur,
            previewUrl = url,
            downloadUrl = url,
            fileExtension = "mp3",
            category = OnlineCategory.Sfx,
            mediaKind = OnlineMediaKind.Audio,
            providerName = "Katalog Bawaan",
            tags = tags,
        )

    private fun gsItem(id: String, title: String, author: String, dur: Double, url: String, thumb: String?, tags: String) =
        OnlineAssetItem(
            id = id,
            title = title,
            author = author,
            durationSec = dur,
            previewUrl = url,
            downloadUrl = url,
            thumbnailUrl = thumb,
            fileExtension = "mp4",
            category = OnlineCategory.GreenScreen,
            mediaKind = OnlineMediaKind.VideoOverlay,
            providerName = "Katalog Bawaan",
            tags = tags,
        )

    private fun gifItem(id: String, title: String, author: String, url: String, thumb: String?, tags: String) =
        OnlineAssetItem(
            id = id,
            title = title,
            author = author,
            durationSec = null,
            previewUrl = url,
            downloadUrl = url,
            thumbnailUrl = thumb,
            fileExtension = "mp4",
            category = OnlineCategory.GifSticker,
            mediaKind = OnlineMediaKind.AnimatedOverlay,
            providerName = "Katalog Bawaan",
            tags = tags,
        )

    private fun ncsItem(id: String, title: String, author: String, dur: Double, url: String, thumb: String?, tags: String) =
        OnlineAssetItem(
            id = id,
            title = title,
            author = author,
            durationSec = dur,
            previewUrl = url,
            downloadUrl = url,
            thumbnailUrl = thumb,
            fileExtension = "mp3",
            category = OnlineCategory.NcsMusic,
            mediaKind = OnlineMediaKind.Audio,
            providerName = "NCS",
            attributionText = ncsCredit(author, title),
            tags = tags,
        )
}

// ── 1. Sound Effect (SFX) Providers ───────────────────────────────────────────────────────────────

private object FreesoundSfxProvider : OnlineAssetProvider {
    override val id = "freesound"
    override val displayName = "Freesound"
    override val category = OnlineCategory.Sfx

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.freesoundKey.isBlank()) {
            // Works immediately without API Key: try MyInstants live search + built-in SFX catalog.
            val live = MyInstantsProvider.search(query, subTab, config)
            val items = if (live.items.isNotEmpty()) live.items else BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, query)
            return OnlineSearchResult(
                items = items,
                notice = "Tanpa Freesound API Key — menampilkan hasil langsung dari MyInstants & Katalog Bawaan (API Key opsional di ⚙).",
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
            if (items.isEmpty()) {
                OnlineSearchResult(items = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, q))
            } else {
                OnlineSearchResult(items = items)
            }
        }.getOrElse {
            OnlineSearchResult(
                items = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, q),
                notice = "Freesound sedang tidak terjangkau — menampilkan Katalog SFX Bawaan.",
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
                    items = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, q),
                    notice = "Menampilkan Katalog SFX Bawaan (tidak ditemukan hasil MyInstants untuk \"$q\").",
                )
            } else {
                OnlineSearchResult(items = parsed)
            }
        }.getOrElse {
            OnlineSearchResult(
                items = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, q),
                notice = "MyInstants sedang sibuk — menampilkan Katalog SFX Bawaan.",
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
        """https://assets\.mixkit\.co/active_storage/sfx/\d+/[^"'\s]+\.(?:wav|mp3)""",
        RegexOption.IGNORE_CASE,
    )
    private val MIXKIT_ITEM_TITLE = Regex(
        """data-audio-player-preview-url-value=["'](https://assets\.mixkit\.co/[^"']+\.(?:wav|mp3))["'][\s\S]{0,600}?<h2[^>]*>([\s\S]{1,120}?)</h2>""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val slug = query.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val url = if (slug.isEmpty()) {
            "https://mixkit.co/free-sound-effects/whoosh/"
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
                    val labelPrefix = slug.replace('-', ' ').replaceFirstChar { it.uppercase() }.ifBlank { "Mixkit SFX" }
                    items += OnlineAssetItem(
                        id = "mk_${items.size}_${audioUrl.hashCode()}",
                        title = "$labelPrefix #${items.size + 1}",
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
                val mi = MyInstantsProvider.search(query, subTab, config)
                val fallback = if (mi.items.isNotEmpty()) mi.items else BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, query)
                OnlineSearchResult(items = fallback)
            } else {
                OnlineSearchResult(items = items)
            }
        }.getOrElse {
            val mi = MyInstantsProvider.search(query, subTab, config)
            val fallback = if (mi.items.isNotEmpty()) mi.items else BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, query)
            OnlineSearchResult(items = fallback)
        }
    }
}

private object PixabaySfxProvider : OnlineAssetProvider {
    override val id = "pixabay_sfx"
    override val displayName = "Pixabay SFX"
    override val category = OnlineCategory.Sfx

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.customCatalogUrl.isNotBlank()) {
            val custom = CustomCatalogProvider(OnlineCategory.Sfx).search(query, subTab, config)
            if (custom.items.isNotEmpty()) return custom
        }
        val mixkit = MixkitSfxProvider.search(query, subTab, config)
        val items = if (mixkit.items.isNotEmpty()) mixkit.items else BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, query)
        return OnlineSearchResult(
            items = items,
            notice = "Menampilkan katalog SFX bebas royalti (Mixkit & Katalog Bawaan — langsung pakai tanpa API Key).",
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

/** Zero-key live Mixkit stock video helper + built-in Green Screen MP4 catalog fallback. */
private object MixkitFreeVideoHelper {
    private val VIDEO_MP4 = Regex(
        """https://assets\.mixkit\.co/videos/(\d+)/\1-(720|360)\.mp4""",
        RegexOption.IGNORE_CASE,
    )
    private val THUMB_JPG = Regex(
        """https://assets\.mixkit\.co/videos/(\d+)/\1-thumb-[^"'\s]+\.jpg""",
        RegexOption.IGNORE_CASE,
    )

    suspend fun searchNoKey(query: String, providerLabel: String): OnlineSearchResult {
        val cleanTag = query.trim().lowercase()
            .replace("green screen", "")
            .replace("greenscreen", "")
            .trim()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        val slug = when {
            cleanTag.isBlank() -> "green-screen"
            "ledakan" in cleanTag || "explosion" in cleanTag -> "explosion"
            "api" in cleanTag || "asap" in cleanTag || "fire" in cleanTag || "smoke" in cleanTag -> "fire"
            "partikel" in cleanTag || "particle" in cleanTag -> "particles"
            "transisi" in cleanTag || "transition" in cleanTag -> "transition"
            "subscribe" in cleanTag -> "subscribe"
            "kartun" in cleanTag || "meme" in cleanTag || "cartoon" in cleanTag -> "green-screen"
            else -> cleanTag
        }
        val liveItems = runCatching {
            val html = OnlineHttp.getText("https://mixkit.co/free-stock-video/$slug/")
            val thumbsById = HashMap<String, String>()
            for (tm in THUMB_JPG.findAll(html)) {
                thumbsById.putIfAbsent(tm.groupValues[1], tm.value)
            }
            val bestMp4ById = LinkedHashMap<String, Pair<String, Int>>()
            for (vm in VIDEO_MP4.findAll(html)) {
                val vid = vm.groupValues[1]
                val res = vm.groupValues[2].toIntOrNull() ?: 360
                val prev = bestMp4ById[vid]
                if (prev == null || res > prev.second) {
                    bestMp4ById[vid] = vm.value to res
                }
            }
            val titlePrefix = slug.replace('-', ' ').split(' ')
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            bestMp4ById.entries.take(18).mapIndexed { idx, (vid, pair) ->
                OnlineAssetItem(
                    id = "mkgs_$vid",
                    title = "$titlePrefix Overlay #${idx + 1}",
                    author = "Mixkit Free",
                    durationSec = null,
                    previewUrl = pair.first,
                    downloadUrl = pair.first,
                    thumbnailUrl = thumbsById[vid],
                    fileExtension = "mp4",
                    category = OnlineCategory.GreenScreen,
                    mediaKind = OnlineMediaKind.VideoOverlay,
                    providerName = providerLabel,
                )
            }
        }.getOrDefault(emptyList())

        val builtIn = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.greenScreen, query)
        val merged = LinkedHashMap<String, OnlineAssetItem>()
        for (item in builtIn) merged.putIfAbsent(item.downloadUrl, item)
        for (item in liveItems) merged.putIfAbsent(item.downloadUrl, item)
        return OnlineSearchResult(
            items = merged.values.toList(),
            notice = "Katalog Green Screen bawaan aktif tanpa API Key (API Key $providerLabel opsional di ⚙).",
        )
    }
}

private object PixabayVideoProvider : OnlineAssetProvider {
    override val id = "pixabay_video"
    override val displayName = "Pixabay Video"
    override val category = OnlineCategory.GreenScreen

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = ensureGreenScreenQuery(query)
        if (config.pixabayKey.isBlank()) {
            return MixkitFreeVideoHelper.searchNoKey(q, displayName)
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
            if (items.isEmpty()) MixkitFreeVideoHelper.searchNoKey(q, displayName) else OnlineSearchResult(items = items)
        }.getOrElse {
            MixkitFreeVideoHelper.searchNoKey(q, displayName)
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
            return MixkitFreeVideoHelper.searchNoKey(q, displayName)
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
            if (items.isEmpty()) MixkitFreeVideoHelper.searchNoKey(q, displayName) else OnlineSearchResult(items = items)
        }.getOrElse {
            MixkitFreeVideoHelper.searchNoKey(q, displayName)
        }
    }
}

// ── 3. GIF & Stiker Animasi Providers ─────────────────────────────────────────────────────────────

/** Live zero-API-key Tenor web search helper + built-in animated GIF/Sticker catalog fallback. */
private object PublicGifSearchHelper {
    private val TENOR_MEDIA = Regex(
        """https://media1?\.tenor\.com/(?:m/)?([A-Za-z0-9_-]+)/([A-Za-z0-9_-]+)\.(mp4|gif)""",
        RegexOption.IGNORE_CASE,
    )

    suspend fun searchNoKey(query: String, subTab: String, providerLabel: String): OnlineSearchResult {
        val raw = query.trim().ifBlank { if (subTab == "sticker") "sparkle" else "funny" }
        val slug = raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "funny" }
        val suffix = if (subTab == "sticker") "stickers" else "gifs"
        val liveItems = runCatching {
            val html = OnlineHttp.getText(
                "https://tenor.com/search/$slug-$suffix",
                headers = mapOf("Referer" to "https://tenor.com/"),
            )
            // Group by slug name so each animation gets its MP4 download + GIF thumbnail
            val mp4BySlug = LinkedHashMap<String, String>()
            val gifBySlug = LinkedHashMap<String, String>()
            for (m in TENOR_MEDIA.findAll(html)) {
                val name = m.groupValues[2]
                val ext = m.groupValues[3].lowercase()
                if (ext == "mp4") mp4BySlug.putIfAbsent(name, m.value)
                else gifBySlug.putIfAbsent(name, m.value)
            }
            val keys = (mp4BySlug.keys + gifBySlug.keys).distinct().take(24)
            keys.mapIndexedNotNull { idx, name ->
                val mp4 = mp4BySlug[name]
                val gif = gifBySlug[name]
                val dl = mp4 ?: gif ?: return@mapIndexedNotNull null
                val title = name.replace('-', ' ').replace('_', ' ')
                    .split(' ')
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                    .ifBlank { "GIF #${idx + 1}" }
                OnlineAssetItem(
                    id = "pubgif_${name.take(36)}_$idx",
                    title = title,
                    author = "Tenor Publik",
                    durationSec = null,
                    previewUrl = dl,
                    downloadUrl = dl,
                    thumbnailUrl = gif,
                    fileExtension = if (mp4 != null) "mp4" else "gif",
                    category = OnlineCategory.GifSticker,
                    mediaKind = OnlineMediaKind.AnimatedOverlay,
                    providerName = providerLabel,
                )
            }
        }.getOrDefault(emptyList())

        val builtIn = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.gifs, query)
        val merged = LinkedHashMap<String, OnlineAssetItem>()
        for (item in liveItems) merged.putIfAbsent(item.downloadUrl, item)
        for (item in builtIn) merged.putIfAbsent(item.downloadUrl, item)
        return OnlineSearchResult(
            items = merged.values.toList(),
            notice = "Pencarian GIF & Stiker publik aktif tanpa API Key (API Key $providerLabel opsional di ⚙).",
        )
    }
}

private object GiphyProvider : OnlineAssetProvider {
    override val id = "giphy"
    override val displayName = "GIPHY"
    override val category = OnlineCategory.GifSticker

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.giphyKey.isBlank()) {
            return PublicGifSearchHelper.searchNoKey(query, subTab, displayName)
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
            if (items.isEmpty()) PublicGifSearchHelper.searchNoKey(query, subTab, displayName) else OnlineSearchResult(items = items)
        }.getOrElse {
            PublicGifSearchHelper.searchNoKey(query, subTab, displayName)
        }
    }
}

private object TenorProvider : OnlineAssetProvider {
    override val id = "tenor"
    override val displayName = "Tenor"
    override val category = OnlineCategory.GifSticker

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.tenorKey.isBlank()) {
            return PublicGifSearchHelper.searchNoKey(query, subTab, displayName)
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
            if (items.isEmpty()) PublicGifSearchHelper.searchNoKey(query, subTab, displayName) else OnlineSearchResult(items = items)
        }.getOrElse {
            PublicGifSearchHelper.searchNoKey(query, subTab, displayName)
        }
    }
}

// ── 4. NCS Music / Musik Bebas Royalti Providers ──────────────────────────────────────────────────

private object NcsMusicProvider : OnlineAssetProvider {
    override val id = "ncs"
    override val displayName = "NCS"
    override val category = OnlineCategory.NcsMusic

    private val NCS_AUDIO_MP3 = Regex(
        """https://audio\.ncs\.io/[^"'\s]+\.mp3""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = query.trim()
        val liveItems = runCatching {
            val html = OnlineHttp.getText("https://ncs.io/music", headers = mapOf("Referer" to "https://ncs.io/"))
            parseNcsPoolJson(html).ifEmpty { parseNcsFallbackMp3s(html) }
        }.getOrDefault(emptyList())

        val combined = LinkedHashMap<String, OnlineAssetItem>()
        for (item in liveItems) combined.putIfAbsent(item.downloadUrl, item)
        for (item in BuiltInOnlineCatalogs.ncsMusic) combined.putIfAbsent(item.downloadUrl, item)

        val all = combined.values.toList()
        val filtered = BuiltInOnlineCatalogs.filterBuiltIn(all, q)
        return OnlineSearchResult(items = filtered)
    }

    /** Extracts the structured `"pool":[{title, artist, art, mp3, g, m}, ...]` catalog embedded in ncs.io/music. */
    private fun parseNcsPoolJson(html: String): List<OnlineAssetItem> {
        val marker = html.indexOf("\"pool\":[")
        if (marker < 0) return emptyList()
        val start = marker + 7
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        val limit = kotlin.math.min(html.length, start + 500_000)
        for (i in start until limit) {
            val ch = html[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '\u0022') inString = false
            } else {
                when (ch) {
                    '\u0022' -> inString = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) {
                            end = i + 1
                            break
                        }
                    }
                }
            }
        }
        if (end <= start) return emptyList()
        val arr = runCatching { JSONArray(html.substring(start, end)) }.getOrNull() ?: return emptyList()
        val out = ArrayList<OnlineAssetItem>(arr.length())
        val seen = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val mp3 = obj.optString("mp3").trim()
            if (mp3.isBlank() || !seen.add(mp3)) continue
            val title = obj.optString("title").trim().ifBlank { "NCS Track #${i + 1}" }
            val artist = obj.optString("artist").trim().ifBlank { "NoCopyrightSounds" }
            val art = obj.optString("art").trim().ifBlank { null }
            val genre = obj.optString("g").trim()
            val moodsArr = obj.optJSONArray("m")
            val moods = buildString {
                if (genre.isNotEmpty()) append(genre).append(' ')
                if (moodsArr != null) {
                    for (j in 0 until moodsArr.length()) {
                        append(moodsArr.optString(j)).append(' ')
                    }
                }
                append("electronic ncs music")
            }
            val credit = "Track: $artist - $title [NCS Release]\nMusic provided by NoCopyrightSounds.\nFree Download / Stream: https://ncs.io/"
            out += OnlineAssetItem(
                id = "ncs_${obj.optString("id", "$i")}_${mp3.hashCode()}",
                title = title,
                author = artist,
                durationSec = null,
                previewUrl = mp3,
                downloadUrl = mp3,
                thumbnailUrl = art,
                fileExtension = "mp3",
                category = OnlineCategory.NcsMusic,
                mediaKind = OnlineMediaKind.Audio,
                providerName = "NCS",
                attributionText = credit,
                tags = moods,
            )
        }
        return out
    }

    private fun parseNcsFallbackMp3s(html: String): List<OnlineAssetItem> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<OnlineAssetItem>()
        for (m in NCS_AUDIO_MP3.findAll(html)) {
            val mp3 = m.value
            if (!seen.add(mp3)) continue
            val slug = mp3.substringBeforeLast('/').substringAfterLast('/').ifBlank { "NCS Track" }
            val title = slug.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
            out += OnlineAssetItem(
                id = "ncs_fb_${mp3.hashCode()}",
                title = title,
                author = "NoCopyrightSounds",
                durationSec = null,
                previewUrl = mp3,
                downloadUrl = mp3,
                fileExtension = "mp3",
                category = OnlineCategory.NcsMusic,
                mediaKind = OnlineMediaKind.Audio,
                providerName = "NCS",
                attributionText = "Track: $title [NCS Release]\nMusic provided by NoCopyrightSounds.\nFree Download / Stream: https://ncs.io/",
            )
            if (out.size >= 24) break
        }
        return out
    }
}

private object PixabayMusicProvider : OnlineAssetProvider {
    override val id = "pixabay_music"
    override val displayName = "Pixabay Music"
    override val category = OnlineCategory.NcsMusic

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        if (config.customCatalogUrl.isNotBlank()) {
            val custom = CustomCatalogProvider(OnlineCategory.NcsMusic).search(query, subTab, config)
            if (custom.items.isNotEmpty()) return custom
        }
        val ncs = NcsMusicProvider.search(query, subTab, config)
        return OnlineSearchResult(
            items = ncs.items,
            notice = "Menampilkan katalog musik bebas royalti NCS bawaan (langsung streaming & unduh tanpa API Key).",
        )
    }
}

private object FreeMusicArchiveProvider : OnlineAssetProvider {
    override val id = "fma"
    override val displayName = "Free Music Archive"
    override val category = OnlineCategory.NcsMusic

    private val FMA_DATA = Regex(
        """data-track-info=["'](\{[\s\S]*?\})["']""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val q = query.trim()
        val genreSlug = when (q.lowercase()) {
            "electronic", "gaming", "energetic" -> "Electronic"
            "house", "phonk" -> "Electronic"
            "lo-fi", "lofi", "chill" -> "Ambient"
            else -> ""
        }
        val url = if (genreSlug.isNotEmpty()) {
            "https://freemusicarchive.org/genre/$genreSlug/"
        } else if (q.isEmpty()) {
            "https://freemusicarchive.org/genre/Electronic/"
        } else {
            "https://freemusicarchive.org/search?quicksearch=${OnlineHttp.encode(q)}"
        }
        val live = runCatching {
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
            items
        }.getOrDefault(emptyList())

        return if (live.isNotEmpty()) {
            OnlineSearchResult(items = live)
        } else {
            val builtIn = BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.ncsMusic, q)
            OnlineSearchResult(
                items = builtIn,
                notice = "Menampilkan katalog musik bebas royalti bawaan (FMA tidak mengembalikan hasil langsung).",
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

// ── 5. Custom JSON Catalog Provider (Works across ALL 4 Categories + Built-in Default) ───────────

private class CustomCatalogProvider(override val category: OnlineCategory) : OnlineAssetProvider {
    override val id = "custom_json"
    override val displayName = "Katalog Kustom (JSON)"

    private fun builtInForCategory(query: String): List<OnlineAssetItem> = when (category) {
        OnlineCategory.Sfx -> BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.sfx, query)
        OnlineCategory.GreenScreen -> BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.greenScreen, query)
        OnlineCategory.GifSticker -> BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.gifs, query)
        OnlineCategory.NcsMusic -> BuiltInOnlineCatalogs.filterBuiltIn(BuiltInOnlineCatalogs.ncsMusic, query)
    }

    override suspend fun search(query: String, subTab: String, config: OnlineSourceConfig): OnlineSearchResult {
        val customUrl = config.customCatalogUrl.trim()
        if (customUrl.isBlank()) {
            return OnlineSearchResult(
                items = builtInForCategory(query),
                notice = "Menampilkan Katalog Bawaan. Anda juga bisa menempelkan URL Katalog JSON sendiri di ikon Pengaturan (⚙).",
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
            if (items.isEmpty()) {
                OnlineSearchResult(
                    items = builtInForCategory(query),
                    notice = "Tidak ada item cocok di URL JSON Kustom — menampilkan Katalog Bawaan.",
                )
            } else {
                OnlineSearchResult(items = items)
            }
        }.getOrElse {
            OnlineSearchResult(
                items = builtInForCategory(query),
                notice = "URL Katalog JSON Kustom gagal dibaca — menampilkan Katalog Bawaan.",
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
