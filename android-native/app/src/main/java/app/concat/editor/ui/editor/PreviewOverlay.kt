// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipBounds
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.Motion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

/** A picture's placement as concat-doc keeps it: scale, offsets as fractions of the frame, clockwise degrees. */
data class Placement(val scale: Double, val offsetX: Double, val offsetY: Double, val rotation: Double) {
    companion object {
        fun of(clip: Clip) = Placement(clip.scale, clip.offsetX, clip.offsetY, clip.rotation)

        fun of(clip: Clip, position: Double): Placement {
            if (!clip.hasKeyframes || clip.duration <= 1e-6) return of(clip)
            val at = ((position - clip.start) / clip.duration).coerceIn(0.0, 1.0)
            return Placement(
                scale = clip.valueAt("scale", at, clip.scale),
                offsetX = clip.valueAt("offsetX", at, clip.offsetX),
                offsetY = clip.valueAt("offsetY", at, clip.offsetY),
                rotation = clip.valueAt("rotation", at, clip.rotation),
            )
        }
    }
}

/** Editable live state of a clip's active top mask. */
private data class MaskPlacement(
    val shape: String,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val scale: Double,
    val rotation: Double,
    val roundness: Double,
) {
    companion object {
        fun from(mask: JSONObject): MaskPlacement? {
            val src = mask.optJSONObject("source") ?: return null
            val shape = src.optString("shape").ifEmpty { return null }
            fun JSONObject?.num(k: String, d: Double) = this?.optDouble(k, d)?.takeIf { !it.isNaN() } ?: d
            return MaskPlacement(
                shape = shape,
                x = mask.num("x", 0.0),
                y = mask.num("y", 0.0),
                width = src.num("width", 0.66),
                height = src.num("height", 0.66),
                scale = mask.num("scale", 1.0),
                rotation = mask.num("rotation", 0.0),
                roundness = src.num("roundness", 0.0),
            )
        }
    }

    fun applyTo(masks: List<JSONObject>): JSONArray {
        val out = JSONArray()
        val base = masks.firstOrNull()?.let { JSONObject(it.toString()) } ?: JSONObject()
        val src = (base.optJSONObject("source")?.let { JSONObject(it.toString()) } ?: JSONObject())
            .put("kind", "shape")
            .put("shape", shape)
            .put("width", width.coerceIn(0.05, 2.0))
            .put("height", height.coerceIn(0.05, 2.0))
            .put("roundness", roundness.coerceIn(0.0, 1.0))
        base.put("source", src)
            .put("x", x.coerceIn(-1.0, 1.0))
            .put("y", y.coerceIn(-1.0, 1.0))
            .put("scale", scale.coerceIn(0.1, 3.0))
            .put("rotation", normaliseDeg(rotation))
        out.put(base)
        for (i in 1 until masks.size) out.put(masks[i])
        return out
    }
}

private fun normaliseDeg(deg: Double): Double {
    var r = deg % 360.0
    if (r > 180.0) r -= 360.0
    if (r <= -180.0) r += 360.0
    return r
}

/**
 * A clip's box on the frame, in pixels of it: centre, size, and turn.
 * [anchor] is the clip's own position, which a gesture moves and turns it
 * about; it is the box's centre but for a title aligned to an edge, whose
 * block the painter lays beside its position.
 */
private class Box(val centre: Offset, val width: Float, val height: Float, val degrees: Float, val anchor: Offset = centre) {
    fun contains(point: Offset, slack: Float = 0f): Boolean {
        val local = unrotate(point)
        return abs(local.x) <= width / 2 + slack && abs(local.y) <= height / 2 + slack
    }

    /** [point] in the box's own frame, its centre the origin. */
    fun unrotate(point: Offset): Offset {
        val d = point - centre
        val r = -degrees * PI.toFloat() / 180f
        return Offset(d.x * cos(r) - d.y * sin(r), d.x * sin(r) + d.y * cos(r))
    }

    fun localPoint(lx: Float, ly: Float): Offset {
        val r = degrees * PI.toFloat() / 180f
        return centre + Offset(lx * cos(r) - ly * sin(r), lx * sin(r) + ly * cos(r))
    }

    fun corner(sx: Float, sy: Float): Offset = localPoint(sx * width / 2, sy * height / 2)

    val corners get() = listOf(corner(-1f, -1f), corner(1f, -1f), corner(1f, 1f), corner(-1f, 1f))
}

private fun maskBoxOf(mp: MaskPlacement, frame: Size): Box {
    val shortSide = min(frame.width, frame.height)
    val cx = frame.width / 2f + (mp.x * frame.width).toFloat()
    val cy = frame.height / 2f + (mp.y * frame.height).toFloat()
    val w = max(24f, (mp.width * shortSide * mp.scale).toFloat())
    val h = max(24f, (mp.height * shortSide * mp.scale).toFloat())
    return Box(Offset(cx, cy), w, h, mp.rotation.toFloat())
}

/**
 * Where [clip] is drawn on a [frame]-sized picture at [placement]: a title's
 * or shape's block as the engine painted it ([bounds], from `clips.bounds`),
 * a reading of its style until that comes, and a picture fitted to the
 * frame (by its own aspect when the probe found one).
 */
