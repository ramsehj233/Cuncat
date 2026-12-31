// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.concat.editor.R
import app.concat.editor.api.CaptionSegment
import app.concat.editor.api.CaptionStyleCard
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.Commands
import app.concat.editor.api.JobTracker
import app.concat.editor.api.Track
import app.concat.editor.api.errorMessage
import app.concat.editor.api.wasCancelled
import app.concat.editor.concat
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import app.concat.editor.ui.timecode
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The source languages offered for speech recognition; null is Auto-detect. */
val CAPTION_LANGUAGES: List<Pair<String?, Int>> = listOf(
    null to R.string.common_auto,
    "id" to R.string.phoneCaptions_indonesian,
    "en" to R.string.phoneCaptions_english,
    "es" to R.string.speech_spanish,
    "ja" to R.string.speech_japanese,
    "ar" to R.string.phoneCaptions_arabic,
    "ko" to R.string.phoneCaptions_korean,
    "zh" to R.string.speech_chinese,
    "fr" to R.string.speech_french,
    "de" to R.string.phoneCaptions_german,
    "pt" to R.string.speech_portuguese,
    "it" to R.string.speech_italian,
    "nl" to R.string.phoneCaptions_dutch,
    "hi" to R.string.speech_hindi,
    "ur" to R.string.phoneCaptions_urdu,
    "tr" to R.string.phoneCaptions_turkish,
    "ru" to R.string.phoneCaptions_russian,
)

enum class CaptionsStep { Setup, Running, Transcript }

/** The built-in caption styles' names here, by the key the engine gives; a hub-made style brings its own. */
private val CAPTION_STYLE_NAMES: Map<String, Int> = mapOf(
    "captionStyle.classic" to R.string.captionStyle_classic,
    "captionStyle.highlight" to R.string.captionStyle_highlight,
    "captionStyle.box" to R.string.captionStyle_box,
    "captionStyle.pop" to R.string.captionStyle_pop,
    "captionStyle.subtle" to R.string.captionStyle_subtle,
    "captionStyle.karaoke" to R.string.captionStyle_karaoke,
    "captionStyle.flash" to R.string.captionStyle_flash,
)

/** Words on screen: the style's own layout, or one of three laid over it, as `captions.place`'s `layout`. */
val CAPTION_LAYOUTS: List<Pair<String, Int>> = listOf(
    "style" to R.string.captions_asTheStyle,
    "short" to R.string.captions_splitShort,
    "twoLines" to R.string.captions_splitTwoLines,
    "oneWord" to R.string.captions_splitOneWord,
)

/** The layout a words-on-screen choice lays over the style's; null keeps the style's. */
fun captionLayout(choice: String): JSONObject? = when (choice) {
    "short" -> JSONObject().put("charsPerLine", 32).put("linesPerScreen", 1).put("wordsPerLine", 0)
    "twoLines" -> JSONObject().put("charsPerLine", 42).put("linesPerScreen", 2).put("wordsPerLine", 0)
    "oneWord" -> JSONObject().put("charsPerLine", 32).put("linesPerScreen", 1).put("wordsPerLine", 1)
    else -> null
}

private val CAPTION_TEXT_SWATCHES = listOf(
    "#ffffff", "#ffe600", "#00f0ff", "#c8ff2e", "#ff7b00",
    "#ff4da6", "#ff2438", "#f6d365", "#a8d8ff", "#101216",
)

private val CAPTION_STROKE_SWATCHES = listOf(
    "#000000", "#ffffff", "#d91e2a", "#0a1026", "#5a3b00", "#4b0082",
)

private val CAPTION_BG_SWATCHES = listOf(
    "" to R.string.captions_bgNone,
    "#00000099" to R.string.captions_bgDarkSoft,
    "#0a0c10e6" to R.string.captions_bgDarkSolid,
    "#ffe600e6" to R.string.captions_bgYellow,
    "#c8ff2ee6" to R.string.captions_bgNeon,
    "#d91e2ae6" to R.string.captions_bgRed,
    "#0b1c40e0" to R.string.captions_bgNavy,
    "#ffffffe6" to R.string.captions_bgWhite,
)

data class CaptionsUi(
    val step: CaptionsStep = CaptionsStep.Setup,
    val clipId: String? = null,
    val model: String? = null,
    /** Source speech language (null = Auto-detect). */
    val language: String? = null,
    /** When true, transcribe + translate into separate aligned caption tracks automatically. */
    val alsoTranslate: Boolean = false,
    /** Target translation language code (default Indonesian). */
    val targetLanguage: String = "id",
    /** When alsoTranslate is on, keep original source track alongside the translated track (default ON). */
    val keepOriginalTrack: Boolean = true,
    val layout: String = "style",
    val style: String = "concat.classic",
    val styles: List<CaptionStyleCard> = emptyList(),
    val stage: String = "",
    val fraction: Float = 0f,
    /** Active track selected inside the Transcript Editor (Daftar Teks). */
    val activeTrackId: String? = null,
    val error: String? = null,
)

/**
 * Unified single & dual-language Auto Captions controller:
 * 1) Transcribes speech on a background job (`captions.transcribe`).
 * 2) Optionally translates every segment off-thread (`TextTranslator.translateLines`).
 * 3) Places either 1 source track, 1 translated track, or 2 SEPARATE aligned tracks
 *    (Track Sumber + Track Terjemahan with identical start/duration), then opens
 *    the built-in Transcript Editor (Daftar Teks) immediately.
 */
class CaptionsViewModel(application: Application, private val path: String) : AndroidViewModel(application) {
    private val api = application.concat.api
    private val _ui = MutableStateFlow(CaptionsUi())
    val ui: StateFlow<CaptionsUi> = _ui
    private val tracker = JobTracker("captions", ::handle)
    private var activeEditor: EditorViewModel? = null
    private var pipelineJob: Job? = null

    init {
        viewModelScope.launch { api.rawEvents.collect { tracker.offer(it) } }
        viewModelScope.launch {
            val language = getApplication<Application>().resources.configuration.locales[0].toLanguageTag()
            val styles = runCatching { api.captionStyles(language) }.getOrDefault(emptyList())
            _ui.update { it.copy(styles = styles) }
        }
    }

    fun attachEditor(editor: EditorViewModel) {
        activeEditor = editor
    }

