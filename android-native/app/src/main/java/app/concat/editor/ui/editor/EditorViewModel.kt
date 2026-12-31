// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import android.content.ContentValues
import androidx.annotation.StringRes
import app.concat.editor.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.concat.editor.api.AppliedEffect
import app.concat.editor.api.ClipBounds
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ColorGradeParams
import app.concat.editor.api.ColorPreset
import app.concat.editor.api.ColorScopes
import app.concat.editor.api.Commands
import app.concat.editor.api.JobTracker
import app.concat.editor.api.ProjectFrameMask
import app.concat.editor.api.ProjectView
import app.concat.editor.api.ShapeCard
import app.concat.editor.api.VoiceStatusInfo
import app.concat.editor.api.errorMessage
import app.concat.editor.api.wasCancelled
import app.concat.editor.concat
import app.concat.editor.engine.PreviewBridge
import app.concat.editor.export.ExportChoice
import app.concat.editor.ui.ExportedBundleState
import app.concat.editor.ui.settings.AutoSavePrefs
import app.concat.editor.ui.stageContentUrisForBundle
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SaveState { Saved, Unsaved, Saving, Error }

/** Persisted role ("source" or "translation") and optional language code for one caption track. */
data class CaptionTrackMeta(val role: String, val language: String? = null)

data class EditorUi(
    val view: ProjectView? = null,
    val selected: String? = null,
    val position: Double = 0.0,
    val playing: Boolean = false,
    /** The preview draws the slower way: the phone's graphics failed under it. */
    val previewSlower: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    /** The clip a reverse is being written for, and how far it is (0..1). */
    val reversing: Pair<String, Float>? = null,
    /** Each title's and shape's block as the engine painted it, for the transform box. */
    val bounds: Map<String, ClipBounds> = emptyMap(),
    /** The Stickers page's cards, once the engine has said them. */
    val stickers: List<ShapeCard> = emptyList(),
    /** The cover the project names, painted; none while it names none (the timeline shows its first frame). */
    val cover: Bitmap? = null,
    /** All available font families (110+ bundled open-source fonts + engine fonts). */
    val fonts: List<String> = emptyList(),
    /** Camera stabilization analysis progress (0..1), or null when idle. */
    val stabilizing: Float? = null,
    /** Background removal progress: Pair(fetchingModel, fraction 0..1), or null when idle. */
    val cuttingOut: Pair<Boolean, Float>? = null,
    /** True while a user cancellation of background removal is in flight. */
    val cutoutCancelling: Boolean = false,
    /** Project progress save status shown in the editor header. */
    val saveState: SaveState = SaveState.Saved,
    /** Epoch millis when the project was last written cleanly to disk, or null if not yet saved in this session. */
    val lastSavedAt: Long? = null,
    /** Whether Auto-Save is active. */
    val autoSaveEnabled: Boolean = true,
    /** Auto-Save cadence in seconds (2 = near-instant after edits, or 15 / 30 / 60). */
    val autoSaveIntervalSec: Int = 2,
    /** Active clip's Color Studio parameters (single-pass WGSL shader). */
    val colorGrade: ColorGradeParams = ColorGradeParams(),
    /** Live CPU-computed RGB Histogram & Luma Waveform scopes. */
    val colorScopes: ColorScopes? = null,
    /** Saved Color Studio presets on disk. */
    val colorPresets: List<ColorPreset> = emptyList(),
    /** True while Color Match CPU analysis or `.cuncat` bundling is running. */
    val colorBusy: Boolean = false,
    /** Staged `.cuncat` project bundle ready to save via SAF or share. */
    val exportedBundle: ExportedBundleState? = null,
    /** Project asset pre-warming progress: Pair(fraction 0..1, stage label), or null when ready. */
    val preloading: Pair<Float, String>? = null,
    /** On-demand 2-stems ONNX AI vocal isolation model status. */
    val voiceStatus: VoiceStatusInfo = VoiceStatusInfo(),
    /** Active AI vocal isolation download/separation progress: Pair(fetchingModel, fraction 0..1), or null when idle. */
    val isolatingVoice: Pair<Boolean, Float>? = null,
    /** True while an AI vocal isolation cancel request is in flight. */
    val voiceCancelling: Boolean = false,
    /** Role & language labels for caption tracks, persisted in `caption_tracks.json` inside `.cuncat`. */
    val captionTrackMeta: Map<String, CaptionTrackMeta> = emptyMap(),
)

/**
 * One open project: its state as the API last replied, the playhead, the
 * selection and the preview. Every edit is `edit.apply` (or undo/redo),
 * then `preview.refresh()`, and the reply is the new state, so the screen
 * never guesses. Engine calls run on the IO dispatcher, one edit at a time.
 */
class EditorViewModel(application: Application, val path: String) : AndroidViewModel(application) {
    private val app = application.concat
    private val api = app.api
    private val _ui = MutableStateFlow(EditorUi())
    val ui: StateFlow<EditorUi> = _ui
    val exports get() = app.exports
    val models get() = app.models

    @Volatile private var preview: PreviewBridge? = null
    /** The surface waiting for the preview, when it came first. */
    private var pending: Triple<Surface, Int, Int>? = null
    private val edits = Mutex()
    private val saveMutex = Mutex()
    private val seeks = Channel<Double>(Channel.CONFLATED)
    @Volatile private var scrubbedAt = 0L
    private var closed = false
    /**
     * The app out of sight, from ON_STOP to ON_START: an edit that lands
     * then - one already on its way when the app went - is written as it
     * lands, since nothing else would write it before the process may be
     * frozen or killed. Read and set on the main thread.
     */
    private var hidden = false
    /** The write waiting for the edits to pause; see [saveSoon]. */
    private var saving: Job? = null
    /** Active project asset pre-warming job (cancellable by user Skip or immediate playback). */
    private var preloadJob: Job? = null

    /** Dismisses the pre-warming overlay and lets remaining thumbnails load lazily in the background. */
    fun dismissPreload() {
        preloadJob?.cancel()
        preloadJob = null
        _ui.update { it.copy(preloading = null) }
    }

    init {
        viewModelScope.launch {
            _ui.update { it.copy(preloading = 0.08f to t(R.string.phonePreload_opening)) }
            try {
                val view = api.open(path)
                val trackMeta = withContext(Dispatchers.IO) { readCaptionTrackMeta(File(path, CAPTION_TRACKS_FILE)) }
                val hasAssets = view.clips.isNotEmpty()
                _ui.update {
                    it.copy(
                        view = view,
                        captionTrackMeta = trackMeta,
                        preloading = if (hasAssets) 0.28f to t(R.string.phonePreload_preview) else null,
                    )
                }
                val made = withContext(Dispatchers.IO) {
                    api.engine.preview(path).also { p ->
                        p.refresh()
                        if (hasAssets) p.seek(0.0)
                    }
                }
                preview = made
                pending?.let { (surface, width, height) -> made.attachSurface(surface, width, height, MODE) }
                if (hasAssets) {
                    preloadJob?.cancel()
                    preloadJob = viewModelScope.launch {
                        try {
                            _ui.update { it.copy(preloading = 0.42f to t(R.string.phonePreload_media)) }
                            app.media.prewarmProject(path, view) { frac ->
                                val scaled = (0.42f + frac.coerceIn(0f, 1f) * 0.58f).coerceIn(0f, 1f)
                                _ui.update { st ->
                                    if (st.preloading != null) st.copy(preloading = scaled to t(R.string.phonePreload_media)) else st
                                }
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Log.w(TAG, "asset prewarm finished with warning", error)
                        } finally {
                            _ui.update { it.copy(preloading = null) }
                        }
                    }
                }
            } catch (error: CancellationException) {
                _ui.update { it.copy(preloading = null) }
                throw error
            } catch (error: Exception) {
                _ui.update { it.copy(preloading = null) }
                Log.e(TAG, "could not open $path", error)
                say(error.message ?: t(R.string.phoneEditor_wouldNotOpen))
            }
        }
        // The painted blocks of the titles and shapes: only re-queried when
        // text/shape clips or canvas dimensions change, keeping video/filter/mask drags smooth.
        viewModelScope.launch {
            ui.map { state ->
                val v = state.view ?: return@map null
                Triple(
                    v.width,
                    v.height,
                    v.clips.filter { it.kind == ClipKind.Text || it.kind == ClipKind.Shape }
                        .map { Triple(it.id, it.text?.toString(), it.name) },
                )
            }.distinctUntilChanged().collectLatest { key ->
                if (key == null) return@collectLatest
                try {
                    val bounds = api.bounds(path)
                    _ui.update { it.copy(bounds = bounds) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "clips.bounds failed", error)
                }
            }
        }
        // The cover, painted again when the document names another.
        viewModelScope.launch {
            ui.map { it.view?.cover?.toString() }.distinctUntilChanged().collectLatest { named ->
                if (named == null) {
                    _ui.update { it.copy(cover = null) }
                    return@collectLatest
                }
                try {
                    val file = File(getApplication<Application>().cacheDir, "cover-${path.hashCode()}.png")
                    api.projectCover(path, file.absolutePath, COVER_SIDE, COVER_SIDE)
                    val painted = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
                    _ui.update { it.copy(cover = painted) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "project.cover failed", error)
                }
            }
        }
        viewModelScope.launch {
            try {
                val cards = api.shapes()
                _ui.update { it.copy(stickers = cards) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "shapes.list failed", error)
            }
        }
        viewModelScope.launch {
            val bundled = withContext(Dispatchers.IO) { FontCatalog.familyNames(getApplication()) }
            val merged = LinkedHashSet<String>(bundled)
            try {
                merged.addAll(api.fonts())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "fonts.list failed; using bundled catalog", error)
            }
            _ui.update { it.copy(fonts = merged.toList()) }
        }
        // Scrubs, the latest one only: a drag sends far more than a frame can show.
        viewModelScope.launch(Dispatchers.IO) {
            for (seconds in seeks) preview?.seek(seconds)
        }
        // The playhead, from the engine's clock while it plays.
        // Only checks `slower()` occasionally so the render thread's stats mutex is not
        // contended at 30 Hz during smooth playback.
        viewModelScope.launch {
            var tick = 0
            while (true) {
                val shown = preview
                if (shown != null && SystemClock.uptimeMillis() - scrubbedAt > 300) {
                    val checkSlower = (tick % 16) == 0
                    val (at, playing, slower) = withContext(Dispatchers.IO) {
                        Triple(shown.position(), shown.isPlaying(), if (checkSlower) shown.slower() else _ui.value.previewSlower)
                    }
                    app.media.setPaused(playing || exports.state.value is app.concat.editor.export.ExportState.Running)
                    _ui.update { it.copy(position = at, playing = playing, previewSlower = slower) }
                }
                tick++
                delay(if (_ui.value.playing) 33 else 250)
            }
        }
        // Keep Auto-Save settings synchronized with SettingsScreen and run a periodic safety flush.
        viewModelScope.launch {
            AutoSavePrefs.observe(getApplication()).collect { cfg ->
                _ui.update { it.copy(autoSaveEnabled = cfg.enabled, autoSaveIntervalSec = cfg.intervalSec) }
                if (cfg.enabled && _ui.value.saveState == SaveState.Unsaved) {
                    saveSoon()
                }
            }
        }
        viewModelScope.launch {
            while (true) {
                val intervalMs = (_ui.value.autoSaveIntervalSec.coerceAtLeast(5)) * 1000L
                delay(intervalMs)
                if (!closed && _ui.value.autoSaveEnabled && _ui.value.saveState == SaveState.Unsaved) {
                    save(announce = false, withThumbnail = false)
                }
            }
        }
    }

    // -- the preview's surface, from the SurfaceHolder callbacks (main thread) --

    fun surfaceChanged(surface: Surface, width: Int, height: Int) {
        pending = Triple(surface, width, height)
        preview?.attachSurface(surface, width, height, MODE)
    }

    fun surfaceDestroyed() {
        pending = null
        // Must return only once nothing draws on it.
        preview?.detachSurface()
    }

    // -- transport --

    fun togglePlay() {
        val shown = preview ?: return
        if (preloadJob?.isActive == true) dismissPreload()
        viewModelScope.launch(Dispatchers.IO) {
            if (shown.isPlaying()) shown.pause() else shown.play()
            val nowPlaying = shown.isPlaying()
            withContext(Dispatchers.Main) { app.media.setPaused(nowPlaying) }
            _ui.update { it.copy(playing = nowPlaying) }
        }
    }

    fun pause() {
        val shown = preview ?: return
        viewModelScope.launch(Dispatchers.IO) {
            shown.pause()
            withContext(Dispatchers.Main) { app.media.setPaused(false) }
            _ui.update { it.copy(playing = false) }
        }
    }

    /** Moves the playhead to [seconds] at once, the frame as soon as the engine can. */
    fun scrubTo(seconds: Double) {
        if (preloadJob?.isActive == true) dismissPreload()
        val duration = _ui.value.view?.duration ?: 0.0
        val at = seconds.coerceIn(0.0, duration)
        scrubbedAt = SystemClock.uptimeMillis()
        app.media.setPaused(true)
        if (_ui.value.playing) pause()
        _ui.update { it.copy(position = at) }
        seeks.trySend(at)
    }

    fun select(clipId: String?) {
        if (clipId != liveCreatedTextId) liveCreatedTextId = null
        _ui.update { it.copy(selected = clipId) }
    }

    // -- edits --

    private fun change(label: String, body: suspend () -> ProjectView?) {
        viewModelScope.launch {
            edits.withLock {
                _ui.update { it.copy(busy = true) }
                try {
                    val view = body()
                    if (view != null) {
                        withContext(Dispatchers.IO) { preview?.refresh() }
                        _ui.update { ui ->
                            ui.copy(
                                view = view,
                                selected = ui.selected?.takeIf { view.clip(it) != null },
                                position = ui.position.coerceAtMost(view.duration),
                            )
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "$label failed", error)
                    say(error.message ?: t(R.string.phoneEditor_didNotWork, label))
                } finally {
                    _ui.update { it.copy(busy = false) }
                    saveSoon()
                }
            }
        }
    }

    private suspend fun apply(command: JSONObject) = api.apply(path, command)

    /**
     * An edit another screen's model makes (captions placed, a file read
     * aloud): run in turn with every other edit, its reply shown and the
     * preview refreshed, as [change] does.
     */
    fun edit(label: String, body: suspend () -> ProjectView?) = change(label, body)

    /**
     * Suspends until [body] completes inside the same serialized edit lock as [change],
     * refreshes preview, updates UI state, schedules auto-save, and returns the resulting view.
     */
    suspend fun editAwait(label: String, body: suspend () -> ProjectView?): ProjectView? = edits.withLock {
        _ui.update { it.copy(busy = true) }
        try {
            val view = body()
            if (view != null) {
                withContext(Dispatchers.IO) { preview?.refresh() }
                _ui.update { ui ->
                    ui.copy(
                        view = view,
                        selected = ui.selected?.takeIf { view.clip(it) != null },
                        position = ui.position.coerceAtMost(view.duration),
                    )
                }
                saveSoon()
            }
            view
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "$label failed", error)
            say(error.message ?: "$label failed")
            null
        } finally {
            _ui.update { it.copy(busy = false) }
        }
    }

