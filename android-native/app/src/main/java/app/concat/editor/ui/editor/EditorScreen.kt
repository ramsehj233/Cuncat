// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.ui.res.stringResource
import app.concat.editor.R
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectFrameMask
import app.concat.editor.api.ProjectView
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.ExpandablePanelHost
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.ToolButton
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.settings.AutoSavePrefs
import app.concat.editor.ui.shortTimecode
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Dimens
import app.concat.editor.ui.theme.Motion
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Which row of tools shows when nothing is selected. */
private enum class Menu { Root, Audio, Text }

/** A tool's options, open above the toolbar. */
private enum class Panel { Speed, Volume, VocalIsolation, Splice, Opacity, Fade, Crop, Perspective, Mask, Stabilize, Cutout, Animation, Keyframe, ColorStudio, StockOverlay, OnlineAssets, TextNew, TextEdit, Effects, Filters, Transitions, Aspect, Background, Captions, Speech, Voiceover, Stickers, Cover }

/** The panels that belong to the selected clip, closed when it is let go. */
private val CLIP_PANELS = setOf(Panel.Speed, Panel.Volume, Panel.VocalIsolation, Panel.Splice, Panel.Opacity, Panel.Fade, Panel.Crop, Panel.Perspective, Panel.Mask, Panel.Stabilize, Panel.Cutout, Panel.Animation, Panel.Keyframe, Panel.ColorStudio, Panel.TextEdit)

/** One tool of the bottom toolbar. */
private class Tool(val icon: ImageVector, val label: String, val enabled: Boolean = true, val active: Boolean = false, val onClick: () -> Unit)

