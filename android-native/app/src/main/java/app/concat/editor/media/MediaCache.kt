// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.media

import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ConcatApi
import app.concat.editor.api.Peaks
import app.concat.editor.api.ProjectView
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One strip as asked for: the file, the stretch of it, how many pictures and how tall. */
data class StripKey(val file: String, val from: Double, val to: Double, val count: Int, val height: Int) {
    /** The same strip at any count: what stands in while the right count loads. */
    val range get() = RangeKey(file, from, to, height)
}

data class RangeKey(val file: String, val from: Double, val to: Double, val height: Int)

/**
 * The timeline's pictures and sound outlines (`media.filmstrip`,
 * `media.peaks`), fetched once and kept in memory, least recently used
 * first out. Reads come from drawing code on the main thread and never
 * block: a miss starts the request and returns what it has, and
 * [version] changes when something lands so whatever drew it draws again.
 */
class MediaCache(private val api: ConcatApi, private val scope: CoroutineScope) {
    /** Read by whatever draws from the cache, so a load redraws it. */
    var version by mutableIntStateOf(0)
        private set

    private val strips = object : LruCache<StripKey, ImageBitmap>(STRIP_BYTES) {
        override fun sizeOf(key: StripKey, value: ImageBitmap) = value.width * value.height * 4
    }
    private val nearest = object : LruCache<RangeKey, ImageBitmap>(STRIP_BYTES / 4) {
        override fun sizeOf(key: RangeKey, value: ImageBitmap) = value.width * value.height * 4
    }
    /** Height-independent stand-in populated by [prewarmProject] so any screen density shows thumbnails immediately. */
    private val warmed = object : LruCache<Triple<String, Double, Double>, ImageBitmap>(STRIP_BYTES / 4) {
        override fun sizeOf(key: Triple<String, Double, Double>, value: ImageBitmap) = value.width * value.height * 4
    }
    private val peaks = LruCache<String, Peaks>(48)
    private val pending = HashSet<Any>()
    private val refused = HashSet<Any>()
    // One background strip/peak decode at a time so newly imported clips never
    // saturate MediaCodec decoders or starve live playback/scrubbing.
    private val gate = Semaphore(1)

    /** Pauses new background thumbnail/peak fetches during active playback, import, or export. */
    @Volatile
    var paused: Boolean = false
        private set

    fun setPaused(pause: Boolean) {
        val was = paused
        paused = pause
        if (was && !pause) version++
    }

    /** The strip for [key], or the nearest one held for the same stretch, or null while it loads. */
    fun strip(key: StripKey): ImageBitmap? {
        strips.get(key)?.let { return it }
        if (!paused && key !in pending && key !in refused) {
            pending += key
            scope.launch(Dispatchers.Main) {
                try {
                    // Brief yield lets newly imported clips start rendering their first frame
                    // and avoids redundant fetches while pinch-zooming the timeline.
                    delay(100)
                    if (paused) return@launch
                    val image = gate.withPermit {
                        if (paused) return@withPermit null
                        val h = key.height.coerceIn(16, MAX_STRIP_HEIGHT)
                        val bytes = api.mediaFilmstrip(key.file, key.from, key.to, key.count.coerceAtMost(COUNTS.last()), h)
                        withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
                    }
                    if (image != null) {
                        strips.put(key, image)
                        nearest.put(key.range, image)
                        warmed.put(Triple(key.file, key.from, key.to), image)
                        version++
                    } else if (!paused) {
                        refused += key
                    }
                } catch (error: Exception) {
                    // An engine without the method, a file that will not decode:
                    // the clip keeps its plain colour.
                    Log.w(TAG, "no filmstrip for ${key.file}: ${error.message}")
                    refused += key
                } finally {
                    pending -= key
                }
            }
        }
        return nearest.get(key.range) ?: warmed.get(Triple(key.file, key.from, key.to))
    }

