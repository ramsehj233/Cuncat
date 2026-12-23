// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.api

import android.util.Log
import app.concat.editor.engine.EngineBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A file's sound outline: `media.peaks`. */
class Peaks(val min: FloatArray, val max: FloatArray, val perSecond: Float)

/** A refusal from the API: its `code` ("refused", "notOpen", ...) and the sentence to show. */
class ApiException(val code: String, override val message: String) : Exception(message)

/**
 * The API's requests as Kotlin calls, each one JSON object through
 * [EngineBridge.call] on the IO dispatcher. The request shapes are
 * concat-api's `Request` (tagged by `method`, camelCase fields), and an
 * edit is concat-api's wire `Command` (tagged by `op`, times in seconds),
 * as [Commands] builds them.
 */
class ConcatApi(val engine: EngineBridge) {
    val events: Flow<ApiEvent> = engine.events.mapNotNull { ApiEvent.parse(it) }

    /** Every event as its JSON object: captions, models and speech read these. */
    val rawEvents: Flow<JSONObject> = engine.events.mapNotNull {
        try {
            JSONObject(it)
        } catch (_: Exception) {
            null
        }
    }

    /** Sends one request; its `result`, or the error thrown. */
    suspend fun request(request: JSONObject): Any = withContext(Dispatchers.IO) {
        val text = request.toString()
        val reply = JSONObject(engine.call(text))
        reply.optJSONObject("error")?.let { error ->
            Log.w(TAG, "${request.optString("method")} refused: $error")
            throw ApiException(error.optString("code", "failed"), error.optString("message", "the editor said no"))
        }
        reply.opt("result") ?: JSONObject()
    }

    private suspend fun view(request: JSONObject) = ProjectView.from(request(request) as JSONObject)

    suspend fun listProjects(): List<ProjectInfo> =
        (request(method("project.list")) as? JSONArray)?.objects()?.map(ProjectInfo::from) ?: emptyList()

    /** Makes a project folder named after [name] under [location], opens it and says where it is. */
    suspend fun createProject(location: String, name: String, width: Int, height: Int, fps: Int): String {
        request(
            method("project.create")
                .put("location", location)
                .put("name", name)
                .put("video", JSONObject().put("width", width).put("height", height).put("rateNum", fps).put("rateDen", 1)),
        )
        // The reply is the editor view, which names no folder; recents put
        // the new project first.
        return listProjects().firstOrNull()?.path ?: throw ApiException("failed", "the new project is not in recents")
    }

    suspend fun open(path: String) = view(method("project.open").put("path", path))

    // -- templates --

    /** `template.list`: the template library, the same one the window's Templates tab shows. */
    suspend fun templates(): List<TemplateCard> =
        (request(method("template.list")) as? JSONArray)?.objects()?.map(TemplateCard::from) ?: emptyList()

    /** A new project under [location] from [template], each slot filled by its file ([fills]: slot media id to path); where it is. */
    suspend fun useTemplate(template: String, location: String, name: String, fills: List<Pair<String, String>>): String {
        request(
            method("template.instantiate").put("template", template).put("location", location).put("name", name)
                .put("fills", JSONArray().apply { fills.forEach { (id, file) -> put(JSONObject().put("mediaId", id).put("file", file)) } }),
        )
        // The reply is the new project's view, which names no folder; recents put it first.
        return listProjects().firstOrNull()?.path ?: throw ApiException("failed", "the new project is not in recents")
    }

    /** `template.save`: an open project packed into a new template. */
    suspend fun saveTemplate(path: String, name: String) =
        TemplateCard.from(request(method("template.save").put("path", path).put("name", name)) as JSONObject)
    suspend fun get(path: String) = view(method("project.get").put("path", path))
    suspend fun save(path: String) = request(method("project.save").put("path", path))

    /** Writes the document under a new name: `project.save` with `name`. */
    suspend fun rename(path: String, name: String) = request(method("project.save").put("path", path).put("name", name))