/**
 * The editor: a top bar, the preview (at most about 42% of
 * the height: the timeline is the product), the transport, the timeline,
 * and a scrollable toolbar whose tools open their options in a panel
 * above it. [startTool] opens a panel at once ("captions", "speech").
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(path: String, session: Int, onClosed: () -> Unit, startTool: String? = null) {
    val application = LocalContext.current.applicationContext as Application
    val model: EditorViewModel = viewModel(
        key = "$path#$session",
        factory = viewModelFactory { initializer { EditorViewModel(application, path) } },
    )
    // The panels' own models, one each per open project: their jobs outlive the panel.
    val captions: CaptionsViewModel = viewModel(
        key = "$path#$session#captions",
        factory = viewModelFactory { initializer { CaptionsViewModel(application, path) } },
    )
    val speech: SpeechViewModel = viewModel(
        key = "$path#$session#speech",
        factory = viewModelFactory { initializer { SpeechViewModel(application, path) } },
    )
    val voiceover: VoiceoverViewModel = viewModel(
        key = "$path#$session#voiceover",
        factory = viewModelFactory { initializer { VoiceoverViewModel(application) } },
    )
    val catalogue: CatalogueViewModel = viewModel(
        key = "catalogue",
        factory = viewModelFactory { initializer { CatalogueViewModel(application) } },
    )
    val ui by model.ui.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(Menu.Root) }
    var panel by remember {
        mutableStateOf(
            when (startTool) {
                "captions" -> Panel.Captions
                "speech" -> Panel.Speech
                else -> null
            },
        )
    }
    var shownPanel by remember { mutableStateOf(panel) }
    if (panel != null) shownPanel = panel
    var catalogueShelf by remember { mutableStateOf<Shelf?>(null) }
    var catalogueAdjust by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var saveDialog by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var inlineEdit by remember { mutableStateOf<String?>(null) }
    var perspectiveEditing by remember { mutableStateOf(false) }
    var perspectiveSnapshot by remember { mutableStateOf<CornerPinState?>(null) }
    LaunchedEffect(ui.selected) {
        perspectiveEditing = false
        perspectiveSnapshot = null
    }
    var translatingClipId by remember { mutableStateOf<String?>(null) }
    var captionsTranslateShortcut by remember { mutableStateOf(false) }
    var captionsOpenNonce by remember { mutableIntStateOf(0) }
    var onlineCategory by remember { mutableStateOf(OnlineCategory.Sfx) }
    var colorStudioTab by remember { mutableStateOf(CapCutColorTab.Adjust) }
    var colorStudioNonce by remember { mutableIntStateOf(0) }

    // Pause when the app is covered; save when it is no longer seen.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> model.pause()
                Lifecycle.Event.ON_STOP -> model.stopped()
                Lifecycle.Event.ON_START -> model.started()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler {
        when {
            perspectiveEditing -> {
                perspectiveSnapshot?.let(model::setClipCornerPin)
                perspectiveEditing = false
                perspectiveSnapshot = null
            }
            inlineEdit != null -> inlineEdit = null
            fullscreen -> fullscreen = false
            panel != null -> panel = null
            ui.selected != null -> model.select(null)
            menu != Menu.Root -> menu = Menu.Root
            else -> model.close(onClosed)
        }
    }

    val pickVisual = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        model.import(uris, audio = false)
    }
    val pickOverlay = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        model.importOverlay(uris)
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.import(uris, audio = true)
    }
    val pickReplacement = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        model.replace(uri)
    }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        model.setCoverPicture(uri)
    }
    val pickReplacementSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        model.replace(uri)
    }
    val pickColorRef = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        model.importColorReference(uri)
    }
    val pickCubeLut = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        model.importCubeLut(uri)
    }
    val saveEditorBundle = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destUri ->
        val staged = ui.exportedBundle
        if (destUri != null && staged != null) {
            model.saveExportedBundleToUri(staged.file, destUri)
        }
    }
    fun addMedia() = pickVisual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))

    val view = ui.view
    // Opened for captions on a project with nothing in it to caption (the
    // home's Auto captions): the video is asked for first, then the
    // captions open on it. Cancelling the pick still opens the captions.
    var askedForVideo by remember { mutableStateOf(startTool != "captions") }
    val pickForCaptions = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.import(listOf(uri), audio = false)
        panel = Panel.Captions
    }
    LaunchedEffect(view != null) {
        if (askedForVideo || view == null) return@LaunchedEffect
        askedForVideo = true
        if (view.clips.none { it.kind.hasSound }) {
            panel = null
            pickForCaptions.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
    }
    val coverImage = remember(ui.cover) { ui.cover?.asImageBitmap() }
    val selected = view?.clip(ui.selected)
    val mainTrackId = view?.let { v -> v.tracks.getOrNull(mainTrackIndex(v))?.id }

    // A clip's panels go when the clip does. When live font/style preview creates a brand-new
    // text clip from Panel.TextNew, seamlessly promote the panel to Panel.TextEdit without closing it.
    LaunchedEffect(selected?.id) {
        if (selected == null && panel in CLIP_PANELS) panel = null
        if (selected != null && panel == Panel.TextNew) {
            panel = if (selected.kind == ClipKind.Text) Panel.TextEdit else null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(ConcatColors.page).safeDrawingPadding()) {
        val total = maxHeight
        val imeVisible = WindowInsets.isImeVisible
        val previewHeight: Dp = if (fullscreen) total - Dimens.topBar - Dimens.transport else total * Dimens.PREVIEW_SHARE
        Column(Modifier.fillMaxSize()) {
            // Everything above the bottom toolbar shares one BoxWithConstraints so any panel
            // can smoothly expand upward over the preview (~50% normal -> ~89% expanded) while
            // staying clipped above the toolbar.
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                val sheetAreaHeight = maxHeight
                Column(Modifier.fillMaxSize()) {
                    TopBar(
                        name = view?.name ?: "",
                        resolution = view?.let { resolutionLabel(it) } ?: "",
                        canExport = view != null && view.clips.isNotEmpty(),
                        saveState = ui.saveState,
                        lastSavedAt = ui.lastSavedAt,
                        autoSaveEnabled = ui.autoSaveEnabled,
                        onClose = { model.close(onClosed) },
                        onRename = { renaming = true },
                        onSave = model::saveProgress,
                        onSaveOptions = { saveDialog = true },
                        onExport = { exporting = true },
                    )

            // The preview, letterboxed on the page.
            BoxWithConstraints(
                Modifier.fillMaxWidth().height(previewHeight).padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (view != null) {
                    val aspect = if (view.height > 0) view.width.toFloat() / view.height else 9f / 16f
                    val roomW = maxWidth - 24.dp
                    val roomH = maxHeight
                    val (w, h) = if (roomW / roomH > aspect) Pair(roomH * aspect, roomH) else Pair(roomW, roomW / aspect)
                    Box(Modifier.size(w, h).background(Color.Black)) {
                        PreviewSurface(model, Modifier.fillMaxSize())
                        if (ui.previewSlower) SlowerPreviewNote(Modifier.align(Alignment.BottomCenter))
                        ui.preloading?.let { (fraction, label) ->
                            val pct = (fraction * 100f).toInt().coerceIn(0, 100)
                            Row(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 10.dp, start = 10.dp, end = 10.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.Black.copy(alpha = 0.84f))
                                    .border(1.dp, ConcatColors.line, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "$label · $pct%",
                                        style = ConcatType.caption,
                                        color = ConcatColors.fg,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    LinearProgressIndicator(
                                        progress = { fraction.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                        color = ConcatColors.accent,
                                        trackColor = ConcatColors.raised,
                                    )
                                }
                                Text(
                                    stringResource(R.string.phonePreload_skip),
                                    style = ConcatType.caption,
                                    color = ConcatColors.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { model.dismissPreload() }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                        }
                        ui.cuttingOut?.let { (fetching, fraction) ->
                            val pct = (fraction * 100f).toInt().coerceIn(0, 100)
                            Row(
                                Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 8.dp, start = 8.dp, end = 8.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.Black.copy(alpha = 0.82f))
                                    .border(1.dp, ConcatColors.line, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        if (ui.cutoutCancelling) {
                                            stringResource(R.string.common_cancel) + "…"
                                        } else {
                                            stringResource(
                                                if (fetching) R.string.clipInspector_fetchingTheModel else R.string.clipInspector_findingTheSubject,
                                                pct,
                                            )
                                        },
                                        style = ConcatType.caption,
                                        color = ConcatColors.fg,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (fraction <= 0.005f && !ui.cutoutCancelling) {
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                            color = ConcatColors.accent,
                                            trackColor = ConcatColors.raised,
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            progress = { fraction.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                            color = ConcatColors.accent,
                                            trackColor = ConcatColors.raised,
                                        )
                                    }
                                }
                                Text(
                                    stringResource(R.string.common_cancel),
                                    style = ConcatType.caption,
                                    color = if (ui.cutoutCancelling) ConcatColors.fgMuted else ConcatColors.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = !ui.cutoutCancelling) { model.cancelCutout() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (ui.cuttingOut == null) {
                            ui.isolatingVoice?.let { (fetching, fraction) ->
                                val pct = (fraction * 100f).toInt().coerceIn(0, 100)
                                Row(
                                    Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 8.dp, start = 8.dp, end = 8.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.Black.copy(alpha = 0.82f))
                                        .border(1.dp, ConcatColors.line, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            if (ui.voiceCancelling) {
                                                stringResource(R.string.common_cancel) + "…"
                                            } else {
                                                stringResource(
                                                    if (fetching) R.string.vocalIso_downloading else R.string.vocalIso_separating,
                                                    pct,
                                                )
                                            },
                                            style = ConcatType.caption,
                                            color = ConcatColors.fg,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (fraction <= 0.005f && !ui.voiceCancelling) {
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                                color = ConcatColors.accent,
                                                trackColor = ConcatColors.raised,
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                progress = { fraction.coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                                color = ConcatColors.accent,
                                                trackColor = ConcatColors.raised,
                                            )
                                        }
                                    }
                                    Text(
                                        stringResource(R.string.common_cancel),
                                        style = ConcatType.caption,
                                        color = if (ui.voiceCancelling) ConcatColors.fgMuted else ConcatColors.accent,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable(enabled = !ui.voiceCancelling) { model.cancelVoiceIsolation() }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                        PreviewOverlay(
                            view = view,
                            position = ui.position,
                            selected = if (inlineEdit != null || perspectiveEditing) null else ui.selected,
                            mainTrackId = mainTrackId,
                            bounds = ui.bounds,
                            onSelect = {
                                model.select(it)
                                if (it != null) menu = Menu.Root
                            },
                            onCommit = { id, p -> model.setTransform(id, p.scale, p.offsetX, p.offsetY, p.rotation) },
                            onEditText = {
                                model.pause()
                                inlineEdit = it
                            },
                            maskEditing = panel == Panel.Mask,
                            onCommitMask = { _, masks ->
                                model.setLook(R.string.mask_title, JSONObject().put("masks", masks))
                            },
                        )
                        if (perspectiveEditing && selected != null) {
                            PerspectivePinOverlay(
                                view = view,
                                clip = selected,
                                position = ui.position,
                                bounds = ui.bounds,
                                initial = CornerPinState.fromClip(selected),
                                onLiveChange = model::liveUpdateCornerPin,
                                onConfirm = { finalPin ->
                                    model.setClipCornerPin(finalPin)
                                    perspectiveEditing = false
                                    perspectiveSnapshot = null
                                },
                                onCancel = {
                                    perspectiveSnapshot?.let(model::setClipCornerPin)
                                    perspectiveEditing = false
                                    perspectiveSnapshot = null
                                },
                            )
                        }
                        if (panel == Panel.Effects && selected != null) {
                            val lightIdx = selected.videoEffects.indexOfLast { it.enabled && it.id in DIRECTIONAL_LIGHT_IDS }
                            if (lightIdx >= 0) {
                                val lightLink = selected.videoEffects[lightIdx]
                                val isLegacyFlare = lightLink.id == "concat.lens-flare"
                                val xKey = if (isLegacyFlare) "x" else "light_x"
                                val yKey = if (isLegacyFlare) "y" else "light_y"
                                LightDirectionOverlay(
                                    xPercent = lightLink.params[xKey] ?: 50.0,
                                    yPercent = lightLink.params[yKey] ?: 25.0,
                                    angleDeg = lightLink.params["angle"] ?: 90.0,
                                    hasAngle = !isLegacyFlare,
                                    onCommit = { lx, ly, ang ->
                                        model.setLightSource(selected.id, lightIdx, xKey, yKey, lx, ly, if (isLegacyFlare) null else ang)
                                    },
                                )
                            }
                        }
                        if (panel == Panel.ColorStudio && selected != null && ui.colorGrade.splitCompare in 0.005..0.995) {
                            SplitCompareOverlay(
                                splitPosition = ui.colorGrade.splitCompare.toFloat(),
                                onChange = {},
                                onCommit = { pos ->
                                    model.updateColorGrade(ui.colorGrade.copy(splitCompare = pos.toDouble()))
                                },
                            )
                        }
                        inlineEdit?.let { id ->
                            view.clip(id)?.let { clip ->
                                InlineTextEditor(clip, w, h, onDone = { content ->
                                    val style = clip.text
                                    model.saveText(
                                        clip.id, content,
                                        style?.optDouble("fontSize", 0.07) ?: 0.07,
                                        style?.optString("color", "#ffffff") ?: "#ffffff",
                                    )
                                    inlineEdit = null
                                })
                            }
                        }
                    }
                }
            }

            Transport(
                position = ui.position,
                duration = view?.duration ?: 0.0,
                playing = ui.playing,
                canUndo = view?.canUndo == true,
                canRedo = view?.canRedo == true,
                canSaveFrame = view?.clips?.isNotEmpty() == true,
                keyframe = selected?.takeIf { it.keyframeable }?.let { clip ->
                    val at = ((ui.position - clip.start) / clip.duration.coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
                    clip.keyedAt(at, 0.5 / ((view?.fps ?: 30.0) * clip.duration.coerceAtLeast(1e-6)))
                },
                fullscreen = fullscreen,
                onPlay = model::togglePlay,
                onUndo = model::undo,
                onRedo = model::redo,
                onSaveFrame = model::saveHdFrame,
                onKeyframe = { model.toggleKeyframe() },
                onFullscreen = { fullscreen = !fullscreen },
            )

                    if (!fullscreen) {
                        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                            if (view != null) {
                                Timeline(
                                    view = view,
                                    projectPath = path,
                                    media = application.concat.media,
                                    position = ui.position,
                                    selected = ui.selected,
                                    onScrub = model::scrubTo,
                                    onSelect = {
                                        model.select(it)
                                        if (it != null) menu = Menu.Root
                                    },
                                    onMove = model::move,
                                    onTrim = model::trim,
                                    onAddMedia = ::addMedia,
                                    onTransition = { next ->
                                        model.select(next)
                                        panel = Panel.Transitions
                                    },
                                    onMuteTrack = model::setTrackSoundMuted,
                                    onCover = {
                                        model.select(null)
                                        panel = Panel.Cover
                                    },
                                    cover = coverImage,
                                )
                            }
                        }
                    }
                }

                if (!fullscreen) {
                    PanelSlot(visible = panel != null, modifier = Modifier.align(Alignment.BottomCenter)) {
                        ExpandablePanelHost(
                            panelKey = shownPanel,
                            availableHeight = sheetAreaHeight,
                            forceCompact = perspectiveEditing || shownPanel == Panel.Mask,
                            onDismiss = {
                                perspectiveEditing = false
                                perspectiveSnapshot = null
                                panel = null
                            },
                        ) { _ ->
                            val close = { panel = null }
                            when (shownPanel) {
                                Panel.Speed -> selected?.let { SpeedPanel(it, model::setSpeed, close) }
                                Panel.Volume -> selected?.let {
                                    VolumePanel(
                                        clip = it,
                                        onApply = model::setVolume,
                                        onMute = model::toggleMute,
                                        onDetachAudio = model::detachAudio,
                                        onOpenVocalIsolation = { panel = Panel.VocalIsolation },
                                        onAudioProcessor = model::setAudioProcessor,
                                        onClose = close,
                                    )
                                }
                                Panel.VocalIsolation -> selected?.takeIf { it.kind.hasSound }?.let {
                                    VocalIsolationPanel(
                                        clip = it,
                                        voiceStatus = ui.voiceStatus,
                                        isolating = ui.isolatingVoice,
                                        cancelling = ui.voiceCancelling,
                                        onRefreshStatus = model::refreshVoiceStatus,
                                        onDownloadModel = model::downloadVoiceModel,
                                        onApply = model::applyVocalIsolation,
                                        onReset = model::resetVocalIsolation,
                                        onCancel = model::cancelVoiceIsolation,
                                        onClose = close,
                                    )
                                }
                                Panel.Splice -> selected?.let { SplicePanel(it, model::setBlend, model::setOpacity, close) }
                                Panel.Opacity -> selected?.let { OpacityPanel(it, model::setOpacity, close) }
                                Panel.Fade -> selected?.let { FadePanel(it, model::setFades, close) }
                                Panel.Crop -> selected?.let { CropPanel(it, { patch -> model.setLook(R.string.clipInspector_crop, patch) }, close) }
                                Panel.Perspective -> selected?.takeIf { it.kind == ClipKind.Image || it.kind == ClipKind.Video || it.kind == ClipKind.Shape }?.let { clip ->
                                    ImagePerspectivePanel(
                                        clip = clip,
                                        perspectiveEditing = perspectiveEditing,
                                        onTogglePerspectiveOverlay = { on ->
                                            if (on) perspectiveSnapshot = CornerPinState.fromClip(clip)
                                            perspectiveEditing = on
                                        },
                                        onCornerPin = model::setClipCornerPin,
                                        onPerspective = model::setClipPerspective,
                                        onApplyAll = { pin, pitch, yaw, roll, depth, zoom ->
                                            model.applyPerspectiveToAll(clip.kind, pin, pitch, yaw, roll, depth, zoom)
                                        },
                                        onClose = {
                                            perspectiveEditing = false
                                            perspectiveSnapshot = null
                                            close()
                                        },
                                    )
                                }
                                Panel.Mask -> selected?.let {
                                    MaskPanel(
                                        clip = it,
                                        frameMask = view?.frameMask ?: ProjectFrameMask(),
                                        onApply = { patch -> model.setLook(R.string.mask_title, patch) },
                                        onApplyAllClips = model::applyMaskToAllClips,
                                        onFrameMask = model::setProjectFrameMask,
                                        onClose = close,
                                    )
                                }
                                Panel.Stabilize -> selected?.let { StabilizePanel(it, ui.stabilizing, model::setStabilize, model::cancelStabilize, close) }
                                Panel.Cutout -> selected?.let { CutoutPanel(it, ui.cuttingOut, ui.cutoutCancelling, model::setCutout, model::cancelCutout, model::setChromaKey, close) }
                                Panel.Animation -> selected?.let { AnimationPanel(it, { patch -> model.setLook(R.string.phoneClipLook_animation, patch) }, close) }
                                Panel.Keyframe -> selected?.takeIf { it.keyframeable }?.let { clip ->
                                    KeyframePanel(
                                        clip = clip,
                                        position = ui.position,
                                        fps = view?.fps ?: 30.0,
                                        onToggleChannel = model::toggleKeyframeChannel,
                                        onSetValue = model::setKeyframeValue,
                                        onJumpTo = model::jumpToKeyframeTime,
                                        onPrev = model::jumpToPrevKeyframe,
                                        onNext = model::jumpToNextKeyframe,
                                        onEaseChannel = model::setKeyframeEaseForChannel,
                                        onClearChannel = model::clearChannelKeyframes,
                                        onClose = close,
                                    )
                                }
                                Panel.StockOverlay -> StockOverlayPanel(
                                    onPickGallery = { pickOverlay.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                                    onPickStock = model::addStockOverlay,
                                    onClose = close,
                                )
                                Panel.OnlineAssets -> OnlineAssetBrowserPanel(
                                    projectPath = path,
                                    initialCategory = onlineCategory,
                                    onAddAsset = model::addOnlineAsset,
                                    onMessage = model::notify,
                                    onClose = close,
                                )
                                Panel.ColorStudio -> selected?.let { clip ->
                                    LaunchedEffect(clip.id) { model.loadColorStudio() }
                                    ColorStudioPanel(
                                        grade = ui.colorGrade,
                                        scopes = ui.colorScopes,
                                        presets = ui.colorPresets,
                                        busy = ui.colorBusy,
                                        initialTab = colorStudioTab,
                                        openNonce = colorStudioNonce,
                                        filterTabContent = {
                                            EmbeddedFilterTab(
                                                catalogue = catalogue,
                                                editor = model,
                                                onMore = {
                                                    catalogueAdjust = false
                                                    catalogueShelf = Shelf.Filters
                                                },
                                                onPickLut = { pickCubeLut.launch(arrayOf("*/*")) },
                                            )
                                        },
                                        onUpdate = model::updateColorGrade,
                                        onApplyAllClips = model::applyColorGradeToAllClips,
                                        onOpenFilters = {
                                            colorStudioTab = CapCutColorTab.Filter
                                            colorStudioNonce++
                                        },
                                        onPickReference = {
                                            pickColorRef.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                        },
                                        onApplyMatch = model::applyColorMatch,
                                        onPickLut = { pickCubeLut.launch(arrayOf("*/*")) },
                                        onRefreshScopes = model::refreshColorScopes,
                                        onSavePreset = model::saveColorPreset,
                                        onApplyPreset = model::applyColorPreset,
                                        onDeletePreset = model::deleteColorPreset,
                                        onReset = model::resetColorGrade,
                                        onClose = close,
                                    )
                                }
                                Panel.TextNew, Panel.TextEdit -> {
                                    val clip = if (shownPanel == Panel.TextEdit) selected else null
                                    if (shownPanel == Panel.TextNew || clip != null) {
                                        val isCaption = clip?.let { c -> view?.tracks?.firstOrNull { it.id == c.trackId }?.captions != null } == true
                                        TextPanel(
                                            existing = clip,
                                            fonts = ui.fonts,
                                            onLiveChange = { style -> model.liveUpdateText(clip?.id, style) },
                                            onSave = { style -> model.saveTextFull(clip?.id, style) },
                                            onApplyToAll = model::applyStyleToAllText,
                                            onPerspective = model::setClipPerspective,
                                            perspectiveEditing = perspectiveEditing,
                                            onTogglePerspectiveOverlay = { on ->
                                                if (on) perspectiveSnapshot = CornerPinState.fromClip(clip)
                                                perspectiveEditing = on
                                            },
                                            onCornerPin = model::setClipCornerPin,
                                            onApplyCornerPinAll = { pin, pitch, yaw, roll, depth, zoom ->
                                                model.applyCornerPinToAllText(pin, pitch, yaw, roll, depth, zoom)
                                            },
                                            onOpenTranslate = clip?.let { c -> { translatingClipId = c.id } },
                                            onClose = {
                                                perspectiveEditing = false
                                                perspectiveSnapshot = null
                                                close()
                                            },
                                            caption = isCaption,
                                        )
                                    }
                                }
                                Panel.Effects -> PackagePanel(Shelf.Effects, catalogue, model, onMore = {
                                    catalogueAdjust = false
                                    catalogueShelf = Shelf.Effects
                                }, onClose = close)
                                Panel.Filters -> PackagePanel(Shelf.Filters, catalogue, model, onMore = {
                                    catalogueAdjust = false
                                    catalogueShelf = Shelf.Filters
                                }, onClose = close)
                                Panel.Transitions -> PackagePanel(Shelf.Transitions, catalogue, model, onMore = {
                                    catalogueAdjust = false
                                    catalogueShelf = Shelf.Transitions
                                }, onClose = close)
                                Panel.Aspect -> view?.let { v -> AspectPanel(v, { model.setAspect(it.width, it.height) }, model::setProjectFrameMask, close) }
                                Panel.Background -> BackgroundPanel(model::setBackground, close)
                                Panel.Cover -> CoverPanel(
                                    ui.cover,
                                    named = view?.cover != null,
                                    onFrame = model::setCoverFrame,
                                    onPicture = { pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                    onReset = model::resetCover,
                                    onClose = close,
                                )
                                Panel.Stickers -> StickersPanel(ui.stickers, { card -> model.addSticker(card, stickerName(application, card)) }, close)
                                Panel.Captions -> CaptionsSheet(
                                    captions = captions,
                                    editor = model,
                                    preferClip = selected?.id,
                                    startWithTranslate = captionsTranslateShortcut,
                                    openNonce = captionsOpenNonce,
                                    onDismiss = close,
                                )
                                Panel.Speech -> SpeechSheet(speech, model, onDismiss = close)
                                Panel.Voiceover -> VoiceoverSheet(voiceover, model, onDismiss = close)
                                null -> Unit
                            }
                        }
                    }
                }
            }

            if (!fullscreen && !imeVisible) {
                val tools = toolsFor(
                    selected = selected,
                    menu = menu,
                    mainTrackId = mainTrackId,
                    panel = panel,
                    colorStudioTab = colorStudioTab,
                    actions = ToolActions(
                        openPanel = { target ->
                            if (target == Panel.Captions && panel != Panel.Captions) {
                                captionsTranslateShortcut = false
                                captionsOpenNonce++
                            }
                            panel = if (panel == target) null else target
                        },
                        openColorStudio = { tab ->
                            if (panel == Panel.ColorStudio && colorStudioTab == tab) {
                                panel = null
                            } else {
                                colorStudioTab = tab
                                colorStudioNonce++
                                panel = Panel.ColorStudio
                            }
                        },
                        openTranslateCaptions = {
                            captionsTranslateShortcut = true
                            captionsOpenNonce++
                            panel = Panel.Captions
                        },
                        openOnlineAssets = { cat ->
                            onlineCategory = cat
                            panel = Panel.OnlineAssets
                        },
                        setMenu = { menu = it },
                        deselect = {
                            model.select(null)
                            panel = null
                        },
                        addMedia = ::addMedia,
                        addOverlay = { panel = Panel.StockOverlay },
                        addAudio = { pickAudio.launch(arrayOf("audio/*")) },
                        replace = { sound ->
                            if (sound) pickReplacementSound.launch(arrayOf("audio/*"))
                            else pickReplacement.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        },
                        reversing = ui.reversing,
                        view = view,
                        selectMain = { model.selectAtPlayhead(mainTrackId) },
                        split = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            model.split()
                        },
                        catalogue = { shelf, adjust ->
                            catalogueAdjust = adjust
                            catalogueShelf = shelf
                        },
                        model = model,
                    ),
                )
                Toolbar(tools, key = "${selected?.kind}-${selected != null}-$menu")
            }
        }

        // What the editor has to say, for a moment, over the bottom of the preview.
        ui.message?.let { message ->
            LaunchedEffect(message) {
                delay(3500)
                model.dismissMessage()
            }
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = Dimens.topBar + previewHeight - 52.dp).padding(horizontal = Spacing.xl)
                    .clip(RoundedCornerShape(Radii.lg)).background(ConcatColors.raised).clickable { model.dismissMessage() }
                    .padding(horizontal = Spacing.lg, vertical = 10.dp),
            ) { Text(message, style = ConcatType.label, color = ConcatColors.fg, textAlign = TextAlign.Center) }
        }
    }

    catalogueShelf?.let { shelf ->
        CatalogueSheet(shelf, catalogue, model, catalogueAdjust, onDismiss = { catalogueShelf = null })
    }
    if (exporting) ExportSheet(model, onDismiss = { exporting = false })
    if (renaming && view != null) {
        RenameDialog(view.name, onDismiss = { renaming = false }) {
            model.rename(it)
            renaming = false
        }
    }
    val context = LocalContext.current
    if (saveDialog) {
        SaveProgressDialog(
            saveState = ui.saveState,
            lastSavedAt = ui.lastSavedAt,
            autoSaveEnabled = ui.autoSaveEnabled,
            intervalSec = ui.autoSaveIntervalSec,
            onSaveNow = {
                model.saveProgress()
                saveDialog = false
            },
            onExportBundle = {
                saveDialog = false
                model.exportProjectBundle()
            },
            onUpdateAutoSave = model::setAutoSave,
            onDismiss = { saveDialog = false },
        )
    }
    ui.exportedBundle?.let { bundle ->
        val sizeText = Formatter.formatShortFileSize(context, bundle.bytes)
        AlertDialog(
            onDismissRequest = model::dismissExportedBundle,
            containerColor = ConcatColors.launchRaised,
            title = { Text(stringResource(R.string.bundle_readyTitle), style = ConcatType.title, color = ConcatColors.fg) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(
                        stringResource(R.string.bundle_readyBody, bundle.fileName, bundle.filesCount, sizeText),
                        style = ConcatType.body,
                        color = ConcatColors.fgMuted,
                    )
                    if (bundle.missing.isNotEmpty()) {
                        val previewMissing = bundle.missing.take(3).joinToString("\n") { "• $it" }
                        Text(
                            stringResource(R.string.bundle_missingWarning, bundle.missing.size) + "\n$previewMissing",
                            style = ConcatType.caption,
                            color = ConcatColors.warn,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { saveEditorBundle.launch(bundle.fileName) }) {
                    Text(stringResource(R.string.bundle_saveToDevice), color = ConcatColors.accent)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    TextButton(onClick = {
                        try {
                            val shareUri = FileProvider.getUriForFile(context, "${context.packageName}.files", bundle.file)
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/octet-stream"
                                putExtra(Intent.EXTRA_STREAM, shareUri)
                                putExtra(Intent.EXTRA_SUBJECT, bundle.fileName)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(intent, bundle.fileName))
                            model.dismissExportedBundle()
                        } catch (_: Exception) {
                            saveEditorBundle.launch(bundle.fileName)
                        }
                    }) { Text(stringResource(R.string.bundle_share)) }
                    TextButton(onClick = model::dismissExportedBundle) { Text(stringResource(R.string.common_cancel)) }
                }
            },
        )
    }
    translatingClipId?.let { targetId ->
        val clip = view?.clip(targetId)
        if (clip == null || clip.kind != ClipKind.Text) {
            translatingClipId = null
        } else {
            val trackTexts = view.clips
                .filter { it.trackId == clip.trackId && it.kind == ClipKind.Text }
                .sortedBy { it.start }
            val singleText = clip.text?.optString("content")?.ifBlank { clip.name } ?: clip.name
            val trackContents = trackTexts.map { c -> c.text?.optString("content")?.ifBlank { c.name } ?: c.name }
            TranslateTextDialog(
                sourceTexts = listOf(singleText),
                allTrackTexts = trackContents,
                onApply = { translated, applyAll ->
                    val updates = if (applyAll) {
                        trackTexts.map { it.id }.zip(translated)
                    } else {
                        listOf(clip.id to (translated.firstOrNull() ?: singleText))
                    }
                    model.applyTranslatedTexts(updates)
                    translatingClipId = null
                },
                onDismiss = { translatingClipId = null },
            )
        }
    }
}