    /** [file]'s sound outline, or null while it loads. */
    fun peaks(projectPath: String?, file: String): Peaks? {
        peaks.get(file)?.let { return it }
        val key = "peaks:$file"
        if (!paused && key !in pending && key !in refused) {
            pending += key
            scope.launch(Dispatchers.Main) {
                try {
                    delay(80)
                    if (paused) return@launch
                    val outline = gate.withPermit {
                        if (paused) return@withPermit null
                        api.mediaPeaks(projectPath, file, PER_SECOND)
                    }
                    if (outline != null) {
                        peaks.put(file, outline)
                        version++
                    }
                } catch (error: Exception) {
                    Log.w(TAG, "no peaks for $file: ${error.message}")
                    refused += key
                } finally {
                    pending -= key
                }
            }
        }
        return null
    }

    /**
     * Pre-warms initial timeline filmstrips and audio waveforms right after a project opens
     * so scrolling, trimming, and playback start smoothly with zero initial stutter.
     * Runs strictly sequentially through [gate] with a tight clip cap to stay memory-safe on mobile.
     */
    suspend fun prewarmProject(
        projectPath: String,
        view: ProjectView,
        onProgress: (Float) -> Unit = {},
    ) {
        val visualJobs = view.clips
            .asSequence()
            .filter { it.kind == ClipKind.Video || it.kind == ClipKind.Image }
            .sortedBy { it.start }
            .mapNotNull { clip ->
                val file = view.mediaOf(clip)?.path?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val from = if (clip.kind == ClipKind.Image) 0.0 else round2(clip.sourceStart)
                val to = if (clip.kind == ClipKind.Image) 0.0 else round2(clip.sourceStart + clip.duration * clip.speed)
                val count = if (clip.kind == ClipKind.Image) 1 else 8
                StripKey(file, from, to, count, MAX_STRIP_HEIGHT)
            }
            .distinct()
            .take(PREWARM_VISUAL_LIMIT)
            .toList()

        val audioFiles = view.clips
            .asSequence()
            .filter { it.kind == ClipKind.Audio || it.kind == ClipKind.Video }
            .sortedBy { it.start }
            .mapNotNull { clip -> view.mediaOf(clip)?.path?.takeIf { it.isNotBlank() } }
            .distinct()
            .take(PREWARM_AUDIO_LIMIT)
            .toList()

        val total = visualJobs.size + audioFiles.size
        if (total == 0) {
            onProgress(1f)
            return
        }

        var done = 0
        for (key in visualJobs) {
            currentCoroutineContext().ensureActive()
            if (strips.get(key) == null && warmed.get(Triple(key.file, key.from, key.to)) == null) {
                try {
                    val image = gate.withPermit {
                        currentCoroutineContext().ensureActive()
                        val bytes = api.mediaFilmstrip(key.file, key.from, key.to, key.count, key.height)
                        withContext(Dispatchers.Default) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        }
                    }
                    if (image != null) {
                        strips.put(key, image)
                        nearest.put(key.range, image)
                        warmed.put(Triple(key.file, key.from, key.to), image)
                        withContext(Dispatchers.Main) { version++ }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "prewarm strip skipped for ${key.file}: ${error.message}")
                }
            }
            done++
            onProgress(done.toFloat() / total)
        }

        for (file in audioFiles) {
            currentCoroutineContext().ensureActive()
            if (peaks.get(file) == null) {
                try {
                    val outline = gate.withPermit {
                        currentCoroutineContext().ensureActive()
                        api.mediaPeaks(projectPath, file, PER_SECOND)
                    }
                    peaks.put(file, outline)
                    withContext(Dispatchers.Main) { version++ }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "prewarm peaks skipped for $file: ${error.message}")
                }
            }
            done++
            onProgress(done.toFloat() / total)
        }
    }

    private fun round2(value: Double) = (value * 100).roundToInt() / 100.0

    companion object {
        private const val TAG = "concat-media"
        private const val STRIP_BYTES = 24 * 1024 * 1024
        private const val MAX_STRIP_HEIGHT = 72
        private const val PREWARM_VISUAL_LIMIT = 6
        private const val PREWARM_AUDIO_LIMIT = 4
        const val PER_SECOND = 20

        /** The strip counts asked for: capped at 24 so newly imported videos load fast without stuttering playback. */
        private val COUNTS = intArrayOf(1, 2, 3, 4, 6, 8, 12, 16, 24)

        fun bucket(wanted: Int): Int = COUNTS.firstOrNull { it >= wanted } ?: COUNTS.last()
    }
}
