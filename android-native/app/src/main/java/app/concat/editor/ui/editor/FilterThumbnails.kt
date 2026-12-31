// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

package app.concat.editor.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Canvas as ComposeCanvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.PackageInfo
import app.concat.editor.api.ProjectView
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lightweight 180x240 filter preview specification approximating each built-in
 * WGSL filter on CPU via ColorMatrix + optional split-tone tint and vignette.
 */
private data class FilterPreviewSpec(
    val rGain: Float = 1f,
    val gGain: Float = 1f,
    val bGain: Float = 1f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val brightness: Float = 0f,
    val matteLift: Float = 0f,
    val shadowTint: Int = 0,
    val highlightTint: Int = 0,
    val vignette: Float = 0f,
    val monochrome: Boolean = false,
)

/** CapCut hero filters featured first in the filter grid. */
val FEATURED_FILTER_IDS: List<String> = listOf(
    "concat.gang-hangat",
    "concat.warm-caramel",
    "concat.hd-4k",
    "concat.jernih-pro",
    "concat.kopi-susu",
    "concat.senja-emas",
    "concat.sicily",
    "concat.dracula",
    "concat.oppenheimer",
    "concat.low-exposure",
    "concat.orange-green",
    "concat.fuji",
    "concat.warm",
    "concat.sunkissed",
    "concat.carmel",
    "concat.cream-aesthetic",
    "concat.vintage-kodak",
    "concat.rosewood",
    "concat.misty-teal",
    "concat.mocha-film",
    "concat.midnight-blue",
    "concat.cherry-blossom",
    "concat.amber-street",
    "concat.teal-orange",
    "concat.portra",
    "concat.classic-chrome",
    "concat.moody",
    "concat.noir",
    "concat.vivid",
    "concat.paris",
    "concat.tokyo",
)

private val FEATURED_RANK: Map<String, Int> = FEATURED_FILTER_IDS.withIndex().associate { (i, id) -> id to i }

/**
 * Memory-bounded LRU cache for base playhead frames (`180x240`) and their
 * per-filter ColorMatrix preview bitmaps. Zero GPU/WGSL contention so scrolling
 * stays 60 FPS on mid-range mobile devices.
 */
object FilterThumbCache {
    private const val THUMB_W = 180
    private const val THUMB_H = 240
    private const val CACHE_KB = 12 * 1024 // 12 MB cap