/** Where a tool's panel slides up from the toolbar, and back down. */
@Composable
private fun PanelSlot(visible: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically(Motion.tweenMedium()) { it } + fadeIn(Motion.tweenShort()),
        exit = slideOutVertically(Motion.tweenShort()) { it } + fadeOut(Motion.tweenShort()),
    ) { content() }
}

private fun resolutionLabel(view: ProjectView): String = when (minOf(view.width, view.height)) {
    in 2000..Int.MAX_VALUE -> "4K"
    in 1300..1999 -> "2K"
    in 1000..1299 -> "1080P"
    in 700..999 -> "720P"
    else -> "${minOf(view.width, view.height)}P"
}

@Composable
private fun TopBar(
    name: String,
    resolution: String,
    canExport: Boolean,
    saveState: SaveState,
    lastSavedAt: Long?,
    autoSaveEnabled: Boolean,
    onClose: () -> Unit,
    onRename: () -> Unit,
    onSave: () -> Unit,
    onSaveOptions: () -> Unit,
    onExport: () -> Unit,
) {
    val savedTime = remember(lastSavedAt) {
        lastSavedAt?.let { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) }
    }
    val statusText = when (saveState) {
        SaveState.Saving -> stringResource(R.string.phoneSave_saving)
        SaveState.Unsaved -> stringResource(R.string.phoneSave_unsaved)
        SaveState.Error -> stringResource(R.string.phoneSave_failed)
        SaveState.Saved -> when {
            savedTime != null && autoSaveEnabled -> stringResource(R.string.phoneSave_autoSavedAt, savedTime)
            savedTime != null -> stringResource(R.string.phoneSave_savedAt, savedTime)
            autoSaveEnabled -> stringResource(R.string.phoneSave_autoOn)
            else -> stringResource(R.string.common_saved)
        }
    }
    val statusColor = when (saveState) {
        SaveState.Unsaved -> ConcatColors.accent
        SaveState.Error -> ConcatColors.danger
        else -> ConcatColors.fgDim
    }
    Row(
        Modifier.fillMaxWidth().height(Dimens.topBar).padding(horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(ConcatIcons.Close, stringResource(R.string.phoneEditor_saveAndClose), onClose)
        Column(
            Modifier.weight(1f).fillMaxHeight().padding(horizontal = Spacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                name,
                style = ConcatType.heading,
                color = ConcatColors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClickLabel = stringResource(R.string.phoneCommon_rename), onClick = onRename),
            )
            Row(
                Modifier.clip(RoundedCornerShape(Radii.sm))
                    .clickable(onClickLabel = stringResource(R.string.phoneSave_title), onClick = onSaveOptions)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(statusColor))
                Text(statusText, style = ConcatType.caption.copy(fontSize = 10.sp), color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconAction(
            ConcatIcons.Save,
            stringResource(R.string.phoneSave_saveNow),
            onSave,
            enabled = saveState != SaveState.Saving,
            tint = when (saveState) {
                SaveState.Unsaved -> ConcatColors.accent
                SaveState.Error -> ConcatColors.danger
                else -> ConcatColors.fg
            },
            size = 18.dp,
            box = 34.dp,
        )
        if (resolution.isNotEmpty()) {
            Box(
                Modifier.height(28.dp).clip(RoundedCornerShape(Radii.sm)).border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.sm))
                    .clickable(onClickLabel = stringResource(R.string.phoneEditor_exportSettings), onClick = onExport).padding(horizontal = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(resolution, style = ConcatType.badge.copy(fontSize = 11.sp), color = ConcatColors.fg)
                    ConcatIcon(ConcatIcons.ChevronDown, tint = ConcatColors.fgMuted, size = 14.dp)
                }
            }
        }
        Spacer(Modifier.width(Spacing.xs))
        AccentButton(stringResource(R.string.common_export), onExport, enabled = canExport, height = 32.dp, modifier = Modifier.padding(end = Spacing.xs))
    }
}

