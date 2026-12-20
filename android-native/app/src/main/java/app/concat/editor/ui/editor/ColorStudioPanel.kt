// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

package app.concat.editor.ui.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.R
import app.concat.editor.api.ColorGradeParams
import app.concat.editor.api.ColorPreset
import app.concat.editor.api.ColorScopes
import app.concat.editor.api.CurvePoint
import app.concat.editor.api.HslChannel
import app.concat.editor.api.WheelGrade
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class ColorTab(val labelRes: Int) {
    Match(R.string.colorStudio_tabMatch),
    Basic(R.string.colorStudio_tabBasic),
    Wheels(R.string.colorStudio_tabWheels),
    Curves(R.string.colorStudio_tabCurves),
    Hsl(R.string.colorStudio_tabHsl),
    Creative(R.string.colorStudio_tabCreative),
}

private enum class CurveChannel(val labelRes: Int, val tint: Color, val hueCurve: Boolean) {
    Rgb(R.string.colorStudio_curveRgb, Color(0xFFF2F5FA), false),
    Red(R.string.colorStudio_hslRed, Color(0xFFFF5252), false),
    Green(R.string.colorStudio_hslGreen, Color(0xFF4CE08A), false),
    Blue(R.string.colorStudio_hslBlue, Color(0xFF4DA6FF), false),
    HueVsSat(R.string.colorStudio_curveHueSat, Color(0xFFFFB74D), true),
    HueVsHue(R.string.colorStudio_curveHueHue, Color(0xFFCE93D8), true),
    HueVsLuma(R.string.colorStudio_curveHueLuma, Color(0xFF80DEEA), true),
}

private data class HslBandMeta(val index: Int, val labelRes: Int, val swatch: Color)

private val HSL_BANDS = listOf(
    HslBandMeta(0, R.string.colorStudio_hslRed, Color(0xFFE53935)),
    HslBandMeta(1, R.string.colorStudio_hslOrange, Color(0xFFFB8C00)),
    HslBandMeta(2, R.string.colorStudio_hslYellow, Color(0xFFFDD835)),
    HslBandMeta(3, R.string.colorStudio_hslGreen, Color(0xFF43A047)),
    HslBandMeta(4, R.string.colorStudio_hslAqua, Color(0xFF00ACC1)),
    HslBandMeta(5, R.string.colorStudio_hslBlue, Color(0xFF1E88E5)),
    HslBandMeta(6, R.string.colorStudio_hslPurple, Color(0xFF8E24AA)),
    HslBandMeta(7, R.string.colorStudio_hslMagenta, Color(0xFFD81B60)),
)

/**
 * Professional Lumetri + DaVinci Resolve Color Grading & Color Match Studio panel.
 * All grading renders in one single branchless WGSL shader (`concat.color-studio`).
 */