    /** Sets the active timeline's frame and rate, one undo step: `project.setVideo`. */
    suspend fun setVideo(path: String, width: Int, height: Int, rateNum: Long, rateDen: Long) = view(
        method("project.setVideo").put("path", path)
            .put("video", JSONObject().put("width", width).put("height", height).put("rateNum", rateNum).put("rateDen", rateDen)),
    )

    // -- pictures and sound outlines for the timeline --
    //
    // Plain JSON requests like every other, so both bridges carry them
    // without a binding of their own.

    /**
     * `media.filmstrip`: [count] pictures of [file] side by side at
     * [height] pixels, evenly across [from]..[to] seconds of it, as PNG
     * bytes. The reply's picture is `png` (concat-api's `Picture`); an
     * older build's `pngBase64` is read too.
     */
    suspend fun mediaFilmstrip(file: String, from: Double, to: Double, count: Int, height: Int): ByteArray {
        val reply = request(
            method("media.filmstrip").put("file", file).put("from", from).put("to", to)
                .put("count", count.coerceIn(1, 60)).put("height", height.coerceIn(16, 240)),
        ) as JSONObject
        return decodePicture(reply)
    }

    /** `media.peaks`: the loudness outline of [file]'s sound, [perSecond] slices a second. */
    suspend fun mediaPeaks(path: String?, file: String, perSecond: Int = 20): Peaks {
        val reply = request(
            method("media.peaks").put("path", path ?: JSONObject.NULL).put("file", file)
                .put("stream", JSONObject.NULL).put("perSecond", perSecond),
        ) as JSONObject
        fun floats(name: String): FloatArray {
            val array = reply.optJSONArray(name) ?: return FloatArray(0)
            return FloatArray(array.length()) { array.optDouble(it).toFloat() }
        }
        return Peaks(floats("min"), floats("max"), reply.optDouble("perSecond", perSecond.toDouble()).toFloat())
    }

    /** `preview.frame`: the true frame at [time], written to [output] as a PNG. */
    suspend fun previewFrameTo(path: String, time: Double, output: String, width: Int, height: Int) = request(
        method("preview.frame").put("path", path).put("time", time).put("output", output).put("width", width).put("height", height),
    )

    private fun decodePicture(reply: JSONObject): ByteArray {
        val text = reply.optString("png").ifEmpty { reply.optString("pngBase64") }
        if (text.isEmpty()) throw ApiException("failed", "no picture in the reply")
        return android.util.Base64.decode(text, android.util.Base64.DEFAULT)
    }
    suspend fun close(path: String, save: Boolean) = request(method("project.close").put("path", path).put("save", save))
    suspend fun undo(path: String) = view(method("edit.undo").put("path", path))
    suspend fun redo(path: String) = view(method("edit.redo").put("path", path))
    suspend fun import(path: String, file: String) = view(method("media.import").put("path", path).put("file", file))

    suspend fun apply(path: String, command: JSONObject) =
        view(method("edit.apply").put("path", path).put("command", command))

    /** Starts an export; the job's name. */
    /** [fps] null renders at the timeline's own rate. */
    suspend fun exportRun(path: String, output: String, width: Int, height: Int, crf: Int, preset: String, fps: Int? = null): String {
        val run = method("export.run")
            .put("path", path)
            .put("output", output)
            .put("width", width)
            .put("height", height)
            .put("crf", crf)
            .put("preset", preset)
            .put("codec", "h264")
        if (fps != null) run.put("rateNum", fps).put("rateDen", 1)
        val started = request(run) as JSONObject
        return started.getString("job")
    }

    suspend fun exportCancel(job: String) = request(method("export.cancel").put("job", job))

    suspend fun version(): VersionInfo {
        val json = request(method("version")) as JSONObject
        val caps = json.optJSONArray("capabilities")
        return VersionInfo(
            json.optString("apiVersion"),
            json.optString("concat"),
            caps?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
        )
    }