@Composable
private fun Transport(
    position: Double,
    duration: Double,
    playing: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    canSaveFrame: Boolean,
    keyframe: Boolean?,
    fullscreen: Boolean,
    onPlay: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveFrame: () -> Unit,
    onKeyframe: () -> Unit,
    onFullscreen: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(Dimens.transport).padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = ConcatColors.fg)) { append(shortTimecode(position)) }
                withStyle(SpanStyle(color = ConcatColors.fgDim)) { append(" / " + shortTimecode(duration)) }
            },
            style = ConcatType.timecode,
            modifier = Modifier.weight(1f),
        )
        IconAction(if (playing) ConcatIcons.Pause else ConcatIcons.Play, stringResource(if (playing) R.string.previewPane_pause else R.string.previewPane_play), onPlay, enabled = duration > 0, size = 24.dp, box = 44.dp)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (keyframe != null) {
                IconAction(
                    if (keyframe) ConcatIcons.KeyframeFilled else ConcatIcons.Keyframe,
                    stringResource(R.string.phoneEditor_keyframe),
                    onKeyframe,
                    tint = if (keyframe) ConcatColors.accent else ConcatColors.fg,
                    size = 18.dp,
                    box = 34.dp,
                )
            }
            IconAction(ConcatIcons.Image, stringResource(R.string.previewPane_saveHdFrame), onSaveFrame, enabled = canSaveFrame, size = 18.dp, box = 34.dp)
            IconAction(ConcatIcons.Undo, stringResource(R.string.studio_undo), onUndo, enabled = canUndo, size = 19.dp, box = 34.dp)
            IconAction(ConcatIcons.Redo, stringResource(R.string.studio_redo), onRedo, enabled = canRedo, size = 19.dp, box = 34.dp)
            IconAction(ConcatIcons.Maximize, stringResource(if (fullscreen) R.string.phoneEditor_leaveFullScreen else R.string.phoneEditor_fullScreen), onFullscreen, size = 18.dp, box = 34.dp,
                tint = if (fullscreen) ConcatColors.accent else ConcatColors.fg)
        }
    }
}