@Composable
fun ColorStudioPanel(
    grade: ColorGradeParams,
    scopes: ColorScopes?,
    presets: List<ColorPreset>,
    busy: Boolean,
    onUpdate: (ColorGradeParams) -> Unit,
    onPickReference: () -> Unit,
    onApplyMatch: (strength: Double, skinProtect: Boolean) -> Unit,
    onPickLut: () -> Unit,
    onRefreshScopes: () -> Unit,
    onSavePreset: (String) -> Unit,
    onApplyPreset: (ColorPreset) -> Unit,
    onDeletePreset: (String) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    var tab by remember { mutableStateOf(ColorTab.Match) }
    var showScopes by remember { mutableStateOf(false) }
    var scopeMode by remember { mutableIntStateOf(0) } // 0 = Histogram, 1 = Waveform
    var draft by remember(grade) { mutableStateOf(grade) }
    var savingPreset by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }

    LaunchedEffect(showScopes) {
        if (showScopes && scopes == null) onRefreshScopes()
    }

    fun commit(next: ColorGradeParams) {
        draft = next
        onUpdate(next)
    }

    val splitOn = draft.splitCompare in 0.005..0.995

    ToolPanel(
        title = stringResource(R.string.colorStudio_title),
        onClose = onClose,
        actions = {
            IconAction(
                icon = ConcatIcons.Meter,
                label = stringResource(R.string.colorStudio_scopes),
                onClick = {
                    showScopes = !showScopes
                    if (showScopes) onRefreshScopes()
                },
                tint = if (showScopes) ConcatColors.accent else ConcatColors.fgMuted,
                size = 18.dp,
                box = 34.dp,
            )
            Box(
                Modifier
                    .padding(horizontal = 2.dp)
                    .height(26.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(if (splitOn) ConcatColors.accentSoft else ConcatColors.raised)
                    .border(1.dp, if (splitOn) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(Radii.sm))
                    .clickable {
                        commit(draft.copy(splitCompare = if (splitOn) 0.0 else 0.5))
                    }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.colorStudio_splitShort),
                    style = ConcatType.badge,
                    color = if (splitOn) ConcatColors.accent else ConcatColors.fgMuted,
                )
            }
            IconAction(
                icon = ConcatIcons.Reset,
                label = stringResource(R.string.phoneCommon_reset),
                onClick = {
                    draft = ColorGradeParams()
                    onReset()
                },
                tint = ConcatColors.fgMuted,
                size = 18.dp,
                box = 34.dp,
            )
        },
        padding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs),
    ) {
        if (showScopes) {
            ColorScopesCard(
                scopes = scopes,
                mode = scopeMode,
                onMode = { scopeMode = it },
                onRefresh = onRefreshScopes,
            )
        }

        // 6 Horizontal Navigation Tabs
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            for (t in ColorTab.entries) {
                ChoiceChip(
                    text = stringResource(t.labelRes),
                    selected = tab == t,
                    onClick = { tab = t },
                )
            }
        }

        when (tab) {
            ColorTab.Match -> ColorMatchTab(
                draft = draft,
                busy = busy,
                onPickReference = onPickReference,
                onStrengthChange = { draft = draft.copy(matchStrength = it) },
                onStrengthDone = {
                    if (!draft.refImagePath.isNullOrBlank()) {
                        onApplyMatch(draft.matchStrength, draft.skinProtect)
                    } else {
                        commit(draft)
                    }
                },
                onSkinProtectChange = { on ->
                    val next = draft.copy(skinProtect = on)
                    draft = next
                    if (!next.refImagePath.isNullOrBlank()) {
                        onApplyMatch(next.matchStrength, on)
                    } else {
                        onUpdate(next)
                    }
                },
                onSplitToggle = { on ->
                    commit(draft.copy(splitCompare = if (on) 0.5 else 0.0))
                },
                onApplyMatch = { onApplyMatch(draft.matchStrength, draft.skinProtect) },
                onReset = {
                    draft = ColorGradeParams()
                    onReset()
                },
            )

            ColorTab.Basic -> BasicCorrectionTab(
                draft = draft,
                onDraft = { draft = it },
                onCommit = { commit(draft) },
            )

            ColorTab.Wheels -> ColorWheelsTab(
                draft = draft,
                onDraft = { draft = it },
                onCommit = { commit(it) },
            )

            ColorTab.Curves -> CurvesTab(
                draft = draft,
                onCommit = ::commit,
            )

            ColorTab.Hsl -> HslSecondaryTab(
                draft = draft,
                onDraft = { draft = it },
                onCommit = ::commit,
            )

            ColorTab.Creative -> CreativeTab(
                draft = draft,
                presets = presets,
                onDraft = { draft = it },
                onCommit = ::commit,
                onPickLut = onPickLut,
                onClearLut = { commit(draft.copy(lutPath = null)) },
                onOpenSavePreset = {
                    presetName = ""
                    savingPreset = true
                },
                onApplyPreset = { preset ->
                    draft = preset.params
                    onApplyPreset(preset)
                },
                onDeletePreset = onDeletePreset,
            )
        }
    }

    if (savingPreset) {
        AlertDialog(
            onDismissRequest = { savingPreset = false },
            containerColor = ConcatColors.launchRaised,
            title = { Text(stringResource(R.string.colorStudio_savePreset), style = ConcatType.title, color = ConcatColors.fg) },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.colorStudio_presetName)) },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = presetName.isNotBlank(),
                    onClick = {
                        onSavePreset(presetName.trim())
                        savingPreset = false
                    },
                ) { Text(stringResource(R.string.studio_save), color = ConcatColors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { savingPreset = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

// ── Tab 1: Color Match ───────────────────────────────────────────────────────────────────────────

@Composable
private fun ColorMatchTab(
    draft: ColorGradeParams,
    busy: Boolean,
    onPickReference: () -> Unit,
    onStrengthChange: (Double) -> Unit,
    onStrengthDone: () -> Unit,
    onSkinProtectChange: (Boolean) -> Unit,
    onSplitToggle: (Boolean) -> Unit,
    onApplyMatch: () -> Unit,
    onReset: () -> Unit,
) {
    val refPath = draft.refImagePath
    var thumb by remember(refPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(refPath) {
        thumb = if (refPath.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeThumbnailSafe(refPath, 240) }
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.lg))
            .background(ConcatColors.raised)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.lg))
            .padding(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Box(
            Modifier
                .size(width = 88.dp, height = 62.dp)
                .clip(RoundedCornerShape(Radii.md))
                .background(ConcatColors.page)
                .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.md))
                .clickable(onClick = onPickReference),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                ConcatIcon(ConcatIcons.Image, tint = ConcatColors.fgDim, size = 24.dp)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (refPath.isNullOrBlank()) stringResource(R.string.colorStudio_noReference)
                else File(refPath).name,
                style = ConcatType.label,
                color = ConcatColors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            GhostButton(
                text = stringResource(R.string.colorStudio_pickRef),
                icon = ConcatIcons.Image,
                height = 34.dp,
                onClick = onPickReference,
            )
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        AccentButton(
            text = if (busy) stringResource(R.string.colorStudio_matching) else stringResource(R.string.colorStudio_applyMatch),
            icon = if (busy) null else ConcatIcons.Pipette,
            enabled = !busy && !refPath.isNullOrBlank(),
            height = 38.dp,
            modifier = Modifier.weight(1f),
            onClick = onApplyMatch,
        )
        GhostButton(
            text = stringResource(R.string.phoneCommon_reset),
            icon = ConcatIcons.Reset,
            enabled = !busy,
            height = 38.dp,
            onClick = onReset,
        )
    }

    ValueSlider(
        label = stringResource(R.string.colorStudio_matchStrength),
        value = (draft.matchStrength * 100.0).toFloat(),
        range = 0f..100f,
        describe = { "${it.roundToInt()}%" },
        onChange = { onStrengthChange(it / 100.0) },
        onDone = onStrengthDone,
    )

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.colorStudio_skinProtect), style = ConcatType.label, color = ConcatColors.fg)
            Text(stringResource(R.string.colorStudio_skinProtectHint), style = ConcatType.caption, color = ConcatColors.fgDim)
        }
        Switch(checked = draft.skinProtect, onCheckedChange = onSkinProtectChange)
    }

    val splitActive = draft.splitCompare in 0.005..0.995
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.colorStudio_splitCompare), style = ConcatType.label, color = ConcatColors.fg)
            Text(stringResource(R.string.colorStudio_splitCompareHint), style = ConcatType.caption, color = ConcatColors.fgDim)
        }
        Switch(checked = splitActive, onCheckedChange = onSplitToggle)
    }
}

