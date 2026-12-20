// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

package app.concat.editor.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import java.io.File
import java.io.FileOutputStream

/** Category of built-in offline stock overlay graphics. */
enum class StockCategory { All, Basic, Frame, Gradient, Ui, Cinema }

/** One built-in HD stock overlay rendered cleanly to PNG on demand. */
data class StockOverlayItem(
    val id: String,
    val name: String,
    val category: StockCategory,
    val width: Int = 1080,
    val height: Int = 720,
    val initialScale: Double = 0.72,
    val previewColorA: Color,
    val previewColorB: Color = previewColorA,
)

/** 24 practical offline stock overlays starting with Solid Black & Solid White rectangles. */
val STOCK_OVERLAYS: List<StockOverlayItem> = listOf(
    StockOverlayItem("solid_black", "Hitam Persegi", StockCategory.Basic, 1080, 720, 0.68, Color(0xFF050505)),
    StockOverlayItem("solid_white", "Putih Persegi", StockCategory.Basic, 1080, 720, 0.68, Color(0xFFFAFAFA)),
    StockOverlayItem("solid_charcoal", "Abu Gelap", StockCategory.Basic, 1080, 720, 0.68, Color(0xFF262A30)),
    StockOverlayItem("solid_cream", "Krem Estetik", StockCategory.Basic, 1080, 720, 0.68, Color(0xFFF3EAD8)),
    StockOverlayItem("solid_navy", "Biru Midnight", StockCategory.Basic, 1080, 720, 0.68, Color(0xFF101D36)),
    StockOverlayItem("solid_crimson", "Merah Marun", StockCategory.Basic, 1080, 720, 0.68, Color(0xFF7A1624)),
    StockOverlayItem("letterbox_235", "Letterbox 2.35:1", StockCategory.Cinema, 1920, 1080, 1.0, Color(0xFF0A0A0A), Color(0xFF3A3F4A)),
    StockOverlayItem("grad_bottom_dark", "Gradasi Bawah", StockCategory.Gradient, 1080, 1080, 1.0, Color.Transparent, Color(0xDD000000)),
    StockOverlayItem("grad_top_dark", "Gradasi Atas", StockCategory.Gradient, 1080, 1080, 1.0, Color(0xDD000000), Color.Transparent),
    StockOverlayItem("frame_polaroid", "Bingkai Polaroid", StockCategory.Frame, 1080, 1320, 0.85, Color(0xFFF8F6F2), Color(0xFF22262E)),
    StockOverlayItem("frame_film35", "Bingkai Film 35mm", StockCategory.Cinema, 1920, 1080, 1.0, Color(0xFF121212), Color(0xFF3E4450)),
    StockOverlayItem("rec_viewfinder", "REC Viewfinder", StockCategory.Cinema, 1920, 1080, 1.0, Color(0xFFE53935), Color(0xFFFFFFFF)),
    StockOverlayItem("frame_neon_cyan", "Bingkai Neon Cyan", StockCategory.Frame, 1080, 1080, 0.88, Color(0xFF00F0FF), Color(0xFF0B1C26)),
    StockOverlayItem("frame_gold", "Bingkai Emas", StockCategory.Frame, 1080, 1080, 0.88, Color(0xFFE8C16F), Color(0xFF2A2112)),
    StockOverlayItem("glass_card", "Kartu Kaca", StockCategory.Ui, 1080, 620, 0.72, Color(0x99FFFFFF), Color(0x33FFFFFF)),
    StockOverlayItem("lower_third_pro", "Lower Third Pro", StockCategory.Ui, 1440, 320, 0.82, Color(0xDD141821), Color(0xFF38BDF8)),
    StockOverlayItem("breaking_bar", "Strip Berita", StockCategory.Ui, 1600, 260, 0.90, Color(0xFFD91E2A), Color(0xFFF5F5F5)),
    StockOverlayItem("glass_pill", "Badge Pil Kaca", StockCategory.Ui, 900, 260, 0.56, Color(0xCC1B202C), Color(0x99FFFFFF)),
    StockOverlayItem("soft_vignette", "Vignette Lembut", StockCategory.Cinema, 1920, 1080, 1.0, Color(0x00000000), Color(0xDD000000)),
    StockOverlayItem("grid_3x3", "Grid 3×3", StockCategory.Cinema, 1920, 1080, 1.0, Color(0x66FFFFFF), Color(0xFF1C2029)),
    StockOverlayItem("vintage_paper", "Bingkai Kertas", StockCategory.Frame, 1080, 1080, 0.88, Color(0xFFEDE3CE), Color(0xFFB5A486)),
    StockOverlayItem("grad_sunset", "Gradasi Sunset", StockCategory.Gradient, 1080, 720, 0.72, Color(0xFFFF6B35), Color(0xFF7B2CBF)),
    StockOverlayItem("grad_cyber", "Gradasi Cyber", StockCategory.Gradient, 1080, 720, 0.72, Color(0xFF00D2FF), Color(0xFFFF0080)),
    StockOverlayItem("split_divider", "Garis Split Screen", StockCategory.Ui, 1920, 1080, 1.0, Color(0xFFFFFFFF), Color(0xFF1A1E26)),
)