    /**
     * A clip dragged to [start] on [target]: `moveClips`, or onto a new lane
     * `moveClipsToNewTrack`, which makes the lane and moves the clip in one
     * undo step.
     */
    fun move(clipId: String, start: Double, target: LaneTarget) {
        val at = start.coerceAtLeast(0.0)
        change(t(R.string.phoneEditor_move)) {
            when (target) {
                is LaneTarget.Existing -> apply(Commands.moveClips(listOf(Triple(clipId, at, target.trackId))))
                LaneTarget.NewTop, LaneTarget.NewBottom ->
                    apply(Commands.moveClipsToNewTrack(listOf(clipId to at), bottom = target == LaneTarget.NewBottom))
            }
        }
    }

    /** One end of a clip dragged by [delta] seconds: `trimClip`, the lane left as it is. */
    fun trim(clipId: String, edge: String, delta: Double) {
        change(t(R.string.phoneEditor_trim)) { apply(Commands.trimClip(clipId, edge, delta, ripple = false)) }
    }

    /** A sound file (read aloud, recorded) into the bin and onto the timeline at [at]. */
    fun placeSound(file: String, at: Double, label: String) {
        change(label) {
            val after = api.import(path, file)
            val id = after.createdId ?: after.media.firstOrNull { it.path == file || File(it.path).name == File(file).name }?.id
                ?: return@change after
            val view = apply(Commands.addClipsInSequence(listOf(id), at))
            view.createdId?.let { created -> _ui.update { it.copy(selected = created) } }
            view
        }
    }

    // -- effects, filters, transitions --

    /**
     * A package from the catalogue onto the selected clip: an effect or a
     * filter at the end of its picture chain (`updateClip` with the whole
     * `videoEffects`), a sound effect at the end of its sound chain
     * (`filters`). A transition is a clip of its own, centred on the cut
     * into the selected clip, or at the playhead with nothing selected.
     */
    fun applyPackage(kind: String, packageId: String, name: String, asOverlay: Boolean = false) {
        if (kind == "transition") {
            val clip = selectedClip()
            if (clip?.kind == ClipKind.Transition) {
                // A transition clip selected: this one in its place, at its
                // defaults, one undo step. A transition's package is the clip.
                change(t(R.string.clipInspector_transition)) {
                    val view = apply(
                        Commands.batch(
                            listOf(
                                Commands.removeClips(listOf(clip.id), ripple = false),
                                Commands.addTransitionClip(packageId, name, clip.start, clip.duration, clip.trackId),
                            ),
                        ),
                    )
                    view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                    view
                }
                return
            }
            val at = clip?.start ?: _ui.value.position
            val start = (at - 0.5).coerceAtLeast(0.0)
            change(t(R.string.clipInspector_transition)) {
                val view = apply(Commands.addTransitionClip(packageId, name, start, duration = 1.0))
                view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                view
            }
            return
        }
        val selected = selectedClip()
        // In Overlay mode, if no overlay layer is selected yet, create a new Layer clip on top;
        // if an overlay layer IS already selected, combine/stack the new filter onto it!
        if (asOverlay && (selected == null || (kind != "audio" && selected.kind != ClipKind.Layer) || (kind == "audio" && selected.kind != ClipKind.SoundLayer))) {
            addFilterOverlay(kind, packageId, name, fullTimeline = false)
            return
        }
        val clip = selected ?: return say(t(R.string.phoneEditor_selectClipFirst))
        val field = if (kind == "audio") "filters" else "videoEffects"
        val chain = (if (kind == "audio") clip.filters else clip.videoEffects).map { it.raw }
        change(name) { apply(Commands.setChain(clip.id, field, chain + AppliedEffect.fresh(packageId))) }
    }

    /** Creates an independent Filter/Effect Overlay Layer (`ClipKind.Layer`) spanning all tracks underneath. */
    fun addFilterOverlay(kind: String, packageId: String, name: String, fullTimeline: Boolean = false) {
        val view = _ui.value.view ?: return
        val sound = kind == "audio"
        val start = if (fullTimeline) 0.0 else _ui.value.position.coerceAtLeast(0.0)
        val remaining = (view.duration - start).coerceAtLeast(0.0)
        val duration = if (fullTimeline) {
            view.duration.coerceAtLeast(3.0)
        } else if (remaining >= 0.5) {
            min(5.0, remaining)
        } else {
            3.0
        }
        change(name) {
            val updated = apply(Commands.addLayerClip(packageId, name, start, duration = duration, sound = sound))
            updated.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
            updated
        }
    }

    /**
     * Applies the current clip's active filter/effect stack (including combined filters and
     * their exact intensities) to EVERY video and image clip on the timeline in one undo step,
     * preserving other unrelated effects (like Chroma Key) on each clip.
     */
    fun applyShelfToAllClips(shelfPackageIds: Set<String>, links: List<AppliedEffect>, field: String) {
        val view = _ui.value.view ?: return
        if (links.isEmpty()) return
        val targets = if (field == "filters") {
            view.clips.filter { it.kind == ClipKind.Video || it.kind == ClipKind.Audio }
        } else {
            view.clips.filter { it.kind == ClipKind.Video || it.kind == ClipKind.Image }
        }
        if (targets.isEmpty()) {
            say(t(R.string.phoneEditor_emptyTimeline))
            return
        }
        val incoming = links.map { JSONObject(it.raw.toString()) }
        val commands = targets.map { clip ->
            val existing = if (field == "filters") clip.filters else clip.videoEffects
            val kept = existing.filterNot { it.id in shelfPackageIds }.map { JSONObject(it.raw.toString()) }
            Commands.setChain(clip.id, field, kept + incoming)
        }
        change(t(R.string.phoneCatalogue_applyAllClips)) {
            val updated = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            say(t(R.string.phoneCatalogue_appliedToAll, targets.size))
            updated
        }
    }

    /**
     * Converts the selected clip's active filter stack into a draggable Filter Overlay Layer
     * (`ClipKind.Layer`) above the timeline, removing those links from the source clip so
     * filters are never double-applied.
     */
    fun promoteLinksToOverlay(
        sourceClipId: String,
        links: List<AppliedEffect>,
        sourceIndices: List<Pair<String, Int>>,
        name: String,
    ) {
        val view = _ui.value.view ?: return
        val source = view.clip(sourceClipId) ?: return
        if (links.isEmpty()) return
        val first = links.first()
        val start = source.start.coerceAtLeast(0.0)
        val duration = source.duration.coerceAtLeast(1.0)
        change(t(R.string.phoneCatalogue_toOverlay)) {
            val added = apply(Commands.addLayerClip(first.id, name, start, duration = duration, sound = false))
            val layerId = added.createdId
            val commands = mutableListOf<JSONObject>()
            if (layerId != null) {
                commands += Commands.setChain(layerId, "videoEffects", links.map { JSONObject(it.raw.toString()) })
            }
            val goneVideo = sourceIndices.filter { it.first == "videoEffects" }.map { it.second }.toSet()
            if (goneVideo.isNotEmpty() && source.kind != ClipKind.Layer) {
                val remaining = source.videoEffects.filterIndexed { idx, _ -> idx !in goneVideo }.map { it.raw }
                commands += Commands.setChain(source.id, "videoEffects", remaining)
            }
            val finalView = if (commands.isEmpty()) {
                added
            } else {
                apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            }
            if (layerId != null) _ui.update { it.copy(selected = layerId) }
            say(t(R.string.phoneCatalogue_createdOverlay))
            finalView
        }
    }

    private val liveChains = Channel<Triple<String, String, List<JSONObject>>>(Channel.CONFLATED)
    private val liveText = Channel<Pair<String?, JSONObject>>(Channel.CONFLATED)
    @Volatile private var liveCreatedTextId: String? = null

    init {
        viewModelScope.launch {
            for ((clipId, field, chain) in liveChains) {
                edits.withLock {
                    try {
                        val view = apply(Commands.setChain(clipId, field, chain))
                        saveSoon()
                        withContext(Dispatchers.IO) { preview?.refresh() }
                        _ui.update { it.copy(view = view) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "live parameter failed", error)
                    }
                }
            }
        }
        viewModelScope.launch {
            for ((requestedId, style) in liveText) {
                edits.withLock {
                    try {
                        val currentView = _ui.value.view ?: return@withLock
                        val targetId = requestedId ?: liveCreatedTextId?.takeIf { currentView.clip(it) != null }
                        val existing = currentView.clip(targetId)
                        val lane = existing?.let { clip -> currentView.tracks.firstOrNull { it.id == clip.trackId } }
                        val captions = lane?.captions
                        val view = if (existing != null && lane != null && captions != null) {
                            apply(Commands.batch(buildLinkedCaptionStyleBatch(currentView, existing, lane, captions, style)))
                        } else if (existing != null) {
                            apply(Commands.updateClip(existing.id, JSONObject().put("text", style)))
                        } else {
                            val added = apply(Commands.addTextClip(_ui.value.position, style))
                            added.createdId?.let { created ->
                                liveCreatedTextId = created
                                _ui.update { it.copy(selected = created) }
                            }
                            added
                        }
                        saveSoon()
                        withContext(Dispatchers.IO) { preview?.refresh() }
                        _ui.update { it.copy(view = view) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "live text update failed", error)
                    }
                }
            }
        }
    }