private fun boxOf(view: ProjectView, clip: Clip, placement: Placement, frame: Size, bounds: Map<String, ClipBounds>): Box {
    val centre = Offset(
        frame.width / 2f + (placement.offsetX * frame.width).toFloat(),
        frame.height / 2f + (placement.offsetY * frame.height).toFloat(),
    )
    val scale = placement.scale.toFloat()
    val turn = placement.rotation.toFloat()
    val painted = bounds[clip.id]?.takeIf { clip.kind == ClipKind.Text || clip.kind == ClipKind.Shape }
    if (painted != null) {
        // The block's offset is canvas pixels: it scales and turns with the clip.
        val px = (painted.offsetX * frame.width).toFloat() * scale
        val py = (painted.offsetY * frame.height).toFloat() * scale
        val r = turn * PI.toFloat() / 180f
        val shift = Offset(px * cos(r) - py * sin(r), px * sin(r) + py * cos(r))
        return Box(
            centre + shift,
            (painted.width * frame.width).toFloat() * scale,
            (painted.height * frame.height).toFloat() * scale,
            turn,
            anchor = centre,
        )
    }
    if (clip.kind == ClipKind.Text) {
        val style = clip.text
        val font = ((style?.optDouble("fontSize", 0.09) ?: 0.09).toFloat() * frame.height * scale).coerceAtLeast(6f)
        val lines = (style?.optString("content") ?: clip.name).lines().ifEmpty { listOf("") }
        val longest = lines.maxOf { it.length }.coerceAtLeast(1)
        val pad = font * 0.3f
        return Box(centre, longest * font * 0.5f + pad * 2, lines.size * font * 1.2f + pad * 2, turn)
    }
    if (clip.kind == ClipKind.Shape) {
        // Until it is painted: a figure's default size, a third of the frame's height.
        val side = 0.35f * frame.height * scale
        return Box(centre, side, side, turn)
    }
    val media = view.mediaOf(clip)
    val aspect = if (media != null && media.width > 0 && media.height > 0) media.width.toFloat() / media.height else frame.width / frame.height
    val fitted = if (aspect > frame.width / frame.height) Size(frame.width, frame.width / aspect) else Size(frame.height * aspect, frame.height)
    return Box(centre, fitted.width * scale, fitted.height * scale, turn)
}

private enum class Grip { None, Body, Corner }
private enum class MaskGrip { None, Body, WidthRight, HeightBottom, ScaleCorner, RotateStem }

/**
 * Editing on the preview: tap a title, picture or overlay to select it;
 * one finger drags it, two pinch and turn it, a corner handle scales and
 * turns it about its centre. When [maskEditing] is true and the selected
 * clip has a mask, interactive mask handles let the user drag to move,
 * pull right/bottom handles to resize width/height, pull the corner to
 * scale, or pull the top stem (or pinch/twist with two fingers) to rotate.
 */
