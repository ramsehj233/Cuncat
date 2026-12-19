// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.export

import kotlin.math.pow
import android.content.ContentValues
import app.concat.editor.R
import android.content.Context
import androidx.annotation.StringRes
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.concat.editor.api.ApiEvent
import app.concat.editor.api.ConcatApi
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How a file comes out: smaller and quicker, the recommended default, or finer and bigger. */
enum class ExportQuality(val crf: Int, val preset: String, @StringRes val label: Int) {
    Smaller(24, "ultrafast", R.string.phoneExport_smaller),
    Recommended(20, "veryfast", R.string.phoneExport_recommended),
    Higher(17, "fast", R.string.phoneExport_higher),
}

/**
 * What the export sheet chose: the short side of the frame (the timeline's
 * shape kept), the frame rate (null for the timeline's own), and the quality.
 */
data class ExportChoice(val shortSide: Int, val fps: Int?, val quality: ExportQuality) {
    /**
     * About how big the file comes out, in bytes, for [duration] seconds of a [width] x [height]
     * timeline at [timelineFps]. A phone's encoder is steered by a bitrate, and the engine sets it
     * from the quality by its own rule: 16 Mb/s for H.264 at 1080p30 and quality 16, halving every
     * five steps, scaled by the pixels and the rate. The same rule here, so the size the sheet
     * promises is the size written.
     */
    fun estimate(width: Int, height: Int, timelineFps: Double, duration: Double): Long {
        val (w, h) = ExportManager.sized(width, height, shortSide)
        val rate = fps?.toDouble() ?: timelineFps.coerceAtLeast(1.0)
        val mbps = 16.0 * 2.0.pow((16 - quality.crf) / 5.0) * (w.toDouble() * h / (1920.0 * 1080.0)) * (rate / 30.0)
        val videoBits = (mbps * 1_000_000.0).coerceIn(500_000.0, 200_000_000.0) * duration
        val audioBits = 192_000.0 * duration
        return ((videoBits + audioBits) / 8).toLong()
    }
}

/** The short sides the sheet offers, and the names it gives them. */
val EXPORT_SIDES = listOf(480 to "480p", 720 to "720p", 1080 to "1080p", 1440 to "2K", 2160 to "4K")

/** The frame rates the sheet offers besides the timeline's own. */
val EXPORT_RATES = listOf(24, 25, 30, 50, 60)

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val job: String, val title: String, val stage: String, val fraction: Float, val cancelling: Boolean = false) : ExportState
    data class Done(val title: String, val file: File, val published: Uri?, val note: String?) : ExportState
    data class Failed(val title: String, val message: String, val cancelled: Boolean) : ExportState
}

/**
 * The one export a process runs, as the sheet and the foreground service
 * both see it: `export.run`, then the job's events, then the file
 * published to the chosen folder or Movies/Concat. Lives in the application,
 * so it outlives the editor screen and the activity.
 */