// ── Tab 2: Basic Correction (12 Lumetri Controls) ────────────────────────────────────────────────

@Composable
private fun BasicCorrectionTab(
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: () -> Unit,
) {
    ValueSlider(
        label = stringResource(R.string.colorStudio_temperature),
        value = draft.temperature.toFloat(),
        range = 2000f..11000f,
        describe = { "${it.roundToInt()} K" },
        onChange = { onDraft(draft.copy(temperature = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_tint),
        value = draft.tint.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(tint = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_exposure),
        value = draft.exposure.toFloat(),
        range = -3f..3f,
        describe = { String.format(Locale.US, "%+.2f EV", it) },
        onChange = { onDraft(draft.copy(exposure = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_contrast),
        value = draft.contrast.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(contrast = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_highlights),
        value = draft.highlights.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(highlights = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_shadows),
        value = draft.shadows.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(shadows = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_whites),
        value = draft.whites.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(whites = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_blacks),
        value = draft.blacks.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(blacks = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_saturation),
        value = draft.saturation.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(saturation = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_vibrance),
        value = draft.vibrance.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(vibrance = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_clarity),
        value = draft.clarity.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(clarity = it.toDouble())) },
        onDone = onCommit,
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_dehaze),
        value = draft.dehaze.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(dehaze = it.toDouble())) },
        onDone = onCommit,
    )
}

// ── Tab 3: 4 Interactive DaVinci Color Wheels ────────────────────────────────────────────────────

@Composable
private fun ColorWheelsTab(
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ColorWheelCard(
                title = stringResource(R.string.colorStudio_wheelLift),
                wheel = draft.lift,
                modifier = Modifier.weight(1f),
                onDraft = { onDraft(draft.copy(lift = it)) },
                onCommit = { onCommit(draft.copy(lift = it)) },
            )
            ColorWheelCard(
                title = stringResource(R.string.colorStudio_wheelGamma),
                wheel = draft.gamma,
                modifier = Modifier.weight(1f),
                onDraft = { onDraft(draft.copy(gamma = it)) },
                onCommit = { onCommit(draft.copy(gamma = it)) },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ColorWheelCard(
                title = stringResource(R.string.colorStudio_wheelGain),
                wheel = draft.gain,
                modifier = Modifier.weight(1f),
                onDraft = { onDraft(draft.copy(gain = it)) },
                onCommit = { onCommit(draft.copy(gain = it)) },
            )
            ColorWheelCard(
                title = stringResource(R.string.colorStudio_wheelOffset),
                wheel = draft.offset,
                modifier = Modifier.weight(1f),
                onDraft = { onDraft(draft.copy(offset = it)) },
                onCommit = { onCommit(draft.copy(offset = it)) },
            )
        }
    }
}