@Composable
fun PreviewOverlay(
    view: ProjectView,
    position: Double,
    selected: String?,
    mainTrackId: String?,
    bounds: Map<String, ClipBounds>,
    onSelect: (String?) -> Unit,
    onCommit: (clipId: String, placement: Placement) -> Unit,
    onEditText: (clipId: String) -> Unit,
    modifier: Modifier = Modifier,
    maskEditing: Boolean = false,
    onCommitMask: (clipId: String, masks: JSONArray) -> Unit = { _, _ -> },
) {
    val haptics = LocalHapticFeedback.current
    var live by remember { mutableStateOf<Pair<String, Placement>?>(null) }
    var liveMask by remember { mutableStateOf<Pair<String, MaskPlacement>?>(null) }
    var guides by remember { mutableStateOf(Pair(false, false)) }
    var moving by remember { mutableStateOf(false) }
    val currentView by rememberUpdatedState(view)
    val currentBounds by rememberUpdatedState(bounds)
    val currentPosition by rememberUpdatedState(position)
    val currentSelected by rememberUpdatedState(selected)
    val currentMaskEditing by rememberUpdatedState(maskEditing)
    val select by rememberUpdatedState(onSelect)
    val commit by rememberUpdatedState(onCommit)
    val commitMask by rememberUpdatedState(onCommitMask)
    val editText by rememberUpdatedState(onEditText)
    val rotateGlyph = rememberVectorPainter(ConcatIcons.Rotate)
    val appear = remember { Animatable(0f) }
    LaunchedEffect(selected) {
        appear.snapTo(0f)
        if (selected != null) appear.animateTo(1f, Motion.tweenShort())
    }
    // The document caught up with what was drawn: let the live copy go.
    val committed = view.clip(live?.first)?.let { Placement.of(it, position) }
    LaunchedEffect(committed) { if (!moving) live = null }
    val committedMask = view.clip(liveMask?.first)?.masks?.firstOrNull()?.toString()
    LaunchedEffect(committedMask, maskEditing) { if (!moving) liveMask = null }

    fun visible(clips: List<Clip>, at: Double) = clips.filter { it.placeable && at >= it.start && at < it.end }

    /** What a tap at [point] lands on: titles and overlays first, the main track's picture last. */
    fun hitTest(point: Offset, frame: Size): Clip? {
        val v = currentView
        val order = v.tracks.map { it.id }
        return visible(v.clips, currentPosition)
            .sortedWith(
                compareByDescending<Clip> { it.trackId != mainTrackId }
                    .thenByDescending { it.kind == ClipKind.Text }
                    .thenByDescending { order.indexOf(it.trackId) },
            )
            .firstOrNull { boxOf(v, it, Placement.of(it, currentPosition), frame, currentBounds).contains(point, 8f) }
    }

    var lastTap by remember { mutableStateOf(Pair("", 0L)) }

    Canvas(
        modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val frame = Size(size.width.toFloat(), size.height.toFloat())
                val v = currentView
                val chosen = v.clip(currentSelected)?.takeIf { it.placeable && currentPosition >= it.start && currentPosition < it.end }
                val handleReach = 26.dp.toPx()
                val stemLen = 30.dp.toPx()

                // --- Interactive Mask Editing Mode ---
                val activeMask = if (currentMaskEditing && chosen != null) {
                    liveMask?.takeIf { it.first == chosen.id }?.second ?: chosen.masks.firstOrNull()?.let(MaskPlacement::from)
                } else null
                if (activeMask != null && chosen != null) {
                    val mBox = maskBoxOf(activeMask, frame)
                    val rotateHandle = mBox.localPoint(0f, -mBox.height / 2f - stemLen)
                    val rightHandle = mBox.localPoint(mBox.width / 2f, 0f)
                    val bottomHandle = mBox.localPoint(0f, mBox.height / 2f)
                    val cornerHandle = mBox.corner(1f, 1f)
                    val mGrip = when {
                        (rotateHandle - down.position).getDistance() < handleReach -> MaskGrip.RotateStem
                        activeMask.shape != "linear" && activeMask.shape != "mirror" && (rightHandle - down.position).getDistance() < handleReach -> MaskGrip.WidthRight
                        activeMask.shape != "linear" && (bottomHandle - down.position).getDistance() < handleReach -> MaskGrip.HeightBottom
                        activeMask.shape != "linear" && (cornerHandle - down.position).getDistance() < handleReach -> MaskGrip.ScaleCorner
                        else -> MaskGrip.Body
                    }
                    down.consume()
                    val startMp: MaskPlacement = activeMask
                    var nowMp: MaskPlacement = startMp
                    val startCentre = mBox.centre
                    val grabbed = down.position - startCentre
                    var travelled = 0f
                    var twoFingers = false
                    val snapPx = 8.dp.toPx()
                    var snapped = Pair(false, false)
                    val shortSide = max(1f, min(frame.width, frame.height))
                    moving = true
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size > 1) twoFingers = true
                        var nextX = nowMp.x
                        var nextY = nowMp.y
                        var nextW = nowMp.width
                        var nextH = nowMp.height
                        var nextScale = nowMp.scale
                        var nextRot = nowMp.rotation

                        if (pressed.size > 1) {
                            nextScale = (nowMp.scale * event.calculateZoom()).coerceIn(0.1, 3.0)
                            nextRot = normaliseDeg(nowMp.rotation + event.calculateRotation())
                            val pan = event.calculatePan()
                            nextX = (nowMp.x + pan.x / frame.width).coerceIn(-0.9, 0.9)
                            nextY = (nowMp.y + pan.y / frame.height).coerceIn(-0.9, 0.9)
                            travelled += pan.getDistance() + 18f
                        } else {
                            val change = event.changes.firstOrNull { it.id == down.id } ?: pressed.first()
                            travelled = max(travelled, (change.position - down.position).getDistance())
                            when (mGrip) {
                                MaskGrip.RotateStem -> {
                                    val v0 = change.position - startCentre
                                    var deg = atan2(v0.y, v0.x) * 180.0 / PI + 90.0
                                    deg = normaliseDeg(deg)
                                    val step45 = (deg / 45.0).roundToInt() * 45.0
                                    if (abs(deg - step45) < 4.5) deg = step45
                                    nextRot = normaliseDeg(deg)
                                }
                                MaskGrip.WidthRight -> {
                                    val local = mBox.unrotate(change.position)
                                    val desiredPx = max(20f, abs(local.x) * 2f)
                                    nextW = (desiredPx / (shortSide * startMp.scale)).coerceIn(0.05, 2.0)
                                }
                                MaskGrip.HeightBottom -> {
                                    val local = mBox.unrotate(change.position)
                                    val desiredPx = max(20f, abs(local.y) * 2f)
                                    nextH = (desiredPx / (shortSide * startMp.scale)).coerceIn(0.05, 2.0)
                                }
                                MaskGrip.ScaleCorner -> {
                                    val from = down.position - startCentre
                                    val to = change.position - startCentre
                                    nextScale = (startMp.scale * to.getDistance() / max(1f, from.getDistance())).coerceIn(0.1, 3.0)
                                    var deg = startMp.rotation + (atan2(to.y, to.x) - atan2(from.y, from.x)) * 180.0 / PI
                                    deg = normaliseDeg(deg)
                                    val step45 = (deg / 45.0).roundToInt() * 45.0
                                    if (abs(deg - step45) < 4.0) deg = step45
                                    nextRot = normaliseDeg(deg)
                                }
                                else -> {
                                    var centre = change.position - grabbed
                                    val snapX = abs(centre.x - frame.width / 2f) < snapPx
                                    val snapY = abs(centre.y - frame.height / 2f) < snapPx
                                    if (snapX) centre = Offset(frame.width / 2f, centre.y)
                                    if (snapY) centre = Offset(centre.x, frame.height / 2f)
                                    if ((snapX && !snapped.first) || (snapY && !snapped.second)) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    snapped = Pair(snapX, snapY)
                                    nextX = ((centre.x - frame.width / 2f) / frame.width).toDouble().coerceIn(-0.9, 0.9)
                                    nextY = ((centre.y - frame.height / 2f) / frame.height).toDouble().coerceIn(-0.9, 0.9)
                                }
                            }
                        }

                        if (twoFingers) {
                            val step45 = (nextRot / 45.0).roundToInt() * 45.0
                            if (abs(nextRot - step45) < 4.0) nextRot = normaliseDeg(step45)
                        }

                        nowMp = startMp.copy(
                            x = nextX,
                            y = nextY,
                            width = nextW,
                            height = nextH,
                            scale = nextScale,
                            rotation = nextRot,
                        )
                        if (travelled > viewConfiguration.touchSlop * 0.5f) {
                            liveMask = chosen.id to nowMp
                            guides = snapped
                        }
                        event.changes.forEach { it.consume() }
                    }
                    moving = false
                    guides = Pair(false, false)
                    if (travelled > viewConfiguration.touchSlop * 0.5f) {
                        liveMask = chosen.id to nowMp
                        commitMask(chosen.id, nowMp.applyTo(chosen.masks))
                    }
                    return@awaitEachGesture
                }

                // --- Standard Clip Placement Mode ---
                var grip = Grip.None
                var target: Clip? = null
                val hit = hitTest(down.position, frame)
                val over = hit?.takeIf { it.id != chosen?.id && it.trackId != mainTrackId }
                if (chosen != null) {
                    val box = boxOf(v, chosen, live?.takeIf { it.first == chosen.id }?.second ?: Placement.of(chosen, currentPosition), frame, currentBounds)
                    when {
                        box.corners.any { (it - down.position).getDistance() < handleReach } -> grip = Grip.Corner
                        over == null && box.contains(down.position, 6f) -> grip = Grip.Body
                    }
                    if (grip != Grip.None) target = chosen
                }
                if (target == null) {
                    target = hit
                    if (target != null) grip = Grip.Body
                }
                val clip = target
                if (clip == null) {
                    var tapped = true
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) tapped = false
                        if (!change.pressed) break
                    }
                    if (tapped) select(null)
                    return@awaitEachGesture
                }
                down.consume()
                if (clip.id != currentSelected) select(clip.id)

                val start = live?.takeIf { it.first == clip.id }?.second ?: Placement.of(clip, currentPosition)
                var now = start
                val startBox = boxOf(v, clip, start, frame, currentBounds)
                val grabbed = down.position - startBox.anchor
                var travelled = 0f
                var twoFingers = false
                val snapPx = 8.dp.toPx()
                var snapped = Pair(false, false)
                moving = true
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size > 1) twoFingers = true
                    var scale = now.scale
                    var rotation = now.rotation
                    var centre: Offset
                    if (grip == Grip.Corner && !twoFingers) {
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val from = down.position - startBox.anchor
                        val to = change.position - startBox.anchor
                        scale = (start.scale * to.getDistance() / max(1f, from.getDistance())).coerceIn(0.05, 8.0)
                        rotation = start.rotation + (atan2(to.y, to.x) - atan2(from.y, from.x)) * 180.0 / PI
                        centre = startBox.anchor
                        travelled = max(travelled, (change.position - down.position).getDistance())
                    } else if (pressed.size > 1) {
                        scale = (now.scale * event.calculateZoom()).coerceIn(0.05, 8.0)
                        rotation = now.rotation + event.calculateRotation()
                        val pan = event.calculatePan()
                        centre = boxOf(v, clip, now, frame, currentBounds).anchor + pan
                        travelled += pan.getDistance() + 20f
                    } else {
                        val change = event.changes.firstOrNull { it.id == down.id } ?: pressed.first()
                        centre = change.position - grabbed
                        travelled = max(travelled, (change.position - down.position).getDistance())
                    }
                    val snapX = abs(centre.x - frame.width / 2) < snapPx
                    val snapY = abs(centre.y - frame.height / 2) < snapPx
                    if (snapX) centre = Offset(frame.width / 2, centre.y)
                    if (snapY) centre = Offset(centre.x, frame.height / 2)
                    val square = (rotation / 90.0).roundToInt() * 90.0
                    if (abs(rotation - square) < 4.0 && (grip == Grip.Corner || twoFingers)) rotation = square
                    if ((snapX && !snapped.first) || (snapY && !snapped.second)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    snapped = Pair(snapX, snapY)
                    now = Placement(
                        scale,
                        ((centre.x - frame.width / 2) / frame.width).toDouble(),
                        ((centre.y - frame.height / 2) / frame.height).toDouble(),
                        rotation,
                    )
                    if (travelled > viewConfiguration.touchSlop) {
                        live = clip.id to now
                        guides = snapped
                    }
                    event.changes.forEach { it.consume() }
                }
                moving = false
                guides = Pair(false, false)
                if (travelled > viewConfiguration.touchSlop) {
                    live = clip.id to now
                    commit(clip.id, now)
                } else {
                    val time = down.uptimeMillis
                    if (clip.kind == ClipKind.Text && lastTap.first == clip.id && time - lastTap.second < viewConfiguration.doubleTapTimeoutMillis + 100) {
                        editText(clip.id)
                        lastTap = Pair("", 0L)
                    } else {
                        lastTap = Pair(clip.id, time)
                    }
                }
            }
        },
    ) {
        val frame = size
        val stroke = 1.5.dp.toPx()
        if (moving) {
            val insetX = frame.width * 0.06f
            val insetY = frame.height * 0.08f
            drawRect(
                Color.White.copy(alpha = 0.35f),
                Offset(insetX, insetY),
                Size(frame.width - insetX * 2, frame.height - insetY * 2),
                style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
            )
            if (guides.first) drawLine(ConcatColors.accent, Offset(frame.width / 2, 0f), Offset(frame.width / 2, frame.height), 1.5.dp.toPx())
            if (guides.second) drawLine(ConcatColors.accent, Offset(0f, frame.height / 2), Offset(frame.width, frame.height / 2), 1.5.dp.toPx())
        }
        val clip = view.clip(selected)?.takeIf { it.placeable && position >= it.start && position < it.end } ?: return@Canvas

        // Draw Interactive Mask Handles when Mask Panel is open and a mask is active
        val maskState = if (maskEditing) {
            liveMask?.takeIf { it.first == clip.id }?.second ?: clip.masks.firstOrNull()?.let(MaskPlacement::from)
        } else null
        if (maskState != null) {
            val mBox = maskBoxOf(maskState, frame)
            val stemLen = 30.dp.toPx()
            rotate(mBox.degrees, mBox.centre) {
                val left = mBox.centre.x - mBox.width / 2f
                val top = mBox.centre.y - mBox.height / 2f
                val shapePath = Path().apply {
                    when (maskState.shape) {
                        "circle" -> addOval(Rect(left, top, left + mBox.width, top + mBox.height))
                        "rectangle" -> {
                            val r = (maskState.roundness.toFloat().coerceIn(0f, 1f)) * min(mBox.width, mBox.height) * 0.5f
                            addRoundRect(RoundRect(left, top, left + mBox.width, top + mBox.height, CornerRadius(r, r)))
                        }
                        "linear" -> {
                            moveTo(mBox.centre.x - frame.width, mBox.centre.y)
                            lineTo(mBox.centre.x + frame.width, mBox.centre.y)
                        }
                        "mirror" -> {
                            moveTo(mBox.centre.x - frame.width, top)
                            lineTo(mBox.centre.x + frame.width, top)
                            moveTo(mBox.centre.x - frame.width, top + mBox.height)
                            lineTo(mBox.centre.x + frame.width, top + mBox.height)
                        }
                        else -> addRect(Rect(left, top, left + mBox.width, top + mBox.height))
                    }
                }
                drawPath(shapePath, Color.Black.copy(alpha = 0.5f), style = Stroke(stroke + 2.5.dp.toPx()))
                drawPath(shapePath, ConcatColors.accent, style = Stroke(stroke + 0.5.dp.toPx()))

                // Rotation stem line above top edge
                val stemStart = Offset(mBox.centre.x, top)
                val stemEnd = Offset(mBox.centre.x, top - stemLen)
                drawLine(Color.Black.copy(alpha = 0.5f), stemStart, stemEnd, 3.dp.toPx())
                drawLine(ConcatColors.accent, stemStart, stemEnd, 1.5.dp.toPx())

                // Center crosshair dot
                drawCircle(Color.Black.copy(alpha = 0.45f), 5.dp.toPx(), mBox.centre)
                drawCircle(ConcatColors.accent, 3.5.dp.toPx(), mBox.centre)
            }

            // Rotation handle (top stem)
            val rotHandle = mBox.localPoint(0f, -mBox.height / 2f - stemLen)
            val rr = 12.dp.toPx()
            drawCircle(Color.Black.copy(alpha = 0.4f), rr + 1.5.dp.toPx(), rotHandle)
            drawCircle(ConcatColors.accent, rr, rotHandle)
            val g = 14.dp.toPx()
            translate(rotHandle.x - g / 2f, rotHandle.y - g / 2f) {
                rotate(mBox.degrees, Offset(g / 2f, g / 2f)) {
                    with(rotateGlyph) { draw(Size(g, g), colorFilter = ColorFilter.tint(ConcatColors.onAccent)) }
                }
            }

            // Width handle (right edge) & Height handle (bottom edge) & Scale corner handle
            if (maskState.shape != "linear" && maskState.shape != "mirror") {
                val rH = mBox.localPoint(mBox.width / 2f, 0f)
                drawCircle(Color.Black.copy(alpha = 0.4f), 9.dp.toPx(), rH)
                drawCircle(Color.White, 7.5.dp.toPx(), rH)
                drawCircle(ConcatColors.accent, 3.5.dp.toPx(), rH)
            }
            if (maskState.shape != "linear") {
                val bH = mBox.localPoint(0f, mBox.height / 2f)
                drawCircle(Color.Black.copy(alpha = 0.4f), 9.dp.toPx(), bH)
                drawCircle(Color.White, 7.5.dp.toPx(), bH)
                drawCircle(ConcatColors.accent, 3.5.dp.toPx(), bH)

                val cH = mBox.corner(1f, 1f)
                drawCircle(Color.Black.copy(alpha = 0.4f), 9.dp.toPx(), cH)
                drawCircle(ConcatColors.accent, 7.5.dp.toPx(), cH)
            }
            return@Canvas
        }

        // Standard Clip Transform Box
        val placement = live?.takeIf { it.first == clip.id }?.second ?: Placement.of(clip, position)
        val box = boxOf(view, clip, placement, frame, bounds)
        val alpha = appear.value
        val outline = Path().apply {
            val c = box.corners
            moveTo(c[0].x, c[0].y)
            for (i in 1..3) lineTo(c[i].x, c[i].y)
            close()
        }
        drawPath(outline, Color.Black.copy(alpha = 0.35f * alpha), style = Stroke(stroke + 2.dp.toPx()))
        drawPath(outline, Color.White.copy(alpha = alpha), style = Stroke(stroke))
        val corners = box.corners
        for ((i, corner) in corners.withIndex()) {
            if (i == 2) continue
            drawCircle(Color.Black.copy(alpha = 0.3f * alpha), 7.dp.toPx(), corner)
            drawCircle(Color.White.copy(alpha = alpha), 6.dp.toPx(), corner)
        }
        val handle = corners[2]
        val r = 12.dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.3f * alpha), r + 1.dp.toPx(), handle)
        drawCircle(ConcatColors.accent.copy(alpha = alpha), r, handle)
        val g = 14.dp.toPx()
        translate(handle.x - g / 2, handle.y - g / 2) {
            rotate(box.degrees, Offset(g / 2, g / 2)) {
                with(rotateGlyph) { draw(Size(g, g), alpha = alpha, colorFilter = ColorFilter.tint(ConcatColors.onAccent)) }
            }
        }
    }
}