class ExportManager(private val context: Context, private val api: ConcatApi, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state

    private val _destinationLabel = MutableStateFlow(readDestinationLabel())
    /** Display label of a user-chosen SAF folder, or null for the default Gallery (Movies/Concat). */
    val destinationLabel: StateFlow<String?> = _destinationLabel

    /** Events for a job whose `export.run` reply has not come back yet. */
    private val early = HashMap<String, ApiEvent>()

    init {
        scope.launch { api.events.collect { handle(it) } }
    }

    private fun readDestinationUri(): Uri? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DEST_URI, null)
        return raw?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }

    private fun readDestinationLabel(): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DEST_LABEL, null)?.takeIf { it.isNotBlank() }

    /** Persists a user-picked SAF folder URI for future exports, or null to restore default Gallery (`Movies/Concat`). */
    fun setDestination(treeUri: Uri?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (treeUri == null) {
            prefs.edit().remove(KEY_DEST_URI).remove(KEY_DEST_LABEL).apply()
            _destinationLabel.value = null
            return
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
            .onFailure { Log.w(TAG, "could not persist folder permission for $treeUri", it) }
        val label = friendlyFolderLabel(treeUri)
        prefs.edit().putString(KEY_DEST_URI, treeUri.toString()).putString(KEY_DEST_LABEL, label).apply()
        _destinationLabel.value = label
    }

    private fun friendlyFolderLabel(treeUri: Uri): String = try {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val afterColon = docId.substringAfter(':', docId).trim('/')
        when {
            afterColon.isBlank() && docId.startsWith("primary") -> "Internal Storage"
            afterColon.isNotBlank() -> afterColon
            else -> docId
        }
    } catch (_: Exception) {
        treeUri.lastPathSegment ?: "Selected folder"
    }

    private fun handle(event: ApiEvent) = synchronized(this) {
        val running = _state.value as? ExportState.Running
        if (running == null || event.job != running.job) {
            // An engine may report before the reply naming the job lands;
            // the last word on each job is kept for that moment.
            if (early.size > 8) early.clear()
            early[event.job] = event
            return@synchronized
        }
        when (event) {
            is ApiEvent.Progress -> if (!running.cancelling) {
                _state.value = running.copy(
                    stage = event.stage,
                    fraction = if (event.total > 0) (event.frame.toFloat() / event.total).coerceIn(0f, 1f) else running.fraction,
                )
            }
            is ApiEvent.Analysing -> if (!running.cancelling) {
                _state.value = running.copy(stage = event.what, fraction = event.fraction.toFloat())
            }
            is ApiEvent.Done -> finish(running.title, File(event.output))
            is ApiEvent.Failed -> _state.value =
                ExportState.Failed(running.title, event.message, cancelled = event.code == "cancelled" || running.cancelling)
        }
    }

    /** The sheet's last choice, kept between exports and launches. */
    var lastChoice: ExportChoice
        get() {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val side = prefs.getInt("side", 1080).takeIf { s -> EXPORT_SIDES.any { it.first == s } } ?: 1080
            val fps = prefs.getInt("fps", 0).takeIf { it in EXPORT_RATES }
            val quality = runCatching { ExportQuality.valueOf(prefs.getString("quality", null) ?: "") }.getOrDefault(ExportQuality.Recommended)
            return ExportChoice(side, fps, quality)
        }
        set(choice) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("side", choice.shortSide).putInt("fps", choice.fps ?: 0).putString("quality", choice.quality.name).apply()
        }

    /** Starts rendering [path] as [choice] says; the frame keeps the timeline's shape. */
    suspend fun start(path: String, title: String, width: Int, height: Int, choice: ExportChoice): Result<Unit> {
        if (_state.value is ExportState.Running) return Result.failure(IllegalStateException(context.getString(R.string.phoneExport_alreadyRunning)))
        val (w, h) = sized(width, height, choice.shortSide)
        lastChoice = choice
        return try {
            // Always stage inside the app's own internal cacheDir (Scoped Storage safe on Android 10-15).
            val dir = File(context.cacheDir, "exports").apply {
                if (!exists() && !mkdirs()) throw java.io.IOException("Cannot create export cache directory: $absolutePath")
            }
            val safe = title.replace(Regex("[^A-Za-z0-9 _-]"), "_").ifBlank { "Concat" }
            val output = File(dir, "$safe-${System.currentTimeMillis()}.mp4")
            val job = api.exportRun(path, output.absolutePath, w, h, choice.quality.crf, choice.quality.preset, choice.fps)
            val caught = synchronized(this) {
                _state.value = ExportState.Running(job, title, "starting", 0f)
                early.remove(job)
            }
            caught?.let(::handle)
            // Starting the foreground service may be restricted if backgrounded on Android 12+;
            // never fail the already-running export because of a notification service restriction.
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, ExportService::class.java))
            }.onFailure { Log.w(TAG, "foreground export service could not start", it) }
            Result.success(Unit)
        } catch (error: Exception) {
            Log.e(TAG, "export start failed", error)
            val msg = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            _state.value = ExportState.Failed(title, msg, cancelled = false)
            Result.failure(error)
        }
    }

    fun cancel() {
        val running = synchronized(this) {
            val current = _state.value as? ExportState.Running ?: return@synchronized null
            if (current.cancelling) return@synchronized null
            val updated = current.copy(stage = context.getString(R.string.phoneExport_cancelling), cancelling = true)
            _state.value = updated
            updated
        } ?: return
        scope.launch {
            try {
                api.exportCancel(running.job)
            } catch (error: Exception) {
                Log.w(TAG, "cancel refused", error)
                synchronized(this@ExportManager) {
                    val now = _state.value as? ExportState.Running
                    if (now != null && now.job == running.job) {
                        _state.value = ExportState.Failed(now.title, "", cancelled = true)
                    }
                }
                return@launch
            }
            // Safety watchdog so Cancel never leaves the UI stuck even if a slow encoder lags.
            delay(5_000)
            synchronized(this@ExportManager) {
                val now = _state.value as? ExportState.Running
                if (now != null && now.job == running.job && now.cancelling) {
                    _state.value = ExportState.Failed(now.title, "", cancelled = true)
                }
            }
        }
    }

    /** Back to nothing, once the sheet has shown how it ended. */
    fun dismiss() {
        if (_state.value !is ExportState.Running) _state.value = ExportState.Idle
    }

    private fun finish(title: String, file: File) {
        scope.launch {
            val (uri, note) = withContext(Dispatchers.IO) {
                val customTree = readDestinationUri()
                val customLabel = readDestinationLabel()
                if (customTree != null) {
                    try {
                        val saved = publishToTree(customTree, file)
                        return@withContext saved to context.getString(R.string.phoneExport_savedToFolder, customLabel ?: friendlyFolderLabel(customTree))
                    } catch (error: Exception) {
                        Log.w(TAG, "custom folder publish failed, falling back to Movies/Concat", error)
                    }
                }
                try {
                    publish(file, title) to null
                } catch (error: Exception) {
                    Log.w(TAG, "could not publish ${file.name}", error)
                    null to context.getString(R.string.phoneExport_savedInAppOnly, error.message ?: error.javaClass.simpleName)
                }
            }
            _state.value = ExportState.Done(title, file, uri, note)
        }
    }

    /** Copies the staged MP4 into a user-chosen SAF directory (`OpenDocumentTree`). */
    private fun publishToTree(treeUri: Uri, file: File): Uri {
        val resolver = context.contentResolver
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(resolver, parentDocUri, "video/mp4", file.name)
            ?: error("Could not create ${file.name} in chosen folder")
        try {
            resolver.openOutputStream(created)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
                ?: error("Could not open output stream for chosen folder")
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw error
        }
        return created
    }

    /** Copies the file into Movies/Concat, where the gallery finds it. */
    private fun publish(file: File, title: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.TITLE, title)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Concat")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            } else {
                // Before scoped storage the row names its file, which needs
                // WRITE_EXTERNAL_STORAGE (declared up to API 28).
                @Suppress("DEPRECATION")
                val movies = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Concat").apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Video.Media.DATA, File(movies, file.name).absolutePath)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val uri = resolver.insert(collection, values) ?: error("the media store made no entry")
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
                ?: error("the media store would not open the entry")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            }
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        return uri
    }

    /** The share sheet for a finished export: its gallery entry, or the app's own copy. */
    fun shareIntent(done: ExportState.Done): Intent {
        val uri = done.published
            ?: FileProvider.getUriForFile(context, "${context.packageName}.files", done.file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, context.getString(R.string.phoneExport_shareVideo))
    }

    companion object {
        private const val TAG = "concat-export"
        private const val PREFS = "app.concat.editor.export"
        private const val KEY_DEST_URI = "dest_tree_uri"
        private const val KEY_DEST_LABEL = "dest_label"

        /** The timeline's shape with its short side at [short], both even. */
        internal fun sized(width: Int, height: Int, short: Int): Pair<Int, Int> {
            if (width <= 0 || height <= 0) return 1080 to 1920
            val scale = short.toDouble() / minOf(width, height)
            fun even(v: Double) = (Math.round(v / 2) * 2).toInt().coerceAtLeast(2)
            return even(width * scale) to even(height * scale)
        }
    }
}