    private val cache = object : LruCache<String, Bitmap>(CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.allocationByteCount / 1024)
    }

    @Volatile
    private var sampleFallback: Bitmap? = null

    /** Resolves the best active visual clip at [position] for live thumbnail preview. */
    fun resolvePreviewSource(view: ProjectView?, selected: Clip?, position: Double): Triple<String?, ClipKind?, Double> {
        val candidate = when {
            selected != null && (selected.kind == ClipKind.Video || selected.kind == ClipKind.Image) -> selected
            else -> view?.clips?.firstOrNull {
                (it.kind == ClipKind.Video || it.kind == ClipKind.Image) &&
                    position >= it.start && position <= it.start + it.duration
            } ?: view?.clips?.firstOrNull { it.kind == ClipKind.Video || it.kind == ClipKind.Image }
        } ?: return Triple(null, null, 0.0)
        val media = view?.mediaOf(candidate) ?: return Triple(null, null, 0.0)
        val localSec = if (candidate.kind == ClipKind.Video) {
            ((position - candidate.start).coerceIn(0.0, candidate.duration) * candidate.speed.coerceAtLeast(0.05)) +
                candidate.sourceStart
        } else {
            0.0
        }
        return Triple(media.path, candidate.kind, localSec)
    }

    /** Loads a downsampled 180x240 base thumbnail on [Dispatchers.IO] (or bundled sample fallback). */
    suspend fun loadBaseFrame(
        context: Context,
        mediaPath: String?,
        kind: ClipKind?,
        timeSec: Double,
    ): Pair<String, Bitmap> = withContext(Dispatchers.IO) {
        val bucket = (timeSec.coerceAtLeast(0.0) * 2.0).roundToInt()
        val key = if (!mediaPath.isNullOrBlank() && kind != null) "base:$mediaPath:$kind:$bucket" else "base:sample"
        synchronized(cache) { cache.get(key) }?.let { return@withContext key to it }

        val decoded = when {
            mediaPath.isNullOrBlank() || kind == null -> null
            kind == ClipKind.Image -> decodeImageThumb(mediaPath)
            kind == ClipKind.Video -> decodeVideoThumb(mediaPath, timeSec)
            else -> null
        }
        if (decoded != null) {
            synchronized(cache) { cache.put(key, decoded) }
            return@withContext key to decoded
        }
        val sample = loadSampleBitmap(context)
        "base:sample" to sample
    }

    /** Returns cached filtered bitmap immediately if available (zero work on main thread). */
    fun peekFiltered(baseKey: String, filterId: String): Bitmap? =
        synchronized(cache) { cache.get("$baseKey|$filterId") }

    /** Renders a filtered 180x240 preview bitmap on [Dispatchers.Default] and caches it. */
    suspend fun renderFiltered(baseKey: String, base: Bitmap, filterId: String): Bitmap = withContext(Dispatchers.Default) {
        val cacheKey = "$baseKey|$filterId"
        synchronized(cache) { cache.get(cacheKey) }?.let { return@withContext it }

        val spec = specFor(filterId)
        val out = applySpec(base, spec)
        synchronized(cache) { cache.put(cacheKey, out) }
        out
    }

    private fun decodeVideoThumb(path: String, timeSec: Double): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val us = (timeSec.coerceAtLeast(0.0) * 1_000_000.0).toLong()
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_W * 2, THUMB_H * 2)
                    ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_W * 2, THUMB_H * 2)
            } else {
                retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null
            val cropped = centerCropScale(raw, THUMB_W, THUMB_H)
            if (cropped !== raw) raw.recycle()
            cropped
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeImageThumb(path: String): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > THUMB_W * 2 && bounds.outHeight / sample > THUMB_H * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = BitmapFactory.decodeFile(path, opts) ?: return null
            val cropped = centerCropScale(raw, THUMB_W, THUMB_H)
            if (cropped !== raw) raw.recycle()
            cropped
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadSampleBitmap(context: Context): Bitmap {
        sampleFallback?.let { return it }
        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeResource(context.resources, R.drawable.filter_sample, opts)
        }.getOrNull()
        val result = if (decoded != null) {
            val scaled = centerCropScale(decoded, THUMB_W, THUMB_H)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } else {
            createProceduralFallback()
        }
        sampleFallback = result
        return result
    }

    private fun createProceduralFallback(): Bitmap {
        val bmp = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, 0f, THUMB_H.toFloat(),
            intArrayOf(0xFF3A74C8.toInt(), 0xFFF2B680.toInt(), 0xFF2D8C96.toInt(), 0xFF3C6E42.toInt(), 0xFF8C5A3C.toInt()),
            floatArrayOf(0f, 0.42f, 0.62f, 0.80f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, THUMB_W.toFloat(), THUMB_H.toFloat(), p)
        return bmp
    }

    private fun centerCropScale(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val sw = src.width.coerceAtLeast(1)
        val sh = src.height.coerceAtLeast(1)
        val srcRatio = sw.toFloat() / sh.toFloat()
        val dstRatio = targetW.toFloat() / targetH.toFloat()
        val cropRect = if (srcRatio > dstRatio) {
            val cw = (sh * dstRatio).roundToInt().coerceIn(1, sw)
            val left = (sw - cw) / 2
            Rect(left, 0, left + cw, sh)
        } else {
            val ch = (sw / dstRatio).roundToInt().coerceIn(1, sh)
            val top = (sh - ch) / 2
            Rect(0, top, sw, top + ch)
        }
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(src, cropRect, Rect(0, 0, targetW, targetH), paint)
        return out
    }

    private fun applySpec(base: Bitmap, spec: FilterPreviewSpec): Bitmap {
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val cm = ColorMatrix()
        if (spec.monochrome) {
            cm.setSaturation(0f)
        } else if (abs(spec.saturation - 1f) > 0.005f) {
            cm.setSaturation(spec.saturation.coerceIn(0f, 2.2f))
        }

        val c = spec.contrast
        val t = (1f - c) * 127.5f + spec.brightness * 255f
        val liftScale = 1f - spec.matteLift
        val liftAdd = spec.matteLift * 255f
        val tone = ColorMatrix(
            floatArrayOf(
                c * spec.rGain * liftScale, 0f, 0f, 0f, t * spec.rGain * liftScale + liftAdd,
                0f, c * spec.gGain * liftScale, 0f, 0f, t * spec.gGain * liftScale + liftAdd,
                0f, 0f, c * spec.bGain * liftScale, 0f, t * spec.bGain * liftScale + liftAdd,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        cm.postConcat(tone)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(base, 0f, 0f, paint)

        // Subtle split-tone / atmospheric wash
        if (spec.shadowTint != 0 || spec.highlightTint != 0) {
            val topColor = if (spec.highlightTint != 0) spec.highlightTint else 0x00000000
            val botColor = if (spec.shadowTint != 0) spec.shadowTint else 0x00000000
            val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, out.height.toFloat(),
                    topColor, botColor, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), tintPaint)
        }

        if (spec.vignette > 0.01f) {
            val alpha = (spec.vignette.coerceIn(0f, 0.85f) * 210f).roundToInt().coerceIn(0, 220)
            val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    out.width * 0.5f, out.height * 0.5f,
                    max(out.width, out.height) * 0.72f,
                    intArrayOf(0x00000000, 0x00000000, (alpha shl 24)),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), vigPaint)
        }
        return out
    }

    /** Faithful preview specs matching each built-in CapCut / Concat WGSL filter. */
    private fun specFor(id: String): FilterPreviewSpec = when (id) {
        "concat.gang-hangat" -> FilterPreviewSpec(rGain = 1.18f, gGain = 1.03f, bGain = 0.80f, contrast = 1.12f, saturation = 0.92f, matteLift = 0.045f, shadowTint = 0x264A2B12, highlightTint = 0x28FFB347, vignette = 0.24f)
        "concat.warm-caramel" -> FilterPreviewSpec(rGain = 1.16f, gGain = 1.04f, bGain = 0.84f, contrast = 1.08f, saturation = 0.94f, brightness = 0.02f, matteLift = 0.04f, shadowTint = 0x245C3618, highlightTint = 0x24FFCC78)
        "concat.kopi-susu" -> FilterPreviewSpec(rGain = 1.10f, gGain = 1.02f, bGain = 0.90f, contrast = 0.88f, saturation = 0.76f, brightness = 0.03f, matteLift = 0.075f, shadowTint = 0x22664B38, highlightTint = 0x22F5E0C4)
        "concat.senja-emas" -> FilterPreviewSpec(rGain = 1.24f, gGain = 1.02f, bGain = 0.76f, contrast = 1.14f, saturation = 1.16f, shadowTint = 0x2A3A1538, highlightTint = 0x34FF9838, vignette = 0.24f)
        "concat.jernih-pro" -> FilterPreviewSpec(rGain = 0.98f, gGain = 1.02f, bGain = 1.06f, contrast = 1.20f, saturation = 1.16f, brightness = 0.03f)
        "concat.sunkissed" -> FilterPreviewSpec(rGain = 1.17f, gGain = 1.05f, bGain = 0.86f, contrast = 1.08f, saturation = 1.15f, brightness = 0.03f, highlightTint = 0x28FFB86C)
        "concat.rosewood" -> FilterPreviewSpec(rGain = 1.12f, gGain = 0.96f, bGain = 0.98f, contrast = 1.04f, saturation = 0.84f, matteLift = 0.055f, shadowTint = 0x26481828, highlightTint = 0x26F0A8B8)
        "concat.misty-teal" -> FilterPreviewSpec(rGain = 0.86f, gGain = 1.06f, bGain = 1.12f, contrast = 1.08f, saturation = 0.92f, matteLift = 0.045f, shadowTint = 0x2A0B3B42, highlightTint = 0x1CC8F0EC)
        "concat.mocha-film" -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.00f, bGain = 0.84f, contrast = 1.14f, saturation = 0.74f, matteLift = 0.055f, shadowTint = 0x2C3E2412, vignette = 0.22f)
        "concat.midnight-blue" -> FilterPreviewSpec(rGain = 0.82f, gGain = 0.94f, bGain = 1.22f, contrast = 1.22f, saturation = 0.84f, brightness = -0.05f, shadowTint = 0x380A1854, vignette = 0.30f)
        "concat.cherry-blossom" -> FilterPreviewSpec(rGain = 1.10f, gGain = 1.00f, bGain = 1.06f, contrast = 0.92f, saturation = 1.04f, brightness = 0.05f, matteLift = 0.045f, highlightTint = 0x2CFFBCD8)
        "concat.amber-street" -> FilterPreviewSpec(rGain = 1.16f, gGain = 1.01f, bGain = 0.88f, contrast = 1.22f, saturation = 1.10f, shadowTint = 0x36083644, highlightTint = 0x32FF9C2E, vignette = 0.28f)
        "concat.hd-4k" -> FilterPreviewSpec(rGain = 0.99f, gGain = 1.01f, bGain = 1.04f, contrast = 1.24f, saturation = 1.14f, brightness = 0.02f)
        "concat.dracula" -> FilterPreviewSpec(rGain = 1.04f, gGain = 0.88f, bGain = 1.12f, contrast = 1.26f, saturation = 0.62f, brightness = -0.07f, shadowTint = 0x3A160B2E, vignette = 0.36f)
        "concat.low-exposure" -> FilterPreviewSpec(rGain = 0.94f, gGain = 0.95f, bGain = 1.02f, contrast = 1.18f, saturation = 0.84f, brightness = -0.14f, vignette = 0.34f)
        "concat.sicily" -> FilterPreviewSpec(rGain = 1.15f, gGain = 1.04f, bGain = 0.84f, contrast = 1.08f, saturation = 0.98f, matteLift = 0.04f, highlightTint = 0x26FFD488)
        "concat.oppenheimer" -> FilterPreviewSpec(rGain = 1.18f, gGain = 0.98f, bGain = 0.80f, contrast = 1.26f, saturation = 0.82f, shadowTint = 0x360C1E2E, highlightTint = 0x34FF9D36, vignette = 0.36f)
        "concat.orange-green" -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.06f, bGain = 0.82f, contrast = 1.16f, saturation = 1.14f, shadowTint = 0x3208381E, highlightTint = 0x2EFF9436)
        "concat.fuji" -> FilterPreviewSpec(rGain = 0.96f, gGain = 1.06f, bGain = 1.02f, contrast = 1.08f, saturation = 0.94f, matteLift = 0.04f, shadowTint = 0x220E2E26)
        "concat.warm" -> FilterPreviewSpec(rGain = 1.16f, gGain = 1.03f, bGain = 0.82f, contrast = 1.04f, saturation = 1.06f)
        "concat.cool" -> FilterPreviewSpec(rGain = 0.86f, gGain = 0.98f, bGain = 1.16f, contrast = 1.04f, saturation = 1.02f)
        "concat.carmel" -> FilterPreviewSpec(rGain = 1.15f, gGain = 1.03f, bGain = 0.84f, contrast = 1.08f, saturation = 0.92f, matteLift = 0.04f, shadowTint = 0x24522D14)
        "concat.cream-aesthetic" -> FilterPreviewSpec(rGain = 1.08f, gGain = 1.04f, bGain = 0.94f, contrast = 0.90f, saturation = 0.84f, brightness = 0.04f, matteLift = 0.065f)
        "concat.vintage-kodak" -> FilterPreviewSpec(rGain = 1.16f, gGain = 1.04f, bGain = 0.82f, contrast = 1.12f, saturation = 1.06f, highlightTint = 0x26FFCC66)
        "concat.warm-sunset" -> FilterPreviewSpec(rGain = 1.24f, gGain = 1.00f, bGain = 0.74f, contrast = 1.14f, saturation = 1.20f, highlightTint = 0x36FF8C36, vignette = 0.24f)
        "concat.clear-blue" -> FilterPreviewSpec(rGain = 0.88f, gGain = 1.02f, bGain = 1.18f, contrast = 1.12f, saturation = 1.20f)
        "concat.cold-winter" -> FilterPreviewSpec(rGain = 0.82f, gGain = 0.98f, bGain = 1.22f, contrast = 1.14f, saturation = 0.78f, shadowTint = 0x280C244A)
        "concat.teal-orange" -> FilterPreviewSpec(rGain = 1.10f, gGain = 1.00f, bGain = 0.92f, contrast = 1.18f, saturation = 1.12f, shadowTint = 0x36083846, highlightTint = 0x2EFF9A42)
        "concat.teal-dream" -> FilterPreviewSpec(rGain = 0.84f, gGain = 1.08f, bGain = 1.14f, contrast = 1.08f, saturation = 1.08f, shadowTint = 0x2806383E)
        "concat.moody" -> FilterPreviewSpec(rGain = 0.94f, gGain = 0.96f, bGain = 1.02f, contrast = 1.22f, saturation = 0.72f, brightness = -0.06f, vignette = 0.30f)
        "concat.noir" -> FilterPreviewSpec(contrast = 1.38f, brightness = -0.04f, vignette = 0.35f, monochrome = true)
        "concat.mono" -> FilterPreviewSpec(contrast = 1.12f, monochrome = true)
        "concat.silver" -> FilterPreviewSpec(rGain = 0.98f, gGain = 1.00f, bGain = 1.04f, contrast = 1.18f, brightness = 0.03f, monochrome = true)
        "concat.high-contrast-mono" -> FilterPreviewSpec(contrast = 1.48f, brightness = -0.02f, monochrome = true)
        "concat.vivid" -> FilterPreviewSpec(contrast = 1.16f, saturation = 1.38f, brightness = 0.02f)
        "concat.vibrant-hd" -> FilterPreviewSpec(contrast = 1.20f, saturation = 1.32f, brightness = 0.02f)
        "concat.vibrance" -> FilterPreviewSpec(contrast = 1.06f, saturation = 1.28f)
        "concat.contrast-pop" -> FilterPreviewSpec(contrast = 1.32f, saturation = 1.14f)
        "concat.landscape-pop" -> FilterPreviewSpec(rGain = 0.98f, gGain = 1.08f, bGain = 1.08f, contrast = 1.18f, saturation = 1.30f)
        "concat.portra" -> FilterPreviewSpec(rGain = 1.08f, gGain = 1.02f, bGain = 0.93f, contrast = 1.04f, saturation = 0.94f, brightness = 0.02f, matteLift = 0.035f)
        "concat.classic-chrome" -> FilterPreviewSpec(rGain = 1.02f, gGain = 1.00f, bGain = 0.96f, contrast = 1.18f, saturation = 0.78f, shadowTint = 0x2018242C)
        "concat.paris" -> FilterPreviewSpec(rGain = 1.06f, gGain = 1.01f, bGain = 0.96f, contrast = 0.96f, saturation = 0.90f, brightness = 0.04f, matteLift = 0.045f, highlightTint = 0x20FFDBE6)
        "concat.tokyo" -> FilterPreviewSpec(rGain = 0.88f, gGain = 0.98f, bGain = 1.16f, contrast = 1.18f, saturation = 1.10f, shadowTint = 0x2A101C42, highlightTint = 0x22FF4EB8)
        "concat.miami" -> FilterPreviewSpec(rGain = 1.10f, gGain = 0.96f, bGain = 1.14f, contrast = 1.14f, saturation = 1.26f, shadowTint = 0x2808384A, highlightTint = 0x28FF5EC4)
        "concat.cyberpunk" -> FilterPreviewSpec(rGain = 1.06f, gGain = 0.88f, bGain = 1.24f, contrast = 1.26f, saturation = 1.32f, shadowTint = 0x36140844, highlightTint = 0x3000E5FF)
        "concat.cyber-neon" -> FilterPreviewSpec(rGain = 1.12f, gGain = 0.88f, bGain = 1.26f, contrast = 1.28f, saturation = 1.36f, shadowTint = 0x34280648, highlightTint = 0x2E00F0FF)
        "concat.vaporwave" -> FilterPreviewSpec(rGain = 1.16f, gGain = 0.90f, bGain = 1.22f, contrast = 1.06f, saturation = 1.24f, matteLift = 0.05f, highlightTint = 0x2EFF70D8)
        "concat.neon" -> FilterPreviewSpec(rGain = 1.08f, gGain = 0.94f, bGain = 1.18f, contrast = 1.26f, saturation = 1.42f)
        "concat.city-lights" -> FilterPreviewSpec(rGain = 1.06f, gGain = 0.98f, bGain = 1.12f, contrast = 1.20f, saturation = 1.18f, shadowTint = 0x2C121636, highlightTint = 0x26FFB84A)
        "concat.vhs" -> FilterPreviewSpec(rGain = 1.06f, gGain = 0.98f, bGain = 1.04f, contrast = 0.94f, saturation = 0.88f, matteLift = 0.08f, shadowTint = 0x2628143A)
        "concat.retro-70s" -> FilterPreviewSpec(rGain = 1.16f, gGain = 1.04f, bGain = 0.78f, contrast = 1.06f, saturation = 0.86f, matteLift = 0.07f, highlightTint = 0x28FFD070)
        "concat.super-8" -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.02f, bGain = 0.84f, contrast = 1.12f, saturation = 0.88f, matteLift = 0.06f, vignette = 0.28f)
        "concat.vintage" -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.02f, bGain = 0.86f, contrast = 0.96f, saturation = 0.78f, matteLift = 0.10f)
        "concat.film" -> FilterPreviewSpec(rGain = 1.04f, gGain = 1.02f, bGain = 0.96f, contrast = 1.16f, saturation = 0.92f, matteLift = 0.035f)
        "concat.bleach-bypass" -> FilterPreviewSpec(rGain = 0.98f, gGain = 1.00f, bGain = 1.02f, contrast = 1.38f, saturation = 0.42f, vignette = 0.22f)
        "concat.after-hours" -> FilterPreviewSpec(rGain = 0.90f, gGain = 1.02f, bGain = 1.12f, contrast = 1.22f, saturation = 0.86f, brightness = -0.06f, shadowTint = 0x34082236, vignette = 0.28f)
        "concat.walnut" -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.00f, bGain = 0.86f, contrast = 1.08f, saturation = 0.80f, matteLift = 0.05f, shadowTint = 0x263E2616)
        "concat.dark-academia" -> FilterPreviewSpec(rGain = 1.10f, gGain = 0.98f, bGain = 0.82f, contrast = 1.18f, saturation = 0.72f, brightness = -0.05f, shadowTint = 0x302C1C10, vignette = 0.28f)
        "concat.golden-hour" -> FilterPreviewSpec(rGain = 1.20f, gGain = 1.04f, bGain = 0.78f, contrast = 1.08f, saturation = 1.14f, matteLift = 0.035f, highlightTint = 0x2EFFBA55)
        "concat.forest-mood", "concat.black-forest" -> FilterPreviewSpec(rGain = 0.90f, gGain = 1.08f, bGain = 0.92f, contrast = 1.18f, saturation = 0.82f, brightness = -0.04f, shadowTint = 0x300A2818, vignette = 0.24f)
        "concat.autumn" -> FilterPreviewSpec(rGain = 1.18f, gGain = 1.00f, bGain = 0.78f, contrast = 1.12f, saturation = 1.12f, shadowTint = 0x26421E0C)
        "concat.aquamarine" -> FilterPreviewSpec(rGain = 0.88f, gGain = 1.08f, bGain = 1.12f, contrast = 1.04f, saturation = 1.12f)
        "concat.blush", "concat.rosy" -> FilterPreviewSpec(rGain = 1.12f, gGain = 0.98f, bGain = 1.02f, contrast = 0.98f, saturation = 1.02f, brightness = 0.03f, matteLift = 0.04f, highlightTint = 0x24FFACC8)
        "concat.pastel-peach" -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.03f, bGain = 0.92f, contrast = 0.92f, saturation = 0.92f, brightness = 0.04f, matteLift = 0.05f, highlightTint = 0x24FFC8A2)
        "concat.misty", "concat.dreamy", "concat.soft-light" -> FilterPreviewSpec(rGain = 1.02f, gGain = 1.02f, bGain = 1.05f, contrast = 0.88f, saturation = 0.88f, brightness = 0.04f, matteLift = 0.085f)
        "concat.whitewash", "concat.linen" -> FilterPreviewSpec(rGain = 1.04f, gGain = 1.03f, bGain = 1.00f, contrast = 0.86f, saturation = 0.76f, brightness = 0.06f, matteLift = 0.11f)
        "concat.mint-haze" -> FilterPreviewSpec(rGain = 0.92f, gGain = 1.08f, bGain = 1.04f, contrast = 0.94f, saturation = 0.92f, matteLift = 0.06f)
        "concat.pink-fuzz" -> FilterPreviewSpec(rGain = 1.14f, gGain = 0.94f, bGain = 1.08f, contrast = 0.92f, saturation = 1.02f, matteLift = 0.08f)
        "concat.night", "concat.wet-street" -> FilterPreviewSpec(rGain = 0.86f, gGain = 0.96f, bGain = 1.16f, contrast = 1.24f, saturation = 0.88f, brightness = -0.08f, shadowTint = 0x340A1A36, vignette = 0.28f)
        "concat.window-seat" -> FilterPreviewSpec(rGain = 0.94f, gGain = 1.00f, bGain = 1.08f, contrast = 0.96f, saturation = 0.84f, matteLift = 0.07f)
        "concat.winter-cool", "concat.cool-blue" -> FilterPreviewSpec(rGain = 0.84f, gGain = 0.98f, bGain = 1.20f, contrast = 1.12f, saturation = 0.88f)
        "concat.tropical" -> FilterPreviewSpec(rGain = 1.06f, gGain = 1.08f, bGain = 1.02f, contrast = 1.12f, saturation = 1.32f, brightness = 0.02f)
        "concat.delicious" -> FilterPreviewSpec(rGain = 1.14f, gGain = 1.04f, bGain = 0.88f, contrast = 1.14f, saturation = 1.22f, brightness = 0.02f)
        "concat.fresh", "concat.clean", "concat.clear", "concat.cloudless-sky" -> FilterPreviewSpec(rGain = 0.96f, gGain = 1.03f, bGain = 1.08f, contrast = 1.10f, saturation = 1.14f, brightness = 0.03f)
        "concat.natural", "concat.luminous" -> FilterPreviewSpec(rGain = 1.04f, gGain = 1.02f, bGain = 0.98f, contrast = 1.04f, saturation = 1.04f, brightness = 0.03f)
        "concat.bronze" -> FilterPreviewSpec(rGain = 1.18f, gGain = 1.00f, bGain = 0.78f, contrast = 1.14f, saturation = 0.86f, shadowTint = 0x2A3E240E)
        "concat.burgundy" -> FilterPreviewSpec(rGain = 1.16f, gGain = 0.88f, bGain = 0.98f, contrast = 1.18f, saturation = 0.90f, shadowTint = 0x34380A1C)
        "concat.indie" -> FilterPreviewSpec(rGain = 1.06f, gGain = 1.02f, bGain = 0.94f, contrast = 1.08f, saturation = 0.86f, matteLift = 0.04f)
        "concat.cinema-lut" -> FilterPreviewSpec(rGain = 1.06f, gGain = 1.00f, bGain = 0.94f, contrast = 1.22f, saturation = 0.96f, shadowTint = 0x32082236, highlightTint = 0x26FFA84E, vignette = 0.26f)
        "concat.sci-fi" -> FilterPreviewSpec(rGain = 0.84f, gGain = 1.04f, bGain = 1.18f, contrast = 1.20f, saturation = 0.94f, shadowTint = 0x3004263C)
        "concat.spooky" -> FilterPreviewSpec(rGain = 0.88f, gGain = 1.04f, bGain = 0.94f, contrast = 1.28f, saturation = 0.60f, brightness = -0.08f, shadowTint = 0x360C2214, vignette = 0.36f)
        "concat.falling-dust", "concat.instant-print", "concat.point-and-shoot" -> FilterPreviewSpec(rGain = 1.08f, gGain = 1.02f, bGain = 0.90f, contrast = 1.04f, saturation = 0.88f, matteLift = 0.07f)
        "concat.retro-cartoon" -> FilterPreviewSpec(rGain = 1.10f, gGain = 1.06f, bGain = 0.94f, contrast = 1.30f, saturation = 1.36f)
        else -> {
            // Deterministic varied tone for any custom/user filter
            val h = abs(id.hashCode()) % 6
            when (h) {
                0 -> FilterPreviewSpec(rGain = 1.12f, gGain = 1.02f, bGain = 0.88f, contrast = 1.10f)
                1 -> FilterPreviewSpec(rGain = 0.90f, gGain = 1.02f, bGain = 1.14f, contrast = 1.10f)
                2 -> FilterPreviewSpec(rGain = 1.06f, gGain = 1.04f, bGain = 0.94f, contrast = 1.12f, matteLift = 0.05f)
                3 -> FilterPreviewSpec(rGain = 0.94f, gGain = 1.08f, bGain = 1.00f, contrast = 1.08f)
                4 -> FilterPreviewSpec(rGain = 1.10f, gGain = 0.96f, bGain = 1.08f, contrast = 1.12f)
                else -> FilterPreviewSpec(contrast = 1.16f, saturation = 1.18f)
            }
        }
    }
}