/** Package IDs of directional Light effects that expose `light_x`, `light_y`, and `angle`. */
val DIRECTIONAL_LIGHT_IDS = setOf(
    "concat.god-rays", "concat.angel-glow", "concat.angel-wings", "concat.sunbeam",
    "concat.cathedral-rays", "concat.anamorphic-flare", "concat.rainbow-prism", "concat.golden-rim",
    "concat.stage-spotlight", "concat.neon-rim", "concat.aurora-light", "concat.starburst",
    "concat.soft-halo", "concat.prism-leak", "concat.warm-bokeh", "concat.caustics-light",
    "concat.window-blind-light", "concat.sunset-blaze", "concat.moonbeam", "concat.laser-beams",
    "concat.fairy-lights", "concat.disco-light", "concat.police-beacon", "concat.firelight",
    "concat.holy-aura", "concat.diamond-sparkle", "concat.projector-beam", "concat.sunrise-mist",
    "concat.cyber-grid-glow", "concat.crystal-flare", "concat.velvet-bloom", "concat.eclipse-ring",
    "concat.lens-flare",
)

/**
 * Interactive on-preview directional light handle: drag the glowing sun orb to move the light
 * origin anywhere on the video frame, or drag the aim arrow tip to rotate the beam 360°.
 */
@Composable
fun LightDirectionOverlay(
    xPercent: Double,
    yPercent: Double,
    angleDeg: Double,
    hasAngle: Boolean,
    onCommit: (xPercent: Double, yPercent: Double, angleDeg: Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    var liveX by remember(xPercent) { mutableStateOf(xPercent.toFloat()) }
    var liveY by remember(yPercent) { mutableStateOf(yPercent.toFloat()) }
    var liveAngle by remember(angleDeg) { mutableStateOf(angleDeg.toFloat()) }
    val curCommit by rememberUpdatedState(onCommit)
    val curHasAngle by rememberUpdatedState(hasAngle)

    Canvas(
        modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val w = size.width.toFloat().coerceAtLeast(1f)
                val h = size.height.toFloat().coerceAtLeast(1f)
                val origin = Offset(liveX / 100f * w, liveY / 100f * h)
                val armLen = 68.dp.toPx()
                val rad = liveAngle * PI / 180.0
                val aimTip = Offset(
                    origin.x + (cos(rad) * armLen).toFloat(),
                    origin.y + (sin(rad) * armLen).toFloat(),
                )
                val reach = 30.dp.toPx()
                val draggingAim = curHasAngle && (down.position - aimTip).getDistance() < reach
                val draggingOrb = !draggingAim && (down.position - origin).getDistance() < reach * 1.25f
                if (!draggingAim && !draggingOrb) return@awaitEachGesture
                down.consume()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.pressed } ?: break
                    change.consume()
                    if (draggingAim) {
                        val v = change.position - Offset(liveX / 100f * w, liveY / 100f * h)
                        var deg = (atan2(v.y, v.x) * 180.0 / PI).toFloat()
                        if (deg < 0f) deg += 360f
                        liveAngle = deg
                    } else {
                        liveX = (change.position.x / w * 100f).coerceIn(0f, 100f)
                        liveY = (change.position.y / h * 100f).coerceIn(0f, 100f)
                    }
                }
                curCommit(liveX.toDouble(), liveY.toDouble(), liveAngle.toDouble())
            }
        },
    ) {
        val origin = Offset(liveX / 100f * size.width, liveY / 100f * size.height)
        val gold = Color(0xFFFFD166)
        if (hasAngle) {
            val armLen = 68.dp.toPx()
            val rad = liveAngle * PI / 180.0
            val tip = Offset(
                origin.x + (cos(rad) * armLen).toFloat(),
                origin.y + (sin(rad) * armLen).toFloat(),
            )
            // Soft directional beam guide cone
            val spreadRad = 0.28
            val c1 = Offset(origin.x + (cos(rad - spreadRad) * armLen * 1.15f).toFloat(), origin.y + (sin(rad - spreadRad) * armLen * 1.15f).toFloat())
            val c2 = Offset(origin.x + (cos(rad + spreadRad) * armLen * 1.15f).toFloat(), origin.y + (sin(rad + spreadRad) * armLen * 1.15f).toFloat())
            drawLine(gold.copy(alpha = 0.35f), origin, c1, strokeWidth = 1.2.dp.toPx())
            drawLine(gold.copy(alpha = 0.35f), origin, c2, strokeWidth = 1.2.dp.toPx())
            drawLine(Color.Black.copy(alpha = 0.45f), origin, tip, strokeWidth = 4.dp.toPx())
            drawLine(gold, origin, tip, strokeWidth = 2.dp.toPx())
            drawCircle(Color.Black.copy(alpha = 0.45f), 11.dp.toPx(), tip)
            drawCircle(Color.White, 9.dp.toPx(), tip)
            drawCircle(gold, 5.dp.toPx(), tip)
        }
        // Glowing sun origin orb
        drawCircle(gold.copy(alpha = 0.28f), 22.dp.toPx(), origin)
        drawCircle(Color.Black.copy(alpha = 0.45f), 13.dp.toPx(), origin)
        drawCircle(Color.White, 11.dp.toPx(), origin)
        drawCircle(gold, 6.5.dp.toPx(), origin)
    }
}

