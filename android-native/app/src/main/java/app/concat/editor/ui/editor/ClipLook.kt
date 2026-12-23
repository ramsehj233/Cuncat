// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ProjectFrameMask
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/*
 * The clip's look beyond its placement: crop, mask, stabilize, cutout (remove
 * background + chroma key), and animation. Every change is one undo step,
 * sent when a slider is let go or a chip is tapped.
 */

/** A row of chips that scrolls sideways when it is wider than the panel. */
@Composable
private fun <T> Chips(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        for (option in options) ChoiceChip(label(option), option == selected, onClick = { onSelect(option) })
    }
}

private fun JSONObject?.number(name: String, default: Double): Double =
    this?.optDouble(name, default)?.takeIf { !it.isNaN() } ?: default

/**
 * How much is cut off each side, as fractions of the picture. Each side
 * stops short of meeting its opposite, so something is always left.
 */
@Composable
fun CropPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    val crop = clip.crop
    var left by remember(clip.id) { mutableFloatStateOf(crop.number("left", 0.0).toFloat()) }
    var top by remember(clip.id) { mutableFloatStateOf(crop.number("top", 0.0).toFloat()) }
    var right by remember(clip.id) { mutableFloatStateOf(crop.number("right", 0.0).toFloat()) }
    var bottom by remember(clip.id) { mutableFloatStateOf(crop.number("bottom", 0.0).toFloat()) }
    fun send() {
        val none = left <= 0f && top <= 0f && right <= 0f && bottom <= 0f
        onApply(
            JSONObject().put(
                "crop",
                if (none) JSONObject.NULL
                else JSONObject().put("left", left.toDouble()).put("top", top.toDouble())
                    .put("right", right.toDouble()).put("bottom", bottom.toDouble()),
            ),
        )
    }
    fun percent(value: Float) = "${(value * 100).toInt()}%"
    // Each side may take what its opposite leaves, less a tenth of the picture.
    fun room(opposite: Float) = 0f..(0.9f - opposite).coerceAtLeast(0f)
    ToolPanel(
        stringResource(R.string.clipInspector_crop),
        onClose = onClose,
        onConfirm = onClose,
        actions = {
            ChoiceChip(stringResource(R.string.phoneCommon_reset), false, onClick = {
                left = 0f; top = 0f; right = 0f; bottom = 0f
                send()
            })
        },
    ) {
        ValueSlider(stringResource(R.string.common_left), left, room(right), ::percent, onChange = { left = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_right), right, room(left), ::percent, onChange = { right = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_top), top, room(bottom), ::percent, onChange = { top = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_bottom), bottom, room(top), ::percent, onChange = { bottom = it }, onDone = ::send)
    }
}

/** The shapes a mask is drawn from, Circle & Rectangle first; null is no mask. */
private val MASK_SHAPES = listOf(null, "circle", "rectangle", "linear", "mirror", "heart", "star")

@Composable
private fun shapeLabel(shape: String?): String = when (shape) {
    null -> stringResource(R.string.phoneCommon_none)
    "circle" -> stringResource(R.string.mask_circle)
    "rectangle" -> stringResource(R.string.mask_rectangle)
    "linear" -> stringResource(R.string.mediaPane_shapeLine)
    "mirror" -> stringResource(R.string.phoneClipLook_band)
    "heart" -> stringResource(R.string.mask_heart)
    "star" -> stringResource(R.string.mask_star)
    else -> shape.replaceFirstChar { it.uppercase() }
}

/**
 * Interactive mask panel: Circle, Rectangle, Linear, Mirror, Heart, Star with
 * easy Size (Scale, Width, Height), Rotation (slider + quick angle chips),
 * Position X/Y, Corner Roundness (for Rectangle), Feather, and Invert.
 * Syncs live with direct drag/pinch/rotate handles on the preview.
 */