@Composable
private fun ColorWheelCard(
    title: String,
    wheel: WheelGrade,
    modifier: Modifier,
    onDraft: (WheelGrade) -> Unit,
    onCommit: (WheelGrade) -> Unit,
) {
    val curWheel by rememberUpdatedState(wheel)
    val curDraft by rememberUpdatedState(onDraft)
    val curCommit by rememberUpdatedState(onCommit)

    val (ux0, uy0) = rgbToWheelXy(wheel.r, wheel.g, wheel.b)

    Column(
        modifier
            .clip(RoundedCornerShape(Radii.lg))
            .background(ConcatColors.raised)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.lg))
            .padding(Spacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = ConcatType.label, color = ConcatColors.fg, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconAction(
                icon = ConcatIcons.Reset,
                label = stringResource(R.string.phoneCommon_reset),
                onClick = { curCommit(WheelGrade()) },
                tint = ConcatColors.fgDim,
                size = 14.dp,
                box = 24.dp,
            )
        }

        Canvas(
            Modifier
                .fillMaxWidth(0.86f)
                .aspectRatio(1f)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val radius = (min(size.width, size.height) / 2f - 8.dp.toPx()).coerceAtLeast(1f)

                        fun updateAt(pos: Offset): WheelGrade {
                            var dx = (pos.x - cx) / radius
                            var dy = -(pos.y - cy) / radius
                            val dist = hypot(dx, dy)
                            if (dist > 1f) {
                                dx /= dist
                                dy /= dist
                            }
                            val (r, g, b) = wheelXyToRgb(dx.toDouble(), dy.toDouble())
                            return curWheel.copy(r = r, g = g, b = b)
                        }

                        var latest = updateAt(down.position)
                        curDraft(latest)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.pressed } ?: break
                            change.consume()
                            latest = updateAt(change.position)
                            curDraft(latest)
                        }
                        curCommit(latest)
                    }
                },
        ) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = (min(size.width, size.height) / 2f - 8.dp.toPx()).coerceAtLeast(1f)
            // Hue ring + soft center desaturation matching exact RGB basis: 0°=R, 120°CW=B, 240°CW=G
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color(0xFFFF4040), // 0° Red
                        Color(0xFFFF40D0), // 60° CW Magenta
                        Color(0xFF4068FF), // 120° CW Blue
                        Color(0xFF30E0F0), // 180° Cyan
                        Color(0xFF40E060), // 240° CW Green
                        Color(0xFFFFE040), // 300° CW Yellow
                        Color(0xFFFF4040), // 360° Red
                    ),
                    center = center,
                ),
                radius = radius,
                center = center,
                alpha = 0.85f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1F2229), Color(0x991F2229), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.18f),
                radius = radius,
                center = center,
                style = Stroke(width = 1.2.dp.toPx()),
            )
            // Center crosshair
            val cross = 6.dp.toPx()
            drawLine(Color.White.copy(alpha = 0.28f), Offset(center.x - cross, center.y), Offset(center.x + cross, center.y), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.28f), Offset(center.x, center.y - cross), Offset(center.x, center.y + cross), 1.dp.toPx())

            // Draggable puck
            val px = center.x + (ux0.toFloat() * radius)
            val py = center.y - (uy0.toFloat() * radius)
            drawLine(Color.White.copy(alpha = 0.4f), center, Offset(px, py), 1.2.dp.toPx())
            drawCircle(Color.Black.copy(alpha = 0.65f), 9.dp.toPx(), Offset(px, py))
            drawCircle(Color.White, 7.dp.toPx(), Offset(px, py))
            drawCircle(ConcatColors.accent, 3.5.dp.toPx(), Offset(px, py))
        }

        // Luma slider under wheel
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.colorStudio_luma), style = ConcatType.badge, color = ConcatColors.fgDim)
            Spacer(Modifier.weight(1f))
            Text(String.format(Locale.US, "%+.2f", wheel.luma), style = ConcatType.badge, color = ConcatColors.accent)
        }
        Slider(
            value = wheel.luma.toFloat().coerceIn(-1f, 1f),
            onValueChange = { curDraft(curWheel.copy(luma = it.toDouble())) },
            onValueChangeFinished = { curCommit(curWheel) },
            valueRange = -1f..1f,
            colors = SliderDefaults.colors(
                thumbColor = ConcatColors.fgHot,
                activeTrackColor = ConcatColors.accent,
                inactiveTrackColor = ConcatColors.fieldActive,
            ),
            modifier = Modifier.height(26.dp),
        )
    }
}