/**
 * Interactive Before/After split divider rendered over the video preview when Color Studio
 * Split Compare is enabled: drag left/right to scrub the split wipe position (0.05..0.95).
 */
@Composable
fun SplitCompareOverlay(
    splitPosition: Float,
    onChange: (Float) -> Unit,
    onCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var livePos by remember(splitPosition) { mutableStateOf(splitPosition.coerceIn(0.05f, 0.95f)) }
    val curChange by rememberUpdatedState(onChange)
    val curCommit by rememberUpdatedState(onCommit)

    Canvas(
        modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val w = size.width.toFloat().coerceAtLeast(1f)
                val lineX = livePos * w
                if (abs(down.position.x - lineX) > 32.dp.toPx()) return@awaitEachGesture
                down.consume()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.pressed } ?: break
                    change.consume()
                    val next = (change.position.x / w).coerceIn(0.05f, 0.95f)
                    livePos = next
                    curChange(next)
                }
                curCommit(livePos)
            }
        },
    ) {
        val x = livePos * size.width
        drawLine(Color.Black.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 3.5.dp.toPx())
        drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.6.dp.toPx())
        val mid = Offset(x, size.height * 0.5f)
        drawCircle(Color.Black.copy(alpha = 0.5f), 15.dp.toPx(), mid)
        drawCircle(Color.White, 13.dp.toPx(), mid)
        drawCircle(ConcatColors.accent, 6.dp.toPx(), mid)
    }
}