@Composable
fun MaskPanel(
    clip: Clip,
    frameMask: ProjectFrameMask,
    onApply: (JSONObject) -> Unit,
    onApplyAllClips: (JSONArray) -> Unit,
    onFrameMask: (ProjectFrameMask) -> Unit,
    onClose: () -> Unit,
) {
    var modeTab by remember { mutableIntStateOf(0) } // 0 = Clip mask, 1 = Global project rounded frame
    val first = clip.masks.firstOrNull()
    val maskKey = "${clip.id}|${first?.toString().orEmpty()}"
    val src = first?.optJSONObject("source")
    var shape by remember(maskKey) { mutableStateOf(src?.optString("shape")?.ifEmpty { null }) }
    var x by remember(maskKey) { mutableFloatStateOf(first.number("x", 0.0).toFloat()) }
    var y by remember(maskKey) { mutableFloatStateOf(first.number("y", 0.0).toFloat()) }
    var scale by remember(maskKey) { mutableFloatStateOf(first.number("scale", 1.0).toFloat()) }
    var width by remember(maskKey) { mutableFloatStateOf(src.number("width", 0.66).toFloat()) }
    var height by remember(maskKey) { mutableFloatStateOf(src.number("height", 0.66).toFloat()) }
    var rotation by remember(maskKey) { mutableFloatStateOf(first.number("rotation", 0.0).toFloat()) }
    var roundness by remember(maskKey) { mutableFloatStateOf(src.number("roundness", 0.0).toFloat()) }
    var feather by remember(maskKey) { mutableFloatStateOf(first.number("feather", 0.0).toFloat()) }
    var invert by remember(maskKey) { mutableStateOf(first?.optBoolean("invert") ?: false) }

    fun buildMasksArray(resetGeometry: Boolean = false): JSONArray {
        val rest = clip.masks.drop(1)
        val masks = JSONArray()
        val chosen = shape
        if (chosen != null) {
            val sameShape = first?.optJSONObject("source")?.optString("shape") == chosen && !resetGeometry
            val mask = if (first != null && sameShape) JSONObject(first.toString())
            else JSONObject().apply { first?.optString("id")?.takeIf { it.isNotEmpty() }?.let { put("id", it) } }
            val source = JSONObject()
                .put("kind", "shape")
                .put("shape", chosen)
                .put("width", width.toDouble().coerceIn(0.05, 2.0))
                .put("height", height.toDouble().coerceIn(0.05, 2.0))
                .put("roundness", roundness.toDouble().coerceIn(0.0, 1.0))
            mask.put("source", source)
                .put("x", x.toDouble().coerceIn(-1.0, 1.0))
                .put("y", y.toDouble().coerceIn(-1.0, 1.0))
                .put("scale", scale.toDouble().coerceIn(0.1, 3.0))
                .put("rotation", rotation.toDouble().coerceIn(-180.0, 180.0))
                .put("feather", feather.toDouble().coerceIn(0.0, 1.0))
                .put("invert", invert)
            masks.put(mask)
        }
        rest.forEach { masks.put(it) }
        return masks
    }

    fun send(resetGeometry: Boolean = false) {
        onApply(JSONObject().put("masks", buildMasksArray(resetGeometry)))
    }

    ToolPanel(
        stringResource(if (modeTab == 1) R.string.frameMask_title else R.string.mask_title),
        onClose = onClose,
        onConfirm = onClose,
        actions = {
            if (modeTab == 0 && shape != null) {
                ChoiceChip(stringResource(R.string.phoneCommon_reset), false, onClick = {
                    x = 0f; y = 0f; scale = 1f; width = 0.66f; height = 0.66f
                    rotation = 0f; roundness = 0f; feather = 0f; invert = false
                    send(resetGeometry = true)
                })
            }
        },
    ) {
        // Quick toggle between Per-Clip Mask and Global Project Rounded Frame Mask
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChoiceChip(stringResource(R.string.mask_tabClip), selected = modeTab == 0, onClick = { modeTab = 0 })
            ChoiceChip(stringResource(R.string.frameMask_title), selected = modeTab == 1 || frameMask.enabled, onClick = { modeTab = 1 })
            if (modeTab == 0 && shape != null) {
                GhostButton(
                    stringResource(R.string.mask_applyAll),
                    onClick = { onApplyAllClips(buildMasksArray()) },
                    height = 32.dp,
                )
            }
        }
        if (modeTab == 1) {
            ProjectFrameMaskControls(frameMask, onFrameMask)
        } else {
            Chips(MASK_SHAPES, shape, { shapeLabel(it) }) { picked ->
                val wasDifferent = picked != shape
                shape = picked
                if (wasDifferent && picked != null) {
                    x = 0f; y = 0f; scale = 1f; width = 0.66f; height = 0.66f
                    rotation = 0f; roundness = 0f
                }
                send(resetGeometry = wasDifferent)
            }
            if (shape != null) {
                PanelLabel(stringResource(R.string.phoneClipLook_maskDragHint))

            // Quick rotation buttons + full -180..+180 slider
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for (angle in listOf(-90f, -45f, 0f, 45f, 90f)) {
                    ChoiceChip("${angle.toInt()}°", selected = abs(rotation - angle) < 1f, onClick = {
                        rotation = angle
                        send()
                    })
                }
            }
            ValueSlider(
                stringResource(R.string.common_rotation),
                rotation,
                -180f..180f,
                { "${it.roundToInt()}°" },
                onChange = { rotation = it },
                onDone = { send() },
            )
            ValueSlider(
                stringResource(R.string.common_scale),
                scale,
                0.1f..3.0f,
                { "${(it * 100).roundToInt()}%" },
                onChange = { scale = it },
                onDone = { send() },
            )
            if (shape != "linear" && shape != "mirror") {
                ValueSlider(
                    stringResource(R.string.common_width),
                    width,
                    0.05f..2.0f,
                    { "${(it * 100).roundToInt()}%" },
                    onChange = { width = it },
                    onDone = { send() },
                )
            }
            if (shape != "linear") {
                ValueSlider(
                    stringResource(R.string.common_height),
                    height,
                    0.05f..2.0f,
                    { "${(it * 100).roundToInt()}%" },
                    onChange = { height = it },
                    onDone = { send() },
                )
            }
            if (shape == "rectangle") {
                ValueSlider(
                    stringResource(R.string.mask_roundness),
                    roundness,
                    0f..1f,
                    { "${(it * 100).roundToInt()}%" },
                    onChange = { roundness = it },
                    onDone = { send() },
                )
            }
            ValueSlider(
                stringResource(R.string.common_positionX),
                x,
                -0.8f..0.8f,
                { "${(it * 100).roundToInt()}%" },
                onChange = { x = it },
                onDone = { send() },
            )
            ValueSlider(
                stringResource(R.string.common_positionY),
                y,
                -0.8f..0.8f,
                { "${(it * 100).roundToInt()}%" },
                onChange = { y = it },
                onDone = { send() },
            )
            ValueSlider(
                stringResource(R.string.clipInspector_feather),
                feather,
                0f..1f,
                { "${(it * 100).roundToInt()}%" },
                onChange = { feather = it },
                onDone = { send() },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                ChoiceChip(stringResource(R.string.phoneClipLook_keepInside), !invert, onClick = { invert = false; send() })
                ChoiceChip(stringResource(R.string.phoneClipLook_keepOutside), invert, onClick = { invert = true; send() })
            }
        }
        }
    }
}