    private fun handle(event: JSONObject) {
        when (event.optString("event")) {
            "captions.progress" -> _ui.update { state ->
                val raw = event.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f)
                val scaled = if (state.alsoTranslate) raw * 0.70f else raw * 0.92f
                val stageText = event.optString("stage").ifBlank { t(R.string.captions_stageTranscribing) }
                state.copy(stage = stageText, fraction = scaled)
            }
            "captions.done" -> {
                tracker.stop()
                val segments = CaptionSegment.list(event.optJSONArray("segments"))
                if (segments.isEmpty()) {
                    _ui.update {
                        it.copy(
                            step = CaptionsStep.Setup,
                            error = t(R.string.phoneCaptions_nothingSaid),
                        )
                    }
                    return
                }
                val snapshot = _ui.value
                pipelineJob?.cancel()
                pipelineJob = viewModelScope.launch {
                    finalizeGeneratedCaptions(segments, snapshot)
                }
            }
            "captions.failed" -> {
                tracker.stop()
                _ui.update {
                    it.copy(
                        step = CaptionsStep.Setup,
                        error = if (event.wasCancelled()) null else event.errorMessage(t(R.string.phoneJobs_didNotWork)),
                    )
                }
            }
        }
    }

    private suspend fun finalizeGeneratedCaptions(segments: List<CaptionSegment>, snapshot: CaptionsUi) {
        val editor = activeEditor
        val clipId = snapshot.clipId
        if (editor == null || clipId == null) {
            _ui.update { it.copy(step = CaptionsStep.Setup, error = t(R.string.phoneJobs_didNotWork)) }
            return
        }
        try {
            if (!snapshot.alsoTranslate) {
                // Single-language source caption track.
                _ui.update { it.copy(stage = t(R.string.captions_stagePlacing), fraction = 0.95f) }
                val beforeIds = editor.ui.value.view?.tracks?.map { it.id }?.toSet().orEmpty()
                val placed = editor.editAwait(t(R.string.captions_captions)) {
                    api.captionsPlace(path, clipId, segments, "bottom", "medium", snapshot.style, captionLayout(snapshot.layout))
                }
                val sourceTrackId = placed?.tracks?.firstOrNull { it.id !in beforeIds }?.id
                    ?: placed?.createdId?.takeIf { id -> placed.tracks.any { it.id == id } }
                    ?: placed?.tracks?.lastOrNull { it.captions != null }?.id
                if (sourceTrackId != null) {
                    editor.recordCaptionTrackMeta(sourceTrackId, "source", snapshot.language)
                }
                _ui.update {
                    it.copy(
                        step = CaptionsStep.Transcript,
                        activeTrackId = sourceTrackId ?: it.activeTrackId,
                        fraction = 1f,
                        error = null,
                    )
                }
                return
            }

            if (snapshot.keepOriginalTrack) {
                // Dual-language separate tracks: place Source Track first, then translate every placed cue
                // 1:1 into a brand-new separate Translation Track with identical start & duration.
                _ui.update { it.copy(stage = t(R.string.captions_stagePlacingSource), fraction = 0.72f) }
                val beforeIds = editor.ui.value.view?.tracks?.map { it.id }?.toSet().orEmpty()
                val placedSource = editor.editAwait(t(R.string.captions_captions)) {
                    api.captionsPlace(path, clipId, segments, "bottom", "medium", snapshot.style, captionLayout(snapshot.layout))
                }
                val sourceTrackId = placedSource?.tracks?.firstOrNull { it.id !in beforeIds }?.id
                    ?: placedSource?.createdId?.takeIf { id -> placedSource.tracks.any { it.id == id } }
                    ?: placedSource?.tracks?.lastOrNull { it.captions != null }?.id
                if (sourceTrackId == null) {
                    _ui.update { it.copy(step = CaptionsStep.Setup, error = t(R.string.phoneJobs_didNotWork)) }
                    return
                }
                editor.recordCaptionTrackMeta(sourceTrackId, "source", snapshot.language)

                _ui.update { it.copy(stage = t(R.string.captions_stageTranslating), fraction = 0.75f) }
                val translatedTrackId = try {
                    editor.placeTranslatedCaptionTrack(
                        sourceTrackId = sourceTrackId,
                        sourceLang = snapshot.language ?: "auto",
                        targetLang = snapshot.targetLanguage,
                        heardClipId = clipId,
                        onProgress = { p ->
                            _ui.update {
                                it.copy(
                                    stage = t(R.string.captions_stageTranslating),
                                    fraction = 0.75f + p.coerceIn(0f, 1f) * 0.23f,
                                )
                            }
                        },
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (err: Exception) {
                    // Keep the placed source track safely and open Transcript Editor so the user can retry.
                    _ui.update {
                        it.copy(
                            step = CaptionsStep.Transcript,
                            activeTrackId = sourceTrackId,
                            fraction = 1f,
                            error = t(R.string.captions_translateFallbackWarning, err.message ?: t(R.string.translate_failed)),
                        )
                    }
                    return
                }
                _ui.update {
                    it.copy(
                        step = CaptionsStep.Transcript,
                        activeTrackId = translatedTrackId ?: sourceTrackId,
                        fraction = 1f,
                        error = null,
                    )
                }
            } else {
                // Single translated track only (Keep Original Track = OFF).
                _ui.update { it.copy(stage = t(R.string.captions_stageTranslating), fraction = 0.72f) }
                val sourceLines = segments.map { it.text }
                val translatedLines = TextTranslator.translateLines(
                    lines = sourceLines,
                    sourceLang = EditorViewModel.toTranslateLangCode(snapshot.language),
                    targetLang = EditorViewModel.toTranslateLangCode(snapshot.targetLanguage),
                    onProgress = { p ->
                        _ui.update {
                            it.copy(
                                stage = t(R.string.captions_stageTranslating),
                                fraction = 0.72f + p.coerceIn(0f, 1f) * 0.23f,
                            )
                        }
                    },
                )
                val translatedSegments = segments.mapIndexed { idx, seg ->
                    val line = translatedLines.getOrNull(idx)?.trim().orEmpty().ifBlank { seg.text }
                    seg.copy(text = line, words = null)
                }
                _ui.update { it.copy(stage = t(R.string.captions_stagePlacing), fraction = 0.96f) }
                val beforeIds = editor.ui.value.view?.tracks?.map { it.id }?.toSet().orEmpty()
                val placed = editor.editAwait(t(R.string.captions_translateTrack)) {
                    api.captionsPlace(path, clipId, translatedSegments, "bottom", "medium", snapshot.style, captionLayout(snapshot.layout))
                }
                val newTrackId = placed?.tracks?.firstOrNull { it.id !in beforeIds }?.id
                    ?: placed?.createdId?.takeIf { id -> placed.tracks.any { it.id == id } }
                    ?: placed?.tracks?.lastOrNull { it.captions != null }?.id
                if (newTrackId != null) {
                    editor.recordCaptionTrackMeta(newTrackId, "translation", snapshot.targetLanguage)
                }
                _ui.update {
                    it.copy(
                        step = CaptionsStep.Transcript,
                        activeTrackId = newTrackId ?: it.activeTrackId,
                        fraction = 1f,
                        error = null,
                    )
                }
            }
        } catch (cancel: CancellationException) {
            _ui.update { it.copy(step = CaptionsStep.Setup, error = null) }
            throw cancel
        } catch (error: Exception) {
            _ui.update {
                it.copy(
                    step = CaptionsStep.Setup,
                    error = error.message ?: t(R.string.phoneJobs_didNotWork),
                )
            }
        }
    }

    private fun t(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    fun chooseClip(id: String) = _ui.update { if (it.step != CaptionsStep.Running) it.copy(clipId = id) else it }
    fun chooseModel(id: String) = _ui.update { it.copy(model = id) }
    fun chooseLanguage(code: String?) = _ui.update { state ->
        val nextTarget = if (code != null && code == state.targetLanguage) {
            if (code == "id") "en" else "id"
        } else {
            state.targetLanguage
        }
        state.copy(language = code, targetLanguage = nextTarget)
    }
    fun setAlsoTranslate(enabled: Boolean) = _ui.update { it.copy(alsoTranslate = enabled) }
    fun chooseTargetLanguage(code: String) = _ui.update { it.copy(targetLanguage = code) }
    fun setKeepOriginalTrack(keep: Boolean) = _ui.update { it.copy(keepOriginalTrack = keep) }
    fun chooseLayout(value: String) = _ui.update { it.copy(layout = value) }
    fun chooseStyle(value: String) = _ui.update { it.copy(style = value) }
    fun selectTrack(trackId: String) = _ui.update { it.copy(activeTrackId = trackId) }
    fun dismissError() = _ui.update { it.copy(error = null) }

    fun showStep(step: CaptionsStep) = _ui.update { state ->
        if (state.step == CaptionsStep.Running) state else state.copy(step = step, error = null)
    }

    /** Called when opened from the clip toolbar's "Terjemahkan Caption" shortcut. */
    fun openTranslateShortcut(clipId: String?) = _ui.update { state ->
        if (state.step == CaptionsStep.Running) {
            state
        } else {
            state.copy(
                step = CaptionsStep.Setup,
                clipId = clipId ?: state.clipId,
                alsoTranslate = true,
                keepOriginalTrack = true,
                error = null,
            )
        }
    }

    /** Starts the unified transcription (+ optional translation + track placement) background workflow. */
    fun generate(editor: EditorViewModel) {
        activeEditor = editor
        val now = _ui.value
        val clip = now.clipId ?: return
        val model = now.model ?: return
        _ui.update {
            it.copy(
                step = CaptionsStep.Running,
                stage = t(R.string.captions_stageStarting),
                fraction = 0f,
                error = null,
            )
        }
        tracker.expect()
        viewModelScope.launch {
            try {
                tracker.start(api.captionsTranscribe(path, clip, model, now.language))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                tracker.stop()
                _ui.update {
                    it.copy(
                        step = CaptionsStep.Setup,
                        error = error.message ?: t(R.string.phoneCaptions_didNotStart),
                    )
                }
            }
        }
    }

    fun cancel() {
        pipelineJob?.cancel()
        pipelineJob = null
        val job = tracker.job
        if (job == null) {
            tracker.stop()
            _ui.update { it.copy(step = CaptionsStep.Setup, error = null) }
            return
        }
        viewModelScope.launch {
            try {
                api.captionsCancel(job)
            } catch (_: Exception) {
                tracker.stop()
                _ui.update { it.copy(step = CaptionsStep.Setup, error = null) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptionsSheet(
    captions: CaptionsViewModel,
    editor: EditorViewModel,
    preferClip: String?,
    startWithTranslate: Boolean = false,
    openNonce: Int = 0,
    onDismiss: () -> Unit,
) {
    val ui by captions.ui.collectAsStateWithLifecycle()
    val editorUi by editor.ui.collectAsStateWithLifecycle()
    val store = editor.models
    val models by store.state.collectAsStateWithLifecycle()
    val view = editorUi.view
    val sound: List<Clip> = view?.clips?.filter { it.kind.hasSound } ?: emptyList()

    // Identify all caption/text tracks in timeline order (caption lanes first, then any text track)
    // so the Transcript Editor (Daftar Teks) works seamlessly for both auto-captions and manual text.
    val captionTracks: List<Track> = remember(view?.tracks, view?.clips) {
        val v = view ?: return@remember emptyList()
        val withText = v.tracks.filter { track ->
            v.clips.any { it.trackId == track.id && it.kind == ClipKind.Text }
        }
        withText.sortedByDescending { it.captions != null }
    }

    var editingTemplateTrackId by remember { mutableStateOf<String?>(null) }
    var translatingTrackId by remember { mutableStateOf<String?>(null) }

    val pickSubtitles = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            editor.importSubtitles(uri)
            captions.showStep(CaptionsStep.Transcript)
        }
    }

    LaunchedEffect(editor) { captions.attachEditor(editor) }
    LaunchedEffect(Unit) { store.refresh() }
    LaunchedEffect(openNonce, startWithTranslate) {
        if (startWithTranslate) {
            captions.openTranslateShortcut(preferClip)
        } else if (ui.step == CaptionsStep.Setup && captionTracks.isNotEmpty()) {
            captions.showStep(CaptionsStep.Transcript)
        }
    }
    LaunchedEffect(preferClip, sound.size) {
        val wanted = preferClip?.takeIf { id -> sound.any { it.id == id } }
            ?: ui.clipId?.takeIf { id -> sound.any { it.id == id } }
        (wanted ?: sound.firstOrNull()?.id)?.let(captions::chooseClip)
    }
    LaunchedEffect(models.info.transcribers) {
        if (ui.model == null || models.info.transcribers.none { it.id == ui.model && it.downloaded }) {
            models.info.transcribers.firstOrNull { it.downloaded }?.let { captions.chooseModel(it.id) }
        }
    }
    LaunchedEffect(captionTracks) {
        val valid = ui.activeTrackId?.takeIf { id -> captionTracks.any { it.id == id } }
        if (valid == null && captionTracks.isNotEmpty()) {
            captions.selectTrack(captionTracks.first().id)
        }
    }

    val activeTrack = captionTracks.firstOrNull { it.id == ui.activeTrackId } ?: captionTracks.firstOrNull()

    ToolPanel(
        title = stringResource(R.string.mediaPane_autoCaptions),
        onClose = onDismiss,
        scroll = false,
        padding = PaddingValues(0.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.md).imePadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            // Top mode switcher: Buat (Generate) | Daftar Teks (Transcript Editor)
            if (ui.step != CaptionsStep.Running && editingTemplateTrackId == null && translatingTrackId == null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radii.md))
                        .background(ConcatColors.raised)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val generateSelected = ui.step == CaptionsStep.Setup
                    ModeTabPill(
                        label = stringResource(R.string.captions_tabGenerate),
                        selected = generateSelected,
                        onClick = { captions.showStep(CaptionsStep.Setup) },
                        modifier = Modifier.weight(1f),
                    )
                    val totalSegments = remember(captionTracks, view?.clips) {
                        val ids = captionTracks.map { it.id }.toSet()
                        view?.clips?.count { it.trackId in ids && it.kind == ClipKind.Text } ?: 0
                    }
                    val transcriptLabel = if (totalSegments > 0) {
                        "${stringResource(R.string.captions_tabTranscript)} ($totalSegments)"
                    } else {
                        stringResource(R.string.captions_tabTranscript)
                    }
                    ModeTabPill(
                        label = transcriptLabel,
                        selected = ui.step == CaptionsStep.Transcript,
                        onClick = { captions.showStep(CaptionsStep.Transcript) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            ui.error?.let { err ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(ConcatColors.raised)
                        .border(1.dp, ConcatColors.warn, RoundedCornerShape(Radii.sm))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(err, color = ConcatColors.warn, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(
                        "✕",
                        color = ConcatColors.fgMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { captions.dismissError() }.padding(4.dp),
                    )
                }
            }

            when {
                editingTemplateTrackId != null -> {
                    val targetTrack = captionTracks.firstOrNull { it.id == editingTemplateTrackId }
                    if (targetTrack == null) {
                        editingTemplateTrackId = null
                    } else {
                        val trackClips = view?.clips
                            ?.filter { it.trackId == targetTrack.id && it.kind == ClipKind.Text }
                            ?.sortedBy { it.start }
                            ?: emptyList()
                        val trackLabel = captionTrackDisplayName(
                            track = targetTrack,
                            index = captionTracks.indexOf(targetTrack),
                            meta = editorUi.captionTrackMeta[targetTrack.id],
                        )
                        CaptionTrackTemplateEditor(
                            trackLabel = trackLabel,
                            track = targetTrack,
                            sampleText = trackClips.firstOrNull()?.text?.optString("content")?.ifBlank { null }
                                ?: stringResource(R.string.captions_templateSample),
                            firstClip = trackClips.firstOrNull(),
                            onApply = { styleJson, offsetY ->
                                editor.applyCaptionTrackTemplate(targetTrack.id, styleJson, offsetY)
                                editingTemplateTrackId = null
                            },
                            onBack = { editingTemplateTrackId = null },
                        )
                    }
                }
                translatingTrackId != null -> {
                    val sourceTrack = captionTracks.firstOrNull { it.id == translatingTrackId }
                    if (sourceTrack == null) {
                        translatingTrackId = null
                    } else {
                        val trackLabel = captionTrackDisplayName(
                            track = sourceTrack,
                            index = captionTracks.indexOf(sourceTrack),
                            meta = editorUi.captionTrackMeta[sourceTrack.id],
                        )
                        val defaultSrc = editorUi.captionTrackMeta[sourceTrack.id]?.language ?: ui.language ?: "auto"
                        TranslateCaptionTrackPane(
                            sourceTrackLabel = trackLabel,
                            sourceTrackId = sourceTrack.id,
                            defaultSourceLang = defaultSrc,
                            editor = editor,
                            onCreatedTrack = { newTrackId ->
                                captions.selectTrack(newTrackId)
                                translatingTrackId = null
                            },
                            onBack = { translatingTrackId = null },
                        )
                    }
                }
                ui.step == CaptionsStep.Running -> {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        JobProgress(ui.stage, ui.fraction)
                        SectionLabel(
                            stringResource(
                                if (ui.alsoTranslate) R.string.captions_runningDualHint else R.string.phoneCaptions_carriesOn,
                            ),
                        )
                        OutlinedButton(
                            onClick = captions::cancel,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.common_cancel)) }
                    }
                }
                ui.step == CaptionsStep.Transcript -> {
                    TranscriptEditorView(
                        captionTracks = captionTracks,
                        activeTrack = activeTrack,
                        clips = view?.clips ?: emptyList(),
                        trackMeta = editorUi.captionTrackMeta,
                        playhead = editorUi.position,
                        canUndo = view?.canUndo == true,
                        canRedo = view?.canRedo == true,
                        onSelectTrack = captions::selectTrack,
                        onScrubTo = { clip ->
                            editor.scrubTo(clip.start)
                            editor.select(clip.id)
                        },
                        onEditText = editor::updateCaptionSegmentText,
                        onDeleteSegment = editor::deleteCaptionSegment,
                        onDeleteAll = { editor.deleteAllCaptionTexts(onlyTrackId = null) },
                        onEditTemplate = { trackId -> editingTemplateTrackId = trackId },
                        onTranslateTrack = { trackId -> translatingTrackId = trackId },
                        onUndo = editor::undo,
                        onRedo = editor::redo,
                        onGoGenerate = { captions.showStep(CaptionsStep.Setup) },
                    )
                }
                else -> {
                    // CaptionsStep.Setup — Unified Single/Dual-Language Auto Captions Form
                    Column(
                        Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (sound.isEmpty()) {
                            SectionLabel(stringResource(R.string.phoneCaptions_noSound))
                        } else {
                            SectionLabel(stringResource(R.string.phoneCaptions_clip))
                            ChoiceChips(sound.map { it.id }, ui.clipId ?: "", { id ->
                                val clip = sound.first { it.id == id }
                                stringResource(
                                    R.string.phoneCaptions_clipAt,
                                    clip.name.ifBlank { clip.kind.name }.take(18),
                                    timecode(clip.start, view?.fps ?: 30.0),
                                )
                            }, captions::chooseClip)
                        }

                        SectionLabel(stringResource(R.string.phoneCaptions_speechModel))
                        ModelPicker(
                            models.info.transcribers,
                            ui.model,
                            models.downloads,
                            { captions.chooseModel(it.id) },
                            store::download,
                            store::cancel,
                        )

                        // Unified Source Language Dropdown + Also Translate Toggle Card
                        val englishOnly = models.info.transcribers.firstOrNull { it.id == ui.model }?.englishOnly == true
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(Radii.md))
                                .background(ConcatColors.panel)
                                .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CaptionLanguageDropdown(
                                label = stringResource(R.string.captions_sourceLang),
                                options = if (englishOnly) {
                                    listOf("en" to R.string.phoneCaptions_english)
                                } else {
                                    CAPTION_LANGUAGES
                                },
                                selectedCode = if (englishOnly) "en" else ui.language,
                                onSelect = { code -> if (!englishOnly) captions.chooseLanguage(code) },
                            )

                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        stringResource(R.string.captions_alsoTranslate),
                                        style = ConcatType.heading,
                                        color = ConcatColors.fg,
                                    )
                                    Text(
                                        stringResource(R.string.captions_alsoTranslateHint),
                                        style = ConcatType.caption,
                                        color = ConcatColors.fgMuted,
                                    )
                                }
                                Switch(
                                    checked = ui.alsoTranslate,
                                    onCheckedChange = captions::setAlsoTranslate,
                                )
                            }

                            if (ui.alsoTranslate) {
                                CaptionLanguageDropdown(
                                    label = stringResource(R.string.captions_targetLang),
                                    options = TRANSLATE_TARGET_LANGUAGES.map { it.first as String? to it.second },
                                    selectedCode = ui.targetLanguage,
                                    onSelect = { code -> if (code != null) captions.chooseTargetLanguage(code) },
                                )
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            stringResource(R.string.captions_keepOriginalTrack),
                                            style = ConcatType.label,
                                            color = ConcatColors.fg,
                                        )
                                        Text(
                                            stringResource(
                                                if (ui.keepOriginalTrack) {
                                                    R.string.captions_keepOriginalOnHint
                                                } else {
                                                    R.string.captions_keepOriginalOffHint
                                                },
                                            ),
                                            style = ConcatType.caption,
                                            color = ConcatColors.fgMuted,
                                        )
                                    }
                                    Switch(
                                        checked = ui.keepOriginalTrack,
                                        onCheckedChange = captions::setKeepOriginalTrack,
                                    )
                                }
                            }
                        }

                        SectionLabel(stringResource(R.string.textPanel_style))
                        CaptionStyleCards(ui.styles, ui.style, captions::chooseStyle)

                        SectionLabel(stringResource(R.string.captions_wordsOnScreen))
                        ChoiceChips(
                            CAPTION_LAYOUTS,
                            CAPTION_LAYOUTS.first { it.first == ui.layout },
                            { stringResource(it.second) },
                        ) { captions.chooseLayout(it.first) }

                        Button(
                            onClick = { captions.generate(editor) },
                            enabled = ui.clipId != null && models.info.transcribers.any { it.id == ui.model && it.downloaded },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    if (ui.alsoTranslate) R.string.captions_generateAndTranslate else R.string.phoneCaptions_transcribe,
                                ),
                            )
                        }
                        OutlinedButton(
                            onClick = { pickSubtitles.launch(arrayOf("application/x-subrip", "text/*", "application/octet-stream")) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.captions_importSrt)) }
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().padding(bottom = 8.dp))
        }
    }
}