/** Normalized 4-point corner pin perspective state (`-1.0..2.0` relative to the text/layer box). */
data class CornerPinState(
    val enabled: Boolean = false,
    val tlX: Float = 0f,
    val tlY: Float = 0f,
    val trX: Float = 1f,
    val trY: Float = 0f,
    val brX: Float = 1f,
    val brY: Float = 1f,
    val blX: Float = 0f,
    val blY: Float = 1f,
) {
    val isIdentity: Boolean
        get() = abs(tlX) < 0.005f && abs(tlY) < 0.005f &&
            abs(trX - 1f) < 0.005f && abs(trY) < 0.005f &&
            abs(brX - 1f) < 0.005f && abs(brY - 1f) < 0.005f &&
            abs(blX) < 0.005f && abs(blY - 1f) < 0.005f

    fun withCorner(index: Int, x: Float, y: Float): CornerPinState {
        val cx = x.coerceIn(-1f, 2f)
        val cy = y.coerceIn(-1f, 2f)
        return when (index) {
            0 -> copy(enabled = true, tlX = cx, tlY = cy)
            1 -> copy(enabled = true, trX = cx, trY = cy)
            2 -> copy(enabled = true, brX = cx, brY = cy)
            else -> copy(enabled = true, blX = cx, blY = cy)
        }
    }

    companion object {
        val IDENTITY = CornerPinState()

        fun fromClip(clip: Clip?): CornerPinState {
            val fx = clip?.videoEffects?.firstOrNull { it.id == "concat.corner-pin" } ?: return IDENTITY
            return CornerPinState(
                enabled = fx.enabled,
                tlX = (fx.params["tl_x"] ?: 0.0).toFloat().coerceIn(-1f, 2f),
                tlY = (fx.params["tl_y"] ?: 0.0).toFloat().coerceIn(-1f, 2f),
                trX = (fx.params["tr_x"] ?: 1.0).toFloat().coerceIn(-1f, 2f),
                trY = (fx.params["tr_y"] ?: 0.0).toFloat().coerceIn(-1f, 2f),
                brX = (fx.params["br_x"] ?: 1.0).toFloat().coerceIn(-1f, 2f),
                brY = (fx.params["br_y"] ?: 1.0).toFloat().coerceIn(-1f, 2f),
                blX = (fx.params["bl_x"] ?: 0.0).toFloat().coerceIn(-1f, 2f),
                blY = (fx.params["bl_y"] ?: 1.0).toFloat().coerceIn(-1f, 2f),
            )
        }
    }
}