private val FRAME_MASK_BG_COLORS = listOf(
    "#000000", "#ffffff", "#00000000", "#111318", "#1e1b2e", "#f5f0e6", "#0b192c", "#1a1a1a",
)

private val FRAME_MASK_BORDER_COLORS = listOf(
    "#ffffff", "#cbf53f", "#ffd166", "#ff375f", "#0a84ff", "#000000",
)

/**
 * Global Project Rounded Frame Mask controls:
 * Single-pass WGSL SDF rounded box applied automatically across every clip, text, and overlay.
 */
@Composable
fun ProjectFrameMaskControls(
    mask: ProjectFrameMask,
    onChange: (ProjectFrameMask) -> Unit,
) {
    var enabled by remember(mask) { mutableStateOf(mask.enabled) }
    var radius by remember(mask) { mutableFloatStateOf(mask.cornerRadius.toFloat()) }
    var inset by remember(mask) { mutableFloatStateOf(mask.inset.toFloat()) }
    var feather by remember(mask) { mutableFloatStateOf(mask.feather.toFloat()) }
    var borderWidth by remember(mask) { mutableFloatStateOf(mask.borderWidth.toFloat()) }
    var borderColor by remember(mask) { mutableStateOf(mask.borderColor) }
    var bgColor by remember(mask) { mutableStateOf(mask.bgColor) }

    fun push() {
        onChange(
            ProjectFrameMask(
                enabled = enabled,
                cornerRadius = radius.toDouble(),
                inset = inset.toDouble(),
                feather = feather.toDouble(),
                borderWidth = borderWidth.toDouble(),
                borderColor = borderColor,
                bgColor = bgColor,
            ),
        )
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.frameMask_title), style = ConcatType.heading, color = ConcatColors.fg)
            Text(stringResource(R.string.frameMask_hint), style = ConcatType.caption, color = ConcatColors.fgMuted)
        }
        Switch(
            checked = enabled,
            onCheckedChange = {
                enabled = it
                push()
            },
        )
    }
    if (enabled) {
        ValueSlider(
            label = stringResource(R.string.frameMask_cornerRadius),
            value = radius,
            range = 0f..1f,
            describe = { "${(it * 100).roundToInt()}%" },
            onChange = { radius = it },
            onDone = { push() },
        )
        ValueSlider(
            label = stringResource(R.string.frameMask_inset),
            value = inset,
            range = 0f..0.35f,
            describe = { "${(it * 100).roundToInt()}%" },
            onChange = { inset = it },
            onDone = { push() },
        )
        ValueSlider(
            label = stringResource(R.string.clipInspector_feather),
            value = feather,
            range = 0f..0.25f,
            describe = { "${(it * 100).roundToInt()}%" },
            onChange = { feather = it },
            onDone = { push() },
        )
        ValueSlider(
            label = stringResource(R.string.frameMask_border),
            value = borderWidth,
            range = 0f..0.04f,
            describe = { "${(it * 1000).roundToInt()}" },
            onChange = { borderWidth = it },
            onDone = { push() },
        )
        if (borderWidth > 0.0005f) {
            PanelLabel(stringResource(R.string.frameMask_borderColor))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (hex in FRAME_MASK_BORDER_COLORS) {
                    val picked = borderColor.equals(hex, ignoreCase = true)
                    Box(
                        Modifier.size(30.dp).clip(CircleShape)
                            .border(if (picked) 2.dp else 1.dp, if (picked) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                            .padding(if (picked) 3.dp else 0.dp)
                            .clip(CircleShape)
                            .background(colourOf(hex))
                            .clickable {
                                borderColor = hex
                                push()
                            },
                    )
                }
            }
        }
        PanelLabel(stringResource(R.string.frameMask_bgColor))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (hex in FRAME_MASK_BG_COLORS) {
                val isTransparent = hex == "#00000000"
                val picked = bgColor.equals(hex, ignoreCase = true)
                if (isTransparent) {
                    ChoiceChip(
                        stringResource(R.string.frameMask_transparent),
                        selected = picked,
                        onClick = {
                            bgColor = hex
                            push()
                        },
                    )
                } else {
                    Box(
                        Modifier.size(32.dp).clip(CircleShape)
                            .border(if (picked) 2.dp else 1.dp, if (picked) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                            .padding(if (picked) 3.dp else 0.dp)
                            .clip(CircleShape)
                            .background(colourOf(hex))
                            .clickable {
                                bgColor = hex
                                push()
                            },
                    )
                }
            }
        }
    }
}