private fun wheelXyToRgb(ux: Double, uy: Double): Triple<Double, Double, Double> {
    val r = ux.coerceIn(-1.0, 1.0)
    val g = (-0.5 * ux + 0.8660254 * uy).coerceIn(-1.0, 1.0)
    val b = (-0.5 * ux - 0.8660254 * uy).coerceIn(-1.0, 1.0)
    return Triple(r, g, b)
}

private fun rgbToWheelXy(r: Double, g: Double, b: Double): Pair<Double, Double> {
    var ux = (2.0 * r - g - b) / 3.0
    var uy = (g - b) / 1.7320508
    val len = hypot(ux, uy)
    if (len > 1.0) {
        ux /= len
        uy /= len
    }
    return ux to uy
}

// ── Tab 4: Interactive RGB & Hue Curves ──────────────────────────────────────────────────────────

@Composable
private fun CurvesTab(
    draft: ColorGradeParams,
    onCommit: (ColorGradeParams) -> Unit,
) {
    var channel by remember { mutableStateOf(CurveChannel.Rgb) }

    fun pointsFor(c: CurveChannel, g: ColorGradeParams): List<CurvePoint> = when (c) {
        CurveChannel.Rgb -> g.curveRgb
        CurveChannel.Red -> g.curveR
        CurveChannel.Green -> g.curveG
        CurveChannel.Blue -> g.curveB
        CurveChannel.HueVsSat -> g.hueVsSat
        CurveChannel.HueVsHue -> g.hueVsHue
        CurveChannel.HueVsLuma -> g.hueVsLuma
    }

    fun withPoints(c: CurveChannel, g: ColorGradeParams, pts: List<CurvePoint>): ColorGradeParams = when (c) {
        CurveChannel.Rgb -> g.copy(curveRgb = pts)
        CurveChannel.Red -> g.copy(curveR = pts)
        CurveChannel.Green -> g.copy(curveG = pts)
        CurveChannel.Blue -> g.copy(curveB = pts)
        CurveChannel.HueVsSat -> g.copy(hueVsSat = pts)
        CurveChannel.HueVsHue -> g.copy(hueVsHue = pts)
        CurveChannel.HueVsLuma -> g.copy(hueVsLuma = pts)
    }

    val stored = pointsFor(channel, draft)
    val defaultPts = remember(channel) {
        if (channel.hueCurve) {
            listOf(
                CurvePoint(0.0, 0.5),
                CurvePoint(0.25, 0.5),
                CurvePoint(0.5, 0.5),
                CurvePoint(0.75, 0.5),
                CurvePoint(1.0, 0.5),
            )
        } else {
            listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.5), CurvePoint(1.0, 1.0))
        }
    }
    var livePts by remember(channel, stored) {
        mutableStateOf(if (stored.size >= 2) stored.sortedBy { it.x } else defaultPts)
    }
    val curChannel by rememberUpdatedState(channel)
    val curDraft by rememberUpdatedState(draft)
    val curCommit by rememberUpdatedState(onCommit)

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        for (c in CurveChannel.entries) {
            ChoiceChip(
                text = stringResource(c.labelRes),
                selected = channel == c,
                onClick = { channel = c },
            )
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(186.dp)
            .clip(RoundedCornerShape(Radii.lg))
            .background(Color(0xFF0E1015))
            .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.lg))
            .padding(10.dp),
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(channel) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val nx = (down.position.x / w).coerceIn(0f, 1f).toDouble()
                        val ny = (1f - down.position.y / h).coerceIn(0f, 1f).toDouble()
                        val hitPx = 26.dp.toPx()

                        var working = livePts.toMutableList()
                        var activeIdx = working.indices.minByOrNull { idx ->
                            val pt = working[idx]
                            hypot(pt.x.toFloat() * w - down.position.x, (1f - pt.y.toFloat()) * h - down.position.y)
                        }?.takeIf { idx ->
                            val pt = working[idx]
                            hypot(pt.x.toFloat() * w - down.position.x, (1f - pt.y.toFloat()) * h - down.position.y) <= hitPx
                        } ?: -1

                        if (activeIdx < 0 && working.size < 7) {
                            working.add(CurvePoint(nx, ny))
                            working.sortBy { it.x }
                            activeIdx = working.indexOfFirst { abs(it.x - nx) < 1e-6 && abs(it.y - ny) < 1e-6 }
                            livePts = working.toList()
                        }

                        if (activeIdx >= 0) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.pressed } ?: break
                                change.consume()
                                val cx = (change.position.x / w).coerceIn(0f, 1f).toDouble()
                                val cy = (1f - change.position.y / h).coerceIn(0f, 1f).toDouble()
                                val pinnedX = when {
                                    activeIdx == 0 && curChannel.hueCurve -> 0.0
                                    activeIdx == working.lastIndex && curChannel.hueCurve -> 1.0
                                    activeIdx == 0 -> cx.coerceIn(0.0, (working.getOrNull(1)?.x ?: 0.5) - 0.03)
                                    activeIdx == working.lastIndex -> cx.coerceIn((working.getOrNull(activeIdx - 1)?.x ?: 0.5) + 0.03, 1.0)
                                    else -> cx.coerceIn(working[activeIdx - 1].x + 0.03, working[activeIdx + 1].x - 0.03)
                                }
                                working[activeIdx] = CurvePoint(pinnedX, cy)
                                livePts = working.toList()
                            }
                            curCommit(withPoints(curChannel, curDraft, livePts))
                        }
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            // 4x4 grid
            for (i in 1..3) {
                val frac = i / 4f
                drawLine(Color.White.copy(alpha = 0.08f), Offset(w * frac, 0f), Offset(w * frac, h), 1.dp.toPx())
                drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, h * frac), Offset(w, h * frac), 1.dp.toPx())
            }
            // Reference baseline (diagonal for RGB, 0.5 midline + hue spectrum bar for Hue curves)
            if (channel.hueCurve) {
                drawLine(Color.White.copy(alpha = 0.22f), Offset(0f, h * 0.5f), Offset(w, h * 0.5f), 1.dp.toPx())
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color(0xFFFF3B30),
                            Color(0xFFFFCC00),
                            Color(0xFF34C759),
                            Color(0xFF00C7BE),
                            Color(0xFF007AFF),
                            Color(0xFFAF52DE),
                            Color(0xFFFF3B30),
                        ),
                    ),
                    topLeft = Offset(0f, h - 4.dp.toPx()),
                    size = Size(w, 4.dp.toPx()),
                )
            } else {
                drawLine(Color.White.copy(alpha = 0.2f), Offset(0f, h), Offset(w, 0f), 1.dp.toPx())
            }

            // Smooth sampled curve path
            val path = Path()
            val steps = 48
            for (s in 0..steps) {
                val x = s.toDouble() / steps
                val y = sampleCurve(livePts, x)
                val px = (x * w).toFloat()
                val py = ((1.0 - y) * h).toFloat()
                if (s == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color = channel.tint, style = Stroke(width = 2.2.dp.toPx()))

            // Control point handles
            for (pt in livePts) {
                val c = Offset((pt.x * w).toFloat(), ((1.0 - pt.y) * h).toFloat())
                drawCircle(Color(0xFF0E1015), 7.dp.toPx(), c)
                drawCircle(channel.tint, 5.5.dp.toPx(), c)
                drawCircle(Color.White, 2.5.dp.toPx(), c)
            }
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.colorStudio_curveHint),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
            modifier = Modifier.weight(1f),
        )
        GhostButton(
            text = stringResource(R.string.colorStudio_resetCurve),
            icon = ConcatIcons.Reset,
            height = 32.dp,
            onClick = {
                livePts = defaultPts
                onCommit(withPoints(channel, draft, emptyList()))
            },
        )
    }
}