/**
 * Forward projective 3x3 homography mapping unit square `[0,1]^2` -> 4 screen points `(p0, p1, p2, p3)`.
 * Used to render a true perspective-warped 6x4 PixelLab grid over the video preview.
 */
private fun evalForwardHomography(
    p0: Offset,
    p1: Offset,
    p2: Offset,
    p3: Offset,
): ((Float, Float) -> Offset)? {
    val dx1 = (p1.x - p2.x).toDouble()
    val dx2 = (p3.x - p2.x).toDouble()
    val sx = (p0.x - p1.x + p2.x - p3.x).toDouble()
    val dy1 = (p1.y - p2.y).toDouble()
    val dy2 = (p3.y - p2.y).toDouble()
    val sy = (p0.y - p1.y + p2.y - p3.y).toDouble()
    val denom = dx1 * dy2 - dx2 * dy1
    if (!denom.isFinite() || abs(denom) < 1e-6) return null
    val g = (sx * dy2 - sy * dx2) / denom
    val h = (dx1 * sy - dy1 * sx) / denom
    val a = p1.x - p0.x + g * p1.x
    val b = p3.x - p0.x + h * p3.x
    val c = p0.x.toDouble()
    val d = p1.y - p0.y + g * p1.y
    val e = p3.y - p0.y + h * p3.y
    val f = p0.y.toDouble()
    return { u, v ->
        val w = g * u + h * v + 1.0
        if (abs(w) < 1e-5) {
            Offset(
                ((1f - u) * (1f - v) * p0.x + u * (1f - v) * p1.x + u * v * p2.x + (1f - u) * v * p3.x),
                ((1f - u) * (1f - v) * p0.y + u * (1f - v) * p1.y + u * v * p2.y + (1f - u) * v * p3.y),
            )
        } else {
            Offset(((a * u + b * v + c) / w).toFloat(), ((d * u + e * v + f) / w).toFloat())
        }
    }
}

/**
 * PixelLab-style interactive 4-Point Perspective overlay:
 * renders 4 freely draggable corner handles, a true projective 6x4 perspective grid,
 * and floating Confirm (✓) / Cancel (✕) action buttons right over the video preview.
 */