/**
 * Video Stabilizer panel: enables background optical-flow camera stabilization
 * with Smoothness, Max Zoom, and Tripod lock controls.
 */
@Composable
fun StabilizePanel(
    clip: Clip,
    progress: Float?,
    onApply: (JSONObject?) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    val stab = clip.stabilize
    var enabled by remember(clip.id, stab != null) { mutableStateOf(stab != null) }
    var smoothness by remember(clip.id, stab?.toString()) { mutableFloatStateOf(stab.number("smoothness", 0.6).toFloat()) }
    var maxZoom by remember(clip.id, stab?.toString()) { mutableFloatStateOf(stab.number("maxZoom", 1.2).toFloat()) }
    var tripod by remember(clip.id, stab?.toString()) { mutableStateOf(stab?.optBoolean("tripod", false) ?: false) }

    fun send(on: Boolean = enabled) {
        if (!on) {
            onApply(null)
        } else {
            onApply(
                JSONObject()
                    .put("smoothness", smoothness.toDouble().coerceIn(0.0, 1.0))
                    .put("maxZoom", maxZoom.toDouble().coerceIn(1.0, 1.5))
                    .put("keepRotation", false)
                    .put("tripod", tripod),
            )
        }
    }

    ToolPanel(stringResource(R.string.clipInspector_stabilize), onClose = onClose, onConfirm = onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ChoiceChip(stringResource(R.string.common_off), selected = !enabled, onClick = {
                enabled = false
                send(false)
            })
            ChoiceChip(stringResource(R.string.clipInspector_stabilize), selected = enabled, onClick = {
                enabled = true
                send(true)
            })
        }
        if (progress != null) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                PanelLabel(stringResource(R.string.clipInspector_measuringShake, (progress * 100).roundToInt()))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = ConcatColors.accent,
                    trackColor = ConcatColors.raised,
                )
                GhostButton(stringResource(R.string.common_cancel), onCancel, height = 34.dp)
            }
        } else if (enabled) {
            PanelLabel(stringResource(R.string.phoneClipLook_stabilizeReady))
        }
        if (enabled) {
            ValueSlider(
                stringResource(R.string.clipInspector_smoothness),
                smoothness,
                0f..1f,
                { "${(it * 100).roundToInt()}%" },
                onChange = { smoothness = it },
                onDone = { send(true) },
            )
            ValueSlider(
                stringResource(R.string.clipInspector_maxZoom),
                maxZoom,
                1.0f..1.5f,
                { "${(it * 100).roundToInt()}%" },
                onChange = { maxZoom = it },
                onDone = { send(true) },
            )
            ChoiceChip(stringResource(R.string.clipInspector_tripod), selected = tripod, onClick = {
                tripod = !tripod
                send(true)
            })
        } else {
            PanelLabel(stringResource(R.string.clipInspector_stabilizeHelp))
        }
    }
}