/**
 * CapCut-style 4-column live-frame filter thumbnail grid:
 * - Category chips + "Apply to all clips" button at top
 * - Optional intensity slider slot right above the grid
 * - First tile is "Tidak ada" (⊘) to clear filters
 * - Every filter tile displays the live active frame (or sample fallback) with that filter applied,
 *   full-bleed rounded corners, bottom dark gradient name bar, and active accent border.
 */
@Composable
fun CapCutFilterGrid(
    packages: List<PackageInfo>,
    view: ProjectView?,
    selectedClip: Clip?,
    position: Double,
    appliedIds: Set<String>,
    focusedFilterId: String?,
    enabled: Boolean,
    hasActiveLinks: Boolean,
    showApplyAll: Boolean,
    onApplyAll: () -> Unit,
    onClearAll: () -> Unit,
    onPickFilter: (PackageInfo) -> Unit,
    modifier: Modifier = Modifier,
    gridMaxHeight: Dp = 260.dp,
    fillHeight: Boolean = false,
    showCategoryBar: Boolean = true,
    intensitySlot: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val (mediaPath, mediaKind, sourceSec) = remember(view, selectedClip?.id, (position * 2.0).roundToInt()) {
        FilterThumbCache.resolvePreviewSource(view, selectedClip, position)
    }
    var baseFrame by remember { mutableStateOf<Pair<String, Bitmap>?>(null) }
    LaunchedEffect(mediaPath, mediaKind, (sourceSec * 2.0).roundToInt()) {
        baseFrame = FilterThumbCache.loadBaseFrame(context, mediaPath, mediaKind, sourceSec)
    }

    val categories = remember(packages) {
        packages.map { it.category }.filter { it.isNotBlank() && it != "Adjust" }.distinct().sorted()
    }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var popularOnly by remember { mutableStateOf(false) }

    val ordered = remember(packages, selectedCategory, popularOnly) {
        val visible = packages.filter { it.id != "concat.adjust" && it.id != "concat.color-studio" }
        val filtered = when {
            popularOnly -> visible.filter { it.id in FEATURED_RANK }
            selectedCategory != null -> visible.filter { it.category == selectedCategory }
            else -> visible
        }
        filtered.sortedWith(
            compareBy<PackageInfo>(
                { FEATURED_RANK[it.id] ?: 1000 },
                { it.name.lowercase() },
            ),
        )
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showCategoryBar) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChoiceChip(
                    stringResource(R.string.common_all),
                    selected = !popularOnly && selectedCategory == null,
                    onClick = {
                        popularOnly = false
                        selectedCategory = null
                    },
                )
                ChoiceChip(
                    stringResource(R.string.filterGrid_featured),
                    selected = popularOnly,
                    onClick = {
                        popularOnly = true
                        selectedCategory = null
                    },
                )
                for (cat in categories) {
                    ChoiceChip(
                        cat,
                        selected = !popularOnly && selectedCategory == cat,
                        onClick = {
                            popularOnly = false
                            selectedCategory = cat
                        },
                    )
                }
            }
        }

        if (showApplyAll) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.filterGrid_countLabel, ordered.size),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
                GhostButton(
                    text = stringResource(R.string.phoneCatalogue_applyAllClips),
                    onClick = onApplyAll,
                    enabled = hasActiveLinks,
                    height = 30.dp,
                )
            }
        }

        intensitySlot?.invoke()

        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = if (fillHeight) {
                Modifier.fillMaxWidth().weight(1f)
            } else {
                Modifier.fillMaxWidth().heightIn(min = 164.dp, max = gridMaxHeight)
            },
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "filter-none") {
                NoneFilterCard(
                    selected = !hasActiveLinks,
                    enabled = selectedClip != null && hasActiveLinks,
                    onClick = onClearAll,
                )
            }
            items(ordered, key = { it.id }) { pkg ->
                val isSelected = pkg.id in appliedIds
                val isFocused = focusedFilterId == pkg.id
                LiveFilterThumbnailCard(
                    pkg = pkg,
                    baseFrame = baseFrame,
                    selected = isSelected,
                    focused = isFocused,
                    enabled = enabled,
                    onClick = { onPickFilter(pkg) },
                )
            }
        }
    }
}