@Composable
private fun Toolbar(tools: List<Tool>, key: String) {
    Box(Modifier.fillMaxWidth().height(Dimens.toolbar).background(ConcatColors.launchPanel)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(ConcatColors.line))
        // Keyed by what is selected, not by the tools' states, so a tool
        // lighting up does not swap the row (and lose its scroll).
        Crossfade(targetState = key, animationSpec = Motion.tweenShort(), label = "toolbar") { _ ->
            val shown = tools
            Row(
                Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.xs, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((i, tool) in shown.withIndex()) {
                    if (i == 0 && tool.label.isEmpty()) {
                        // The way back: a narrow chevron and a rule after it.
                        Box(
                            Modifier.width(44.dp).fillMaxHeight().clip(RoundedCornerShape(Radii.md)).clickable(onClickLabel = stringResource(R.string.phoneCommon_back), onClick = tool.onClick),
                            contentAlignment = Alignment.Center,
                        ) { ConcatIcon(tool.icon, size = 22.dp, label = stringResource(R.string.phoneCommon_back)) }
                        Box(Modifier.width(1.dp).height(32.dp).background(ConcatColors.lineStrong))
                        Spacer(Modifier.width(Spacing.xs))
                    } else {
                        ToolButton(tool.icon, tool.label, tool.onClick, active = tool.active, enabled = tool.enabled)
                    }
                }
            }
        }
    }
}