    /**
     * One link of a chain changed as a slider moves: the newest whole chain
     * wins, so a drag sends only what the engine can keep up with.
     */
    fun setLink(clipId: String, field: String, index: Int, link: JSONObject) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        // A transition's package and knobs are the clip itself, not a chain an edit replaces.
        if (clip.kind == ClipKind.Transition) return
        val chain = (if (field == "filters") clip.filters else clip.videoEffects).map { it.raw }.toMutableList()
        if (index !in chain.indices) return
        chain[index] = link
        liveChains.trySend(Triple(clipId, field, chain))
    }

    fun removeLink(clipId: String, field: String, index: Int) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        val chain = (if (field == "filters") clip.filters else clip.videoEffects).map { it.raw }.toMutableList()
        if (index !in chain.indices) return
        chain.removeAt(index)
        change(t(R.string.common_remove)) { apply(Commands.setChain(clipId, field, chain)) }
    }

    /** Several links off one clip at once, (field, index) each: one undo step. */
    fun removeLinks(clipId: String, links: List<Pair<String, Int>>) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        if (links.isEmpty()) return
        val commands = listOf("videoEffects", "filters").mapNotNull { field ->
            val gone = links.filter { it.first == field }.map { it.second }.toSet()
            if (gone.isEmpty()) return@mapNotNull null
            val chain = (if (field == "filters") clip.filters else clip.videoEffects).map { it.raw }
            Commands.setChain(clipId, field, chain.filterIndexed { i, _ -> i !in gone })
        }
        change(t(R.string.common_remove)) { apply(if (commands.size == 1) commands[0] else Commands.batch(commands)) }
    }

    fun undo() = change(t(R.string.studio_undo)) { api.undo(path) }
    fun redo() = change(t(R.string.studio_redo)) { api.redo(path) }

    fun split() {
        val clip = selectedClip() ?: return
        change(t(R.string.phoneEditor_split)) { apply(Commands.splitClips(listOf(clip.id), _ui.value.position)) }
    }

    fun delete() {
        val clip = selectedClip() ?: return
        _ui.update { it.copy(selected = null) }
        change(t(R.string.common_delete)) { apply(Commands.removeClips(listOf(clip.id), ripple = true)) }
    }

    /**
     * A copy of the whole clip right after it, on its lane, in one undo
     * step: the edit model's own `duplicateClips`.
     */
    fun duplicate() {
        val clip = selectedClip() ?: return
        change(t(R.string.studio_duplicate)) {
            val view = apply(Commands.duplicateClips(listOf(clip.id)))
            view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
            view
        }
    }

    /**
     * The picture under the playhead held for a second: `clips.freeze`, the
     * hold left selected. The playhead has to be inside the clip.
     */
    fun freeze() {
        val clip = selectedClip() ?: return
        val at = _ui.value.position
        val edge = 1.0 / (_ui.value.view?.fps ?: 30.0)
        if (at <= clip.start + edge || at >= clip.end - edge) return say(t(R.string.phoneEditor_moveInsideToFreeze))
        change(t(R.string.timelinePane_freeze)) {
            val view = api.clipsFreeze(path, clip.id, at)
            view.clips.firstOrNull { it.trackId == clip.trackId && kotlin.math.abs(it.start - at) < 1e-6 }
                ?.let { hold -> _ui.update { it.copy(selected = hold.id) } }
            view
        }
    }

    /** A picked file in place of the selected clip's, its place, length and look kept. */
    fun replace(uri: Uri?) {
        val clip = selectedClip() ?: return
        if (uri == null) return
        change(t(R.string.export_replace)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            api.clipsReplace(path, clip.id, file.absolutePath)
        }
    }

    private val reverses = JobTracker("reverse", ::onReverse)
    private val stabilizes = JobTracker("stabilize", ::onStabilize)
    private val cutouts = JobTracker("cutout", ::onCutout)
    private val voices = JobTracker("voice", ::onVoice)
    @Volatile private var pendingSplitClipId: String? = null

    init {
        viewModelScope.launch {
            api.rawEvents.collect { event ->
                reverses.offer(event)
                stabilizes.offer(event)
                cutouts.offer(event)
                voices.offer(event)
            }
        }
        refreshVoiceStatus()
    }

    /**
     * The selected clip's span written backwards (`clips.reverse`, a job),
     * then shown from the copy (`clips.useReversed`) as one undo step.
     */
    fun reverse() {
        val clip = selectedClip() ?: return
        if (_ui.value.reversing != null) return say(t(R.string.phoneEditor_reverseRunning))
        _ui.update { it.copy(reversing = clip.id to 0f) }
        reverses.expect()
        viewModelScope.launch {
            try {
                reverses.start(api.clipsReverse(path, clip.id))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reverses.stop()
                _ui.update { it.copy(reversing = null) }
                say(error.message ?: t(R.string.phoneEditor_reverseNotStarted))
            }
        }
    }

    fun cancelReverse() {
        val job = reverses.job ?: return
        viewModelScope.launch {
            try {
                api.reverseCancel(job)
            } catch (error: Exception) {
                Log.w(TAG, "reverse cancel failed", error)
            }
        }
    }

    private fun onReverse(event: JSONObject) {
        when (event.optString("event")) {
            "reverse.progress" -> _ui.update { ui ->
                ui.copy(reversing = ui.reversing?.copy(second = event.optDouble("fraction", 0.0).toFloat()))
            }
            "reverse.done" -> {
                reverses.stop()
                _ui.update { it.copy(reversing = null) }
                change(t(R.string.common_reverse)) { api.clipsUseReversed(path, event) }
            }
            "reverse.failed" -> {
                reverses.stop()
                _ui.update { it.copy(reversing = null) }
                if (!event.wasCancelled()) say(event.errorMessage(t(R.string.phoneJobs_didNotWork)))
            }
        }
    }

    /** Turns camera stabilization on/off or updates its parameters, triggering background analysis when enabled. */
    fun setStabilize(stabilize: JSONObject?) {
        val clip = selectedClip() ?: return
        viewModelScope.launch {
            edits.withLock {
                _ui.update { it.copy(busy = true) }
                try {
                    val view = apply(Commands.setClipStabilize(clip.id, stabilize))
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { ui ->
                        ui.copy(
                            view = view,
                            selected = ui.selected?.takeIf { view.clip(it) != null },
                            position = ui.position.coerceAtMost(view.duration),
                        )
                    }
                    if (stabilize != null) startStabilizeAnalyse()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "stabilize failed", error)
                    say(error.message ?: t(R.string.phoneEditor_didNotWork, t(R.string.clipInspector_stabilize)))
                } finally {
                    _ui.update { it.copy(busy = false) }
                    saveSoon()
                }
            }
        }
    }

    private fun startStabilizeAnalyse() {
        _ui.update { it.copy(stabilizing = 0f) }
        stabilizes.expect()
        viewModelScope.launch {
            try {
                stabilizes.start(api.clipsStabilizeAnalyse(path))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                stabilizes.stop()
                _ui.update { it.copy(stabilizing = null) }
                Log.w(TAG, "clips.stabilizeAnalyse failed", error)
            }
        }
    }

    fun cancelStabilize() {
        val job = stabilizes.job ?: return
        viewModelScope.launch {
            try {
                api.stabilizeCancel(job)
            } catch (error: Exception) {
                Log.w(TAG, "stabilize cancel failed", error)
            }
        }
    }

    private fun onStabilize(event: JSONObject) {
        when (event.optString("event")) {
            "stabilize.progress" -> _ui.update {
                it.copy(stabilizing = event.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f))
            }
            "stabilize.done" -> {
                stabilizes.stop()
                _ui.update { it.copy(stabilizing = null) }
                viewModelScope.launch(Dispatchers.IO) { preview?.refresh() }
            }
            "stabilize.failed" -> {
                stabilizes.stop()
                _ui.update { it.copy(stabilizing = null) }
                if (!event.wasCancelled()) say(event.errorMessage(t(R.string.phoneJobs_didNotWork)))
            }
        }
    }

    /** Turns AI background removal on/off or updates its subject/feather; mutually exclusive with Chroma Key. */
    fun setCutout(cutout: JSONObject?) {
        val clip = selectedClip() ?: return
        viewModelScope.launch {
            edits.withLock {
                _ui.update { it.copy(busy = true) }
                try {
                    val commands = mutableListOf<JSONObject>()
                    if (cutout != null && clip.videoEffects.any { it.id == "concat.chroma-key" }) {
                        val stripped = clip.videoEffects.filterNot { it.id == "concat.chroma-key" }.map { it.raw }
                        commands += Commands.setChain(clip.id, "videoEffects", stripped)
                    }
                    commands += Commands.setClipCutout(clip.id, cutout)
                    val cmd = if (commands.size == 1) commands[0] else Commands.batch(commands)
                    val view = apply(cmd)
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { ui ->
                        ui.copy(
                            view = view,
                            selected = ui.selected?.takeIf { view.clip(it) != null },
                            position = ui.position.coerceAtMost(view.duration),
                        )
                    }
                    if (cutout != null) startCutoutAnalyse()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "cutout failed", error)
                    say(error.message ?: t(R.string.phoneEditor_didNotWork, t(R.string.clipInspector_removeBackground)))
                } finally {
                    _ui.update { it.copy(busy = false) }
                    saveSoon()
                }
            }
        }
    }

    private fun startCutoutAnalyse() {
        _ui.update { it.copy(cuttingOut = false to 0f, cutoutCancelling = false) }
        cutouts.expect()
        viewModelScope.launch {
            try {
                // If a previous cutout analysis is still unwinding (e.g. user changed subject),
                // cancel it cleanly first so the new request starts instead of failing with Busy.
                val jobId = try {
                    api.clipsCutoutAnalyse(path)
                } catch (busy: Exception) {
                    if (busy.message?.contains("already running", ignoreCase = true) == true) {
                        runCatching { api.cutoutCancel("") }
                        delay(200)
                        api.clipsCutoutAnalyse(path)
                    } else {
                        throw busy
                    }
                }
                if (_ui.value.cutoutCancelling) {
                    runCatching { api.cutoutCancel(jobId) }
                    cutouts.stop()
                    _ui.update { it.copy(cuttingOut = null, cutoutCancelling = false) }
                } else {
                    cutouts.start(jobId)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                cutouts.stop()
                _ui.update { it.copy(cuttingOut = null, cutoutCancelling = false) }
                Log.w(TAG, "clips.cutoutAnalyse failed", error)
                say(error.message ?: t(R.string.phoneJobs_didNotWork))
            }
        }
    }

    fun cancelCutout() {
        _ui.update { it.copy(cutoutCancelling = true) }
        val job = cutouts.job.orEmpty()
        viewModelScope.launch {
            try {
                api.cutoutCancel(job)
            } catch (error: Exception) {
                Log.w(TAG, "cutout cancel failed", error)
                cutouts.stop()
                _ui.update { it.copy(cuttingOut = null, cutoutCancelling = false) }
            }
        }
    }

    /** Extracts audio from the selected video clip (or video under playhead) onto its own synchronized audio track (CapCut Separate Audio). */
    fun detachAudio() {
        val currentView = _ui.value.view ?: return
        val clip = selectedClip()?.takeIf { it.kind == ClipKind.Video }
            ?: currentView.clips.firstOrNull {
                it.kind == ClipKind.Video && _ui.value.position >= it.start && _ui.value.position < it.end
            }
            ?: currentView.clips.firstOrNull { it.kind == ClipKind.Video }
            ?: return say(t(R.string.phoneVoice_noVideoForSeparate))
        change(t(R.string.studio_detachAudio)) {
            val command = if (clip.muted) {
                Commands.batch(listOf(Commands.updateClip(clip.id, JSONObject().put("muted", false)), Commands.detachAudio(clip.id)))
            } else {
                Commands.detachAudio(clip.id)
            }
            val view = apply(command)
            say(t(R.string.phoneVoice_audioSeparated))
            view
        }
    }

    /** Queries whether the on-demand 2-stems AI vocal isolation ONNX model is installed locally. */
    fun refreshVoiceStatus() {
        viewModelScope.launch {
            try {
                val status = api.voiceStatus()
                _ui.update { it.copy(voiceStatus = status) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "voice.status failed", error)
            }
        }
    }

    /** Downloads the on-demand 2-stems ONNX vocal model in the background without freezing UI. */
    fun downloadVoiceModel() {
        if (_ui.value.isolatingVoice != null) return
        pendingSplitClipId = null
        _ui.update { it.copy(isolatingVoice = true to 0f, voiceCancelling = false) }
        voices.expect()
        viewModelScope.launch {
            try {
                val jobId = api.voiceDownload()
                voices.start(jobId)
                if (_ui.value.voiceCancelling) {
                    runCatching { api.voiceCancel(jobId) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                voices.stop()
                _ui.update { it.copy(isolatingVoice = null, voiceCancelling = false) }
                say(error.message ?: t(R.string.phoneJobs_didNotWork))
            }
        }
    }

    /**
     * Applies flexible Vocal Isolation & Voice Filter onto the selected clip:
     * - [engineMode] = `"fast"` (real-time DSP: High-pass + 1–4 kHz Vocal EQ + Mid/Side + Noise Gate)
     *   or `"ai"` (on-demand offline ONNX 2-stems Spleeter).
     * - [isolationMode] = `"keepVocals"`, `"keepInstrumental"`, or `"splitBoth"` (AI only: 2 tracks + mute original).
     * - [strength] = `0..100` intensity controlling DSP strength or AI stem blend.
     */
    fun applyVocalIsolation(engineMode: String, isolationMode: String, strength: Int) {
        val clip = selectedClip()?.takeIf { it.kind.hasSound } ?: return
        val clamped = strength.coerceIn(0, 100)
        val cleanedFilters = clip.filters
            .filterNot { it.id == FAST_VOCAL_KEEP_ID || it.id == FAST_VOCAL_REMOVE_ID }
            .map { it.raw }

        if (engineMode == "fast") {
            val targetId = if (isolationMode == "keepInstrumental") FAST_VOCAL_REMOVE_ID else FAST_VOCAL_KEEP_ID
            val nextFilters = cleanedFilters.toMutableList()
            if (clamped > 0) {
                nextFilters += JSONObject()
                    .put("id", targetId)
                    .put("enabled", true)
                    .put("params", JSONObject().put("strength", clamped.toDouble()))
            }
            val commands = listOf(
                Commands.setChain(clip.id, "filters", nextFilters),
                Commands.setClipVoice(clip.id, null),
            )
            change(t(R.string.vocalIso_title)) {
                val view = apply(Commands.batch(commands))
                say(t(R.string.vocalIso_appliedFast))
                view
            }
            return
        }

        // AI (Offline ONNX 2-Stems) mode
        if (isolationMode == "splitBoth") {
            pendingSplitClipId = clip.id
            startVoiceAnalyse(clip.id)
            return
        }

        val frac = clamped / 100.0
        val (voiceGain, bgGain) = if (isolationMode == "keepInstrumental") {
            (1.0 - frac).coerceIn(0.0, 1.0) to 1.0
        } else {
            1.0 to (1.0 - frac).coerceIn(0.0, 1.0)
        }
        val mixJson = JSONObject()
            .put("kind", "vocals")
            .put("voice", voiceGain)
            .put("background", bgGain)
        pendingSplitClipId = null
        viewModelScope.launch {
            edits.withLock {
                _ui.update { it.copy(busy = true) }
                try {
                    val commands = mutableListOf<JSONObject>()
                    if (cleanedFilters.size != clip.filters.size) {
                        commands += Commands.setChain(clip.id, "filters", cleanedFilters)
                    }
                    commands += Commands.setClipVoice(clip.id, mixJson)
                    val view = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { ui ->
                        ui.copy(
                            view = view,
                            selected = ui.selected?.takeIf { view.clip(it) != null },
                            position = ui.position.coerceAtMost(view.duration),
                        )
                    }
                    startVoiceAnalyse(clip.id)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "applyVocalIsolation AI failed", error)
                    say(error.message ?: t(R.string.phoneJobs_didNotWork))
                } finally {
                    _ui.update { it.copy(busy = false) }
                    saveSoon()
                }
            }
        }
    }

    /** Clears both Fast DSP and AI vocal isolation from the selected clip in one undo step. */
    fun resetVocalIsolation() {
        val clip = selectedClip()?.takeIf { it.kind.hasSound } ?: return
        val cleanedFilters = clip.filters
            .filterNot { it.id == FAST_VOCAL_KEEP_ID || it.id == FAST_VOCAL_REMOVE_ID }
            .map { it.raw }
        val commands = listOf(
            Commands.setChain(clip.id, "filters", cleanedFilters),
            Commands.setClipVoice(clip.id, null),
        )
        change(t(R.string.vocalIso_title)) {
            val view = apply(Commands.batch(commands))
            say(t(R.string.vocalIso_resetDone))
            view
        }
    }

    private fun startVoiceAnalyse(clipId: String) {
        val needsDownload = !_ui.value.voiceStatus.installed
        _ui.update { it.copy(isolatingVoice = needsDownload to 0f, voiceCancelling = false) }
        voices.expect()
        viewModelScope.launch {
            try {
                val jobId = try {
                    api.voiceAnalyse(path, clipId)
                } catch (busy: Exception) {
                    if (busy.message?.contains("already running", ignoreCase = true) == true) {
                        runCatching { api.voiceCancel("") }
                        delay(150)
                        api.voiceAnalyse(path, clipId)
                    } else {
                        throw busy
                    }
                }
                voices.start(jobId)
                if (_ui.value.voiceCancelling) {
                    runCatching { api.voiceCancel(jobId) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                pendingSplitClipId = null
                voices.stop()
                _ui.update { it.copy(isolatingVoice = null, voiceCancelling = false) }
                Log.w(TAG, "voice.analyse failed", error)
                say(error.message ?: t(R.string.phoneJobs_didNotWork))
            }
        }
    }

    /** Cancels an active AI vocal model download or separation job cleanly. */
    fun cancelVoiceIsolation() {
        pendingSplitClipId = null
        _ui.update { it.copy(voiceCancelling = true) }
        val job = voices.job.orEmpty()
        viewModelScope.launch {
            try {
                api.voiceCancel(job)
            } catch (error: Exception) {
                Log.w(TAG, "voice cancel failed", error)
                voices.stop()
                _ui.update { it.copy(isolatingVoice = null, voiceCancelling = false) }
            }
        }
    }

    private fun onVoice(event: JSONObject) {
        when (event.optString("event")) {
            "voice.progress" -> _ui.update {
                if (it.voiceCancelling) it else it.copy(
                    isolatingVoice = event.optBoolean("fetching", false) to event.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f),
                )
            }
            "voice.done" -> {
                voices.stop()
                val splitTarget = pendingSplitClipId
                pendingSplitClipId = null
                _ui.update {
                    it.copy(
                        isolatingVoice = null,
                        voiceCancelling = false,
                        voiceStatus = it.voiceStatus.copy(installed = true, busy = false),
                    )
                }
                if (splitTarget != null) {
                    change(t(R.string.vocalIso_splitBoth)) {
                        val updated = api.voiceSplitTracks(path, splitTarget)
                        say(t(R.string.vocalIso_splitDone))
                        updated
                    }
                } else {
                    viewModelScope.launch(Dispatchers.IO) { preview?.refresh() }
                    val clipId = event.optString("clipId")
                    if (clipId.isNotEmpty()) {
                        say(t(R.string.vocalIso_appliedAi))
                    } else {
                        say(t(R.string.vocalIso_modelReady))
                    }
                }
            }
            "voice.failed" -> {
                voices.stop()
                pendingSplitClipId = null
                _ui.update { it.copy(isolatingVoice = null, voiceCancelling = false) }
                refreshVoiceStatus()
                if (!event.wasCancelled()) say(event.errorMessage(t(R.string.phoneJobs_didNotWork)))
            }
        }
    }

    private fun onCutout(event: JSONObject) {
        when (event.optString("event")) {
            "cutout.progress" -> _ui.update {
                if (it.cutoutCancelling) it else it.copy(
                    cuttingOut = event.optBoolean("fetching", false) to event.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f),
                )
            }
            "cutout.done" -> {
                cutouts.stop()
                _ui.update { it.copy(cuttingOut = null, cutoutCancelling = false) }
                viewModelScope.launch(Dispatchers.IO) { preview?.refresh() }
            }
            "cutout.failed" -> {
                cutouts.stop()
                _ui.update { it.copy(cuttingOut = null, cutoutCancelling = false) }
                if (!event.wasCancelled()) say(event.errorMessage(t(R.string.phoneJobs_didNotWork)))
            }
        }
    }

    /** Turns Chroma Key (`concat.chroma-key`) on/off or adjusts its knobs; mutually exclusive with AI cutout. */
    fun setChromaKey(
        enabled: Boolean,
        color: Double,
        strength: Double,
        shadows: Double,
        feather: Double,
        spill: Double,
    ) {
        val clip = selectedClip() ?: return
        val existingIdx = clip.videoEffects.indexOfFirst { it.id == "concat.chroma-key" }
        val chain = clip.videoEffects.map { JSONObject(it.raw.toString()) }.toMutableList()
        if (!enabled) {
            if (existingIdx < 0) return
            chain.removeAt(existingIdx)
            change(t(R.string.clipInspector_chromaKey)) { apply(Commands.setChain(clip.id, "videoEffects", chain)) }
            return
        }
        val params = JSONObject()
            .put("color", color)
            .put("strength", strength)
            .put("shadows", shadows)
            .put("feather", feather)
            .put("spill", spill)
        val link = if (existingIdx >= 0) {
            JSONObject(chain[existingIdx].toString()).put("enabled", true).put("params", params)
        } else {
            JSONObject().put("id", "concat.chroma-key").put("enabled", true).put("params", params)
        }
        if (existingIdx >= 0) chain[existingIdx] = link else chain.add(link)
        change(t(R.string.clipInspector_chromaKey)) {
            val cmds = mutableListOf<JSONObject>()
            if (clip.cutout != null) cmds += Commands.setClipCutout(clip.id, null)
            cmds += Commands.setChain(clip.id, "videoEffects", chain)
            apply(if (cmds.size == 1) cmds[0] else Commands.batch(cmds))
        }
    }

    /** Toggles or updates a clip audio processor (`concat.denoise`, `concat.enhance-voice`, `concat.loudness`). */
    fun setAudioProcessor(packageId: String, enabled: Boolean, params: Map<String, Double> = emptyMap()) {
        val clip = selectedClip() ?: return
        val chain = clip.filters.map { JSONObject(it.raw.toString()) }.toMutableList()
        val idx = chain.indexOfFirst { it.optString("id") == packageId }
        if (!enabled) {
            if (idx < 0) return
            chain.removeAt(idx)
        } else {
            val obj = if (idx >= 0) JSONObject(chain[idx].toString()) else AppliedEffect.fresh(packageId)
            obj.put("enabled", true)
            val pObj = obj.optJSONObject("params") ?: JSONObject()
            for ((k, v) in params) pObj.put(k, v)
            obj.put("params", pObj)
            if (idx >= 0) chain[idx] = obj else chain.add(obj)
        }
        change(t(R.string.clipInspector_reduceNoise)) { apply(Commands.setChain(clip.id, "filters", chain)) }
    }

    fun setSpeed(speed: Double) {
        val clip = selectedClip() ?: return
        change(t(R.string.common_speed)) { apply(Commands.setClipSpeed(clip.id, speed)) }
    }

    fun setVolume(volume: Double) {
        val clip = selectedClip() ?: return
        if (clip.duration > 0 && "volume" in clip.keys) {
            val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
            val ease = clip.easeAt(at, 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration))
            change(t(R.string.phoneCommon_volume)) { apply(Commands.setClipKey(clip.id, "volume", at, volume, ease)) }
        } else {
            change(t(R.string.phoneCommon_volume)) { apply(Commands.updateClip(clip.id, JSONObject().put("volume", volume))) }
        }
    }

    fun setOpacity(opacity: Double) {
        val clip = selectedClip() ?: return
        val clamped = opacity.coerceIn(0.0, 1.0)
        if (clip.duration > 0 && "opacity" in clip.keys) {
            val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
            val ease = clip.easeAt(at, 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration))
            change(t(R.string.common_opacity)) { apply(Commands.setClipKey(clip.id, "opacity", at, clamped, ease)) }
        } else {
            change(t(R.string.common_opacity)) { apply(Commands.updateClip(clip.id, JSONObject().put("opacity", clamped))) }
        }
    }

    /** Sets the selected clip's CapCut-style Splice / Blend mode. */
    fun setBlend(mode: String) {
        val clip = selectedClip() ?: return
        if (clip.blend == mode) return
        change(t(R.string.splice_title)) { apply(Commands.updateClip(clip.id, JSONObject().put("blend", mode))) }
    }

    fun setFades(fadeIn: Double, fadeOut: Double) {
        val clip = selectedClip() ?: return
        change(t(R.string.motion_fade)) { apply(Commands.updateClip(clip.id, JSONObject().put("fadeIn", fadeIn).put("fadeOut", fadeOut))) }
    }

    /** A crop, mask or animation patch ([ClipLook.kt]) onto the selected clip: one undo step. */
    fun setLook(@StringRes label: Int, patch: JSONObject) {
        val clip = selectedClip() ?: return
        change(t(label)) { apply(Commands.updateClip(clip.id, patch)) }
    }

    fun toggleMute() {
        val clip = selectedClip() ?: return
        change(t(if (clip.muted) R.string.phoneEditor_unmute else R.string.studio_mute)) { apply(Commands.updateClip(clip.id, JSONObject().put("muted", !clip.muted))) }
    }

    /** The main track's own sound off or on, every clip on it in one undo step. */
    fun setTrackSoundMuted(trackId: String, muted: Boolean) {
        val clips = _ui.value.view?.clips?.filter { it.trackId == trackId && it.kind == ClipKind.Video }.orEmpty()
        if (clips.isEmpty()) return
        change(t(if (muted) R.string.studio_mute else R.string.phoneEditor_unmute)) {
            apply(Commands.batch(clips.map { Commands.updateClip(it.id, JSONObject().put("muted", muted)) }))
        }
    }

    /** The selected clip's file made a template's slot, or back: the file a person's own replaces when the template is used. */
    fun toggleSlot() {
        val clip = selectedClip() ?: return
        val media = _ui.value.view?.media?.firstOrNull { it.id == clip.mediaId } ?: return
        change(t(R.string.phoneTemplates_slot)) { apply(Commands.setMediaPlaceholder(media.id, !media.placeholder)) }
    }

    fun flip() {
        val clip = selectedClip() ?: return
        change(t(R.string.motion_flip)) { apply(Commands.updateClip(clip.id, JSONObject().put("flipH", !clip.flipH))) }
    }

    /**
     * A picture placed on the preview: writes keyframes automatically when the clip
     * already carries transform keyframes (CapCut-style auto-keyframe), otherwise updates
     * its static transform via `setClipTransform`, one undo step at the end of the gesture.
     */
    fun setTransform(clipId: String, scale: Double, offsetX: Double, offsetY: Double, rotation: Double) {
        val currentView = _ui.value.view
        val clip = currentView?.clip(clipId)
        val autoKey = clip != null && clip.duration > 0 && clip.keys.keys.any { it in TRANSFORM_KEYS }
        if (autoKey && clip != null) {
            val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
            val ease = clip.easeAt(at, 0.5 / ((currentView?.fps ?: 30.0) * clip.duration))
            val commands = listOf(
                Commands.setClipKey(clipId, "scale", at, scale, ease),
                Commands.setClipKey(clipId, "offsetX", at, offsetX, ease),
                Commands.setClipKey(clipId, "offsetY", at, offsetY, ease),
                Commands.setClipKey(clipId, "rotation", at, rotation, ease),
            )
            change(t(R.string.phoneEditor_keyframe)) { apply(Commands.batch(commands)) }
        } else {
            val lane = clip?.let { c -> currentView?.tracks?.firstOrNull { it.id == c.trackId } }
            val captions = lane?.captions
            if (currentView != null && clip != null && lane != null && captions != null) {
                // Moving/scaling/rotating one auto-caption automatically syncs layout across all linked captions on the same track.
                val linked = currentView.clips.filter { it.trackId == lane.id && it.kind == ClipKind.Text }
                val commands = mutableListOf<JSONObject>()
                for (sibling in linked) {
                    commands += Commands.setClipTransform(sibling.id, scale, offsetX, offsetY, rotation)
                }
                val updatedLook = JSONObject(captions.toString()).put("offsetY", offsetY)
                commands += Commands.setCaptionLook(lane.id, updatedLook)
                change(t(R.string.phoneEditor_move)) { apply(Commands.batch(commands)) }
            } else {
                change(t(R.string.phoneEditor_move)) { apply(Commands.setClipTransform(clipId, scale, offsetX, offsetY, rotation)) }
            }
        }
    }

    fun resetTransform() {
        val clip = selectedClip() ?: return
        setTransform(clip.id, 1.0, 0.0, 0.0, 0.0)
    }

    /**
     * CapCut-style keyframe diamond: keys placement + opacity (for visual clips),
     * opacity (for filter overlays), or volume (for audio clips) at the playhead
     * using live interpolated values — or removes all keys at the playhead if it
     * already sits on a keyframe.
     */
    fun toggleKeyframe(ease: List<Double> = EASE_LINEAR) {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0 || !clip.keyframeable) return
        val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        val tolerance = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        if (clip.keyedAt(at, tolerance)) {
            val commands = clip.keys.flatMap { (property, ats) ->
                ats.filter { kotlin.math.abs(it - at) <= tolerance }.map { Commands.clearClipKey(clip.id, property, it) }
            }
            if (commands.isNotEmpty()) {
                change(t(R.string.phoneEditor_keyframe)) { apply(Commands.batch(commands)) }
            }
        } else {
            val properties = keyframePropertiesFor(clip, at)
            if (properties.isNotEmpty()) {
                change(t(R.string.phoneEditor_keyframe)) {
                    apply(Commands.batch(properties.map { (name, value) -> Commands.setClipKey(clip.id, name, at, value, ease) }))
                }
            }
        }
    }

    /** Updates the easing curve of the keyframe at the playhead (or creates one with [ease] if none is there). */
    fun setKeyframeEase(ease: List<Double>) {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0 || !clip.keyframeable) return
        val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        val tolerance = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        val commands = if (clip.keyedAt(at, tolerance)) {
            clip.keyPoints.flatMap { (property, points) ->
                points.filter { kotlin.math.abs(it.at - at) <= tolerance }
                    .map { pt -> Commands.setClipKey(clip.id, property, pt.at, pt.value, ease) }
            }
        } else {
            keyframePropertiesFor(clip, at).map { (name, value) -> Commands.setClipKey(clip.id, name, at, value, ease) }
        }
        if (commands.isNotEmpty()) {
            change(t(R.string.phoneEditor_keyframe)) { apply(Commands.batch(commands)) }
        }
    }

    /** Jumps the playhead to the previous keyframe on the selected clip. */
    fun jumpToPrevKeyframe() {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0) return
        val tol = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        val cur = ((_ui.value.position - clip.start) / clip.duration)
        val prev = clip.allKeyTimes().lastOrNull { it < cur - tol } ?: return
        scrubTo(clip.start + prev * clip.duration)
    }

    /** Jumps the playhead to the next keyframe on the selected clip. */
    fun jumpToNextKeyframe() {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0) return
        val tol = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        val cur = ((_ui.value.position - clip.start) / clip.duration)
        val next = clip.allKeyTimes().firstOrNull { it > cur + tol } ?: return
        scrubTo(clip.start + next * clip.duration)
    }

    /** Removes every keyframe across all animated properties of the selected clip in one undo step. */
    fun clearAllKeyframes() {
        val clip = selectedClip() ?: return
        val props = clip.keys.filterValues { it.isNotEmpty() }.keys.toList()
        if (props.isEmpty()) return
        val commands = props.map { Commands.clearClipKeys(clip.id, it) }
        change(t(R.string.phoneKeyframe_clearAll)) {
            apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
        }
    }

    /** Toggles keyframes for a specific property channel (`all`, `position`, `scale`, `rotation`, `opacity`, `volume`) at the playhead. */
    fun toggleKeyframeChannel(channel: String, ease: List<Double> = EASE_LINEAR) {
        if (channel == "all") {
            toggleKeyframe(ease)
            return
        }
        val clip = selectedClip() ?: return
        if (clip.duration <= 0 || !clip.keyframeable) return
        val props = channelProperties(clip, channel)
        if (props.isEmpty()) return
        val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        val tol = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        val keyedInChannel = props.any { p -> clip.keys[p]?.any { kotlin.math.abs(it - at) <= tol } == true }
        val commands = if (keyedInChannel) {
            props.flatMap { p ->
                (clip.keys[p] ?: emptyList())
                    .filter { kotlin.math.abs(it - at) <= tol }
                    .map { Commands.clearClipKey(clip.id, p, it) }
            }
        } else {
            props.map { p -> Commands.setClipKey(clip.id, p, at, currentPropValue(clip, p, at), ease) }
        }
        if (commands.isNotEmpty()) {
            change(t(R.string.phoneEditor_keyframe)) {
                apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            }
        }
    }

    /** Writes or updates a single property keyframe directly at the current playhead. */
    fun setKeyframeValue(property: String, value: Double, ease: List<Double> = EASE_LINEAR) {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0 || !clip.keyframeable) return
        val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        change(t(R.string.phoneEditor_keyframe)) {
            apply(Commands.setClipKey(clip.id, property, at, value, ease))
        }
    }

    /** Updates easing for the chosen channel's keyframes at the playhead (creating a keyframe if absent). */
    fun setKeyframeEaseForChannel(channel: String, ease: List<Double>) {
        if (channel == "all") {
            setKeyframeEase(ease)
            return
        }
        val clip = selectedClip() ?: return
        if (clip.duration <= 0 || !clip.keyframeable) return
        val props = channelProperties(clip, channel)
        if (props.isEmpty()) return
        val at = ((_ui.value.position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
        val tol = 0.5 / ((_ui.value.view?.fps ?: 30.0) * clip.duration)
        val existing = props.flatMap { p ->
            (clip.keyPoints[p] ?: emptyList())
                .filter { kotlin.math.abs(it.at - at) <= tol }
                .map { pt -> Commands.setClipKey(clip.id, p, pt.at, pt.value, ease) }
        }
        val commands = existing.ifEmpty {
            props.map { p -> Commands.setClipKey(clip.id, p, at, currentPropValue(clip, p, at), ease) }
        }
        if (commands.isNotEmpty()) {
            change(t(R.string.phoneEditor_keyframe)) {
                apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            }
        }
    }

    /** Jumps the playhead directly to normalized keyframe instant [at] (`0..=1`) on the selected clip. */
    fun jumpToKeyframeTime(at: Double) {
        val clip = selectedClip() ?: return
        if (clip.duration <= 0) return
        scrubTo(clip.start + at.coerceIn(0.0, 1.0) * clip.duration)
    }

    /** Clears all keyframes on [channel] (or every channel when [channel] == `"all"`). */
    fun clearChannelKeyframes(channel: String) {
        if (channel == "all") {
            clearAllKeyframes()
            return
        }
        val clip = selectedClip() ?: return
        val props = channelProperties(clip, channel).filter { clip.keys[it]?.isNotEmpty() == true }
        if (props.isEmpty()) return
        val commands = props.map { Commands.clearClipKeys(clip.id, it) }
        change(t(R.string.phoneKeyframe_clearAll)) {
            apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
        }
    }

    private fun channelProperties(clip: app.concat.editor.api.Clip, channel: String): List<String> = when (channel) {
        "position" -> if (clip.placeable) listOf("offsetX", "offsetY") else emptyList()
        "scale" -> if (clip.placeable) listOf("scale") else emptyList()
        "rotation" -> if (clip.placeable) listOf("rotation") else emptyList()
        "opacity" -> if (clip.placeable || clip.kind == ClipKind.Layer) listOf("opacity") else emptyList()
        "volume" -> if (clip.kind.hasSound) listOf("volume") else emptyList()
        else -> keyframePropertiesFor(clip, 0.0).map { it.first }
    }

    private fun currentPropValue(clip: app.concat.editor.api.Clip, property: String, at: Double): Double = when (property) {
        "scale" -> clip.valueAt("scale", at, clip.scale)
        "offsetX" -> clip.valueAt("offsetX", at, clip.offsetX)
        "offsetY" -> clip.valueAt("offsetY", at, clip.offsetY)
        "rotation" -> clip.valueAt("rotation", at, clip.rotation)
        "opacity" -> clip.valueAt("opacity", at, clip.opacity)
        "volume" -> clip.valueAt("volume", at, clip.volume)
        else -> 0.0
    }

    private fun keyframePropertiesFor(clip: app.concat.editor.api.Clip, at: Double): List<Pair<String, Double>> = when {
        clip.placeable -> listOf(
            "scale" to clip.valueAt("scale", at, clip.scale),
            "offsetX" to clip.valueAt("offsetX", at, clip.offsetX),
            "offsetY" to clip.valueAt("offsetY", at, clip.offsetY),
            "rotation" to clip.valueAt("rotation", at, clip.rotation),
            "opacity" to clip.valueAt("opacity", at, clip.opacity),
        )
        clip.kind == ClipKind.Audio -> listOf("volume" to clip.valueAt("volume", at, clip.volume))
        clip.kind == ClipKind.Layer -> listOf("opacity" to clip.valueAt("opacity", at, clip.opacity))
        else -> emptyList()
    }

    /** The frame's shape: `project.setVideo`, the rate kept. */
    fun setAspect(width: Int, height: Int) {
        val view = _ui.value.view ?: return
        if (view.width == width && view.height == height) return
        change(t(R.string.phoneEditor_aspect)) { api.setVideo(path, width, height, view.rateNum, view.rateDen) }
    }

    fun setBackground(background: JSONObject) {
        val view = _ui.value.view ?: return
        change(t(R.string.clipInspector_background)) { apply(Commands.setTimelineBackground(view.timelineId, background)) }
    }

    /** Updates the project-wide global rounded rectangle frame mask applied at the end of compositing. */
    fun setProjectFrameMask(mask: ProjectFrameMask) {
        change(t(R.string.frameMask_title)) { api.projectSetFrameMask(path, mask) }
    }

    /** Copies the current per-clip mask settings to every video & image clip on the main track in one undo step. */
    fun applyMaskToAllClips(masks: org.json.JSONArray) {
        val view = _ui.value.view ?: return
        val mainId = view.tracks.getOrNull(mainTrackIndex(view))?.id
        val targets = view.clips.filter { clip ->
            (clip.kind == ClipKind.Video || clip.kind == ClipKind.Image) &&
                (mainId == null || clip.trackId == mainId)
        }
        if (targets.isEmpty()) return
        val commands = targets.map { clip ->
            val copied = org.json.JSONArray(masks.toString())
            Commands.updateClip(clip.id, JSONObject().put("masks", copied))
        }
        change(t(R.string.mask_applyAll)) {
            val updated = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            say(t(R.string.mask_appliedAll, targets.size))
            updated
        }
    }

    fun rename(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        change(t(R.string.phoneCommon_rename)) {
            api.rename(path, clean)
            api.get(path)
        }
    }

    /** The clip under the playhead on [trackId], selected: the Edit tool. */
    fun selectAtPlayhead(trackId: String?) {
        val view = _ui.value.view ?: return
        if (view.clips.isEmpty()) {
            say(t(R.string.phoneEditor_emptyTimeline))
            return
        }
        val at = _ui.value.position
        val clip = view.clips.firstOrNull { (trackId == null || it.trackId == trackId) && at >= it.start && at < it.end }
            ?: view.clips.filter { trackId == null || it.trackId == trackId }.minByOrNull { kotlin.math.abs(it.start - at) }
            ?: view.clips.minByOrNull { kotlin.math.abs(it.start - at) }
        select(clip?.id)
    }

    /**
     * Builds an atomic command batch updating [existing], the caption lane's shared look,
     * AND every sibling caption clip on [lane] so font/style changes propagate across all
     * linked auto-captions while preserving each caption's own words & timings.
     */
    private fun buildLinkedCaptionStyleBatch(
        view: ProjectView,
        existing: app.concat.editor.api.Clip,
        lane: app.concat.editor.api.Track,
        captions: JSONObject,
        style: JSONObject,
    ): List<JSONObject> {
        val commands = mutableListOf<JSONObject>()
        commands += Commands.updateClip(existing.id, JSONObject().put("text", JSONObject(style.toString())))
        val laneStyle = JSONObject(style.toString()).apply {
            put("content", "")
            remove("words")
            remove("runs")
        }
        val look = JSONObject(captions.toString()).put("style", laneStyle)
        commands += Commands.setCaptionLook(lane.id, look)
        for (sibling in view.clips) {
            if (sibling.id == existing.id || sibling.trackId != lane.id || sibling.kind != ClipKind.Text) continue
            val merged = JSONObject(sibling.text?.toString() ?: "{}")
            val keepContent = merged.optString("content").ifBlank { sibling.name }
            val keepWords = merged.optJSONArray("words")
            val keepRuns = merged.optJSONArray("runs")
            val styleKeys = style.keys()
            while (styleKeys.hasNext()) {
                val key = styleKeys.next()
                if (key == "content" || key == "words" || key == "runs") continue
                merged.put(key, style.get(key))
            }
            merged.put("content", keepContent)
            if (keepWords != null) merged.put("words", keepWords)
            if (keepRuns != null) merged.put("runs", keepRuns)
            commands += Commands.updateClip(sibling.id, JSONObject().put("text", merged))
        }
        return commands
    }

    /** A new title at the playhead, or the selected one restyled when [clipId] names it. */
    fun saveText(clipId: String?, content: String, fontSize: Double, color: String, fontWeight: Double? = null) {
        if (content.isBlank()) return
        val currentView = _ui.value.view
        val existing = currentView?.clip(clipId)
        val lane = existing?.let { clip -> currentView.tracks.firstOrNull { it.id == clip.trackId } }
        val captions = lane?.captions
        change(t(R.string.common_text)) {
            if (currentView != null && existing != null && lane != null && captions != null) {
                val styled = Commands.textStyle(content, fontSize, color, existing.text, fontWeight)
                apply(Commands.batch(buildLinkedCaptionStyleBatch(currentView, existing, lane, captions, styled)))
            } else if (existing != null) {
                apply(Commands.updateClip(existing.id, JSONObject().put("text", Commands.textStyle(content, fontSize, color, existing.text, fontWeight))))
            } else {
                val view = apply(Commands.addTextClip(_ui.value.position, Commands.textStyle(content, fontSize, color, fontWeight = fontWeight)))
                view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                view
            }
        }
    }

    /** Live instant text/font/style update without waiting for the confirm button. */
    fun liveUpdateText(clipId: String?, style: JSONObject) {
        if (style.optString("content").isBlank()) return
        liveText.trySend(clipId to JSONObject(style.toString()))
    }

    /** Full text style save (font, weight, italic, underline, strike, case, align, shadow, stroke, plate, opacity). */
    fun saveTextFull(clipId: String?, style: JSONObject) {
        if (style.optString("content").isBlank()) return
        val effectiveId = clipId ?: liveCreatedTextId
        liveCreatedTextId = null
        val currentView = _ui.value.view
        val existing = currentView?.clip(effectiveId)
        val lane = existing?.let { clip -> currentView.tracks.firstOrNull { it.id == clip.trackId } }
        val captions = lane?.captions
        change(t(R.string.common_text)) {
            if (currentView != null && existing != null && lane != null && captions != null) {
                apply(Commands.batch(buildLinkedCaptionStyleBatch(currentView, existing, lane, captions, style)))
            } else if (existing != null) {
                apply(Commands.updateClip(existing.id, JSONObject().put("text", style)))
            } else {
                val view = apply(Commands.addTextClip(_ui.value.position, style))
                view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
                view
            }
        }
    }

    /** Applies translated or bilingual text updates to one or many text/caption clips while keeping their exact template/style. */
    fun applyTranslatedTexts(updates: List<Pair<String, String>>) {
        val currentView = _ui.value.view ?: return
        val commands = updates.mapNotNull { (clipId, newContent) ->
            val clip = currentView.clip(clipId) ?: return@mapNotNull null
            if (clip.kind != ClipKind.Text || newContent.isBlank()) return@mapNotNull null
            val style = JSONObject(clip.text?.toString() ?: "{}")
            style.put("content", newContent)
            // Clear stale per-word timing runs so the full bilingual/translated lines paint cleanly in the same template.
            style.remove("words")
            style.remove("runs")
            Commands.updateClip(clip.id, JSONObject().put("text", style))
        }
        if (commands.isEmpty()) return
        change(t(R.string.translate_title)) {
            val updated = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            say(t(R.string.translate_applied, commands.size))
            updated
        }
    }

    /** Deletes all transcript/caption text clips across all caption/text tracks in ONE undoable step. */
    fun deleteAllCaptionTexts(onlyTrackId: String? = null) {
        val view = _ui.value.view ?: return
        val ids = if (onlyTrackId != null) {
            view.clips.filter { it.trackId == onlyTrackId && it.kind == ClipKind.Text }.map { it.id }
        } else {
            view.clips.filter { it.kind == ClipKind.Text }.map { it.id }
        }
        if (ids.isEmpty()) return
        if (_ui.value.selected in ids) _ui.update { it.copy(selected = null) }
        change(t(R.string.captions_deleteAll)) {
            val updated = apply(Commands.removeClips(ids, ripple = false))
            say(t(R.string.captions_deletedAll, ids.size))
            updated
        }
    }

    /** Deletes a single caption/text segment clip in one undoable step. */
    fun deleteCaptionSegment(clipId: String) {
        if (_ui.value.selected == clipId) _ui.update { it.copy(selected = null) }
        change(t(R.string.common_delete)) {
            apply(Commands.removeClips(listOf(clipId), ripple = false))
        }
    }

    /**
     * Imports a locally cached online asset (`<project>/media/online/...`) and places it
     * onto an audio track (SFX/Music) or overlay track (Green Screen/GIF) at the playhead.
     * When [applyGreenScreen] is true, automatically enables green Chroma Key in one step.
     */
    fun addOnlineAsset(file: File, kind: OnlineMediaKind, title: String, applyGreenScreen: Boolean = false) {
        change(title.ifBlank { t(R.string.online_title) }) {
            app.media.setPaused(true)
            try {
                val afterImport = api.import(path, file.absolutePath)
                val mediaId = afterImport.createdId
                    ?: afterImport.media.firstOrNull { it.path == file.absolutePath || File(it.path).name == file.name }?.id
                    ?: return@change afterImport
                val bottom = kind == OnlineMediaKind.Audio
                val lane = apply(Commands.addTrack(bottom = bottom))
                val trackId = lane.createdId ?: if (bottom) lane.tracks.first().id else lane.tracks.last().id
                var view = apply(Commands.addClip(mediaId, trackId, _ui.value.position, ripple = false))
                val clipId = view.createdId
                if (clipId != null) {
                    if (applyGreenScreen && kind != OnlineMediaKind.Audio) {
                        val chromaParams = JSONObject()
                            .put("color", 120.0)
                            .put("strength", 42.0)
                            .put("shadows", 20.0)
                            .put("feather", 18.0)
                            .put("spill", 55.0)
                        val chromaLink = JSONObject()
                            .put("id", "concat.chroma-key")
                            .put("enabled", true)
                            .put("params", chromaParams)
                        view = apply(Commands.setChain(clipId, "videoEffects", listOf(chromaLink)))
                    }
                    _ui.update { it.copy(selected = clipId) }
                }
                view
            } finally {
                app.media.setPaused(false)
            }
        }
    }

    /** Surfaces a short toast banner from child sheets (e.g. clipboard copy confirmation). */
    fun notify(message: String) = say(message)

    /** Records a caption track's role ("source" or "translation") & language code, persisted inside the project folder & `.cuncat`. */
    fun recordCaptionTrackMeta(trackId: String, role: String, language: String?) {
        val cleanLang = language?.trim()?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
        val next = _ui.value.captionTrackMeta + (trackId to CaptionTrackMeta(role, cleanLang))
        _ui.update { it.copy(captionTrackMeta = next) }
        app.scope.launch(Dispatchers.IO) {
            writeCaptionTrackMeta(File(path, CAPTION_TRACKS_FILE), next)
        }
    }

    /** Edits one caption segment's text directly from the Transcript Editor in one undoable step. */
    fun updateCaptionSegmentText(clipId: String, newText: String) {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return
        val clip = _ui.value.view?.clip(clipId) ?: return
        if (clip.kind != ClipKind.Text) return
        val currentText = clip.text?.optString("content").orEmpty().ifBlank { clip.name }
        if (currentText == trimmed) return
        val style = JSONObject(clip.text?.toString() ?: "{}")
        style.put("content", trimmed)
        // Drop stale word-level timings when edited manually so karaoke highlights never misalign.
        style.remove("words")
        style.remove("runs")
        change(t(R.string.captions_editSegment)) {
            apply(Commands.updateClip(clip.id, JSONObject().put("text", style)))
        }
    }

    /**
     * Applies an independent visual template (font, size, color, stroke, background, shadow,
     * and vertical position [offsetY]) to EVERY caption segment on [trackId] in one undo step,
     * leaving all other caption/language tracks completely untouched.
     */
    fun applyCaptionTrackTemplate(trackId: String, style: JSONObject, offsetY: Double) {
        val view = _ui.value.view ?: return
        if (view.tracks.none { it.id == trackId }) return
        val clampedY = offsetY.coerceIn(-0.48, 0.48)
        val laneStyle = JSONObject(style.toString()).apply {
            put("content", "")
            remove("words")
            remove("runs")
        }
        val look = JSONObject()
            .put("style", laneStyle)
            .put("offsetY", clampedY)
        val commands = mutableListOf<JSONObject>()
        commands += Commands.setCaptionLook(trackId, look)
        for (clip in view.clips) {
            if (clip.trackId != trackId || clip.kind != ClipKind.Text) continue
            if (kotlin.math.abs(clip.offsetY - clampedY) > 1e-4) {
                commands += Commands.setClipTransform(clip.id, clip.scale, clip.offsetX, clampedY, clip.rotation)
            }
        }
        change(t(R.string.captions_editTemplate)) {
            val updated = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            say(t(R.string.captions_templateApplied))
            updated
        }
    }

    /**
     * Translates every caption segment on [sourceTrackId] into a BRAND-NEW separate caption track
     * with identical `start` and `duration`, keeping [sourceTrackId] completely intact (never
     * overwriting or merging into the source boxes). Returns the newly created translation track ID.
     */
    suspend fun placeTranslatedCaptionTrack(
        sourceTrackId: String,
        sourceLang: String?,
        targetLang: String,
        heardClipId: String? = null,
        onProgress: (Float) -> Unit = {},
    ): String? {
        val currentView = _ui.value.view ?: return null
        val sourceTrack = currentView.tracks.firstOrNull { it.id == sourceTrackId } ?: return null
        val sourceClips = currentView.clips
            .filter { it.trackId == sourceTrackId && it.kind == ClipKind.Text }
            .sortedBy { it.start }
        if (sourceClips.isEmpty()) return null

        val sourceLines = sourceClips.map { it.text?.optString("content").orEmpty().ifBlank { it.name } }
        val apiSrc = toTranslateLangCode(sourceLang)
        val apiDst = toTranslateLangCode(targetLang)
        val translatedLines = TextTranslator.translateLines(sourceLines, apiSrc, apiDst, onProgress)

        val cues = sourceClips.mapIndexed { idx, clip ->
            val translated = translatedLines.getOrNull(idx)?.trim().orEmpty().ifBlank { sourceLines[idx] }
            Commands.captionCue(clip.start, clip.duration, translated, heardClipId)
        }

        val baseStyle = JSONObject(
            (sourceTrack.captions?.optJSONObject("style") ?: sourceClips.first().text ?: JSONObject()).toString(),
        ).apply {
            put("content", "")
            remove("words")
            remove("runs")
        }
        val baseSize = baseStyle.optDouble("fontSize", 0.05).coerceIn(0.025, 0.14)
        val currentY = sourceTrack.captions?.optDouble("offsetY", sourceClips.first().offsetY)
            ?: sourceClips.first().offsetY

        // Separate the two tracks cleanly vertically so source & translation never overlap.
        val shouldLiftSource = currentY >= 0.30
        val translationY = when {
            shouldLiftSource -> 0.38
            currentY <= -0.25 -> (currentY + 0.14).coerceIn(-0.45, 0.45)
            else -> (currentY + 0.14).coerceIn(-0.45, 0.45)
        }
        val translationStyle = JSONObject(baseStyle.toString()).apply {
            put("fontSize", baseSize.coerceIn(0.042, 0.11))
            remove("wordLooks")
        }
        val translationLook = JSONObject()
            .put("style", translationStyle)
            .put("offsetY", translationY)

        val beforeTrackIds = currentView.tracks.map { it.id }.toSet()
        val commands = mutableListOf<JSONObject>()
        if (shouldLiftSource) {
            val liftedSourceStyle = JSONObject(baseStyle.toString()).apply {
                put("fontSize", (baseSize * 0.84).coerceIn(0.032, 0.09))
            }
            val liftedSourceLook = JSONObject()
                .put("style", liftedSourceStyle)
                .put("offsetY", 0.24)
            commands += Commands.setCaptionLook(sourceTrackId, liftedSourceLook)
            for (clip in sourceClips) {
                commands += Commands.setClipTransform(clip.id, clip.scale, clip.offsetX, 0.24, clip.rotation)
            }
        }
        commands += Commands.placeCaptions(translationLook, cues)

        val afterView = editAwait(t(R.string.captions_translateTrack)) {
            apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
        } ?: return null

        val newTrackId = afterView.tracks.firstOrNull { it.id !in beforeTrackIds }?.id
            ?: afterView.createdId?.takeIf { id -> afterView.tracks.any { it.id == id } }
            ?: afterView.tracks.lastOrNull { it.captions != null && it.id != sourceTrackId }?.id

        if (sourceTrackId !in _ui.value.captionTrackMeta) {
            recordCaptionTrackMeta(sourceTrackId, "source", sourceLang)
        }
        if (newTrackId != null) {
            recordCaptionTrackMeta(newTrackId, "translation", targetLang)
        }
        return newTrackId
    }

    /** Updates position & direction of an active directional Light effect on a clip in one step. */
    fun setLightSource(
        clipId: String,
        effectIndex: Int,
        xKey: String,
        yKey: String,
        xVal: Double,
        yVal: Double,
        angleVal: Double?,
    ) {
        val clip = _ui.value.view?.clip(clipId) ?: return
        val links = clip.videoEffects.map { JSONObject(it.raw.toString()) }
        val target = links.getOrNull(effectIndex) ?: return
        val params = target.optJSONObject("params") ?: JSONObject().also { target.put("params", it) }
        params.put(xKey, xVal.coerceIn(0.0, 100.0))
        params.put(yKey, yVal.coerceIn(0.0, 100.0))
        if (angleVal != null) params.put("angle", ((angleVal % 360.0) + 360.0) % 360.0)
        viewModelScope.launch {
            edits.withLock {
                try {
                    val view = apply(Commands.setChain(clipId, "videoEffects", links))
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { ui ->
                        ui.copy(
                            view = view,
                            selected = ui.selected?.takeIf { view.clip(it) != null },
                            position = ui.position.coerceAtMost(view.duration),
                        )
                    }
                    saveSoon()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "setLightSource failed", error)
                }
            }
        }
    }

    /** Normalized `(x, y, w, h)` bounding box inside the full-frame texture for a clip (tight block for Text/Shape, full `[0,0,1,1]` for media). */
    private fun cornerPinBoxFor(
        clip: app.concat.editor.api.Clip,
        boundsMap: Map<String, app.concat.editor.api.ClipBounds> = _ui.value.bounds,
    ): DoubleArray {
        if (clip.kind != ClipKind.Text && clip.kind != ClipKind.Shape) {
            return doubleArrayOf(0.0, 0.0, 1.0, 1.0)
        }
        val b = boundsMap[clip.id]
        if (b != null && b.width > 0.02 && b.height > 0.02) {
            val bw = b.width.coerceIn(0.02, 1.5)
            val bh = b.height.coerceIn(0.02, 1.5)
            val bx = (0.5 + b.offsetX - bw * 0.5).coerceIn(-0.5, 1.0)
            val by = (0.5 + b.offsetY - bh * 0.5).coerceIn(-0.5, 1.0)
            return doubleArrayOf(bx, by, bw, bh)
        }
        val fontSize = (clip.text?.optDouble("fontSize", 0.09) ?: 0.09).coerceIn(0.03, 0.3)
        val lines = (clip.text?.optString("content") ?: clip.name).lines().ifEmpty { listOf("Text") }
        val bw = (lines.maxOf { it.length }.coerceAtLeast(1) * fontSize * 0.55 + 0.08).coerceIn(0.12, 0.96)
        val bh = (lines.size * fontSize * 1.25 + 0.06).coerceIn(0.08, 0.92)
        return doubleArrayOf(0.5 - bw * 0.5, 0.5 - bh * 0.5, bw, bh)
    }

    private fun buildCornerPinJson(
        clip: app.concat.editor.api.Clip,
        pin: CornerPinState,
        boundsMap: Map<String, app.concat.editor.api.ClipBounds> = _ui.value.bounds,
    ): JSONObject? {
        if (!pin.enabled || pin.isIdentity) return null
        val isMedia = clip.kind != ClipKind.Text && clip.kind != ClipKind.Shape
        val lo = if (isMedia) 0.0 else -1.0
        val hi = if (isMedia) 1.0 else 2.0
        val box = cornerPinBoxFor(clip, boundsMap)
        return JSONObject()
            .put("id", "concat.corner-pin")
            .put("enabled", true)
            .put(
                "params",
                JSONObject()
                    .put("tl_x", pin.tlX.toDouble().coerceIn(lo, hi))
                    .put("tl_y", pin.tlY.toDouble().coerceIn(lo, hi))
                    .put("tr_x", pin.trX.toDouble().coerceIn(lo, hi))
                    .put("tr_y", pin.trY.toDouble().coerceIn(lo, hi))
                    .put("br_x", pin.brX.toDouble().coerceIn(lo, hi))
                    .put("br_y", pin.brY.toDouble().coerceIn(lo, hi))
                    .put("bl_x", pin.blX.toDouble().coerceIn(lo, hi))
                    .put("bl_y", pin.blY.toDouble().coerceIn(lo, hi))
                    .put("box_x", box[0])
                    .put("box_y", box[1])
                    .put("box_w", box[2])
                    .put("box_h", box[3]),
            )
    }

    private fun buildPerspective3dJson(
        pitch: Double,
        yaw: Double,
        roll: Double,
        depth: Double,
        zoom: Double,
    ): JSONObject? {
        val identity = kotlin.math.abs(pitch) < 0.1 &&
            kotlin.math.abs(yaw) < 0.1 &&
            kotlin.math.abs(roll) < 0.1 &&
            kotlin.math.abs(zoom - 100.0) < 0.5
        if (identity) return null
        return JSONObject()
            .put("id", "concat.perspective-3d")
            .put("enabled", true)
            .put(
                "params",
                JSONObject()
                    .put("pitch", pitch.coerceIn(-65.0, 65.0))
                    .put("yaw", yaw.coerceIn(-65.0, 65.0))
                    .put("roll", roll.coerceIn(-45.0, 45.0))
                    .put("depth", depth.coerceIn(0.0, 100.0))
                    .put("zoom", zoom.coerceIn(50.0, 180.0)),
            )
    }

    private fun buildCornerPinChain(
        clip: app.concat.editor.api.Clip,
        pin: CornerPinState,
        boundsMap: Map<String, app.concat.editor.api.ClipBounds> = _ui.value.bounds,
    ): List<JSONObject> {
        val kept = clip.videoEffects.filterNot { it.id == "concat.corner-pin" }.map { it.raw }.toMutableList()
        buildCornerPinJson(clip, pin, boundsMap)?.let { kept += it }
        return kept
    }

    private fun buildFullPerspectiveChain(
        clip: app.concat.editor.api.Clip,
        pin: CornerPinState,
        pitch: Double,
        yaw: Double,
        roll: Double,
        depth: Double,
        zoom: Double,
        boundsMap: Map<String, app.concat.editor.api.ClipBounds>,
    ): List<JSONObject> {
        val kept = clip.videoEffects
            .filterNot { it.id == "concat.corner-pin" || it.id == "concat.perspective-3d" }
            .map { it.raw }
            .toMutableList()
        buildCornerPinJson(clip, pin, boundsMap)?.let { kept += it }
        buildPerspective3dJson(pitch, yaw, roll, depth, zoom)?.let { kept += it }
        return kept
    }

    /** Live-streams 4-point corner pin drags smoothly through the conflated effect channel. */
    fun liveUpdateCornerPin(pin: CornerPinState) {
        val clip = selectedClip() ?: return
        liveChains.trySend(Triple(clip.id, "videoEffects", buildCornerPinChain(clip, pin)))
    }

    /** Commits PixelLab 4-Point Corner Pin perspective (refreshes bounds and syncs sibling auto-captions on the same lane). */
    fun setClipCornerPin(pin: CornerPinState) {
        val view = _ui.value.view ?: return
        val clip = selectedClip() ?: return
        val lane = view.tracks.firstOrNull { it.id == clip.trackId }
        val targets = if (lane?.captions != null) {
            view.clips.filter { it.trackId == lane.id && it.kind == ClipKind.Text }
        } else {
            listOf(clip)
        }
        change(t(R.string.textPanel_perspective)) {
            val freshBounds = if (clip.kind == ClipKind.Text || clip.kind == ClipKind.Shape) {
                runCatching { api.bounds(path) }.getOrDefault(_ui.value.bounds).also { b ->
                    _ui.update { it.copy(bounds = b) }
                }
            } else {
                _ui.value.bounds
            }
            val commands = targets.map { target ->
                Commands.setChain(target.id, "videoEffects", buildCornerPinChain(target, pin, freshBounds))
            }
            apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
        }
    }

    /**
     * Applies BOTH 4-point corner pin AND 3D perspective (Pitch/Yaw/Roll/Depth/Zoom)
     * in exact synchronization to every clip of [kind] (`Text`, `Image`, `Video`, or `Shape`),
     * refreshing live title bounds first so every clip warps identically with zero drift or clipping.
     */
    fun applyPerspectiveToAll(
        kind: ClipKind,
        pin: CornerPinState,
        pitch: Double,
        yaw: Double,
        roll: Double,
        depth: Double,
        zoom: Double,
    ) {
        val view = _ui.value.view ?: return
        val targets = view.clips.filter { it.kind == kind }
        if (targets.isEmpty()) {
            say(
                when (kind) {
                    ClipKind.Text -> t(R.string.phoneText_noTextClips)
                    ClipKind.Image -> t(R.string.perspective_noImageClips)
                    else -> t(R.string.phoneText_noTextClips)
                },
            )
            return
        }
        val title = when (kind) {
            ClipKind.Text -> t(R.string.textPanel_perspectiveApplyAll)
            ClipKind.Image -> t(R.string.perspective_applyAllImages)
            else -> t(R.string.perspective_applyAllClips)
        }
        change(title) {
            val freshBounds = if (kind == ClipKind.Text || kind == ClipKind.Shape) {
                runCatching { api.bounds(path) }.getOrDefault(_ui.value.bounds).also { b ->
                    _ui.update { it.copy(bounds = b) }
                }
            } else {
                _ui.value.bounds
            }
            val commands = targets.map { target ->
                Commands.setChain(
                    target.id,
                    "videoEffects",
                    buildFullPerspectiveChain(target, pin, pitch, yaw, roll, depth, zoom, freshBounds),
                )
            }
            val updated = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            val msg = when (kind) {
                ClipKind.Text -> t(R.string.textPanel_perspectiveAppliedAll, targets.size)
                ClipKind.Image -> t(R.string.perspective_appliedAllImages, targets.size)
                else -> t(R.string.perspective_appliedAllClips, targets.size)
            }
            say(msg)
            updated
        }
    }

    /** Applies current 4-point corner pin & active 3D perspective to EVERY text clip on the timeline in sync. */
    fun applyCornerPinToAllText(
        pin: CornerPinState,
        pitch: Double? = null,
        yaw: Double? = null,
        roll: Double? = null,
        depth: Double? = null,
        zoom: Double? = null,
    ) {
        val pfx = selectedClip()?.videoEffects?.firstOrNull { it.id == "concat.perspective-3d" && it.enabled }
        applyPerspectiveToAll(
            kind = ClipKind.Text,
            pin = pin,
            pitch = pitch ?: pfx?.params?.get("pitch") ?: 0.0,
            yaw = yaw ?: pfx?.params?.get("yaw") ?: 0.0,
            roll = roll ?: pfx?.params?.get("roll") ?: 0.0,
            depth = depth ?: pfx?.params?.get("depth") ?: 55.0,
            zoom = zoom ?: pfx?.params?.get("zoom") ?: 100.0,
        )
    }

    /** Applies or removes the 3D projective perspective shader (`concat.perspective-3d`) on the selected clip (syncing sibling auto-captions on the same lane). */
    fun setClipPerspective(pitch: Double, yaw: Double, roll: Double, depth: Double, zoom: Double) {
        val curView = _ui.value.view ?: return
        val clip = selectedClip() ?: return
        val lane = curView.tracks.firstOrNull { it.id == clip.trackId }
        val targets = if (lane?.captions != null) {
            curView.clips.filter { it.trackId == lane.id && it.kind == ClipKind.Text }
        } else {
            listOf(clip)
        }
        val p3d = buildPerspective3dJson(pitch, yaw, roll, depth, zoom)
        val commands = targets.map { target ->
            val kept = target.videoEffects.filterNot { it.id == "concat.perspective-3d" }.map { it.raw }.toMutableList()
            if (p3d != null) kept += JSONObject(p3d.toString())
            Commands.setChain(target.id, "videoEffects", kept)
        }
        viewModelScope.launch {
            edits.withLock {
                try {
                    val view = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { ui ->
                        ui.copy(
                            view = view,
                            selected = ui.selected?.takeIf { view.clip(it) != null },
                            position = ui.position.coerceAtMost(view.duration),
                        )
                    }
                    saveSoon()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "setClipPerspective failed", error)
                }
            }
        }
    }

    /**
     * Applies the chosen text typography & style (font, weight, italic, underline,
     * strikethrough, case, alignment, size, color, opacity, shadow, stroke, plate)
     * to every text clip and caption lane on the timeline in one undo step,
     * preserving each text clip's own words.
     */
    fun applyStyleToAllText(style: JSONObject) {
        val view = _ui.value.view ?: return
        val textClips = view.clips.filter { it.kind == ClipKind.Text }
        if (textClips.isEmpty()) {
            if (style.optString("content").isNotBlank()) {
                saveTextFull(null, style)
            } else {
                say(t(R.string.phoneText_noTextClips))
            }
            return
        }
        val commands = mutableListOf<JSONObject>()
        for (clip in textClips) {
            val ownContent = clip.text?.optString("content").orEmpty().ifBlank { clip.name }
            val merged = JSONObject(clip.text?.toString() ?: "{}")
            val keys = style.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k != "content" && k != "runs") {
                    merged.put(k, style.get(k))
                }
            }
            merged.put("content", ownContent)
            commands += Commands.updateClip(clip.id, JSONObject().put("text", merged))
        }
        for (track in view.tracks) {
            val captions = track.captions ?: continue
            val laneStyle = JSONObject(style.toString()).put("content", "")
            val look = JSONObject(captions.toString()).put("style", laneStyle)
            commands += Commands.setCaptionLook(track.id, look)
        }
        change(t(R.string.textPanel_applyToAll)) {
            val updated = apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
            say(t(R.string.textPanel_appliedToAll, textClips.size))
            updated
        }
    }

    /** Saves the currently selected frame at guaranteed HD resolution (short side >= 1080p, or native 4K) to Pictures/Concat. */
    fun saveHdFrame() {
        val view = _ui.value.view ?: return
        if (view.clips.isEmpty()) {
            say(t(R.string.phoneEditor_emptyTimeline))
            return
        }
        pause()
        val at = _ui.value.position
        val (hdW, hdH) = hdFrameSize(view.width, view.height)
        say(t(R.string.phoneEditor_savingFrame))
        viewModelScope.launch {
            val safeName = view.name.replace(Regex("[^A-Za-z0-9 _-]"), "_").ifBlank { "Concat" }
            val fileName = "$safeName-frame-${System.currentTimeMillis()}.png"
            val tmpFile = File(getApplication<Application>().cacheDir, "frames/$fileName").apply { parentFile?.mkdirs() }
            try {
                api.previewFrameTo(path, at, tmpFile.absolutePath, hdW, hdH)
                withContext(Dispatchers.IO) {
                    publishImageToGallery(tmpFile, fileName, view.name.ifBlank { "Concat" })
                    tmpFile.delete()
                }
                say(t(R.string.phoneEditor_savedHdFrame, hdW, hdH))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                tmpFile.delete()
                Log.w(TAG, "saveHdFrame failed", error)
                say(error.message ?: t(R.string.phoneEditor_didNotWork, t(R.string.previewPane_saveHdFrame)))
            }
        }
    }

    private fun publishImageToGallery(file: File, displayName: String, title: String): Uri {
        val resolver = getApplication<Application>().contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.TITLE, title)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Concat")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val pictures = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Concat").apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, File(pictures, displayName).absolutePath)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val uri = resolver.insert(collection, values) ?: error("the media store made no entry")
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
                ?: error("the media store would not open the entry")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        return uri
    }

    // -- cover --

    /** The frame under the playhead as the cover. */
    fun setCoverFrame() {
        val at = _ui.value.position
        change(t(R.string.phoneCover_title)) { apply(Commands.setCover(time = at)) }
    }

    /** A picture from the phone as the cover, copied in so the project keeps it. */
    fun setCoverPicture(uri: Uri?) {
        if (uri == null) return
        change(t(R.string.phoneCover_title)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            apply(Commands.setCover(picture = file.absolutePath))
        }
    }

    /** Back to a frame early in the edit. */
    fun resetCover() {
        if (_ui.value.view?.cover == null) return
        change(t(R.string.phoneCover_title)) { apply(Commands.setCover()) }
    }

    /** A sticker from the Stickers page at the playhead, over the picture, and selected. */
    fun addSticker(card: ShapeCard, name: String) {
        change(t(R.string.phoneEditor_sticker)) {
            val view = apply(Commands.addShapeClip(_ui.value.position, card.style, name))
            view.createdId?.let { id -> _ui.update { it.copy(selected = id) } }
            view
        }
    }

    /**
     * Picked files copied into the app's storage (the engine reads paths),
     * imported one by one in the order picked, then laid down as one run:
     * pictures after the last picture, sound at the playhead.
     */
    fun import(uris: List<Uri>, audio: Boolean) {
        if (uris.isEmpty()) return
        change(t(R.string.mediaPane_import)) {
            app.media.setPaused(true)
            try {
                var view: ProjectView? = null
                val ids = mutableListOf<String>()
                for (uri in uris) {
                    val file = withContext(Dispatchers.IO) { copyIn(uri) }
                    val after = api.import(path, file.absolutePath)
                    view = after
                    val id = after.createdId ?: after.media.firstOrNull { it.path == file.absolutePath || File(it.path).name == file.name }?.id
                    if (id != null) ids += id
                }
                if (ids.isEmpty()) return@change view
                val start = if (audio) _ui.value.position else view?.pictureEnd ?: 0.0
                apply(Commands.addClipsInSequence(ids, start))
            } finally {
                app.media.setPaused(false)
            }
        }
    }

    /**
     * Picked pictures over the main track: each onto a new lane on top, at
     * the playhead.
     */
    /** Generates and places one built-in HD stock overlay onto a new overlay track, immediately selected for rotate/resize. */
    fun addStockOverlay(item: StockOverlayItem) {
        change(item.name) {
            app.media.setPaused(true)
            try {
                val stockDir = File(File(path, "media"), "stock")
                val file = withContext(Dispatchers.IO) { renderStockOverlayPng(stockDir, item) }
                val after = api.import(path, file.absolutePath)
                val id = after.createdId ?: after.media.firstOrNull { it.path == file.absolutePath || File(it.path).name == file.name }?.id
                    ?: return@change after
                val lane = apply(Commands.addTrack(bottom = false))
                val trackId = lane.createdId ?: lane.tracks.last().id
                var view = apply(Commands.addClip(id, trackId, _ui.value.position, ripple = false))
                val clipId = view.createdId
                if (clipId != null) {
                    if (kotlin.math.abs(item.initialScale - 1.0) > 1e-3) {
                        view = apply(Commands.setClipTransform(clipId, scale = item.initialScale, offsetX = 0.0, offsetY = 0.0, rotation = 0.0))
                    }
                    _ui.update { it.copy(selected = clipId) }
                }
                view
            } finally {
                app.media.setPaused(false)
            }
        }
    }

    fun importOverlay(uris: List<Uri>) {
        if (uris.isEmpty()) return
        change(t(R.string.phoneEditor_overlay)) {
            app.media.setPaused(true)
            try {
                var view: ProjectView? = null
                for (uri in uris) {
                    val file = withContext(Dispatchers.IO) { copyIn(uri) }
                    val after = api.import(path, file.absolutePath)
                    val id = after.createdId ?: after.media.firstOrNull { it.path == file.absolutePath || File(it.path).name == file.name }?.id
                        ?: continue
                    val lane = apply(Commands.addTrack(bottom = false))
                    val trackId = lane.createdId ?: lane.tracks.last().id
                    view = apply(Commands.addClip(id, trackId, _ui.value.position, ripple = false))
                    view.createdId?.let { created -> _ui.update { it.copy(selected = created) } }
                }
                view
            } finally {
                app.media.setPaused(false)
            }
        }
    }

    /** A picked SubRip file's subtitles as captions where it times them, one undo step (#918). */
    /** A SubRip file as captions, low on the frame at the middle size. */
    fun importSubtitles(uri: Uri) {
        change(t(R.string.captions_captions)) {
            val file = withContext(Dispatchers.IO) { copyIn(uri) }
            try {
                api.captionsImport(path, file.absolutePath, "bottom", "medium")
            } finally {
                file.delete()
            }
        }
    }

    private fun copyIn(uri: Uri): File {
        val resolver = getApplication<Application>().contentResolver
        var name = "picked-${System.currentTimeMillis()}"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        // Each pick its own file: two picks of one name are two files.
        val target = File(app.mediaDir, "${System.currentTimeMillis()}-${name.replace('/', '_')}")
        val input = resolver.openInputStream(uri) ?: throw IOException("The provider would not open $uri")
        input.use { stream -> target.outputStream().use { stream.copyTo(it, 1 shl 21) } }
        return target
    }

    // -- export --

    fun export(choice: ExportChoice) {
        val view = _ui.value.view ?: return
        viewModelScope.launch {
            // Stop preview playback and wait for its GPU pool to shrink before
            // the export opens its own compositor + MediaCodec encoder.
            withContext(Dispatchers.IO) {
                runCatching { preview?.pause() }
            }
            _ui.update { it.copy(playing = false) }
            // The document on disk first: what renders is what was saved.
            try {
                api.save(path)
            } catch (error: Exception) {
                Log.w(TAG, "save before export failed", error)
            }
            exports.start(path, view.name.ifBlank { "Concat" }, view.width, view.height, choice)
                .onFailure { say(it.message ?: t(R.string.phoneEditor_exportNotStarted)) }
        }
    }

    // -- lifecycle --

    /**
     * The app gone out of sight (ON_STOP): the project written now, not
     * after the edits' pause. Once out of sight the process may be frozen
     * or killed at any moment - swiped away in the recent apps, or for
     * memory - so this may be the last write there is. It does not wait
     * for an edit still on its way (a file being copied in can take
     * seconds): that edit writes itself when it lands.
     */
    fun stopped() {
        hidden = true
        saving?.cancel()
        if (_ui.value.autoSaveEnabled && _ui.value.saveState != SaveState.Saved) {
            save(announce = false, withThumbnail = false)
        }
    }

    /** The app back in sight (ON_START): edits are written at the next stop again. */
    fun started() {
        hidden = false
    }

    /** Updates Auto-Save enabled state & interval (in seconds) persistently across sessions. */
    fun setAutoSave(enabled: Boolean, intervalSec: Int) {
        AutoSavePrefs.update(getApplication(), enabled, intervalSec)
        if (enabled && _ui.value.saveState == SaveState.Unsaved) {
            saveSoon()
        }
    }

    /** Explicit Save Progress button: writes project + card/thumbnail immediately and confirms in UI. */
    fun saveProgress() {
        if (closed) return
        saving?.cancel()
        save(announce = true, withThumbnail = true)
    }

    /**
     * An edit landed: marks progress unsaved, and when Auto-Save is enabled writes
     * once edits settle (or immediately if the app is backgrounded).
     */
    private fun saveSoon() {
        saving?.cancel()
        _ui.update { it.copy(saveState = SaveState.Unsaved) }
        val state = _ui.value
        if (!state.autoSaveEnabled) return
        if (hidden) {
            save(announce = false, withThumbnail = false)
            return
        }
        val waitMs = if (state.autoSaveIntervalSec <= 2) SAVE_PAUSE_MS else state.autoSaveIntervalSec * 1000L
        saving = viewModelScope.launch {
            delay(waitMs)
            save(announce = false, withThumbnail = false)
        }
    }

    /**
     * Writes the project as the engine holds it on an IO thread under [app.scope]
     * so leaving the screen cannot cancel a write in flight. Updates the live
     * [SaveState], [lastSavedAt] timestamp, and the project card metadata.
     */
    private fun save(announce: Boolean = false, withThumbnail: Boolean = false) {
        if (closed) return
        app.scope.launch(Dispatchers.IO) {
            saveMutex.withLock {
                if (closed) return@withLock
                _ui.update { it.copy(saveState = SaveState.Saving) }
                try {
                    api.save(path)
                    writeCard(withThumbnail = withThumbnail)
                    val now = System.currentTimeMillis()
                    _ui.update { it.copy(saveState = SaveState.Saved, lastSavedAt = now) }
                    if (announce) say(t(R.string.studio_projectSaved))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "save failed", error)
                    _ui.update { it.copy(saveState = SaveState.Error) }
                    say(t(R.string.studio_couldNotSave, error.message ?: "I/O error"))
                }
            }
        }
    }

    /** Back: save, close the project, let the preview go, then [done]. */
    fun close(done: () -> Unit) {
        if (closed) return done()
        closed = true
        preloadJob?.cancel()
        saving?.cancel()
        val shown = preview
        preview = null
        viewModelScope.launch {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    shown?.pause()
                    shown?.release()
                    writeCard(withThumbnail = true)
                    api.close(path, save = true)
                } catch (error: Exception) {
                    Log.w(TAG, "close failed", error)
                }
            }
            done()
        }
    }

    /**
     * The projects screen's card for this project: clip count, length and timestamp
     * (fast JSON write on every auto-save), plus cover PNG thumbnail on manual Save / Close.
     */
    private suspend fun writeCard(withThumbnail: Boolean = true) {
        val view = _ui.value.view ?: return
        val folder = File(path)
        try {
            File(folder, CARD).writeText(
                JSONObject().put("duration", view.duration).put("clips", view.clips.size)
                    .put("savedAt", System.currentTimeMillis()).toString(),
            )
        } catch (error: Exception) {
            Log.w(TAG, "no card for $path", error)
        }
        if (!withThumbnail) return
        if (view.clips.isEmpty()) {
            File(folder, THUMBNAIL).delete()
            return
        }
        val tall = view.height >= view.width
        val width = if (tall) 270 else 480
        val height = (width * view.height.toDouble() / view.width.coerceAtLeast(1)).toInt()
        try {
            api.projectCover(path, File(folder, THUMBNAIL).absolutePath, width, height)
        } catch (error: Exception) {
            Log.w(TAG, "no thumbnail for $path: ${error.message}")
        }
    }

    override fun onCleared() {
        val shown = preview
        preview = null
        if (shown != null) app.scope.launch(Dispatchers.IO) { shown.release() }
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }
    fun dismissExportedBundle() = _ui.update { it.copy(exportedBundle = null) }

    // ── Color Studio (Lumetri + DaVinci single-pass WGSL) ──

    /** Loads the selected clip's Color Studio parameters and saved preset library. */
    fun loadColorStudio() {
        val clip = selectedClip() ?: return
        viewModelScope.launch {
            try {
                val grade = api.colorGetGrade(path, clip.id)
                val presets = api.colorPresetList()
                _ui.update { it.copy(colorGrade = grade, colorPresets = presets, colorScopes = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "loadColorStudio failed", error)
            }
        }
    }

    /** Applies [params] onto the selected clip's single-pass `concat.color-studio` shader. */
    fun updateColorGrade(params: ColorGradeParams) {
        val clip = selectedClip() ?: return
        _ui.update { it.copy(colorGrade = params) }
        viewModelScope.launch {
            edits.withLock {
                try {
                    val view = api.colorSetGrade(path, clip.id, params)
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { it.copy(view = view, saveState = SaveState.Unsaved) }
                    saveSoon()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "colorSetGrade failed", error)
                    say(error.message ?: t(R.string.colorStudio_failed))
                }
            }
        }
    }

    /** Copies a picked reference photo into `<project>/media/color/` and runs Color Match on CPU. */
    fun importColorReference(uri: Uri?) {
        if (uri == null) return
        val clip = selectedClip() ?: return
        viewModelScope.launch {
            _ui.update { it.copy(colorBusy = true) }
            try {
                val dest = withContext(Dispatchers.IO) {
                    copyUriToColorDir(uri, prefix = "ref", fallbackExt = "jpg")
                }
                val current = _ui.value.colorGrade
                val matched = api.colorMatch(
                    path = path,
                    clipId = clip.id,
                    refImagePath = dest.absolutePath,
                    timestamp = _ui.value.position,
                    matchStrength = current.matchStrength,
                    skinProtect = current.skinProtect,
                ).copy(splitCompare = current.splitCompare, lutPath = current.lutPath, lutStrength = current.lutStrength)
                _ui.update { it.copy(colorGrade = matched, colorBusy = false) }
                updateColorGrade(matched)
                say(t(R.string.colorStudio_matched))
            } catch (error: CancellationException) {
                _ui.update { it.copy(colorBusy = false) }
                throw error
            } catch (error: Exception) {
                _ui.update { it.copy(colorBusy = false) }
                say(error.message ?: t(R.string.colorStudio_failed))
            }
        }
    }

    /** Re-runs CPU Color Match against the current reference image with [strength] and [skinProtect]. */
    fun applyColorMatch(strength: Double, skinProtect: Boolean) {
        val clip = selectedClip() ?: return
        val refPath = _ui.value.colorGrade.refImagePath ?: return
        viewModelScope.launch {
            _ui.update { it.copy(colorBusy = true) }
            try {
                val current = _ui.value.colorGrade
                val matched = api.colorMatch(
                    path = path,
                    clipId = clip.id,
                    refImagePath = refPath,
                    timestamp = _ui.value.position,
                    matchStrength = strength,
                    skinProtect = skinProtect,
                ).copy(splitCompare = current.splitCompare, lutPath = current.lutPath, lutStrength = current.lutStrength)
                _ui.update { it.copy(colorGrade = matched, colorBusy = false) }
                updateColorGrade(matched)
            } catch (error: CancellationException) {
                _ui.update { it.copy(colorBusy = false) }
                throw error
            } catch (error: Exception) {
                _ui.update { it.copy(colorBusy = false) }
                say(error.message ?: t(R.string.colorStudio_failed))
            }
        }
    }

    /** Copies a picked `.cube` 3D LUT file into `<project>/media/color/` and activates it in the shader. */
    fun importCubeLut(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            try {
                val dest = withContext(Dispatchers.IO) {
                    copyUriToColorDir(uri, prefix = "lut", fallbackExt = "cube")
                }
                val next = _ui.value.colorGrade.copy(lutPath = dest.absolutePath, lutStrength = 100.0)
                updateColorGrade(next)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                say(error.message ?: t(R.string.colorStudio_failed))
            }
        }
    }

    /** Computes lightweight CPU RGB Histogram & Luma Waveform scopes for the active clip. */
    fun refreshColorScopes() {
        val clip = selectedClip() ?: return
        viewModelScope.launch {
            try {
                val scopes = api.colorScopes(path, clip.id, _ui.value.position)
                _ui.update { it.copy(colorScopes = scopes) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "colorScopes failed", error)
            }
        }
    }

    fun saveColorPreset(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            try {
                api.colorPresetSave(clean, _ui.value.colorGrade)
                val presets = api.colorPresetList()
                _ui.update { it.copy(colorPresets = presets) }
                say(t(R.string.colorStudio_presetSaved, clean))
            } catch (error: Exception) {
                say(error.message ?: t(R.string.colorStudio_failed))
            }
        }
    }

    fun applyColorPreset(preset: ColorPreset) {
        updateColorGrade(preset.params)
    }

    fun deleteColorPreset(name: String) {
        viewModelScope.launch {
            try {
                api.colorPresetDelete(name)
                val presets = api.colorPresetList()
                _ui.update { it.copy(colorPresets = presets) }
            } catch (error: Exception) {
                say(error.message ?: t(R.string.colorStudio_failed))
            }
        }
    }

    fun resetColorGrade() {
        updateColorGrade(ColorGradeParams())
    }

    /**
     * Applies ALL 18 Color Studio adjustment parameters (including 8-band HSL, Curves,
     * 3-Way Color Wheels, LUT, and basic/finishing knobs) to every video/image clip on
     * the main track in one undoable batch.
     */
    fun applyColorGradeToAllClips(params: ColorGradeParams) {
        val selected = selectedClip() ?: return
        _ui.update { it.copy(colorGrade = params) }
        viewModelScope.launch {
            edits.withLock {
                _ui.update { it.copy(busy = true) }
                try {
                    // Persist full grade onto selected clip first so we get the canonical shader JSON link.
                    val fresh = api.colorSetGrade(path, selected.id, params)
                    val colorLink = fresh.clip(selected.id)?.videoEffects
                        ?.firstOrNull { it.id == "concat.color-studio" }
                        ?.raw
                    val mainTrackId = fresh.tracks.getOrNull(mainTrackIndex(fresh))?.id
                    val targets = fresh.clips.filter { clip ->
                        (clip.kind == ClipKind.Video || clip.kind == ClipKind.Image) &&
                            (mainTrackId == null || clip.trackId == mainTrackId) &&
                            clip.id != selected.id
                    }
                    val finalView = if (colorLink != null && targets.isNotEmpty()) {
                        val commands = targets.map { clip ->
                            val kept = clip.videoEffects
                                .filterNot { it.id == "concat.color-studio" }
                                .map { JSONObject(it.raw.toString()) }
                            Commands.setChain(clip.id, "videoEffects", listOf(JSONObject(colorLink.toString())) + kept)
                        }
                        apply(if (commands.size == 1) commands[0] else Commands.batch(commands))
                    } else {
                        fresh
                    }
                    withContext(Dispatchers.IO) { preview?.refresh() }
                    _ui.update { it.copy(view = finalView, saveState = SaveState.Unsaved) }
                    saveSoon()
                    say(t(R.string.colorStudio_appliedToAll, targets.size + 1))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "applyColorGradeToAllClips failed", error)
                    say(error.message ?: t(R.string.colorStudio_failed))
                } finally {
                    _ui.update { it.copy(busy = false) }
                }
            }
        }
    }

    private fun copyUriToColorDir(uri: Uri, prefix: String, fallbackExt: String): File {
        val resolver = getApplication<Application>().contentResolver
        var displayName = ""
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) displayName = c.getString(0) ?: ""
        }
        val ext = displayName.substringAfterLast('.', "").lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,6}")) } ?: fallbackExt
        val dir = File(File(path, "media"), "color").apply { mkdirs() }
        val dest = File(dir, "${prefix}_${System.currentTimeMillis()}.$ext")
        val input = resolver.openInputStream(uri) ?: throw IOException("Could not read selected file")
        input.use { stream ->
            dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                }
                out.flush()
            }
        }
        return dest
    }

    // ── Portable .cuncat Project Bundle Export from inside the Editor ──

    /** Saves current edits first, then packages the project + all media into a portable `.cuncat` bundle. */
    fun exportProjectBundle() {
        viewModelScope.launch {
            _ui.update { it.copy(colorBusy = true) }
            val context = getApplication<Application>()
            var stagedCache: File? = null
            try {
                withContext(Dispatchers.IO) {
                    saveMutex.withLock {
                        api.save(path)
                        writeCard(withThumbnail = true)
                    }
                    stagedCache = stageContentUrisForBundle(context, File(path))
                }
                val projectName = _ui.value.view?.name?.trim()?.ifEmpty { "project" } ?: "project"
                val safeName = projectName.replace(Regex("[^A-Za-z0-9 _.-]"), "_")
                val dir = File(context.cacheDir, "bundles").apply { mkdirs() }
                val outFile = File(dir, "$safeName.cuncat")
                val report = api.exportProjectBundle(path, outFile.absolutePath)
                _ui.update {
                    it.copy(
                        colorBusy = false,
                        saveState = SaveState.Saved,
                        lastSavedAt = System.currentTimeMillis(),
                        exportedBundle = ExportedBundleState(
                            file = outFile,
                            fileName = "$safeName.cuncat",
                            filesCount = report.files,
                            bytes = report.bytes,
                            missing = report.missing,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                _ui.update { it.copy(colorBusy = false) }
                throw error
            } catch (error: Exception) {
                _ui.update { it.copy(colorBusy = false) }
                say(error.message ?: t(R.string.bundle_exportFailed))
            } finally {
                stagedCache?.let { cache ->
                    withContext(NonCancellable + Dispatchers.IO) { cache.deleteRecursively() }
                }
            }
        }
    }

    /** Streams the staged `.cuncat` file into a SAF destination URI chosen by the user. */
    fun saveExportedBundleToUri(source: File, destUri: Uri) {
        viewModelScope.launch {
            try {
                val resolver = getApplication<Application>().contentResolver
                withContext(Dispatchers.IO) {
                    val out = resolver.openOutputStream(destUri) ?: throw IOException("Could not open destination")
                    out.use { output ->
                        source.inputStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                            }
                            output.flush()
                        }
                    }
                }
                _ui.update { it.copy(exportedBundle = null) }
                say(t(R.string.bundle_saved))
            } catch (error: Exception) {
                say(error.message ?: t(R.string.bundle_exportFailed))
            }
        }
    }
    private fun t(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)
    private fun say(message: String) = _ui.update { it.copy(message = message) }
    private fun selectedClip() = _ui.value.view?.clip(_ui.value.selected)

    companion object {
        private const val TAG = "concat-editor"
        /** Vulkan, falling back to OpenGL ES inside the engine. */
        private const val MODE = "vulkan"
        /** The projects screen's card for a project: its frame and its facts, in its folder. */
        const val THUMBNAIL = ".concat-thumb.png"
        const val CARD = ".concat-card.json"
        const val CAPTION_TRACKS_FILE = "caption_tracks.json"

        /** Maps Whisper / UI language codes to Google Translate / MyMemory codes cleanly. */
        fun toTranslateLangCode(code: String?): String = when (code?.trim()?.lowercase()) {
            null, "", "auto" -> "auto"
            "zh", "zh-cn" -> "zh-CN"
            else -> code.trim()
        }

        private fun readCaptionTrackMeta(file: File): Map<String, CaptionTrackMeta> {
            if (!file.isFile) return emptyMap()
            return try {
                val root = JSONObject(file.readText())
                val out = LinkedHashMap<String, CaptionTrackMeta>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val trackId = keys.next()
                    val obj = root.optJSONObject(trackId) ?: continue
                    val role = obj.optString("role", "source").ifBlank { "source" }
                    val lang = obj.optString("language").ifBlank { null }
                    out[trackId] = CaptionTrackMeta(role, lang)
                }
                out
            } catch (_: Exception) {
                emptyMap()
            }
        }

        private fun writeCaptionTrackMeta(file: File, meta: Map<String, CaptionTrackMeta>) {
            try {
                file.parentFile?.mkdirs()
                val root = JSONObject()
                for ((trackId, info) in meta) {
                    val obj = JSONObject().put("role", info.role)
                    if (!info.language.isNullOrBlank()) obj.put("language", info.language)
                    root.put(trackId, obj)
                }
                file.writeText(root.toString())
            } catch (error: Exception) {
                Log.w(TAG, "could not write caption_tracks.json", error)
            }
        }
        /** The timeline's cover square, painted at this many pixels a side. */
        private const val COVER_SIDE = 160
        /** How long the edits pause before they are written, as on the desktop. */
        private const val SAVE_PAUSE_MS = 1500L
        const val FAST_VOCAL_KEEP_ID = "concat.vocal-isolate-fast"
        const val FAST_VOCAL_REMOVE_ID = "concat.vocal-remove-fast"
        private val TRANSFORM_KEYS = setOf("scale", "offsetX", "offsetY", "rotation")
        val EASE_LINEAR = listOf(0.0, 0.0, 1.0, 1.0)
        val EASE_IN = listOf(0.42, 0.0, 1.0, 1.0)
        val EASE_OUT = listOf(0.0, 0.0, 0.58, 1.0)
        val EASE_SMOOTH = listOf(0.42, 0.0, 0.58, 1.0)
        val EASE_FAST_SNAP = listOf(0.16, 1.0, 0.30, 1.0)
        val EASE_SHARP_IN = listOf(0.70, 0.0, 0.84, 0.0)
        val EASE_BOUNCE = listOf(0.34, 1.56, 0.64, 1.0)
        val EASE_ELASTIC = listOf(0.68, -0.55, 0.27, 1.55)

        /** Guarantees HD output (>= 1080p on short side, keeping native if already >= HD, capped at 4096, even dims). */
        internal fun hdFrameSize(width: Int, height: Int): Pair<Int, Int> {
            val w = max(2, width).toDouble()
            val h = max(2, height).toDouble()
            val shortSide = min(w, h)
            val up = if (shortSide < 1080.0) 1080.0 / shortSide else 1.0
            val down = min(1.0, 4096.0 / max(w * up, h * up))
            val scale = up * down
            fun even(v: Double) = ((v / 2.0).roundToInt() * 2).coerceIn(2, 4096)
            return even(w * scale) to even(h * scale)
        }
    }
}