private fun packRgba(r: Int, g: Int, b: Int): Double =
    (((r and 0xFF).toLong() shl 24) or ((g and 0xFF).toLong() shl 16) or ((b and 0xFF).toLong() shl 8) or 0xFFL).toDouble()

private val CHROMA_PRESETS: List<Pair<Double, Color>> = listOf(
    packRgba(0, 177, 64) to Color(0xFF00B140),   // Broadcast green
    packRgba(0, 255, 0) to Color(0xFF00FF00),    // Pure green
    packRgba(0, 71, 187) to Color(0xFF0047BB),   // Broadcast blue
    packRgba(0, 180, 255) to Color(0xFF00B4FF),  // Cyan screen
    packRgba(255, 0, 180) to Color(0xFFFF00B4),  // Magenta screen
)

/**
 * Remove Background panel: offers Auto Removal (AI foreground segmentation)
 * and Chroma Key (green/blue screen removal with spill suppression & feather).
 */
@Composable
fun CutoutPanel(
    clip: Clip,
    progress: Pair<Boolean, Float>?,
    cancelling: Boolean = false,
    onCutout: (JSONObject?) -> Unit,
    onCancelCutout: () -> Unit,
    onChromaKey: (enabled: Boolean, color: Double, strength: Double, shadows: Double, feather: Double, spill: Double) -> Unit,
    onClose: () -> Unit,
) {
    val cutout = clip.cutout
    val chroma = clip.videoEffects.firstOrNull { it.id == "concat.chroma-key" && it.enabled }
    // 0 = Off, 1 = Auto Removal (AI), 2 = Chroma Key
    var mode by remember(clip.id, cutout != null, chroma != null) {
        mutableStateOf(
            when {
                cutout != null -> 1
                chroma != null -> 2
                else -> 0
            },
        )
    }
    var subject by remember(clip.id, cutout?.toString()) { mutableStateOf(cutout?.optString("subject")?.ifEmpty { null } ?: "auto") }
    var aiFeather by remember(clip.id, cutout?.toString()) { mutableFloatStateOf(cutout.number("feather", 0.01).toFloat()) }

    var ckColor by remember(clip.id, chroma?.raw?.toString()) { mutableDoubleStateOf(chroma?.params?.get("color") ?: 0.0) }
    var ckStrength by remember(clip.id, chroma?.raw?.toString()) { mutableFloatStateOf((chroma?.params?.get("strength") ?: 100.0).toFloat()) }
    var ckShadows by remember(clip.id, chroma?.raw?.toString()) { mutableFloatStateOf((chroma?.params?.get("shadows") ?: 50.0).toFloat()) }
    var ckFeather by remember(clip.id, chroma?.raw?.toString()) { mutableFloatStateOf((chroma?.params?.get("feather") ?: 0.0).toFloat()) }
    var ckSpill by remember(clip.id, chroma?.raw?.toString()) { mutableFloatStateOf((chroma?.params?.get("spill") ?: 100.0).toFloat()) }

    fun sendAi() {
        onCutout(
            JSONObject()
                .put("mode", "auto")
                .put("subject", subject)
                .put("feather", aiFeather.toDouble().coerceIn(0.0, 0.1))
                .put("strokes", cutout?.optJSONArray("strokes") ?: JSONArray()),
        )
    }

    fun sendChroma() {
        onChromaKey(
            true,
            ckColor,
            ckStrength.toDouble(),
            ckShadows.toDouble(),
            ckFeather.toDouble(),
            ckSpill.toDouble(),
        )
    }

    ToolPanel(stringResource(R.string.clipInspector_removeBackground), onClose = onClose, onConfirm = onClose) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ChoiceChip(stringResource(R.string.common_off), selected = mode == 0, onClick = {
                mode = 0
                if (cutout != null) onCutout(null)
                if (chroma != null) onChromaKey(false, 0.0, 100.0, 50.0, 0.0, 100.0)
            })
            ChoiceChip(stringResource(R.string.clipInspector_autoRemoval), selected = mode == 1, onClick = {
                mode = 1
                sendAi()
            })
            ChoiceChip(stringResource(R.string.clipInspector_chromaKey), selected = mode == 2, onClick = {
                mode = 2
                sendChroma()
            })
        }

        when (mode) {
            1 -> {
                if (progress != null) {
                    val (fetching, fraction) = progress
                    val pct = (fraction * 100f).roundToInt().coerceIn(0, 100)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ConcatColors.raised)
                            .border(1.dp, ConcatColors.line, RoundedCornerShape(10.dp))
                            .padding(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PanelLabel(
                                if (cancelling) {
                                    stringResource(R.string.common_cancel) + "…"
                                } else {
                                    stringResource(
                                        if (fetching) R.string.clipInspector_fetchingTheModel else R.string.clipInspector_findingTheSubject,
                                        pct,
                                    )
                                },
                            )
                            Spacer(Modifier.weight(1f))
                            Text("$pct%", style = ConcatType.caption, color = ConcatColors.accent)
                        }
                        if (fraction <= 0.005f && !cancelling) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = ConcatColors.accent,
                                trackColor = ConcatColors.well,
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { fraction.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = ConcatColors.accent,
                                trackColor = ConcatColors.well,
                            )
                        }
                        GhostButton(
                            stringResource(R.string.common_cancel),
                            onCancelCutout,
                            enabled = !cancelling,
                            height = 34.dp,
                        )
                    }
                } else {
                    PanelLabel(stringResource(R.string.phoneClipLook_cutoutReady))
                }
                PanelLabel(stringResource(R.string.clipInspector_subject))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.common_auto), selected = subject == "auto", onClick = { subject = "auto"; sendAi() })
                    ChoiceChip(stringResource(R.string.clipInspector_person), selected = subject == "person", onClick = { subject = "person"; sendAi() })
                    ChoiceChip(stringResource(R.string.clipInspector_object), selected = subject == "object", onClick = { subject = "object"; sendAi() })
                }
                ValueSlider(
                    stringResource(R.string.clipInspector_feather),
                    aiFeather,
                    0f..0.1f,
                    { "%.1f%%".format(it * 100f) },
                    onChange = { aiFeather = it },
                    onDone = { sendAi() },
                )
            }

            2 -> {
                PanelLabel(stringResource(R.string.phoneClipLook_chromaPickColor))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChoiceChip(
                        stringResource(R.string.clipInspector_autoColour),
                        selected = ckColor < 1.0,
                        onClick = { ckColor = 0.0; sendChroma() },
                    )
                    for ((packed, swatch) in CHROMA_PRESETS) {
                        val picked = abs(ckColor - packed) < 1.0
                        Box(
                            Modifier.size(32.dp).clip(CircleShape)
                                .border(if (picked) 2.dp else 1.dp, if (picked) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                                .padding(if (picked) 4.dp else 0.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .clickable { ckColor = packed; sendChroma() },
                        )
                    }
                }
                ValueSlider(
                    stringResource(R.string.clipInspector_strength),
                    ckStrength,
                    50f..200f,
                    { "${it.roundToInt()}%" },
                    onChange = { ckStrength = it },
                    onDone = { sendChroma() },
                )
                ValueSlider(
                    stringResource(R.string.phoneClipLook_chromaSimilarity),
                    ckShadows,
                    0f..90f,
                    { "${it.roundToInt()}%" },
                    onChange = { ckShadows = it },
                    onDone = { sendChroma() },
                )
                ValueSlider(
                    stringResource(R.string.clipInspector_feather),
                    ckFeather,
                    0f..8f,
                    { "%.1fpx".format(it) },
                    onChange = { ckFeather = it },
                    onDone = { sendChroma() },
                )
                ValueSlider(
                    stringResource(R.string.phoneClipLook_chromaSpill),
                    ckSpill,
                    0f..100f,
                    { "${it.roundToInt()}%" },
                    onChange = { ckSpill = it },
                    onDone = { sendChroma() },
                )
            }
        }
    }
}