    /** The packages of one kind ("effect", "filter", "audio", "transition"), or all. */
    suspend fun catalogue(kind: String? = null): List<PackageInfo> {
        val request = method("catalogue.list").apply { if (kind != null) put("kind", kind) }
        return (request(request) as? JSONArray)?.objects()?.map(PackageInfo::from) ?: emptyList()
    }

    /** `project.cover`: the cover written to [output] as a PNG of [width] × [height]. */
    suspend fun projectCover(path: String, output: String, width: Int, height: Int) = request(
        method("project.cover").put("path", path).put("output", output).put("width", width).put("height", height),
    )

    // -- stickers and bounds --

    /** `shapes.list`: the Stickers page's cards, in order. */
    suspend fun shapes(): List<ShapeCard> =
        (request(method("shapes.list")) as? JSONArray)?.objects()?.map { ShapeCard(it.getString("id"), it.getJSONObject("style")) }
            ?: emptyList()

    /** `fonts.list`: every font family the engine can paint titles with. */
    suspend fun fonts(): List<String> {
        val arr = request(method("fonts.list")) as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
    }

    /** `clips.stabilizeAnalyse`: starts background camera-motion measurement for stabilized clips; returns job id. */
    suspend fun clipsStabilizeAnalyse(path: String): String =
        (request(method("clips.stabilizeAnalyse").put("path", path)) as JSONObject).getString("job")

    suspend fun stabilizeCancel(job: String) = request(method("stabilize.cancel").put("job", job))

    /** `clips.cutoutAnalyse`: starts background foreground-mask generation for cutout clips; returns job id. */
    suspend fun clipsCutoutAnalyse(path: String): String =
        (request(method("clips.cutoutAnalyse").put("path", path)) as JSONObject).getString("job")

    /** `cutout.cancel`: cancels an in-flight background removal analysis job (empty job cancels active cutout). */
    suspend fun cutoutCancel(job: String = "") = request(method("cutout.cancel").put("job", job))

    /** `clips.bounds`: each title's and shape's painted block, by clip id. */
    suspend fun bounds(path: String): Map<String, ClipBounds> =
        (request(method("clips.bounds").put("path", path)) as? JSONArray)?.objects()?.associate {
            it.getString("clipId") to ClipBounds(it.optDouble("width"), it.optDouble("height"), it.optDouble("offsetX", 0.0), it.optDouble("offsetY", 0.0))
        } ?: emptyMap()

    // -- speech models --

    suspend fun models(): ModelsInfo = ModelsInfo.from(request(method("models.list")) as JSONObject)

    /** Starts a download; the job's name. [kind] is "transcriber" or "speech". */
    suspend fun modelsDownload(kind: String, id: String): String =
        (request(method("models.download").put("kind", kind).put("id", id)) as JSONObject).getString("job")

    suspend fun modelsDelete(kind: String, id: String) = request(method("models.delete").put("kind", kind).put("id", id))

    /** `models.cancel`: cancels an in-flight language/speech model download cleanly. */
    suspend fun modelsCancel(kind: String? = null) =
        request(method("models.cancel").apply { if (kind != null) put("kind", kind) })

    // -- captions --

    /** Starts hearing [clipId]; the job's name. Its words come in `captions.done`. */
    suspend fun captionsTranscribe(path: String, clipId: String, model: String, language: String?): String {
        val request = method("captions.transcribe").put("path", path).put("clipId", clipId).put("model", model)
        if (!language.isNullOrBlank()) request.put("language", language)
        return (request(request) as JSONObject).getString("job")
    }