@Composable
private fun ModeTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .height(34.dp)
            .clip(RoundedCornerShape(Radii.sm))
            .background(if (selected) ConcatColors.accent else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = ConcatType.label,
            color = if (selected) ConcatColors.onAccent else ConcatColors.fgMuted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Clean dark-themed dropdown language selector for Source & Target languages. */
@Composable
private fun CaptionLanguageDropdown(
    label: String,
    options: List<Pair<String?, Int>>,
    selectedCode: String?,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedOption = options.firstOrNull { it.first == selectedCode } ?: options.first()

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = ConcatType.caption, color = ConcatColors.fgMuted)
        Box(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.raised)
                    .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.sm))
                    .clickable(enabled = options.size > 1) { expanded = true }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(selectedOption.second),
                    style = ConcatType.body,
                    color = ConcatColors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (options.size > 1) {
                    ConcatIcon(ConcatIcons.ChevronDown, tint = ConcatColors.fgMuted, size = 16.dp)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(ConcatColors.launchRaised).heightIn(max = 280.dp),
            ) {
                for ((code, nameRes) in options) {
                    val active = code == selectedOption.first
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(nameRes),
                                style = ConcatType.body,
                                color = if (active) ConcatColors.accent else ConcatColors.fg,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelect(code)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Daftar Teks (Transcript Editor):
 * - Top filter chips for Track Sumber | Track Terjemahan whenever >1 caption track exists.
 * - Per-track Edit Template button + Translate-to-New-Track button + Undo/Redo.
 * - Scrollable LazyColumn of every segment from start to end of the video:
 *   tappable timestamp (00:00.0 – 00:03.2) jumps playhead; inline text field saves directly
 *   with Undo/Redo support.
 */
@Composable
private fun TranscriptEditorView(
    captionTracks: List<Track>,
    activeTrack: Track?,
    clips: List<Clip>,
    trackMeta: Map<String, CaptionTrackMeta>,
    playhead: Double,
    canUndo: Boolean,
    canRedo: Boolean,
    onSelectTrack: (String) -> Unit,
    onScrubTo: (Clip) -> Unit,
    onEditText: (String, String) -> Unit,
    onDeleteSegment: (String) -> Unit,
    onDeleteAll: () -> Unit,
    onEditTemplate: (String) -> Unit,
    onTranslateTrack: (String) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onGoGenerate: () -> Unit,
) {
    if (captionTracks.isEmpty() || activeTrack == null) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.md))
                .background(ConcatColors.panel)
                .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.captions_emptyTranscript),
                style = ConcatType.body,
                color = ConcatColors.fgMuted,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onGoGenerate) {
                Text(stringResource(R.string.captions_tabGenerate))
            }
        }
        return
    }

    val segments = remember(clips, activeTrack.id) {
        clips.filter { it.trackId == activeTrack.id && it.kind == ClipKind.Text }.sortedBy { it.start }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Track language filter chips when >1 caption track exists
        if (captionTracks.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                captionTracks.forEachIndexed { idx, track ->
                    val label = captionTrackDisplayName(track, idx, trackMeta[track.id])
                    ChoiceChip(
                        text = label,
                        selected = track.id == activeTrack.id,
                        onClick = { onSelectTrack(track.id) },
                    )
                }
            }
        }

        // Per-track action bar: Edit Template, Translate to New Track, 1-Tap Delete All, Undo/Redo
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.raised)
                    .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.sm))
                    .clickable { onEditTemplate(activeTrack.id) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                ConcatIcon(ConcatIcons.TextMark, tint = ConcatColors.accent, size = 14.dp)
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(R.string.captions_editTemplate),
                    style = ConcatType.caption,
                    color = ConcatColors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.accentSoft)
                    .border(1.dp, ConcatColors.accent, RoundedCornerShape(Radii.sm))
                    .clickable { onTranslateTrack(activeTrack.id) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                ConcatIcon(ConcatIcons.Sparkle, tint = ConcatColors.accent, size = 14.dp)
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(R.string.captions_translateButton),
                    style = ConcatType.caption,
                    color = ConcatColors.accent,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.raised)
                    .border(1.dp, ConcatColors.danger.copy(alpha = 0.65f), RoundedCornerShape(Radii.sm))
                    .clickable(onClick = onDeleteAll)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ConcatIcon(
                    ConcatIcons.Trash,
                    tint = ConcatColors.danger,
                    size = 14.dp,
                    label = stringResource(R.string.captions_deleteAll),
                )
                Text(
                    stringResource(R.string.captions_deleteAllShort),
                    style = ConcatType.caption,
                    color = ConcatColors.danger,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.raised)
                    .clickable(enabled = canUndo, onClick = onUndo),
                contentAlignment = Alignment.Center,
            ) {
                ConcatIcon(
                    ConcatIcons.Undo,
                    tint = if (canUndo) ConcatColors.fg else ConcatColors.fgDim,
                    size = 15.dp,
                    label = stringResource(R.string.studio_undo),
                )
            }
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.raised)
                    .clickable(enabled = canRedo, onClick = onRedo),
                contentAlignment = Alignment.Center,
            ) {
                ConcatIcon(
                    ConcatIcons.Redo,
                    tint = if (canRedo) ConcatColors.fg else ConcatColors.fgDim,
                    size = 15.dp,
                    label = stringResource(R.string.studio_redo),
                )
            }
        }

        // Scrollable full-video segment list
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 560.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(segments, key = { it.id }) { clip ->
                val isCurrent = playhead >= clip.start - 0.05 && playhead <= clip.end + 0.05
                TranscriptSegmentRow(
                    clip = clip,
                    active = isCurrent,
                    onJump = { onScrubTo(clip) },
                    onCommit = { updated -> onEditText(clip.id, updated) },
                    onDelete = { onDeleteSegment(clip.id) },
                )
            }
        }
    }
}