/** Which of a clip's three motions the Animation panel is showing. */
private enum class Phase(val field: String, @StringRes val title: Int) {
    Enter("in", R.string.motion_in),
    Exit("out", R.string.motion_out),
    Loop("loop", R.string.motion_loop),
}

private val ENTRANCES = listOf(
    "fade", "slide-left", "slide-right", "slide-up", "slide-down",
    "zoom-in", "zoom-out", "pop", "drop", "rise", "spin", "flip", "swing", "squash",
    "bounce", "elastic", "shake", "tilt-left", "tilt-right", "whip-left", "whip-right",
    "pendulum", "roll", "float-up", "zoom-bounce", "unfold",
)
private val LOOPS = listOf("pulse", "heartbeat", "float", "wiggle", "sway", "jitter", "spin", "flicker", "breathe")

@Composable
private fun moveLabel(kind: String?): String = when (kind) {
    null -> stringResource(R.string.phoneCommon_none)
    "fade" -> stringResource(R.string.motion_fade)
    "slide-left" -> stringResource(R.string.phoneClipLook_slideLeft)
    "slide-right" -> stringResource(R.string.phoneClipLook_slideRight)
    "slide-up" -> stringResource(R.string.phoneClipLook_slideUp)
    "slide-down" -> stringResource(R.string.phoneClipLook_slideDown)
    "zoom-in" -> stringResource(R.string.phoneClipLook_zoomIn)
    "zoom-out" -> stringResource(R.string.phoneClipLook_zoomOut)
    "pop" -> stringResource(R.string.motion_pop)
    "drop" -> stringResource(R.string.motion_drop)
    "rise" -> stringResource(R.string.motion_rise)
    "spin" -> stringResource(R.string.motion_spin)
    "flip" -> stringResource(R.string.motion_flip)
    "swing" -> stringResource(R.string.motion_swing)
    "squash" -> stringResource(R.string.motion_squash)
    "bounce" -> stringResource(R.string.motion_bounce)
    "elastic" -> stringResource(R.string.motion_elastic)
    "shake" -> stringResource(R.string.motion_shake)
    "tilt-left" -> stringResource(R.string.motion_tiltLeft)
    "tilt-right" -> stringResource(R.string.motion_tiltRight)
    "whip-left" -> stringResource(R.string.motion_whipLeft)
    "whip-right" -> stringResource(R.string.motion_whipRight)
    "pendulum" -> stringResource(R.string.motion_pendulum)
    "roll" -> stringResource(R.string.motion_roll)
    "float-up" -> stringResource(R.string.motion_floatUp)
    "zoom-bounce" -> stringResource(R.string.motion_zoomBounce)
    "unfold" -> stringResource(R.string.motion_unfold)
    "pulse" -> stringResource(R.string.motion_pulse)
    "heartbeat" -> stringResource(R.string.motion_heartbeat)
    "float" -> stringResource(R.string.motion_float)
    "wiggle" -> stringResource(R.string.motion_wiggle)
    "sway" -> stringResource(R.string.motion_sway)
    "jitter" -> stringResource(R.string.motion_jitter)
    "flicker" -> stringResource(R.string.motion_flicker)
    "breathe" -> stringResource(R.string.motion_breathe)
    else -> kind.replace('-', ' ').replaceFirstChar { it.uppercase() }
}