/** Renders [item] to a crisp PNG file inside [dir] (reusing it if already rendered). */
fun renderStockOverlayPng(dir: File, item: StockOverlayItem): File {
    dir.mkdirs()
    val outFile = File(dir, "stock_${item.id}.png")
    if (outFile.isFile && outFile.length() > 128L) return outFile

    val w = item.width
    val h = item.height
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    when (item.id) {
        "solid_black" -> c.drawColor(AndroidColor.rgb(5, 5, 5))
        "solid_white" -> c.drawColor(AndroidColor.rgb(252, 252, 252))
        "solid_charcoal" -> c.drawColor(AndroidColor.rgb(38, 42, 48))
        "solid_cream" -> c.drawColor(AndroidColor.rgb(243, 234, 216))
        "solid_navy" -> c.drawColor(AndroidColor.rgb(16, 29, 54))
        "solid_crimson" -> c.drawColor(AndroidColor.rgb(122, 22, 36))
        "letterbox_235" -> {
            p.color = AndroidColor.BLACK
            val bar = h * 0.125f
            c.drawRect(0f, 0f, w.toFloat(), bar, p)
            c.drawRect(0f, h - bar, w.toFloat(), h.toFloat(), p)
        }
        "grad_bottom_dark" -> {
            p.shader = LinearGradient(0f, h * 0.35f, 0f, h.toFloat(), AndroidColor.TRANSPARENT, AndroidColor.argb(235, 0, 0, 0), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        "grad_top_dark" -> {
            p.shader = LinearGradient(0f, 0f, 0f, h * 0.65f, AndroidColor.argb(235, 0, 0, 0), AndroidColor.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        "frame_polaroid" -> {
            c.drawColor(AndroidColor.rgb(249, 247, 242))
            c.drawRect(w * 0.075f, h * 0.065f, w * 0.925f, h * 0.78f, clear)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 6f
            p.color = AndroidColor.argb(45, 0, 0, 0)
            c.drawRect(w * 0.075f, h * 0.065f, w * 0.925f, h * 0.78f, p)
        }
        "frame_film35" -> {
            p.color = AndroidColor.rgb(14, 14, 14)
            val bar = h * 0.13f
            c.drawRect(0f, 0f, w.toFloat(), bar, p)
            c.drawRect(0f, h - bar, w.toFloat(), h.toFloat(), p)
            val holeW = w * 0.036f
            val holeH = bar * 0.50f
            val step = w / 16f
            for (i in 0 until 16) {
                val x = i * step + (step - holeW) * 0.5f
                c.drawRoundRect(RectF(x, bar * 0.25f, x + holeW, bar * 0.25f + holeH), 10f, 10f, clear)
                c.drawRoundRect(RectF(x, h - bar + bar * 0.25f, x + holeW, h - bar + bar * 0.25f + holeH), 10f, 10f, clear)
            }
        }
        "rec_viewfinder" -> {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 10f
            p.color = AndroidColor.argb(225, 255, 255, 255)
            val m = 72f
            val len = 110f
            // 4 corner brackets
            c.drawLine(m, m, m + len, m, p); c.drawLine(m, m, m, m + len, p)
            c.drawLine(w - m, m, w - m - len, m, p); c.drawLine(w - m, m, w - m, m + len, p)
            c.drawLine(m, h - m, m + len, h - m, p); c.drawLine(m, h - m, m, h - m - len, p)
            c.drawLine(w - m, h - m, w - m - len, h - m, p); c.drawLine(w - m, h - m, w - m, h - m - len, p)
            // Center crosshair
            c.drawLine(w * 0.5f - 28f, h * 0.5f, w * 0.5f + 28f, h * 0.5f, p)
            c.drawLine(w * 0.5f, h * 0.5f - 28f, w * 0.5f, h * 0.5f + 28f, p)
            // Red REC dot & text
            p.style = Paint.Style.FILL
            p.color = AndroidColor.rgb(235, 45, 45)
            c.drawCircle(m + 46f, m + 56f, 22f, p)
            p.color = AndroidColor.WHITE
            p.textSize = 48f
            p.isFakeBoldText = true
            c.drawText("REC", m + 82f, m + 73f, p)
        }
        "frame_neon_cyan" -> {
            p.style = Paint.Style.STROKE
            val pad = 54f
            val rect = RectF(pad, pad, w - pad, h - pad)
            p.color = AndroidColor.argb(90, 0, 240, 255)
            p.strokeWidth = 36f
            c.drawRoundRect(rect, 36f, 36f, p)
            p.color = AndroidColor.argb(235, 0, 240, 255)
            p.strokeWidth = 12f
            c.drawRoundRect(rect, 36f, 36f, p)
            p.color = AndroidColor.WHITE
            p.strokeWidth = 4f
            c.drawRoundRect(rect, 36f, 36f, p)
        }
        "frame_gold" -> {
            p.style = Paint.Style.STROKE
            p.color = AndroidColor.rgb(228, 189, 102)
            p.strokeWidth = 16f
            c.drawRect(44f, 44f, w - 44f, h - 44f, p)
            p.strokeWidth = 5f
            c.drawRect(74f, 74f, w - 74f, h - 74f, p)
        }
        "glass_card" -> {
            val rect = RectF(24f, 24f, w - 24f, h - 24f)
            p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), AndroidColor.argb(145, 255, 255, 255), AndroidColor.argb(65, 220, 235, 255), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, 56f, 56f, p)
            p.shader = null
            p.style = Paint.Style.STROKE
            p.strokeWidth = 6f
            p.color = AndroidColor.argb(190, 255, 255, 255)
            c.drawRoundRect(rect, 56f, 56f, p)
        }
        "lower_third_pro" -> {
            val rect = RectF(20f, 30f, w - 20f, h - 30f)
            p.color = AndroidColor.argb(225, 18, 22, 32)
            c.drawRoundRect(rect, 28f, 28f, p)
            p.color = AndroidColor.rgb(56, 189, 248)
            c.drawRoundRect(RectF(20f, 30f, 52f, h - 30f), 20f, 20f, p)
        }
        "breaking_bar" -> {
            p.color = AndroidColor.rgb(217, 30, 42)
            c.drawRect(0f, 20f, w * 0.28f, h - 20f, p)
            p.color = AndroidColor.argb(242, 245, 245, 248)
            c.drawRect(w * 0.28f, 20f, w.toFloat(), h - 20f, p)
        }
        "glass_pill" -> {
            val rect = RectF(16f, 16f, w - 16f, h - 16f)
            p.color = AndroidColor.argb(195, 22, 26, 36)
            c.drawRoundRect(rect, h * 0.5f, h * 0.5f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 6f
            p.color = AndroidColor.argb(165, 255, 255, 255)
            c.drawRoundRect(rect, h * 0.5f, h * 0.5f, p)
        }
        "soft_vignette" -> {
            val r = maxOf(w, h) * 0.72f
            p.shader = RadialGradient(w * 0.5f, h * 0.5f, r, intArrayOf(AndroidColor.TRANSPARENT, AndroidColor.argb(30, 0, 0, 0), AndroidColor.argb(225, 0, 0, 0)), floatArrayOf(0.35f, 0.68f, 1.0f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        "grid_3x3" -> {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4f
            p.color = AndroidColor.argb(135, 255, 255, 255)
            c.drawLine(w / 3f, 0f, w / 3f, h.toFloat(), p)
            c.drawLine(w * 2f / 3f, 0f, w * 2f / 3f, h.toFloat(), p)
            c.drawLine(0f, h / 3f, w.toFloat(), h / 3f, p)
            c.drawLine(0f, h * 2f / 3f, w.toFloat(), h * 2f / 3f, p)
        }
        "vintage_paper" -> {
            c.drawColor(AndroidColor.rgb(237, 227, 206))
            c.drawRoundRect(RectF(w * 0.08f, h * 0.08f, w * 0.92f, h * 0.92f), 18f, 18f, clear)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 8f
            p.color = AndroidColor.rgb(168, 146, 112)
            c.drawRoundRect(RectF(w * 0.08f, h * 0.08f, w * 0.92f, h * 0.92f), 18f, 18f, p)
        }
        "grad_sunset" -> {
            p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(AndroidColor.rgb(255, 107, 53), AndroidColor.rgb(247, 37, 133), AndroidColor.rgb(114, 9, 183)), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        "grad_cyber" -> {
            p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(AndroidColor.rgb(0, 210, 255), AndroidColor.rgb(58, 123, 213), AndroidColor.rgb(255, 0, 128)), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        "split_divider" -> {
            p.color = AndroidColor.WHITE
            val thick = 14f
            c.drawRect(w * 0.5f - thick * 0.5f, 0f, w * 0.5f + thick * 0.5f, h.toFloat(), p)
        }
    }

    FileOutputStream(outFile).use { stream ->
        bmp.compress(Bitmap.CompressFormat.PNG, 95, stream)
    }
    bmp.recycle()
    return outFile
}

/**
 * Overlay picker panel: choose from Gallery OR tap any of 24 built-in offline stock overlays
 * (starting with Solid Black & Solid White rectangles, all rotatable & resizable right on preview).
 */
@Composable
fun StockOverlayPanel(
    onPickGallery: () -> Unit,
    onPickStock: (StockOverlayItem) -> Unit,
    onClose: () -> Unit,
) {
    var category by remember { mutableStateOf(StockCategory.All) }
    val filtered = remember(category) {
        if (category == StockCategory.All) STOCK_OVERLAYS else STOCK_OVERLAYS.filter { it.category == category }
    }
    val categories = listOf(
        StockCategory.All to R.string.common_all,
        StockCategory.Basic to R.string.stockOverlay_catBasic,
        StockCategory.Frame to R.string.stockOverlay_catFrame,
        StockCategory.Gradient to R.string.stockOverlay_catGradient,
        StockCategory.Ui to R.string.stockOverlay_catUi,
        StockCategory.Cinema to R.string.stockOverlay_catCinema,
    )

    ToolPanel(stringResource(R.string.phoneEditor_overlay), onClose = onClose, onConfirm = onClose) {
        AccentButton(
            text = stringResource(R.string.stockOverlay_pickGallery),
            onClick = {
                onClose()
                onPickGallery()
            },
            icon = ConcatIcons.Image,
            modifier = Modifier.fillMaxWidth(),
            height = 38.dp,
        )
        PanelLabel(stringResource(R.string.stockOverlay_hint))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            for ((cat, labelRes) in categories) {
                ChoiceChip(stringResource(labelRes), selected = category == cat, onClick = { category = cat })
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            items(filtered, key = { it.id }) { item ->
                Column(
                    Modifier
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(ConcatColors.raised)
                        .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.sm))
                        .clickable {
                            onPickStock(item)
                            onClose()
                        }
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(1.35f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF1A1E26)),
                    ) {
                        StockPreviewGraphic(item, Modifier.fillMaxSize())
                    }
                    Text(
                        item.name,
                        style = ConcatType.caption,
                        color = ConcatColors.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun StockPreviewGraphic(item: StockOverlayItem, modifier: Modifier) {
    ComposeCanvas(modifier) {
        when (item.id) {
            "solid_black", "solid_white", "solid_charcoal", "solid_cream", "solid_navy", "solid_crimson" -> {
                drawRect(item.previewColorA)
            }
            "letterbox_235" -> {
                drawRect(Color(0xFF3A4150))
                val bar = size.height * 0.22f
                drawRect(Color.Black, Offset.Zero, Size(size.width, bar))
                drawRect(Color.Black, Offset(0f, size.height - bar), Size(size.width, bar))
            }
            "grad_bottom_dark", "grad_top_dark", "grad_sunset", "grad_cyber" -> {
                drawRect(Brush.verticalGradient(listOf(item.previewColorA, item.previewColorB)))
            }
            "frame_polaroid", "frame_gold", "frame_neon_cyan", "vintage_paper" -> {
                drawRect(Color(0xFF2B3240))
                drawRoundRect(
                    color = item.previewColorA,
                    topLeft = Offset(4f, 4f),
                    size = Size(size.width - 8f, size.height - 8f),
                    cornerRadius = CornerRadius(4f, 4f),
                    style = Stroke(width = 6f),
                )
            }
            "frame_film35" -> {
                drawRect(Color(0xFF3A4150))
                val bar = size.height * 0.24f
                drawRect(Color.Black, Offset.Zero, Size(size.width, bar))
                drawRect(Color.Black, Offset(0f, size.height - bar), Size(size.width, bar))
                for (i in 0..4) {
                    val x = size.width * (0.1f + i * 0.2f)
                    drawRect(Color.White.copy(alpha = 0.7f), Offset(x, bar * 0.3f), Size(4f, bar * 0.4f))
                    drawRect(Color.White.copy(alpha = 0.7f), Offset(x, size.height - bar * 0.7f), Size(4f, bar * 0.4f))
                }
            }
            "rec_viewfinder" -> {
                drawRect(Color(0xFF252A34))
                drawCircle(Color(0xFFE53935), radius = 4.5f, center = Offset(14f, 14f))
                drawRect(Color.White.copy(alpha = 0.85f), Offset(6f, 6f), Size(size.width - 12f, size.height - 12f), style = Stroke(2f))
            }
            "glass_card", "glass_pill" -> {
                drawRoundRect(
                    color = item.previewColorA.copy(alpha = 0.45f),
                    topLeft = Offset(8f, 10f),
                    size = Size(size.width - 16f, size.height - 20f),
                    cornerRadius = CornerRadius(14f, 14f),
                )
            }
            "lower_third_pro", "breaking_bar" -> {
                drawRect(Color(0xFF252A34))
                drawRect(item.previewColorA, Offset(4f, size.height * 0.62f), Size(size.width - 8f, size.height * 0.28f))
                drawRect(item.previewColorB, Offset(4f, size.height * 0.62f), Size(size.width * 0.22f, size.height * 0.28f))
            }
            "soft_vignette" -> {
                drawRect(Brush.radialGradient(listOf(Color(0xFF4B5563), Color.Black)))
            }
            "grid_3x3" -> {
                drawRect(Color(0xFF252A34))
                drawLine(Color.White.copy(alpha = 0.6f), Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), 1f)
                drawLine(Color.White.copy(alpha = 0.6f), Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), 1f)
                drawLine(Color.White.copy(alpha = 0.6f), Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), 1f)
                drawLine(Color.White.copy(alpha = 0.6f), Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), 1f)
            }
            "split_divider" -> {
                drawRect(Color(0xFF252A34))
                drawLine(Color.White, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), 2.5f)
            }
        }
    }
}