@Composable
private fun TranscriptSegmentRow(
    clip: Clip,
    active: Boolean,
    onJump: () -> Unit,
    onCommit: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val committed = clip.text?.optString("content").orEmpty().ifBlank { clip.name }
    var draft by remember(clip.id, committed) { mutableStateOf(committed) }
    val dirty = draft.trim().isNotEmpty() && draft.trim() != committed

    // Debounced auto-commit so typo fixes save seamlessly with Undo/Redo without flooding history per keypress.
    LaunchedEffect(clip.id, draft) {
        val next = draft.trim()
        if (next.isEmpty() || next == committed) return@LaunchedEffect
        delay(500)
        onCommit(next)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.sm))
            .background(if (active) ConcatColors.raised else ConcatColors.panel)
            .border(
                width = 1.dp,
                color = if (active) ConcatColors.accent else ConcatColors.line,
                shape = RoundedCornerShape(Radii.sm),
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (active) ConcatColors.accentSoft else ConcatColors.well)
                    .clickable(onClick = onJump)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ConcatIcon(
                    ConcatIcons.Clock,
                    tint = if (active) ConcatColors.accent else ConcatColors.fgMuted,
                    size = 11.dp,
                )
                Text(
                    "${formatTranscriptSeconds(clip.start)} – ${formatTranscriptSeconds(clip.end)}",
                    style = ConcatType.caption,
                    color = if (active) ConcatColors.accent else ConcatColors.fgMuted,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (dirty) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(ConcatColors.accent)
                            .clickable { onCommit(draft.trim()) }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        ConcatIcon(ConcatIcons.Check, tint = ConcatColors.onAccent, size = 12.dp)
                    }
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(ConcatColors.well)
                        .clickable(onClick = onDelete)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    ConcatIcon(
                        ConcatIcons.Trash,
                        tint = ConcatColors.fgDim,
                        size = 12.dp,
                        label = stringResource(R.string.common_delete),
                    )
                }
            }
        }
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focus ->
                    if (!focus.isFocused && draft.trim().isNotEmpty() && draft.trim() != committed) {
                        onCommit(draft.trim())
                    }
                },
            textStyle = ConcatType.body.copy(color = ConcatColors.fg),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ConcatColors.accent,
                unfocusedBorderColor = ConcatColors.line,
                focusedContainerColor = ConcatColors.well,
                unfocusedContainerColor = ConcatColors.well,
                cursorColor = ConcatColors.accent,
            ),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (draft.trim().isNotEmpty() && draft.trim() != committed) {
                        onCommit(draft.trim())
                    }
                },
            ),
            maxLines = 3,
        )
    }
}