private class ToolActions(
    val openPanel: (Panel) -> Unit,
    val openColorStudio: (CapCutColorTab) -> Unit,
    val openTranslateCaptions: () -> Unit,
    val openOnlineAssets: (OnlineCategory) -> Unit,
    val setMenu: (Menu) -> Unit,
    val deselect: () -> Unit,
    val addMedia: () -> Unit,
    val addOverlay: () -> Unit,
    val addAudio: () -> Unit,
    /** A file picked to stand in for the selected clip's: a sound file when true. */
    val replace: (Boolean) -> Unit,
    /** The clip a reverse is being written for, and how far it is. */
    val reversing: Pair<String, Float>?,
    /** The project as it stands: which files are a template's slots. */
    val view: ProjectView?,
    val selectMain: () -> Unit,
    val split: () -> Unit,
    val catalogue: (Shelf, Boolean) -> Unit,
    val model: EditorViewModel,
)

/** The toolbar for what is selected (or the menu open when nothing is): only what the engine does. */
@Composable
private fun toolsFor(
    selected: Clip?,
    menu: Menu,
    mainTrackId: String?,
    panel: Panel?,
    colorStudioTab: CapCutColorTab,
    actions: ToolActions,
): List<Tool> {
    val a = actions
    val m = a.model
    fun open(which: Panel) = { a.openPanel(which) }
    if (selected == null) {
        return when (menu) {
            Menu.Root -> listOf(
                Tool(ConcatIcons.Razor, stringResource(R.string.titleBar_edit), onClick = a.selectMain),
                Tool(ConcatIcons.Music, stringResource(R.string.common_audio)) { a.setMenu(Menu.Audio) },
                Tool(ConcatIcons.TextMark, stringResource(R.string.common_text)) { a.setMenu(Menu.Text) },
                Tool(ConcatIcons.Sticker, stringResource(R.string.mediaPane_stickers), active = panel == Panel.Stickers, onClick = open(Panel.Stickers)),
                Tool(ConcatIcons.Image, stringResource(R.string.phoneEditor_overlay), onClick = a.addOverlay),
                Tool(ConcatIcons.Search, stringResource(R.string.online_toolbarShort), active = panel == Panel.OnlineAssets) {
                    a.openOnlineAssets(OnlineCategory.Sfx)
                },
                Tool(ConcatIcons.Sparkle, stringResource(R.string.common_effects), active = panel == Panel.Effects) {
                    if (a.view?.clips?.isNotEmpty() == true) {
                        a.selectMain()
                        a.openPanel(Panel.Effects)
                    } else {
                        a.openPanel(Panel.Effects)
                    }
                },
                Tool(
                    ConcatIcons.Filter,
                    stringResource(R.string.mediaPane_filters),
                    active = panel == Panel.Filters || (panel == Panel.ColorStudio && colorStudioTab == CapCutColorTab.Filter),
                ) {
                    if (a.view?.clips?.isNotEmpty() == true) {
                        a.selectMain()
                        a.openColorStudio(CapCutColorTab.Filter)
                    } else {
                        a.openPanel(Panel.Filters)
                    }
                },
                Tool(
                    ConcatIcons.Sliders,
                    stringResource(R.string.common_adjust),
                    active = panel == Panel.ColorStudio && colorStudioTab != CapCutColorTab.Filter,
                ) {
                    if (a.view?.clips?.isNotEmpty() == true) {
                        a.selectMain()
                        a.openColorStudio(CapCutColorTab.Adjust)
                    }
                },
                Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
                Tool(ConcatIcons.Transition, stringResource(R.string.mediaPane_transitions), active = panel == Panel.Transitions, onClick = open(Panel.Transitions)),
                Tool(ConcatIcons.Fit, stringResource(R.string.phoneEditor_aspect), active = panel == Panel.Aspect, onClick = open(Panel.Aspect)),
                Tool(ConcatIcons.Slot, stringResource(R.string.clipInspector_background), active = panel == Panel.Background, onClick = open(Panel.Background)),
                Tool(ConcatIcons.Import, stringResource(R.string.common_media), onClick = a.addMedia),
            )
            Menu.Audio -> listOf(
                Tool(ConcatIcons.ChevronLeft, "") { a.setMenu(Menu.Root) },
                Tool(ConcatIcons.Import, stringResource(R.string.sounds_sounds), onClick = a.addAudio),
                Tool(ConcatIcons.Search, stringResource(R.string.online_audioShort), active = panel == Panel.OnlineAssets) {
                    a.openOnlineAssets(OnlineCategory.Sfx)
                },
                Tool(
                    ConcatIcons.Music,
                    stringResource(R.string.studio_detachAudio),
                    enabled = a.view?.clips?.any { it.kind == ClipKind.Video } == true,
                    onClick = m::detachAudio,
                ),
                Tool(
                    ConcatIcons.Waveform,
                    stringResource(R.string.vocalIso_title),
                    enabled = a.view?.clips?.any { it.kind.hasSound } == true,
                ) {
                    val soundClip = a.view?.clips?.firstOrNull { it.kind.hasSound }
                    if (soundClip != null) {
                        a.selectMain()
                        if (a.view.clip(m.ui.value.selected)?.kind?.hasSound != true) {
                            m.select(soundClip.id)
                        }
                        a.openPanel(Panel.VocalIsolation)
                    }
                },
                Tool(ConcatIcons.Mic, stringResource(R.string.voiceover_title), active = panel == Panel.Voiceover, onClick = open(Panel.Voiceover)),
                Tool(ConcatIcons.Waveform, stringResource(R.string.speech_textToSpeech), active = panel == Panel.Speech, onClick = open(Panel.Speech)),
                Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
            )
            Menu.Text -> listOf(
                Tool(ConcatIcons.ChevronLeft, "") { a.setMenu(Menu.Root) },
                Tool(ConcatIcons.Plus, stringResource(R.string.phonePanels_addText), active = panel == Panel.TextNew, onClick = open(Panel.TextNew)),
                Tool(ConcatIcons.Rows, stringResource(R.string.mediaPane_autoCaptions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
                Tool(ConcatIcons.Waveform, stringResource(R.string.speech_textToSpeech), active = panel == Panel.Speech, onClick = open(Panel.Speech)),
            )
        }
    }
    val back = Tool(ConcatIcons.ChevronLeft, "", onClick = a.deselect)
    if (selected.kind == ClipKind.Transition) {
        return listOf(
            back,
            Tool(ConcatIcons.Transition, stringResource(R.string.phoneEditor_change), active = panel == Panel.Transitions, onClick = open(Panel.Transitions)),
            Tool(ConcatIcons.Sliders, stringResource(R.string.common_adjust)) { a.catalogue(Shelf.Transitions, true) },
            Tool(ConcatIcons.Copy, stringResource(R.string.studio_duplicate), onClick = m::duplicate),
            Tool(ConcatIcons.Trash, stringResource(R.string.common_delete), onClick = m::delete),
        )
    }
    val picture = selected.kind == ClipKind.Video || selected.kind == ClipKind.Image
    val visual = selected.kind != ClipKind.Audio && selected.kind != ClipKind.SoundLayer
    val isOverlay = visual && selected.trackId != mainTrackId
    val sound = selected.kind == ClipKind.Video || selected.kind == ClipKind.Audio
    val moved = selected.scale != 1.0 || selected.offsetX != 0.0 || selected.offsetY != 0.0 || selected.rotation != 0.0
    val spliceTool = Tool(
        ConcatIcons.Transition,
        stringResource(R.string.splice_title),
        active = panel == Panel.Splice || selected.blend != "normal",
        onClick = open(Panel.Splice),
    )
    return buildList {
        add(back)
        if (selected.kind == ClipKind.Text) add(Tool(ConcatIcons.TextMark, stringResource(R.string.titleBar_edit), active = panel == Panel.TextEdit, onClick = open(Panel.TextEdit)))
        add(Tool(ConcatIcons.Split, stringResource(R.string.phoneEditor_split), onClick = a.split))
        if (isOverlay) add(spliceTool)
        if (selected.kind != ClipKind.Text && selected.kind != ClipKind.Layer && selected.kind != ClipKind.SoundLayer) {
            add(Tool(ConcatIcons.SpeedConstant, stringResource(R.string.common_speed), active = panel == Panel.Speed, onClick = open(Panel.Speed)))
        }
        if (sound) add(Tool(ConcatIcons.Volume, stringResource(R.string.phoneCommon_volume), active = panel == Panel.Volume, onClick = open(Panel.Volume)))
        if (sound) add(Tool(ConcatIcons.Waveform, stringResource(R.string.vocalIso_title), active = panel == Panel.VocalIsolation || selected.hasVocalIsolation, onClick = open(Panel.VocalIsolation)))
        if (selected.kind == ClipKind.Video) add(Tool(ConcatIcons.Music, stringResource(R.string.studio_detachAudio), onClick = m::detachAudio))
        if (sound) add(Tool(ConcatIcons.Curves, stringResource(R.string.motion_fade), active = panel == Panel.Fade, onClick = open(Panel.Fade)))
        if (selected.keyframeable) {
            add(
                Tool(
                    if (selected.hasKeyframes) ConcatIcons.KeyframeFilled else ConcatIcons.Keyframe,
                    stringResource(R.string.phoneEditor_keyframe),
                    active = panel == Panel.Keyframe || selected.hasKeyframes,
                    onClick = open(Panel.Keyframe),
                ),
            )
        }
        add(Tool(ConcatIcons.Trash, stringResource(R.string.common_delete), onClick = m::delete))
        add(Tool(ConcatIcons.Copy, stringResource(R.string.studio_duplicate), onClick = m::duplicate))
        add(Tool(ConcatIcons.Sparkle, stringResource(R.string.common_effects), active = panel == Panel.Effects, onClick = open(Panel.Effects)))
        if (selected.kind != ClipKind.Audio) {
            add(
                Tool(
                    ConcatIcons.Filter,
                    stringResource(R.string.mediaPane_filters),
                    active = panel == Panel.Filters || (panel == Panel.ColorStudio && colorStudioTab == CapCutColorTab.Filter),
                ) { a.openColorStudio(CapCutColorTab.Filter) },
            )
            val graded = selected.videoEffects.any { it.id == "concat.color-studio" && it.enabled }
            add(
                Tool(
                    ConcatIcons.Sliders,
                    stringResource(R.string.common_adjust),
                    active = (panel == Panel.ColorStudio && colorStudioTab != CapCutColorTab.Filter) || graded,
                ) { a.openColorStudio(CapCutColorTab.Adjust) },
            )
        } else {
            add(Tool(ConcatIcons.Sliders, stringResource(R.string.common_adjust)) { a.catalogue(Shelf.Effects, true) })
        }
        if (visual && !isOverlay) add(spliceTool)
        if (selected.kind != ClipKind.Audio) add(Tool(ConcatIcons.Eye, stringResource(R.string.common_opacity), active = panel == Panel.Opacity, onClick = open(Panel.Opacity)))
        if (picture) add(Tool(ConcatIcons.FlipH, stringResource(R.string.motion_flip), active = selected.flipH, onClick = m::flip))
        if (selected.placeable) add(Tool(ConcatIcons.Wand, stringResource(R.string.phoneClipLook_animation), active = panel == Panel.Animation, onClick = open(Panel.Animation)))
        if (picture) add(Tool(ConcatIcons.Frame, stringResource(R.string.clipInspector_crop), active = panel == Panel.Crop, onClick = open(Panel.Crop)))
        if (picture || selected.kind == ClipKind.Shape) {
            val hasPerspective = selected.videoEffects.any { (it.id == "concat.corner-pin" || it.id == "concat.perspective-3d") && it.enabled }
            add(Tool(ConcatIcons.Angle, stringResource(R.string.textPanel_perspective), active = panel == Panel.Perspective || hasPerspective, onClick = open(Panel.Perspective)))
        }
        if (picture) add(Tool(ConcatIcons.MaskCircle, stringResource(R.string.mask_title), active = panel == Panel.Mask || selected.masks.isNotEmpty(), onClick = open(Panel.Mask)))
        if (picture) {
            val cutoutActive = panel == Panel.Cutout || selected.cutout != null || selected.videoEffects.any { it.id == "concat.chroma-key" && it.enabled }
            add(Tool(ConcatIcons.Eraser, stringResource(R.string.clipInspector_removeBackground), active = cutoutActive, onClick = open(Panel.Cutout)))
        }
        if (selected.kind == ClipKind.Video) {
            add(Tool(ConcatIcons.Fit, stringResource(R.string.clipInspector_stabilize), active = panel == Panel.Stabilize || selected.stabilize != null, onClick = open(Panel.Stabilize)))
        }
        if (picture) add(Tool(ConcatIcons.Pause, stringResource(R.string.timelinePane_freeze), onClick = m::freeze))
        if (selected.kind == ClipKind.Video || selected.kind == ClipKind.Audio) {
            val running = a.reversing
            when {
                running?.first == selected.id ->
                    add(Tool(ConcatIcons.Reverse, stringResource(R.string.phoneEditor_reversing, (running.second * 100).toInt()), active = true, onClick = m::cancelReverse))
                else -> add(Tool(ConcatIcons.Reverse, stringResource(R.string.common_reverse), enabled = running == null, onClick = m::reverse))
            }
        }
        if (picture || selected.kind == ClipKind.Audio) add(Tool(ConcatIcons.Import, stringResource(R.string.export_replace)) { a.replace(selected.kind == ClipKind.Audio) })
        // A file the template asks a person for, when this project is saved as one.
        if (picture || selected.kind == ClipKind.Audio) {
            val slot = a.view?.media?.firstOrNull { it.id == selected.mediaId }?.placeholder == true
            add(Tool(ConcatIcons.Slot, stringResource(R.string.phoneTemplates_slot), active = slot, onClick = m::toggleSlot))
        }
        if (selected.kind == ClipKind.Video) add(Tool(if (selected.muted) ConcatIcons.VolumeOff else ConcatIcons.Volume, stringResource(if (selected.muted) R.string.phoneEditor_unmute else R.string.studio_mute), onClick = m::toggleMute))
        if (selected.placeable) add(Tool(ConcatIcons.Reset, stringResource(R.string.phoneCommon_reset), enabled = moved, onClick = m::resetTransform))
        if (selected.kind.hasSound) {
            add(Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)))
            add(Tool(ConcatIcons.Sparkle, stringResource(R.string.captions_translateShortcut), active = false, onClick = a.openTranslateCaptions))
        }
        if (picture && selected.trackId == mainTrackId) add(Tool(ConcatIcons.Transition, stringResource(R.string.clipInspector_transition), active = panel == Panel.Transitions, onClick = open(Panel.Transitions)))
    }
}