private fun sampleCurve(pts: List<CurvePoint>, x: Double): Double {
    if (pts.isEmpty()) return x
    if (x <= pts.first().x) return pts.first().y
    if (x >= pts.last().x) return pts.last().y
    for (i in 0 until pts.size - 1) {
        val a = pts[i]
        val b = pts[i + 1]
        if (x <= b.x) {
            val span = max(1e-6, b.x - a.x)
            val t = ((x - a.x) / span).coerceIn(0.0, 1.0)
            // Hermite smoothstep for clean filmic spline
            val s = t * t * (3.0 - 2.0 * t)
            return (a.y + (b.y - a.y) * s).coerceIn(0.0, 1.0)
        }
    }
    return pts.last().y
}

// ── Tab 5: 8-Channel HSL Secondary / Color Mixer ─────────────────────────────────────────────────

@Composable
private fun HslSecondaryTab(
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
) {
    var selectedBand by remember { mutableIntStateOf(0) }
    val active = draft.hsl.channel(selectedBand)

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        for (band in HSL_BANDS) {
            val ch = draft.hsl.channel(band.index)
            val edited = abs(ch.hue) > 0.5 || abs(ch.saturation) > 0.5 || abs(ch.luminance) > 0.5
            val selected = selectedBand == band.index
            Column(
                Modifier
                    .clip(RoundedCornerShape(Radii.md))
                    .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
                    .border(1.dp, if (selected) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(Radii.md))
                    .clickable { selectedBand = band.index }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(band.swatch)
                        .border(if (selected) 2.dp else 1.dp, Color.White.copy(alpha = if (selected) 0.9f else 0.25f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (edited) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White))
                    }
                }
                Text(stringResource(band.labelRes), style = ConcatType.badge, color = if (selected) ConcatColors.accent else ConcatColors.fg)
            }
        }
    }

    ValueSlider(
        label = stringResource(R.string.colorStudio_hslHue),
        value = active.hue.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(hsl = draft.hsl.withChannel(selectedBand, active.copy(hue = it.toDouble())))) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_hslSat),
        value = active.saturation.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(hsl = draft.hsl.withChannel(selectedBand, active.copy(saturation = it.toDouble())))) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_hslLuma),
        value = active.luminance.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(hsl = draft.hsl.withChannel(selectedBand, active.copy(luminance = it.toDouble())))) },
        onDone = { onCommit(draft) },
    )

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        GhostButton(
            text = stringResource(R.string.colorStudio_resetChannel),
            icon = ConcatIcons.Reset,
            height = 32.dp,
            onClick = { onCommit(draft.copy(hsl = draft.hsl.withChannel(selectedBand, HslChannel()))) },
        )
    }
}