/**
 * Inline pane launched by the "Terjemahkan" button inside Daftar Teks:
 * translates every segment of [sourceTrackId] into a BRAND-NEW separate caption track
 * (never overwriting or merging into the source track).
 */
@Composable
private fun TranslateCaptionTrackPane(
    sourceTrackLabel: String,
    sourceTrackId: String,
    defaultSourceLang: String,
    editor: EditorViewModel,
    onCreatedTrack: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sourceLang by remember(defaultSourceLang) {
        mutableStateOf(
            TRANSLATE_SOURCE_LANGUAGES.firstOrNull { it.first == defaultSourceLang }?.first ?: "auto",
        )
    }
    var targetLang by remember(defaultSourceLang) {
        mutableStateOf(if (defaultSourceLang == "id") "en" else "id")
    }
    var runningJob by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 480.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.captions_translateTrackTitle),
                    style = ConcatType.heading,
                    color = ConcatColors.fg,
                )
                Text(
                    stringResource(R.string.captions_translateTrackSubtitle, sourceTrackLabel),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
            }
            OutlinedButton(
                onClick = {
                    runningJob?.cancel()
                    runningJob = null
                    onBack()
                },
            ) { Text(stringResource(R.string.common_cancel)) }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.md))
                .background(ConcatColors.panel)
                .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CaptionLanguageDropdown(
                label = stringResource(R.string.captions_sourceLang),
                options = TRANSLATE_SOURCE_LANGUAGES.map { it.first as String? to it.second },
                selectedCode = sourceLang,
                onSelect = { code -> if (code != null) sourceLang = code },
            )
            CaptionLanguageDropdown(
                label = stringResource(R.string.captions_targetLang),
                options = TRANSLATE_TARGET_LANGUAGES.map { it.first as String? to it.second },
                selectedCode = targetLang,
                onSelect = { code -> if (code != null) targetLang = code },
            )
            Text(
                stringResource(R.string.captions_translateSeparateNote),
                style = ConcatType.caption,
                color = ConcatColors.fgMuted,
            )
        }

        if (runningJob != null) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                    color = ConcatColors.accent,
                    trackColor = ConcatColors.raised,
                )
                Text(
                    "${stringResource(R.string.captions_stageTranslating)} ${(progress * 100f).roundToInt()}%",
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
            }
        }

        error?.let {
            Text(it, style = ConcatType.caption, color = ConcatColors.warn)
        }

        Button(
            onClick = {
                error = null
                progress = 0f
                runningJob = scope.launch {
                    try {
                        val createdId = editor.placeTranslatedCaptionTrack(
                            sourceTrackId = sourceTrackId,
                            sourceLang = sourceLang,
                            targetLang = targetLang,
                            onProgress = { p -> progress = p },
                        )
                        runningJob = null
                        if (createdId != null) {
                            onCreatedTrack(createdId)
                        } else {
                            error = editor.getApplication<Application>().getString(R.string.translate_failed)
                        }
                    } catch (cancel: CancellationException) {
                        runningJob = null
                        throw cancel
                    } catch (err: Exception) {
                        runningJob = null
                        error = err.message ?: editor.getApplication<Application>().getString(R.string.translate_failed)
                    }
                }
            },
            enabled = runningJob == null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.captions_createTranslatedTrack))
        }
    }
}

