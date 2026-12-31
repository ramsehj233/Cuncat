// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

package app.concat.editor.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.R
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SFX_QUICK_TAGS = listOf("Whoosh", "Click", "Pop", "Riser", "Hit", "Meme", "Ambience")
private val MYINSTANTS_QUICK_TAGS = listOf("Meme", "Vine Boom", "Bruh", "Fart", "Anime", "Error", "Laugh")
private val GREEN_SCREEN_QUICK_TAGS = listOf("Subscribe", "Transisi", "Ledakan", "Api & Asap", "Kartun / Meme", "Partikel")
private val GIF_QUICK_TAGS = listOf("Trending", "Reaksi", "Lucu", "Panah & Teks", "Efek")
private val NCS_QUICK_MOODS = listOf("Electronic", "Phonk", "Lo-Fi", "House", "Chill", "Energetic", "Gaming")

private fun quickTagQuery(tag: String, category: OnlineCategory): String = when (tag) {
    "Transisi" -> "transition green screen"
    "Ledakan" -> "explosion green screen"
    "Api & Asap" -> "fire smoke green screen"
    "Kartun / Meme" -> "meme cartoon green screen"
    "Partikel" -> "particles green screen"
    "Reaksi" -> "reaction"
    "Lucu" -> "funny"
    "Panah & Teks" -> "arrow text"
    "Efek" -> "effect"
    else -> tag
}

/**
 * Online Asset Browser panel with 4 full categories, per-category provider switcher
 * (including MyInstants for SFX), API Key / Custom JSON settings, streaming preview,
 * local project offline caching (`<project>/media/online/`), and 1-tap Green Screen Chroma Key.
 */