    /** Puts [segments] over [clipId] as titles, one undo step. */
    /** [style]: one of `captions.styles`' ids; [layout]: words on screen over the style's own, or null for the style's. */
    suspend fun captionsPlace(
        path: String, clipId: String, segments: List<CaptionSegment>, placement: String, size: String, style: String, layout: JSONObject?,
    ) = view(
        method("captions.place").put("path", path).put("clipId", clipId)
            .put("segments", JSONArray().apply { segments.forEach { put(it.toJson()) } })
            .put("placement", placement).put("size", size).put("style", style)
            .apply { if (layout != null) put("layout", layout) },
    )

    /** `captions.styles`: every caption style, the built-in ones first, each with the engine's picture of it in [language] (a tag such as "pt-BR"). */
    suspend fun captionStyles(language: String): List<CaptionStyleCard> =
        (request(method("captions.styles").put("language", language)) as? JSONArray)?.objects()?.map {
            CaptionStyleCard(
                it.getString("id"), it.optString("name"),
                it.optString("nameKey").ifBlank { null }, it.optString("preview").ifBlank { null },
                frames = it.optJSONArray("frames")?.objects()?.map { frame ->
                    CaptionCardFrame(
                        frame.getString("base"),
                        frame.optString("word").ifBlank { null },
                        frame.optJSONArray("focus")?.let { box -> List(box.length()) { at -> box.getDouble(at).toFloat() } },
                    )
                } ?: emptyList(),
                motion = it.optString("motion").ifBlank { null },
                motionSeconds = it.optDouble("motionSeconds", 0.0),
            )
        } ?: emptyList()

    /** A SubRip file's subtitles as captions where the file times them. */
    suspend fun captionsImport(path: String, file: String, placement: String, size: String) = view(
        method("captions.import").put("path", path).put("file", file).put("placement", placement).put("size", size),
    )

    suspend fun captionsCancel(job: String) = request(method("captions.cancel").put("job", job))

    // -- reading aloud --

    /** Starts reading [text] into a file in the project; the job's name. */
    suspend fun speechSpeak(path: String, text: String, model: String, voice: Int, speed: Double): String =
        (request(
            method("speech.speak").put("path", path).put("text", text).put("model", model)
                .put("voice", voice).put("speed", speed),
        ) as JSONObject).getString("job")

    suspend fun speechCancel(job: String) = request(method("speech.cancel").put("job", job))

    // -- clip operations that need the host: a frame grabbed, a file probed or written --

    /** The picture at [time] held for [duration] seconds: split, hold, ripple, one undo step. */
    suspend fun clipsFreeze(path: String, clipId: String, time: Double, duration: Double = 1.0) = view(
        method("clips.freeze").put("path", path).put("clipId", clipId).put("time", time).put("duration", duration),
    )

    /** The clip pointed at [file], keeping its place, length and look. */
    suspend fun clipsReplace(path: String, clipId: String, file: String) = view(
        method("clips.replace").put("path", path).put("clipId", clipId).put("file", file),
    )

    /** Starts writing the clip's span backwards; the job's name. `reverse.done` then says where. */
    suspend fun clipsReverse(path: String, clipId: String): String =
        (request(method("clips.reverse").put("path", path).put("clipId", clipId)) as JSONObject).getString("job")

    /** The clip shown from the copy a `reverse.done` [event] named. */
    suspend fun clipsUseReversed(path: String, event: JSONObject) = view(
        method("clips.useReversed").put("path", path).put("clipId", event.getString("clipId"))
            .put("file", event.getString("file")).put("sourceStart", event.getDouble("sourceStart"))
            .put("covered", event.getDouble("covered")),
    )

    suspend fun reverseCancel(job: String) = request(method("reverse.cancel").put("job", job))

    // -- Color Studio (Lumetri + DaVinci Resolve single-pass WGSL) --

    /** `color.match`: analyzes [refImagePath] vs [clipId] at [timestamp] on CPU and returns matched params. */
    suspend fun colorMatch(
        path: String,
        clipId: String,
        refImagePath: String,
        timestamp: Double,
        matchStrength: Double = 1.0,
        skinProtect: Boolean = true,
    ): ColorGradeParams = ColorGradeParams.from(
        request(
            method("color.match")
                .put("path", path)
                .put("clipId", clipId)
                .put("refImagePath", refImagePath)
                .put("timestamp", timestamp)
                .put("matchStrength", matchStrength)
                .put("skinProtect", skinProtect),
        ) as JSONObject,
    )