/**
 * Per-Track Template / Style Editor:
 * applies Font, Size, Color, Stroke/Outline, Background Plate, Bold, Shadow, and
 * Vertical Position (Y) to EVERY segment on ONE caption track at once, leaving all
 * other caption tracks completely independent.
 */
@Composable
private fun CaptionTrackTemplateEditor(
    trackLabel: String,
    track: Track,
    sampleText: String,
    firstClip: Clip?,
    onApply: (style: JSONObject, offsetY: Double) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val baseStyle = remember(track.id, track.captions, firstClip?.text) {
        track.captions?.optJSONObject("style") ?: firstClip?.text ?: JSONObject()
    }
    val initialY = remember(track.id, track.captions, firstClip?.offsetY) {
        track.captions?.optDouble("offsetY", firstClip?.offsetY ?: 0.35) ?: firstClip?.offsetY ?: 0.35
    }

    var fontFamily by remember(track.id) { mutableStateOf(baseStyle.optString("fontFamily", "Hanken Grotesk").ifBlank { "Hanken Grotesk" }) }
    var fontSize by remember(track.id) { mutableFloatStateOf(baseStyle.optDouble("fontSize", 0.05).toFloat().coerceIn(0.025f, 0.14f)) }
    var bold by remember(track.id) { mutableStateOf(baseStyle.optDouble("fontWeight", 700.0) >= 650.0) }
    var shadow by remember(track.id) { mutableStateOf(baseStyle.optBoolean("shadow", true)) }
    var textColor by remember(track.id) { mutableStateOf(baseStyle.optString("color", "#ffffff").ifBlank { "#ffffff" }) }
    var strokeWidth by remember(track.id) { mutableFloatStateOf(baseStyle.optDouble("strokeWidth", 0.0).toFloat().coerceIn(0f, 0.025f)) }
    var strokeColor by remember(track.id) { mutableStateOf(baseStyle.optString("strokeColor", "#000000").ifBlank { "#000000" }) }
    var background by remember(track.id) { mutableStateOf(baseStyle.optString("background", "")) }
    var backgroundRadius by remember(track.id) { mutableFloatStateOf(baseStyle.optDouble("backgroundRadius", 0.014).toFloat().coerceIn(0f, 0.04f)) }
    var offsetY by remember(track.id) { mutableDoubleStateOf(initialY.coerceIn(-0.45, 0.45)) }

    val fonts = remember { FontCatalog.familyNames(context).take(60) }

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.captions_editTemplateTitle, trackLabel),
                    style = ConcatType.heading,
                    color = ConcatColors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.captions_editTemplateHint),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
            }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_cancel)) }
        }

        // Live preview card for this track's template
        val previewBg = if (background.isNotBlank()) colourOf(background) else Color.Transparent
        Box(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(RoundedCornerShape(Radii.md))
                .background(ConcatColors.well)
                .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape((backgroundRadius * 400f).roundToInt().coerceIn(0, 18).dp))
                    .background(previewBg)
                    .then(
                        if (strokeWidth > 0.001f) {
                            Modifier.border(
                                width = (strokeWidth * 110f).coerceIn(1f, 3f).dp,
                                color = colourOf(strokeColor),
                                shape = RoundedCornerShape((backgroundRadius * 400f).roundToInt().coerceIn(0, 18).dp),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = sampleText.take(42),
                    color = colourOf(textColor),
                    fontFamily = FontCatalog.fontFamily(context, fontFamily),
                    fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
                    fontSize = (fontSize * 320f).coerceIn(13f, 24f).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Quick CapCut-style presets
        SectionLabel(stringResource(R.string.captions_templates))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (tpl in TEXT_TEMPLATES.take(14)) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(ConcatColors.raised)
                        .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.sm))
                        .clickable {
                            fontFamily = tpl.fontFamily
                            fontSize = tpl.fontSize.toFloat().coerceIn(0.035f, 0.11f)
                            bold = tpl.fontWeight >= 650.0
                            shadow = tpl.shadow
                            textColor = tpl.color
                            strokeWidth = tpl.strokeWidth.toFloat().coerceIn(0f, 0.025f)
                            strokeColor = tpl.strokeColor
                            background = tpl.background
                            backgroundRadius = tpl.backgroundRadius.toFloat().coerceIn(0f, 0.04f)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        tpl.name,
                        fontFamily = FontCatalog.fontFamily(context, tpl.fontFamily),
                        color = colourOf(tpl.color),
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }

        // Font selector rendered in genuine bundled typefaces
        SectionLabel(stringResource(R.string.textPanel_font))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (family in fonts) {
                val chosen = family.equals(fontFamily, ignoreCase = true)
                Box(
                    Modifier
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(if (chosen) ConcatColors.accentSoft else ConcatColors.raised)
                        .border(1.dp, if (chosen) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(Radii.sm))
                        .clickable { fontFamily = family }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        family,
                        fontFamily = FontCatalog.fontFamily(context, family),
                        color = if (chosen) ConcatColors.accent else ConcatColors.fg,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }

        // Size & Vertical Position (Y) sliders
        ValueSlider(
            label = stringResource(R.string.common_size),
            value = fontSize,
            range = 0.025f..0.14f,
            describe = { "${(it * 1000f).roundToInt()} pt" },
            onChange = { fontSize = it },
        )

        ValueSlider(
            label = stringResource(R.string.captions_verticalPosition),
            value = offsetY.toFloat(),
            range = -0.45f..0.45f,
            describe = { "${(it * 100f).roundToInt()}%" },
            onChange = { offsetY = it.toDouble() },
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val posPresets = listOf(
                R.string.captions_posTop to -0.35,
                R.string.captions_posMiddle to 0.0,
                R.string.captions_posUpperBottom to 0.24,
                R.string.captions_posBottom to 0.37,
            )
            for ((labelRes, yVal) in posPresets) {
                ChoiceChip(
                    text = stringResource(labelRes),
                    selected = kotlin.math.abs(offsetY - yVal) < 0.025,
                    onClick = { offsetY = yVal },
                )
            }
        }

        // Bold & Shadow toggles
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(
                text = stringResource(R.string.textPanel_bold),
                selected = bold,
                onClick = { bold = !bold },
            )
            ChoiceChip(
                text = stringResource(R.string.textPanel_dropShadow),
                selected = shadow,
                onClick = { shadow = !shadow },
            )
        }

        // Text Color swatches
        SectionLabel(stringResource(R.string.common_color))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (hex in CAPTION_TEXT_SWATCHES) {
                val chosen = hex.equals(textColor, ignoreCase = true)
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(colourOf(hex))
                        .border(if (chosen) 2.5.dp else 1.dp, if (chosen) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                        .clickable { textColor = hex },
                )
            }
        }

        // Stroke / Outline controls
        ValueSlider(
            label = stringResource(R.string.textPanel_stroke),
            value = strokeWidth,
            range = 0f..0.025f,
            describe = { "${(it * 1000f).roundToInt()}" },
            onChange = { strokeWidth = it },
        )
        if (strokeWidth > 0.0005f) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (hex in CAPTION_STROKE_SWATCHES) {
                    val chosen = hex.equals(strokeColor, ignoreCase = true)
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(colourOf(hex))
                            .border(if (chosen) 2.5.dp else 1.dp, if (chosen) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                            .clickable { strokeColor = hex },
                    )
                }
            }
        }

        // Background plate controls
        SectionLabel(stringResource(R.string.clipInspector_background))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for ((hex, labelRes) in CAPTION_BG_SWATCHES) {
                ChoiceChip(
                    text = stringResource(labelRes),
                    selected = background.equals(hex, ignoreCase = true),
                    onClick = { background = hex },
                )
            }
        }
        if (background.isNotBlank()) {
            ValueSlider(
                label = stringResource(R.string.captions_bgRadius),
                value = backgroundRadius,
                range = 0f..0.04f,
                describe = { "${(it * 1000f).roundToInt()}" },
                onChange = { backgroundRadius = it },
            )
        }

        Button(
            onClick = {
                val style = Commands.textStyleFull(
                    base = baseStyle,
                    content = "",
                    fontFamily = fontFamily,
                    fontSize = fontSize.toDouble(),
                    fontWeight = if (bold) 700.0 else 500.0,
                    italic = baseStyle.optBoolean("italic", false),
                    underline = baseStyle.optBoolean("underline", false),
                    strikethrough = baseStyle.optBoolean("strikethrough", false),
                    textCase = baseStyle.optString("textCase", "original"),
                    align = baseStyle.optString("align", "center"),
                    color = textColor,
                    opacity = baseStyle.optDouble("opacity", 1.0),
                    shadow = shadow,
                    strokeWidth = strokeWidth.toDouble(),
                    strokeColor = strokeColor,
                    background = background,
                    backgroundRadius = backgroundRadius.toDouble(),
                )
                onApply(style, offsetY)
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.captions_applyTrackTemplate))
        }
    }
}