/** A title's words edited where they sit: the keyboard up, the words over a dimmed frame. */
@Composable
private fun InlineTextEditor(clip: Clip, frameWidth: Dp, frameHeight: Dp, onDone: (String) -> Unit) {
    var content by remember(clip.id) { mutableStateOf(clip.text?.optString("content") ?: clip.name) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(clip.id) { focus.requestFocus() }
    val colour = colourOf(clip.text?.optString("color", "#ffffff") ?: "#ffffff")
    val size = ((clip.text?.optDouble("fontSize", 0.07) ?: 0.07) * frameHeight.value * clip.scale).coerceIn(14.0, 40.0)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { onDone(content) },
    ) {
        BasicTextField(
            value = content,
            onValueChange = { content = it },
            textStyle = ConcatType.title.copy(color = colour, fontSize = size.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(ConcatColors.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            // Where the title sits on the frame, upright, so the words are edited in place.
            modifier = Modifier.align(Alignment.Center)
                .offset(x = frameWidth * clip.offsetX.toFloat(), y = frameHeight * clip.offsetY.toFloat())
                .fillMaxWidth().padding(horizontal = Spacing.lg).focusRequester(focus),
        )
        Box(
            Modifier.align(Alignment.TopEnd).padding(Spacing.sm).size(34.dp).clip(CircleShape).background(ConcatColors.accent)
                .clickable(onClickLabel = stringResource(R.string.phoneCommon_done)) { onDone(content) },
            contentAlignment = Alignment.Center,
        ) { ConcatIcon(ConcatIcons.Check, tint = ConcatColors.onAccent, size = 20.dp, label = stringResource(R.string.phoneCommon_done)) }
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConcatColors.launchRaised,
        title = { Text(stringResource(R.string.phoneProjects_renameProject), style = ConcatType.title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onRename(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.phoneCommon_rename)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun SaveProgressDialog(
    saveState: SaveState,
    lastSavedAt: Long?,
    autoSaveEnabled: Boolean,
    intervalSec: Int,
    onSaveNow: () -> Unit,
    onExportBundle: () -> Unit,
    onUpdateAutoSave: (Boolean, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val savedTime = remember(lastSavedAt) {
        lastSavedAt?.let { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(it)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConcatColors.launchRaised,
        title = { Text(stringResource(R.string.phoneSave_title), style = ConcatType.title, color = ConcatColors.fg) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    when {
                        saveState == SaveState.Saving -> stringResource(R.string.phoneSave_saving)
                        saveState == SaveState.Unsaved -> stringResource(R.string.phoneSave_unsaved)
                        saveState == SaveState.Error -> stringResource(R.string.phoneSave_failed)
                        savedTime != null -> stringResource(R.string.phoneSave_savedAt, savedTime)
                        else -> stringResource(R.string.common_saved)
                    },
                    style = ConcatType.label,
                    color = if (saveState == SaveState.Error) ConcatColors.danger else ConcatColors.fgMuted,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_autoSave), style = ConcatType.heading, color = ConcatColors.fg)
                        Text(stringResource(R.string.settings_autoSaveHint), style = ConcatType.caption, color = ConcatColors.fgMuted)
                    }
                    Switch(
                        checked = autoSaveEnabled,
                        onCheckedChange = { onUpdateAutoSave(it, intervalSec) },
                    )
                }
                if (autoSaveEnabled) {
                    Text(stringResource(R.string.settings_autoSaveInterval), style = ConcatType.caption, color = ConcatColors.fgMuted)
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        for (sec in AutoSavePrefs.INTERVALS) {
                            ChoiceChip(
                                autoSaveIntervalLabel(sec),
                                selected = intervalSec == sec,
                                onClick = { onUpdateAutoSave(true, sec) },
                            )
                        }
                    }
                }
                GhostButton(
                    text = stringResource(R.string.bundle_export),
                    icon = ConcatIcons.Export,
                    height = 38.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onExportBundle,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSaveNow, enabled = saveState != SaveState.Saving) {
                Text(stringResource(R.string.phoneSave_saveNow))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.phoneCommon_done)) }
        },
    )
}

@Composable
private fun autoSaveIntervalLabel(sec: Int): String = when (sec) {
    2 -> stringResource(R.string.settings_autoSaveInstant)
    60 -> stringResource(R.string.settings_autoSave1Min)
    else -> stringResource(R.string.settings_autoSaveSec, sec)
}

/**
 * Said over the preview once it draws the slower way: this phone's graphics
 * failed under it, so playback may stutter. Exports are not affected.
 */
@Composable
private fun SlowerPreviewNote(modifier: Modifier) {
    Text(
        stringResource(R.string.phoneEditor_slowerPreview),
        modifier = modifier
            .padding(6.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        style = ConcatType.caption,
        color = ConcatColors.fgMuted,
    )
}

/** The engine's picture: a SurfaceView it draws on, attached and detached with the surface's life. */
@Composable
private fun PreviewSurface(model: EditorViewModel, modifier: Modifier) {
    // Before Android 12 a SurfaceView makes its hole in the window by
    // clearing the whole clip it is drawn under, and Compose does not clip a
    // view to its own bounds: the hole took in the top bar, which then took
    // taps while showing nothing (#924). Clipped, the hole is the preview's.
    AndroidExternalSurface(modifier = modifier.clipToBounds()) {
        onSurface { surface, width, height ->
            model.surfaceChanged(surface, width, height)
            surface.onChanged { w, h -> model.surfaceChanged(this, w, h) }
            surface.onDestroyed { model.surfaceDestroyed() }
        }
    }
}