@Composable
fun PerspectivePinOverlay(
    view: ProjectView,
    clip: Clip,
    position: Double,
    bounds: Map<String, ClipBounds>,
    initial: CornerPinState,
    onLiveChange: (CornerPinState) -> Unit,
    onConfirm: (CornerPinState) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    var state by remember(clip.id, initial) { mutableStateOf(initial) }
    var activeHandle by remember { mutableIntStateOf(-1) }
    val curView by rememberUpdatedState(view)
    val curClip by rememberUpdatedState(clip)
    val curPosition by rememberUpdatedState(position)
    val curBounds by rememberUpdatedState(bounds)
    val curLive by rememberUpdatedState(onLiveChange)

    Box(modifier.fillMaxSize()) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(clip.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val frameSize = Size(size.width.toFloat().coerceAtLeast(1f), size.height.toFloat().coerceAtLeast(1f))
                    val box = boxOf(curView, curClip, Placement.of(curClip, curPosition), frameSize, curBounds)
                    val bw = max(box.width, 24f)
                    val bh = max(box.height, 24f)
                    val s = state
                    val pts = listOf(
                        box.localPoint((s.tlX - 0.5f) * bw, (s.tlY - 0.5f) * bh),
                        box.localPoint((s.trX - 0.5f) * bw, (s.trY - 0.5f) * bh),
                        box.localPoint((s.brX - 0.5f) * bw, (s.brY - 0.5f) * bh),
                        box.localPoint((s.blX - 0.5f) * bw, (s.blY - 0.5f) * bh),
                    )
                    val reach = 32.dp.toPx()
                    var picked = -1
                    var bestDist = reach
                    for (i in pts.indices) {
                        val d = (down.position - pts[i]).getDistance()
                        if (d < bestDist) {
                            bestDist = d
                            picked = i
                        }
                    }
                    if (picked < 0) return@awaitEachGesture
                    down.consume()
                    activeHandle = picked
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.pressed } ?: break
                        change.consume()
                        val local = box.unrotate(change.position)
                        val isMedia = curClip.kind != ClipKind.Text && curClip.kind != ClipKind.Shape
                        val lo = if (isMedia) 0f else -1f
                        val hi = if (isMedia) 1f else 2f
                        val nx = (local.x / bw + 0.5f).coerceIn(lo, hi)
                        val ny = (local.y / bh + 0.5f).coerceIn(lo, hi)
                        val next = state.withCorner(picked, nx, ny)
                        state = next
                        curLive(next)
                    }
                    activeHandle = -1
                }
            },
        ) {
            val box = boxOf(view, clip, Placement.of(clip, position), size, bounds)
            val bw = max(box.width, 24f)
            val bh = max(box.height, 24f)
            val p0 = box.localPoint((state.tlX - 0.5f) * bw, (state.tlY - 0.5f) * bh)
            val p1 = box.localPoint((state.trX - 0.5f) * bw, (state.trY - 0.5f) * bh)
            val p2 = box.localPoint((state.brX - 0.5f) * bw, (state.brY - 0.5f) * bh)
            val p3 = box.localPoint((state.blX - 0.5f) * bw, (state.blY - 0.5f) * bh)

            // Subtle reference outline of original text box
            val orig = box.corners
            val origPath = Path().apply {
                moveTo(orig[0].x, orig[0].y)
                lineTo(orig[1].x, orig[1].y)
                lineTo(orig[2].x, orig[2].y)
                lineTo(orig[3].x, orig[3].y)
                close()
            }
            drawPath(
                origPath,
                Color.White.copy(alpha = 0.28f),
                style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))),
            )

            // Projective-warped 6x4 translucent perspective grid (PixelLab style)
            val map = evalForwardHomography(p0, p1, p2, p3)
            val cols = 6
            val rows = 4
            val gridColor = Color.White.copy(alpha = 0.42f)
            val gridStroke = 1.dp.toPx()
            if (map != null) {
                for (c in 1 until cols) {
                    val u = c.toFloat() / cols
                    val a = map(u, 0f)
                    val b = map(u, 1f)
                    drawLine(gridColor, a, b, strokeWidth = gridStroke)
                }
                for (r in 1 until rows) {
                    val v = r.toFloat() / rows
                    val a = map(0f, v)
                    val b = map(1f, v)
                    drawLine(gridColor, a, b, strokeWidth = gridStroke)
                }
            } else {
                // Degenerate/collinear fallback: bilinear lines
                for (c in 1 until cols) {
                    val u = c.toFloat() / cols
                    val a = Offset(p0.x + (p1.x - p0.x) * u, p0.y + (p1.y - p0.y) * u)
                    val b = Offset(p3.x + (p2.x - p3.x) * u, p3.y + (p2.y - p3.y) * u)
                    drawLine(gridColor, a, b, strokeWidth = gridStroke)
                }
                for (r in 1 until rows) {
                    val v = r.toFloat() / rows
                    val a = Offset(p0.x + (p3.x - p0.x) * v, p0.y + (p3.y - p0.y) * v)
                    val b = Offset(p1.x + (p2.x - p1.x) * v, p1.y + (p2.y - p1.y) * v)
                    drawLine(gridColor, a, b, strokeWidth = gridStroke)
                }
            }

            // Warped outer quad frame
            val quad = Path().apply {
                moveTo(p0.x, p0.y)
                lineTo(p1.x, p1.y)
                lineTo(p2.x, p2.y)
                lineTo(p3.x, p3.y)
                close()
            }
            drawPath(quad, Color.Black.copy(alpha = 0.55f), style = Stroke(width = 3.5.dp.toPx()))
            drawPath(quad, ConcatColors.accent, style = Stroke(width = 1.8.dp.toPx()))

            // 4 draggable circular corner handles
            val handles = listOf(p0, p1, p2, p3)
            handles.forEachIndexed { idx, pt ->
                val active = idx == activeHandle
                if (active) {
                    drawCircle(ConcatColors.accent.copy(alpha = 0.30f), 22.dp.toPx(), pt)
                }
                drawCircle(Color.Black.copy(alpha = 0.55f), 13.dp.toPx(), pt)
                drawCircle(Color.White, 11.dp.toPx(), pt)
                drawCircle(if (active) Color(0xFF00E5FF) else ConcatColors.accent, 6.5.dp.toPx(), pt)
            }
        }

        // Floating Cancel (✕) and Confirm (✓) buttons at top-right of the preview
        Row(
            Modifier.align(Alignment.TopEnd).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, ConcatColors.lineStrong, CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.common_cancel), onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                ConcatIcon(ConcatIcons.Close, tint = Color.White, size = 18.dp, label = stringResource(R.string.common_cancel))
            }
            Box(
                Modifier.size(34.dp).clip(CircleShape)
                    .background(ConcatColors.accent)
                    .clickable(onClickLabel = stringResource(R.string.phoneCommon_done)) { onConfirm(state) },
                contentAlignment = Alignment.Center,
            ) {
                ConcatIcon(ConcatIcons.Check, tint = ConcatColors.onAccent, size = 18.dp, label = stringResource(R.string.phoneCommon_done))
            }
        }
    }
}