    /** `color.getGrade`: reads the clip's current Color Studio parameters. */
    suspend fun colorGetGrade(path: String, clipId: String): ColorGradeParams = ColorGradeParams.from(
        request(method("color.getGrade").put("path", path).put("clipId", clipId)) as JSONObject,
    )

    /** `color.setGrade`: writes the full [params] onto the clip's single-pass `concat.color-studio` shader. */
    suspend fun colorSetGrade(path: String, clipId: String, params: ColorGradeParams): ProjectView = view(
        method("color.setGrade").put("path", path).put("clipId", clipId).put("params", params.toJson()),
    )

    /** `color.scopes`: computes lightweight CPU RGB Histogram & Luma Waveform scopes. */
    suspend fun colorScopes(path: String, clipId: String, timestamp: Double): ColorScopes = ColorScopes.from(
        request(method("color.scopes").put("path", path).put("clipId", clipId).put("timestamp", timestamp)) as JSONObject,
    )

    /** `color.presetSave`: persists a named Color Studio preset to disk. */
    suspend fun colorPresetSave(name: String, params: ColorGradeParams): ColorPreset = ColorPreset.from(
        request(method("color.presetSave").put("name", name).put("params", params.toJson())) as JSONObject,
    )

    /** `color.presetLoad`: loads one named Color Studio preset. */
    suspend fun colorPresetLoad(name: String): ColorPreset = ColorPreset.from(
        request(method("color.presetLoad").put("name", name)) as JSONObject,
    )

    /** `color.presetList`: lists all saved Color Studio presets. */
    suspend fun colorPresetList(): List<ColorPreset> =
        (request(method("color.presetList")) as? JSONArray)?.objects()?.map(ColorPreset::from) ?: emptyList()

    /** `color.presetDelete`: removes a named Color Studio preset. */
    suspend fun colorPresetDelete(name: String) =
        request(method("color.presetDelete").put("name", name))

    // -- Portable .cuncat Project Bundles --

    /** `project.exportBundle`: packages the project folder + all media into a portable `.cuncat` ZIP archive. */
    suspend fun exportProjectBundle(path: String, output: String): BundleReport = BundleReport.from(
        request(method("project.exportBundle").put("path", path).put("output", output)) as JSONObject,
    )

    /** `project.importBundle`: extracts a portable `.cuncat` archive under [location] and returns the new project info. */
    suspend fun importProjectBundle(bundle: String, location: String): ProjectInfo = ProjectInfo.from(
        request(method("project.importBundle").put("bundle", bundle).put("location", location)) as JSONObject,
    )

    /** `project.setFrameMask`: sets the active sequence's global rounded rectangle frame mask. */
    suspend fun projectSetFrameMask(path: String, mask: ProjectFrameMask): ProjectView = view(
        method("project.setFrameMask").put("path", path).put("mask", mask.toJson()),
    )

    // -- Vocal Isolation (Fast DSP + On-Demand Offline ONNX 2-Stems) --

    /** `voice.status`: reports whether the 2-stems ONNX vocal model is installed locally. */
    suspend fun voiceStatus(): VoiceStatusInfo = VoiceStatusInfo.from(
        request(method("voice.status")) as JSONObject,
    )

    /** `voice.download`: downloads the 2-stems ONNX vocal model in the background; returns job id. */
    suspend fun voiceDownload(): String =
        (request(method("voice.download")) as JSONObject).getString("job")