@Composable
private fun captionTrackDisplayName(track: Track, index: Int, meta: CaptionTrackMeta?): String {
    val langSuffix = meta?.language?.uppercase()?.let { " ($it)" }.orEmpty()
    return when {
        meta?.role == "source" -> stringResource(R.string.captions_trackSource) + langSuffix
        meta?.role == "translation" -> stringResource(R.string.captions_trackTranslation) + langSuffix
        index == 0 -> stringResource(R.string.captions_trackSource) + langSuffix
        index == 1 -> stringResource(R.string.captions_trackTranslation) + langSuffix
        else -> "${stringResource(R.string.captions_trackTranslation)} $index$langSuffix"
    }
}

private fun formatTranscriptSeconds(seconds: Double): String {
    val clamped = seconds.coerceAtLeast(0.0)
    val tenths = (clamped * 10.0).roundToInt()
    val totalSec = tenths / 10
    val tenth = tenths % 10
    val mins = totalSec / 60
    val secs = totalSec % 60
    return "%02d:%02d.%d".format(mins, secs, tenth)
}

/**
 * The caption styles as cards: each the engine's own picture of the style,
 * so what is picked here is what the video shows.
 */
@Composable
private fun CaptionStyleCards(styles: List<CaptionStyleCard>, picked: String, onPick: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (style in styles) {
            val chosen = style.id == picked
            Column(
                Modifier.width(128.dp).clip(RoundedCornerShape(10.dp)).clickable { onPick(style.id) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val frame = Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
                    .border(if (chosen) 2.dp else 1.dp, if (chosen) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(10.dp))
                CaptionCardPicture(style, playing = chosen, modifier = frame)
                Text(
                    style.nameKey?.let(CAPTION_STYLE_NAMES::get)?.let { stringResource(it) } ?: style.name,
                    color = if (chosen) ConcatColors.fg else ConcatColors.fgMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * A caption style's card: the engine's still of it, and while [playing] its
 * line said word by word, each word coming in as the style brings it - the
 * same curves the engine moves a caption's words by, so the card moves as
 * the captions will.
 */
@Composable
private fun CaptionCardPicture(style: CaptionStyleCard, playing: Boolean, modifier: Modifier) {
    val still = remember(style.preview) { style.preview?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    val frames = remember(style.frames) {
        style.frames.map { frame ->
            Triple(
                BitmapFactory.decodeFile(frame.base)?.asImageBitmap(),
                frame.word?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() },
                frame.focus,
            )
        }
    }
    var step by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(playing, frames) {
        step = 0
        if (!playing || frames.isEmpty()) return@LaunchedEffect
        while (true) {
            progress.snapTo(0f)
            launch {
                progress.animateTo(1f, tween((maxOf(style.motionSeconds, 0.22) * 1000).toInt(), easing = LinearEasing))
            }
            delay(520)
            step = (step + 1) % frames.size
        }
    }
    val now = frames.getOrNull(step)?.takeIf { playing }
    val base = now?.first ?: still
    Box(modifier.background(ConcatColors.launchRaised)) {
        if (base != null) {
            Image(base, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
        val word = now?.second
        val focus = now?.third
        if (word != null && focus != null && focus.size == 4) {
            val p = progress.value
            val motion = style.motion
            fun easeOut(x: Float) = 1 - (1 - x) * (1 - x)
            fun easeIn(x: Float) = x * x
            fun ease(x: Float) = x * x * (3 - 2 * x)
            val grow = if (motion != "pop") 1f
                else if (p < 0.6f) 0.7f + 0.38f * easeOut(p / 0.6f)
                else 1.08f - 0.08f * ease((p - 0.6f) / 0.4f)
            val drop = when (motion) {
                "bounce" -> when {
                    p < 0.5f -> -0.45f * (1 - easeIn(p / 0.5f))
                    p < 0.75f -> -0.135f * easeOut((p - 0.5f) / 0.25f)
                    else -> -0.135f * (1 - easeIn((p - 0.75f) / 0.25f))
                }
                "rise" -> 0.35f * (1 - easeOut(p))
                else -> 0f
            }
            val shown = if (motion == "rise" || motion == "fade") easeOut(p) else 1f
            Image(
                word,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = grow
                    scaleY = grow
                    transformOrigin = TransformOrigin(focus[0] + focus[2] / 2, focus[1] + focus[3] / 2)
                    translationY = drop * focus[3] * size.height
                    alpha = shown
                },
            )
        }
    }
}