@Composable
fun OnlineAssetBrowserPanel(
    projectPath: String,
    initialCategory: OnlineCategory = OnlineCategory.Sfx,
    onAddAsset: (file: File, kind: OnlineMediaKind, title: String, applyGreenScreen: Boolean) -> Unit,
    onMessage: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var category by remember(initialCategory) { mutableStateOf(initialCategory) }
    var config by remember { mutableStateOf(OnlineSourcePrefs.load(context)) }
    var showSettings by remember { mutableStateOf(false) }

    // Remember selected provider ID per category (MyInstants ready right in SFX!)
    val selectedProviderByCat = remember {
        mutableStateMapOf(
            OnlineCategory.Sfx to "myinstants",
            OnlineCategory.GreenScreen to "pixabay_video",
            OnlineCategory.GifSticker to "giphy",
            OnlineCategory.NcsMusic to "ncs",
        )
    }

    var gifSubTab by remember { mutableStateOf("gif") }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(OnlineSearchResult(emptyList())) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    // Streaming preview player cleanly released when panel closes
    val audioPlayer = remember { OnlineAudioPreviewPlayer() }
    var playingId by remember { mutableStateOf<String?>(null) }
    var bufferingId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { audioPlayer.stop() }
    }

    val providers = OnlineProviderRegistry.providersFor(category)
    val activeProviderId = selectedProviderByCat[category] ?: providers.first().id
    val activeProvider = providers.firstOrNull { it.id == activeProviderId } ?: providers.first()

    fun runSearch(searchQuery: String = query) {
        audioPlayer.stop()
        playingId = null
        bufferingId = null
        scope.launch {
            loading = true
            try {
                result = activeProvider.search(searchQuery, gifSubTab, config)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Exception) {
                result = OnlineSearchResult(emptyList(), notice = err.message ?: context.getString(R.string.online_networkError))
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(category, activeProvider.id, gifSubTab) {
        runSearch(query)
    }

    fun startDownloadAndAdd(item: OnlineAssetItem, applyGreenScreen: Boolean) {
        if (downloadingId != null) return
        scope.launch {
            downloadingId = item.id
            downloadProgress = 0f
            try {
                val file = OnlineAssetCache.downloadToProjectCache(projectPath, item) { p ->
                    downloadProgress = p
                }
                onAddAsset(file, item.mediaKind, item.title, applyGreenScreen)
                onMessage(
                    context.getString(
                        if (applyGreenScreen) R.string.online_addedGreenScreen else R.string.online_addedToTimeline,
                        item.title.take(28),
                    ),
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Exception) {
                onMessage(context.getString(R.string.online_downloadFailed, err.message ?: "error"))
            } finally {
                downloadingId = null
                downloadProgress = 0f
            }
        }
    }

    fun togglePreview(item: OnlineAssetItem) {
        if (playingId == item.id || bufferingId == item.id) {
            audioPlayer.stop()
            playingId = null
            bufferingId = null
            return
        }
        val playSource = if (OnlineAssetCache.isCached(projectPath, item)) {
            OnlineAssetCache.cachedFileFor(projectPath, item).absolutePath
        } else {
            item.previewUrl
        }
        bufferingId = item.id
        playingId = null
        audioPlayer.play(
            id = item.id,
            url = playSource,
            onPrepared = {
                bufferingId = null
                playingId = item.id
            },
            onEnded = {
                bufferingId = null
                playingId = null
            },
            onError = { msg ->
                bufferingId = null
                playingId = null
                onMessage(msg)
            },
        )
    }

    fun copyCredit(credit: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("NCS Credit", credit))
        onMessage(context.getString(R.string.online_creditCopied))
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(ConcatColors.panel)
            .imePadding()
            .navigationBarsPadding(),
    ) {
        // ── Header with Title, Settings Gear (API Keys & Custom JSON), and Close ──
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.online_title),
                style = ConcatType.heading,
                color = ConcatColors.fg,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(ConcatColors.raised)
                    .clickable { showSettings = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ConcatIcons.Settings,
                    contentDescription = stringResource(R.string.online_settingsTitle),
                    tint = ConcatColors.fg,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(ConcatColors.raised)
                    .clickable {
                        audioPlayer.stop()
                        onClose()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ConcatIcons.Close,
                    contentDescription = stringResource(R.string.phoneCommon_done),
                    tint = ConcatColors.fgMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // ── 4 Category Tabs ──
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val catTabs = listOf(
                OnlineCategory.Sfx to R.string.online_catSfx,
                OnlineCategory.GreenScreen to R.string.online_catGreenScreen,
                OnlineCategory.GifSticker to R.string.online_catGifSticker,
                OnlineCategory.NcsMusic to R.string.online_catNcsMusic,
            )
            for ((cat, labelRes) in catTabs) {
                val selected = category == cat
                Column(
                    Modifier
                        .clip(RoundedCornerShape(Radii.sm))
                        .clickable {
                            category = cat
                            query = ""
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(labelRes),
                        style = ConcatType.label,
                        color = if (selected) ConcatColors.fg else ConcatColors.fgMuted,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        Modifier
                            .width(26.dp)
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (selected) ConcatColors.accent else Color.Transparent),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(ConcatColors.line))

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ── Provider Switcher Chips per Category ──
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.online_sourceLabel), style = ConcatType.caption, color = ConcatColors.fgDim)
                for (p in providers) {
                    ChoiceChip(
                        text = p.displayName,
                        selected = activeProvider.id == p.id,
                        onClick = { selectedProviderByCat[category] = p.id },
                    )
                }
            }

            // ── Sub-tab GIF | Stiker for Category 3 ──
            if (category == OnlineCategory.GifSticker) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceChip(stringResource(R.string.online_subGif), selected = gifSubTab == "gif", onClick = { gifSubTab = "gif" })
                    ChoiceChip(stringResource(R.string.online_subSticker), selected = gifSubTab == "sticker", onClick = { gifSubTab = "sticker" })
                }
            }

            // ── Search Bar ──
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            stringResource(
                                if (category == OnlineCategory.GreenScreen) {
                                    R.string.online_searchGreenScreenHint
                                } else {
                                    R.string.online_searchHint
                                },
                            ),
                            style = ConcatType.caption,
                            color = ConcatColors.fgDim,
                            maxLines = 1,
                        )
                    },
                    singleLine = true,
                    textStyle = ConcatType.body.copy(color = ConcatColors.fg),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ConcatColors.accent,
                        unfocusedBorderColor = ConcatColors.line,
                        focusedContainerColor = ConcatColors.well,
                        unfocusedContainerColor = ConcatColors.well,
                        cursorColor = ConcatColors.accent,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { runSearch(query) }),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(Radii.md))
                        .background(ConcatColors.accent)
                        .clickable { runSearch(query) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = ConcatIcons.Search,
                        contentDescription = stringResource(R.string.online_searchAction),
                        tint = ConcatColors.onAccent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // ── Quick Category / Mood Chips (tailored for MyInstants when selected!) ──
            val quickTags = when (category) {
                OnlineCategory.Sfx -> if (activeProvider.id == "myinstants") MYINSTANTS_QUICK_TAGS else SFX_QUICK_TAGS
                OnlineCategory.GreenScreen -> GREEN_SCREEN_QUICK_TAGS
                OnlineCategory.GifSticker -> GIF_QUICK_TAGS
                OnlineCategory.NcsMusic -> NCS_QUICK_MOODS
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (tag in quickTags) {
                    val mapped = quickTagQuery(tag, category)
                    ChoiceChip(
                        text = tag,
                        selected = query.equals(mapped, ignoreCase = true) || query.equals(tag, ignoreCase = true),
                        onClick = {
                            query = mapped
                            runSearch(mapped)
                        },
                    )
                }
            }

            // ── Active Download Progress Bar ──
            if (downloadingId != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (downloadProgress > 0.01f) {
                        LinearProgressIndicator(
                            progress = { downloadProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = ConcatColors.accent,
                            trackColor = ConcatColors.raised,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = ConcatColors.accent,
                            trackColor = ConcatColors.raised,
                        )
                    }
                    Text(
                        stringResource(R.string.online_downloading, (downloadProgress * 100f).roundToInt()),
                        style = ConcatType.caption,
                        color = ConcatColors.accent,
                    )
                }
            }

            // ── Notice / API Key Guide Banner ──
            result.notice?.let { note ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(ConcatColors.raised)
                        .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.sm))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(note, style = ConcatType.caption, color = ConcatColors.fgMuted, modifier = Modifier.weight(1f))
                    if (result.missingKeyProvider != null) {
                        Text(
                            stringResource(R.string.online_setupKey),
                            style = ConcatType.caption,
                            color = ConcatColors.accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(Radii.sm))
                                .background(ConcatColors.accentSoft)
                                .clickable { showSettings = true }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // ── Results Area (fills remaining expandable height smoothly without scroll conflict) ──
            if (loading) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ConcatColors.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                }
            } else if (result.items.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.online_emptyResults),
                        style = ConcatType.caption,
                        color = ConcatColors.fgDim,
                    )
                }
            } else if (category == OnlineCategory.GreenScreen || category == OnlineCategory.GifSticker) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 10.dp),
                ) {
                    gridItems(result.items, key = { it.id }) { item ->
                        val cached = OnlineAssetCache.isCached(projectPath, item)
                        OnlineVisualCard(
                            item = item,
                            cached = cached,
                            busyDownload = downloadingId != null,
                            onAdd = { startDownloadAndAdd(item, applyGreenScreen = false) },
                            onAddGreenScreenKey = { startDownloadAndAdd(item, applyGreenScreen = true) },
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 10.dp),
                ) {
                    items(result.items, key = { it.id }) { item ->
                        val cached = OnlineAssetCache.isCached(projectPath, item)
                        OnlineAssetRow(
                            item = item,
                            cached = cached,
                            playing = playingId == item.id,
                            buffering = bufferingId == item.id,
                            busyDownload = downloadingId != null,
                            onPreview = { togglePreview(item) },
                            onAdd = { startDownloadAndAdd(item, applyGreenScreen = false) },
                            onAddGreenScreenKey = { startDownloadAndAdd(item, applyGreenScreen = true) },
                            onCopyCredit = { item.attributionText?.let(::copyCredit) },
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        OnlineSourceSettingsDialog(
            initial = config,
            onSave = { updated ->
                OnlineSourcePrefs.save(context, updated)
                config = updated
                showSettings = false
                runSearch(query)
            },
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun OnlineAssetRow(
    item: OnlineAssetItem,
    cached: Boolean,
    playing: Boolean,
    buffering: Boolean,
    busyDownload: Boolean,
    onPreview: () -> Unit,
    onAdd: () -> Unit,
    onAddGreenScreenKey: () -> Unit,
    onCopyCredit: () -> Unit,
) {
    val isAudio = item.mediaKind == OnlineMediaKind.Audio
    val durText = formatAssetDuration(item.durationSec)

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(ConcatColors.raised)
            .border(1.dp, if (playing) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(Radii.md))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Left: Audio Play/Pause button OR Async Thumbnail preview
        if (isAudio) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (playing) ConcatColors.accent else ConcatColors.panel)
                    .border(1.dp, if (playing) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                    .clickable(onClick = onPreview),
                contentAlignment = Alignment.Center,
            ) {
                if (buffering) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ConcatColors.accent)
                } else {
                    Icon(
                        imageVector = if (playing) ConcatIcons.Pause else ConcatIcons.Play,
                        contentDescription = null,
                        tint = if (playing) ConcatColors.onAccent else ConcatColors.fg,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            RemoteThumbBox(
                url = item.thumbnailUrl,
                fallbackIcon = if (item.category == OnlineCategory.GreenScreen) ConcatIcons.Film else ConcatIcons.Sticker,
            )
        }

        // Middle: Title, Author/Provider, Duration, Cached pill, Optional NCS Copy Credit / Green Screen quick action
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                item.title,
                style = ConcatType.label,
                color = ConcatColors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    buildString {
                        append(item.author)
                        if (durText != null) append(" · $durText")
                        append(" · ${item.fileExtension.uppercase()}")
                    },
                    style = ConcatType.caption.copy(fontSize = 10.sp),
                    color = ConcatColors.fgMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (cached) {
                    Text(
                        stringResource(R.string.online_cachedOffline),
                        style = ConcatType.badge,
                        color = ConcatColors.accent,
                    )
                }
            }
            if (item.category == OnlineCategory.GreenScreen) {
                Text(
                    stringResource(R.string.online_removeGreenScreen),
                    style = ConcatType.badge,
                    color = ConcatColors.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(ConcatColors.accentSoft)
                        .clickable(enabled = !busyDownload, onClick = onAddGreenScreenKey)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            } else if (!item.attributionText.isNullOrBlank()) {
                Text(
                    stringResource(R.string.online_copyCredit),
                    style = ConcatType.badge,
                    color = ConcatColors.fgMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(ConcatColors.panel)
                        .border(1.dp, ConcatColors.line, RoundedCornerShape(6.dp))
                        .clickable(onClick = onCopyCredit)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }

        // Right: "+" download & place onto timeline button
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(ConcatColors.accentSoft)
                .border(1.dp, ConcatColors.accent, CircleShape)
                .clickable(enabled = !busyDownload, onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ConcatIcons.Plus,
                contentDescription = stringResource(R.string.online_addToTimeline),
                tint = ConcatColors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun OnlineVisualCard(
    item: OnlineAssetItem,
    cached: Boolean,
    busyDownload: Boolean,
    onAdd: () -> Unit,
    onAddGreenScreenKey: () -> Unit,
) {
    val durText = formatAssetDuration(item.durationSec)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(ConcatColors.raised)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
            .clickable(enabled = !busyDownload, onClick = onAdd)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(Radii.sm))
                .background(if (item.category == OnlineCategory.GreenScreen) Color(0xFF0E2A1A) else ConcatColors.well),
            contentAlignment = Alignment.Center,
        ) {
            RemoteThumbBox(
                url = item.thumbnailUrl,
                fallbackIcon = if (item.category == OnlineCategory.GreenScreen) ConcatIcons.Film else ConcatIcons.Sticker,
                modifier = Modifier.fillMaxSize(),
            )
            // Top-right quick "+" button
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(ConcatColors.accent)
                    .clickable(enabled = !busyDownload, onClick = onAdd),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ConcatIcons.Plus,
                    contentDescription = stringResource(R.string.online_addToTimeline),
                    tint = ConcatColors.onAccent,
                    modifier = Modifier.size(16.dp),
                )
            }
            // Bottom-left format/duration pill
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    buildString {
                        append(item.fileExtension.uppercase())
                        if (durText != null) append(" · $durText")
                        if (cached) append(" · ✓")
                    },
                    style = ConcatType.badge.copy(fontSize = 9.sp),
                    color = Color.White,
                )
            }
        }
        Text(
            item.title,
            style = ConcatType.caption,
            color = ConcatColors.fg,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.category == OnlineCategory.GreenScreen) {
            Text(
                stringResource(R.string.online_removeGreenScreen),
                style = ConcatType.badge,
                color = ConcatColors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(ConcatColors.accentSoft)
                    .clickable(enabled = !busyDownload, onClick = onAddGreenScreenKey)
                    .padding(horizontal = 7.dp, vertical = 4.dp),
            )
        } else {
            Text(
                item.author,
                style = ConcatType.caption.copy(fontSize = 10.sp),
                color = ConcatColors.fgMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RemoteThumbBox(
    url: String?,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier.size(46.dp),
) {
    var bmp by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", OnlineHttp.BROWSER_UA)
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val bytes = conn.inputStream.use { it.readBytes() }
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(Radii.sm))
            .background(ConcatColors.well)
            .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.sm)),
        contentAlignment = Alignment.Center,
    ) {
        val img = bmp
        if (img != null) {
            Image(img.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(fallbackIcon, contentDescription = null, tint = ConcatColors.fgDim, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun OnlineSourceSettingsDialog(
    initial: OnlineSourceConfig,
    onSave: (OnlineSourceConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var freesound by remember { mutableStateOf(initial.freesoundKey) }
    var pixabay by remember { mutableStateOf(initial.pixabayKey) }
    var pexels by remember { mutableStateOf(initial.pexelsKey) }
    var giphy by remember { mutableStateOf(initial.giphyKey) }
    var tenor by remember { mutableStateOf(initial.tenorKey) }
    var customUrl by remember { mutableStateOf(initial.customCatalogUrl) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConcatColors.launchRaised,
        title = {
            Text(stringResource(R.string.online_settingsTitle), style = ConcatType.title, color = ConcatColors.fg)
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.online_settingsHint),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
                KeyField(stringResource(R.string.online_customJsonLabel), customUrl) { customUrl = it }
                KeyField("Freesound API Key", freesound) { freesound = it }
                KeyField("Pixabay API Key", pixabay) { pixabay = it }
                KeyField("Pexels API Key", pexels) { pexels = it }
                KeyField("GIPHY API Key", giphy) { giphy = it }
                KeyField("Tenor API Key", tenor) { tenor = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        OnlineSourceConfig(
                            freesoundKey = freesound,
                            pixabayKey = pixabay,
                            pexelsKey = pexels,
                            giphyKey = giphy,
                            tenorKey = tenor,
                            customCatalogUrl = customUrl,
                        ),
                    )
                },
            ) { Text(stringResource(R.string.common_save), color = ConcatColors.accent) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun KeyField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, style = ConcatType.caption) },
        singleLine = true,
        textStyle = ConcatType.body.copy(color = ConcatColors.fg),
        modifier = Modifier.fillMaxWidth(),
    )
}