    /** `voice.analyse`: runs 2-stems AI vocal separation in the background; returns job id. */
    suspend fun voiceAnalyse(path: String, clipId: String? = null): String =
        (
            request(
                method("voice.analyse").put("path", path).apply {
                    if (clipId != null) put("clipId", clipId)
                },
            ) as JSONObject
        ).getString("job")

    /** `voice.splitTracks`: creates 2 aligned audio tracks (Vocals + Instrumental) beneath [clipId] and mutes original. */
    suspend fun voiceSplitTracks(path: String, clipId: String): ProjectView = view(
        method("voice.splitTracks").put("path", path).put("clipId", clipId),
    )

    /** `voice.cancel`: cancels an in-flight AI vocal model download or separation job cleanly. */
    suspend fun voiceCancel(job: String = "") = request(method("voice.cancel").put("job", job))

    private fun method(name: String) = JSONObject().put("method", name)

    private companion object {
        const val TAG = "concat-api"
    }
}

/** The edit commands as `edit.apply` carries them (concat-api's wire.rs): `{"op": ..., camelCase fields}`. */
object Commands {
    private fun op(name: String) = JSONObject().put("op", name)
    private fun ids(ids: List<String>) = JSONArray().apply { ids.forEach { put(it) } }

    fun addClipsInSequence(mediaIds: List<String>, start: Double, trackId: String? = null) =
        op("addClipsInSequence").put("mediaIds", ids(mediaIds)).put("start", start)
            .put("trackId", trackId ?: JSONObject.NULL).put("ripple", trackId != null)

    fun addClip(mediaId: String, trackId: String, start: Double, ripple: Boolean) =
        op("addClip").put("mediaId", mediaId).put("trackId", trackId).put("start", start).put("ripple", ripple)

    fun addTextClip(start: Double, style: JSONObject, duration: Double? = null, trackId: String? = null) =
        op("addTextClip").put("trackId", trackId ?: JSONObject.NULL).put("above", true).put("start", start)
            .put("style", style).apply { if (duration != null) put("duration", duration) }

    /** A caption lane's look ([look] is `{style, offsetY}`), every caption on it restyled to match, words kept. */
    fun setCaptionLook(trackId: String, look: JSONObject) = op("setCaptionLook").put("trackId", trackId).put("look", look)

    /** Places exact-timed caption [cues] onto a brand-new caption lane (or [trackId]) with [look] (`{style, offsetY}`). */
    fun placeCaptions(look: JSONObject, cues: List<JSONObject>, trackId: String? = null) =
        op("placeCaptions")
            .put("look", look)
            .put("cues", JSONArray().apply { cues.forEach { put(it) } })
            .apply { if (trackId != null) put("trackId", trackId) }

    /** One caption cue for [placeCaptions], preserving exact timeline start and duration. */
    fun captionCue(start: Double, duration: Double, text: String, heardIn: String? = null) =
        JSONObject()
            .put("start", start.coerceAtLeast(0.0))
            .put("duration", duration.coerceAtLeast(0.05))
            .put("text", text)
            .apply { if (!heardIn.isNullOrBlank()) put("heardIn", heardIn) }

    /** The project's cover: a frame at [time], a picture at [picture], or with neither back to a frame early in. */
    fun setCover(time: Double? = null, picture: String? = null) = op("setCover").put(
        "cover",
        when {
            picture != null -> JSONObject().put("kind", "picture").put("path", picture)
            time != null -> JSONObject().put("kind", "frame").put("time", time)
            else -> JSONObject.NULL
        },
    )

    /** A sticker over the picture, on the first free lane above it: [style] is the card's, [name] what the lane calls it. */
    fun addShapeClip(start: Double, style: JSONObject, name: String, duration: Double? = null) =
        op("addShapeClip").put("trackId", JSONObject.NULL).put("above", true).put("start", start)
            .put("style", style).put("name", name).apply { if (duration != null) put("duration", duration) }

    fun splitClips(clipIds: List<String>, time: Double) = op("splitClips").put("clipIds", ids(clipIds)).put("time", time)