/**
 * How the clip comes on, goes off, and moves all along (`motion`): a move
 * by name for each, and how long it takes. All three empty takes the
 * animation off.
 */
@Composable
fun AnimationPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    var phase by remember(clip.id) { mutableStateOf(Phase.Enter) }
    // Per phase: the move's name (null for none) and its seconds.
    val motion = clip.motion
    val kinds = remember(clip.id) {
        Phase.entries.associateWith { motion?.optJSONObject(it.field)?.optString("kind")?.ifEmpty { null } }.toMutableMap()
    }
    val seconds = remember(clip.id) {
        Phase.entries.associateWith { (motion?.optJSONObject(it.field)).number("seconds", if (it == Phase.Loop) 1.0 else 0.5).toFloat() }.toMutableMap()
    }
    var shown by remember(clip.id) { mutableStateOf(kinds[Phase.Enter]) }
    var length by remember(clip.id) { mutableFloatStateOf(seconds.getValue(Phase.Enter)) }
    fun send() {
        kinds[phase] = shown
        seconds[phase] = length
        val out = JSONObject()
        for (each in Phase.entries) {
            val kind = kinds[each] ?: continue
            val move = JSONObject().put("kind", kind).put("seconds", seconds.getValue(each).toDouble())
            if (each == Phase.Loop) move.put("amount", motion?.optJSONObject("loop").number("amount", 1.0))
            out.put(each.field, move)
        }
        onApply(JSONObject().put("motion", if (out.length() == 0) JSONObject.NULL else out))
    }
    // An entrance and an exit share the clip; each may take up to half of it.
    val most = if (phase == Phase.Loop) 4f else (clip.duration / 2).coerceIn(0.1, 3.0).toFloat()
    ToolPanel(stringResource(R.string.phoneClipLook_animation), onClose = onClose, onConfirm = onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (each in Phase.entries) {
                ChoiceChip(stringResource(each.title) + if (kinds[each] != null) " •" else "", phase == each, onClick = {
                    phase = each
                    shown = kinds[each]
                    length = seconds.getValue(each)
                })
            }
        }
        PanelLabel(stringResource(if (phase == Phase.Loop) R.string.phoneClipLook_allAlong else if (phase == Phase.Enter) R.string.phoneClipLook_comesOn else R.string.phoneClipLook_goesOff))
        Chips(listOf<String?>(null) + if (phase == Phase.Loop) LOOPS else ENTRANCES, shown, { moveLabel(it) }) {
            shown = it
            send()
        }
        if (shown != null) {
            ValueSlider(
                stringResource(if (phase == Phase.Loop) R.string.phoneClipLook_oneLap else R.string.motion_length),
                length.coerceAtMost(most),
                0.1f..most,
                { "%.1fs".format(it) },
                onChange = { length = it },
                onDone = ::send,
            )
        }
    }
}