// ── Tab 6: Creative, .cube LUT & Presets ─────────────────────────────────────────────────────────

@Composable
private fun CreativeTab(
    draft: ColorGradeParams,
    presets: List<ColorPreset>,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
    onPickLut: () -> Unit,
    onClearLut: () -> Unit,
    onOpenSavePreset: () -> Unit,
    onApplyPreset: (ColorPreset) -> Unit,
    onDeletePreset: (String) -> Unit,
) {
    ValueSlider(
        label = stringResource(R.string.colorStudio_fadedFilm),
        value = draft.fadedFilm.toFloat(),
        range = 0f..100f,
        describe = { "${it.roundToInt()}%" },
        onChange = { onDraft(draft.copy(fadedFilm = it.toDouble())) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_sharpen),
        value = draft.sharpen.toFloat(),
        range = 0f..100f,
        describe = { "${it.roundToInt()}%" },
        onChange = { onDraft(draft.copy(sharpen = it.toDouble())) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_vignetteAmount),
        value = draft.vignetteAmount.toFloat(),
        range = -100f..100f,
        describe = ::signedInt,
        onChange = { onDraft(draft.copy(vignetteAmount = it.toDouble())) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_vignetteFeather),
        value = draft.vignetteFeather.toFloat(),
        range = 0f..100f,
        describe = { "${it.roundToInt()}%" },
        onChange = { onDraft(draft.copy(vignetteFeather = it.toDouble())) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_filmGrain),
        value = draft.filmGrain.toFloat(),
        range = 0f..100f,
        describe = { "${it.roundToInt()}%" },
        onChange = { onDraft(draft.copy(filmGrain = it.toDouble())) },
        onDone = { onCommit(draft) },
    )

    // .cube 3D LUT row
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(ConcatColors.raised)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.colorStudio_lutCube), style = ConcatType.label, color = ConcatColors.fg)
            Text(
                draft.lutPath?.let { File(it).name } ?: stringResource(R.string.colorStudio_noLut),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!draft.lutPath.isNullOrBlank()) {
            IconAction(ConcatIcons.Trash, stringResource(R.string.common_delete), onClearLut, tint = ConcatColors.danger, size = 16.dp, box = 32.dp)
        }
        GhostButton(text = stringResource(R.string.colorStudio_pickLut), height = 32.dp, onClick = onPickLut)
    }

    if (!draft.lutPath.isNullOrBlank()) {
        ValueSlider(
            label = stringResource(R.string.colorStudio_lutStrength),
            value = draft.lutStrength.toFloat(),
            range = 0f..100f,
            describe = { "${it.roundToInt()}%" },
            onChange = { onDraft(draft.copy(lutStrength = it.toDouble())) },
            onDone = { onCommit(draft) },
        )
    }

    // Presets
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.colorStudio_presets), style = ConcatType.label, color = ConcatColors.fg, modifier = Modifier.weight(1f))
        GhostButton(
            text = stringResource(R.string.colorStudio_savePreset),
            icon = ConcatIcons.Save,
            height = 32.dp,
            onClick = onOpenSavePreset,
        )
    }
    if (presets.isEmpty()) {
        Text(stringResource(R.string.colorStudio_noPresets), style = ConcatType.caption, color = ConcatColors.fgDim)
    } else {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            for (preset in presets) {
                Row(
                    Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(ConcatColors.raised)
                        .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(17.dp))
                        .clickable { onApplyPreset(preset) }
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(preset.name, style = ConcatType.label, color = ConcatColors.fg, maxLines = 1)
                    IconAction(
                        icon = ConcatIcons.Close,
                        label = stringResource(R.string.common_delete),
                        onClick = { onDeletePreset(preset.name) },
                        tint = ConcatColors.fgDim,
                        size = 13.dp,
                        box = 24.dp,
                    )
                }
            }
        }
    }
}