    fun duplicateClips(clipIds: List<String>) = op("duplicateClips").put("clipIds", ids(clipIds))

    fun removeClips(clipIds: List<String>, ripple: Boolean = true) =
        op("removeClips").put("clipIds", ids(clipIds)).put("ripple", ripple)

    fun setClipSpeed(clipId: String, speed: Double) =
        op("setClipSpeed").put("clipId", clipId).put("speed", speed).put("ripple", true)

    fun trimClip(clipId: String, edge: String, delta: Double, ripple: Boolean) =
        op("trimClip").put("clipId", clipId).put("edge", edge).put("delta", delta).put("ripple", ripple)

    fun updateClip(clipId: String, patch: JSONObject) = op("updateClip").put("clipId", clipId).put("patch", patch)

    /**
     * The picture's placement: concat-doc's `SetClipTransform` (the
     * transform is not in `ClipPatch`). Scale over the fitted size,
     * offsets as fractions of the frame (positive right and down),
     * clockwise degrees.
     */
    fun setClipTransform(clipId: String, scale: Double, offsetX: Double, offsetY: Double, rotation: Double) =
        op("setClipTransform").put("clipId", clipId).put("scale", scale).put("offsetX", offsetX)
            .put("offsetY", offsetY).put("rotation", rotation)

    /** One key on one property ("scale", "offsetX", "offsetY", "rotation", "opacity", "volume"), [at] 0..1 into the clip. */
    fun setClipKey(clipId: String, property: String, at: Double, value: Double, ease: List<Double>? = null) =
        op("setClipKey").put("clipId", clipId).put("property", property).put("at", at).put("value", value)
            .apply {
                if (ease != null && ease.size == 4) {
                    put("ease", JSONArray().apply { ease.forEach { put(it) } })
                }
            }

    fun clearClipKey(clipId: String, property: String, at: Double) =
        op("clearClipKey").put("clipId", clipId).put("property", property).put("at", at)

    fun clearClipKeys(clipId: String, property: String) =
        op("clearClipKeys").put("clipId", clipId).put("property", property)

    /** What fills the frame behind the lowest picture: `{"kind":"none"}`, `{"kind":"blur","amount":..}`, `{"kind":"color","color":"#rrggbb"}`. */
    fun setTimelineBackground(timelineId: String, background: JSONObject) =
        op("setTimelineBackground").put("timelineId", timelineId).put("background", background)

    /** Clips to new starts and lanes in one undo step: `{"op":"moveClips","moves":[{clipId,start,trackId}]}`. */
    fun moveClips(moves: List<Triple<String, Double, String>>) = op("moveClips").put(
        "moves",
        JSONArray().apply {
            moves.forEach { (clip, start, track) -> put(JSONObject().put("clipId", clip).put("start", start).put("trackId", track)) }
        },
    )

    /** Clips onto a lane made for them, on top unless [bottom]: the lane and the move are one undo step. */
    fun moveClipsToNewTrack(moves: List<Pair<String, Double>>, bottom: Boolean) = op("moveClipsToNewTrack").put(
        "moves",
        JSONArray().apply { moves.forEach { (clip, start) -> put(JSONObject().put("clipId", clip).put("start", start)) } },
    ).put("bottom", bottom)

    /** A new lane, on top of the others unless [bottom]. */
    fun addTrack(bottom: Boolean) = op("addTrack").put("bottom", bottom)

    /** A file made a template's slot, or back. */
    fun setMediaPlaceholder(mediaId: String, placeholder: Boolean) =
        op("setMediaPlaceholder").put("mediaId", mediaId).put("placeholder", placeholder)

    /** A filter or effect overlay layer (`ClipKind.Layer` / `SoundLayer`) over all lanes beneath it. */
    fun addLayerClip(
        effectId: String,
        name: String,
        start: Double,
        duration: Double? = null,
        sound: Boolean = false,
        trackId: String? = null,
    ) = op("addLayerClip").put("effectId", effectId).put("name", name).put("start", start)
        .put("sound", sound).put("trackId", trackId ?: JSONObject.NULL)
        .apply { if (duration != null) put("duration", duration) }