@Composable
private fun NoneFilterCard(
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(0.75f)
            .clip(shape)
            .background(ConcatColors.raised)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) ConcatColors.accent else ConcatColors.line,
                shape = shape,
            )
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        val glyphColor = if (selected) ConcatColors.accent else ConcatColors.fgMuted
        ComposeCanvas(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 14.dp)
                .size(26.dp),
        ) {
            val r = size.minDimension * 0.42f
            val stroke = 2.dp.toPx()
            drawCircle(color = glyphColor, radius = r, style = Stroke(width = stroke))
            val d = r * 0.707f
            drawLine(
                color = glyphColor,
                start = Offset(center.x - d, center.y + d),
                end = Offset(center.x + d, center.y - d),
                strokeWidth = stroke,
            )
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.phoneCommon_none),
                style = ConcatType.caption.copy(fontSize = 10.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                color = if (selected) ConcatColors.accent else ConcatColors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LiveFilterThumbnailCard(
    pkg: PackageInfo,
    baseFrame: Pair<String, Bitmap>?,
    selected: Boolean,
    focused: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val baseKey = baseFrame?.first
    val baseBitmap = baseFrame?.second
    val preview by produceState<Bitmap?>(
        initialValue = if (baseKey != null) FilterThumbCache.peekFiltered(baseKey, pkg.id) ?: baseBitmap else null,
        key1 = baseKey,
        key2 = pkg.id,
    ) {
        if (baseKey != null && baseBitmap != null) {
            value = FilterThumbCache.peekFiltered(baseKey, pkg.id)
                ?: FilterThumbCache.renderFiltered(baseKey, baseBitmap, pkg.id)
        }
    }

    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(0.75f)
            .clip(shape)
            .background(ConcatColors.well)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) ConcatColors.accent else ConcatColors.line,
                shape = shape,
            )
            .alpha(if (enabled) 1f else 0.48f)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        if (preview != null) {
            Image(
                bitmap = preview!!.asImageBitmap(),
                contentDescription = pkg.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Bottom dark scrim for CapCut-style crisp white filter name readability
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.84f)),
                    ),
                )
                .padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = pkg.name,
                style = ConcatType.caption.copy(
                    fontSize = 10.sp,
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) ConcatColors.accent else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }

        if (selected) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(ConcatColors.accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ConcatIcons.Check,
                    contentDescription = null,
                    tint = ConcatColors.onAccent,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}