// ── Live CPU RGB Histogram & Luma Waveform Scopes Card ───────────────────────────────────────────

@Composable
private fun ColorScopesCard(
    scopes: ColorScopes?,
    mode: Int,
    onMode: (Int) -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(Color(0xFF0A0C10))
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
            .padding(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChoiceChip(stringResource(R.string.colorStudio_histogram), selected = mode == 0, onClick = { onMode(0) })
            ChoiceChip(stringResource(R.string.colorStudio_waveform), selected = mode == 1, onClick = { onMode(1) })
            Spacer(Modifier.weight(1f))
            IconAction(ConcatIcons.Reset, stringResource(R.string.colorStudio_refreshScopes), onRefresh, tint = ConcatColors.fgDim, size = 15.dp, box = 26.dp)
        }
        Box(Modifier.fillMaxWidth().height(76.dp), contentAlignment = Alignment.Center) {
            if (scopes == null) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = ConcatColors.accent, strokeWidth = 2.dp)
            } else if (mode == 0) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    for (i in 1..3) {
                        val y = h * (i / 4f)
                        drawLine(Color.White.copy(alpha = 0.07f), Offset(0f, y), Offset(w, y), 1f)
                    }
                    fun drawChannel(bins: FloatArray, tint: Color) {
                        if (bins.size < 2) return
                        val fill = Path().apply { moveTo(0f, h) }
                        val stroke = Path()
                        for (i in bins.indices) {
                            val x = w * i / (bins.size - 1)
                            val y = h * (1f - bins[i].coerceIn(0f, 1f))
                            fill.lineTo(x, y)
                            if (i == 0) stroke.moveTo(x, y) else stroke.lineTo(x, y)
                        }
                        fill.lineTo(w, h)
                        fill.close()
                        drawPath(fill, color = tint.copy(alpha = 0.32f))
                        drawPath(stroke, color = tint.copy(alpha = 0.9f), style = Stroke(width = 1.4.dp.toPx()))
                    }
                    drawChannel(scopes.histLuma, Color.White.copy(alpha = 0.45f))
                    drawChannel(scopes.histR, Color(0xFFFF4D4D))
                    drawChannel(scopes.histG, Color(0xFF4DE080))
                    drawChannel(scopes.histB, Color(0xFF4DA6FF))
                }
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    val cols = scopes.waveformCols.coerceAtLeast(1)
                    val rows = scopes.waveformRows.coerceAtLeast(1)
                    val cellW = size.width / cols
                    val cellH = size.height / rows
                    drawLine(Color.White.copy(alpha = 0.1f), Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), 1f)
                    for (c in 0 until cols) {
                        for (r in 0 until rows) {
                            val idx = c * rows + r
                            if (idx >= scopes.waveform.size) continue
                            val density = scopes.waveform[idx].coerceIn(0f, 1f)
                            if (density > 0.02f) {
                                val yTop = (rows - 1 - r) * cellH
                                drawRect(
                                    color = Color(0xFF38F2A6).copy(alpha = (0.15f + density * 0.85f).coerceIn(0f, 1f)),
                                    topLeft = Offset(c * cellW, yTop),
                                    size = Size(cellW + 0.5f, cellH + 0.5f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun signedInt(v: Float): String {
    val n = v.roundToInt()
    return if (n > 0) "+$n" else "$n"
}

private fun decodeThumbnailSafe(path: String, maxSide: Int): Bitmap? {
    return try {
        val file = File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (max(w / sample, h / sample) > maxSide * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    } catch (_: Throwable) {
        null
    }
}