    /** A transition as a clip of its own over the lanes beneath it. */
    fun addTransitionClip(transitionId: String, name: String, start: Double, duration: Double? = null, trackId: String? = null) =
        op("addTransitionClip").put("transitionId", transitionId).put("name", name).put("start", start)
            .put("trackId", trackId ?: JSONObject.NULL).apply { if (duration != null) put("duration", duration) }

    /** A whole chain as `updateClip` replaces it: [field] is "videoEffects" or "filters". */
    fun setChain(clipId: String, field: String, chain: List<JSONObject>) =
        updateClip(clipId, JSONObject().put(field, JSONArray().apply { chain.forEach { put(it) } }))

    fun batch(commands: List<JSONObject>) = op("batch").put("commands", JSONArray().apply { commands.forEach { put(it) } })

    /** Sets or removes camera stabilization on a video clip. */
    fun setClipStabilize(clipId: String, stabilize: JSONObject?) =
        op("setClipStabilize").put("clipId", clipId).put("stabilize", stabilize ?: JSONObject.NULL)

    /** Sets or removes AI background removal cutout on a clip. */
    fun setClipCutout(clipId: String, cutout: JSONObject?) =
        op("setClipCutout").put("clipId", clipId).put("cutout", cutout ?: JSONObject.NULL)

    /** Sets or clears AI voice/vocal isolation (`VoiceMix`) on a clip. */
    fun setClipVoice(clipId: String, voice: JSONObject?) =
        op("setClipVoice").put("clipId", clipId).put("voice", voice ?: JSONObject.NULL)

    /** Extracts a video clip's audio stream onto its own audio track while keeping exact timeline sync. */
    fun detachAudio(clipId: String) = op("detachAudio").put("clipId", clipId)

    /** Reattaches previously detached audio back onto its parent video clip. */
    fun reattachAudio(clipId: String) = op("reattachAudio").put("clipId", clipId)

    /** A title's style: the document's `TextStyle`; fields left out take its defaults. */
    fun textStyle(content: String, fontSize: Double, color: String, base: JSONObject? = null, fontWeight: Double? = null): JSONObject =
        JSONObject(base?.toString() ?: "{}").put("content", content).put("fontSize", fontSize).put("color", color)
            .apply { if (fontWeight != null) put("fontWeight", fontWeight) }

    /** Builds a complete `TextStyle` preserving base fields and applying full typography, shadow, stroke, plate, and opacity. */
    fun textStyleFull(
        base: JSONObject? = null,
        content: String,
        fontFamily: String,
        fontSize: Double,
        fontWeight: Double,
        italic: Boolean,
        underline: Boolean,
        strikethrough: Boolean,
        textCase: String,
        align: String,
        color: String,
        opacity: Double,
        shadow: Boolean,
        strokeWidth: Double,
        strokeColor: String,
        background: String,
        backgroundRadius: Double,
    ): JSONObject = JSONObject(base?.toString() ?: "{}")
        .put("content", content)
        .put("fontFamily", fontFamily)
        .put("fontSize", fontSize.coerceIn(0.01, 0.5))
        .put("fontWeight", fontWeight.coerceIn(100.0, 900.0))
        .put("italic", italic)
        .put("underline", underline)
        .put("strikethrough", strikethrough)
        .put("textCase", textCase)
        .put("align", align)
        .put("color", color)
        .put("opacity", opacity.coerceIn(0.0, 1.0))
        .put("shadow", shadow)
        .put("strokeWidth", strokeWidth.coerceAtLeast(0.0))
        .put("strokeColor", strokeColor)
        .put("background", background)
        .put("backgroundRadius", backgroundRadius.coerceAtLeast(0.0))
}
