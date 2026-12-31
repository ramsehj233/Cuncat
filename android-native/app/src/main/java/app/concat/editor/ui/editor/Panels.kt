// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.concat.editor.R
import app.concat.editor.api.AppliedEffect
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.Commands
import app.concat.editor.api.PackageInfo
import app.concat.editor.api.ParamInfo
import app.concat.editor.api.ProjectFrameMask
import app.concat.editor.api.ProjectView
import app.concat.editor.api.VoiceStatusInfo
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.json.JSONObject

/*
 * The tools' sub-panels: what opens above the toolbar when a tool has
 * options. Sliders apply when the finger lifts (one undo
 * step each), chips at once; the check closes the panel.
 */

private val SPEEDS = listOf(0.25, 0.5, 1.0, 1.5, 2.0, 3.0, 5.0)

/** Speed on a log rail from 0.1x to 10x, with the usual stops as chips. */
@Composable
fun SpeedPanel(clip: Clip, onApply: (Double) -> Unit, onClose: () -> Unit) {
    // The rail is log2 of the speed, so 1x sits in the middle.
    var rail by remember(clip.id) { mutableFloatStateOf(log2(clip.speed).toFloat()) }
    ToolPanel(stringResource(R.string.common_speed), onClose = onClose, onConfirm = onClose) {
        ValueSlider(
            stringResource(R.string.common_speed),
            rail,
            log2(0.1).toFloat()..log2(10.0).toFloat(),
            { "%.2fx".format(2.0.pow(it.toDouble())) },
            onChange = { rail = it },
            onDone = { onApply(roundSpeed(2.0.pow(rail.toDouble()))) },
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for (speed in SPEEDS) {
                ChoiceChip(
                    if (speed < 1) "${speed}x" else "${speed.toInt()}${if (speed % 1.0 != 0.0) ".5" else ""}x",
                    selected = abs(clip.speed - speed) < 1e-3,
                    onClick = {
                        rail = log2(speed).toFloat()
                        onApply(speed)
                    },
                )
            }
        }
        PanelLabel(stringResource(R.string.phonePanels_duration, "%.1f".format(clip.duration), "%.2f".format(clip.speed)))
    }
}

private fun log2(value: Double) = ln(value.coerceAtLeast(1e-3)) / ln(2.0)
private fun roundSpeed(value: Double) = (value * 100).toInt() / 100.0

/** The clip's gain (0 to 200%) plus CapCut-style Noise Reduction, Voice Enhancement, and Loudness Normalization. */
@Composable
fun VolumePanel(
    clip: Clip,
    onApply: (Double) -> Unit,
    onMute: () -> Unit,
    onDetachAudio: () -> Unit,
    onOpenVocalIsolation: () -> Unit = {},
    onAudioProcessor: (packageId: String, enabled: Boolean, params: Map<String, Double>) -> Unit,
    onClose: () -> Unit,
) {
    var value by remember(clip.id) { mutableFloatStateOf(clip.volume.toFloat()) }
    val denoise = clip.filters.firstOrNull { it.id == "concat.denoise" && it.enabled }
    val enhance = clip.filters.firstOrNull { it.id == "concat.enhance-voice" && it.enabled }
    val loudness = clip.filters.firstOrNull { it.id == "concat.loudness" && it.enabled }
    var denoiseStrength by remember(clip.id, denoise?.params?.get("strength")) {
        mutableFloatStateOf((denoise?.params?.get("strength") ?: 70.0).toFloat())
    }
    var enhanceAmount by remember(clip.id, enhance?.params?.get("amount")) {
        mutableFloatStateOf((enhance?.params?.get("amount") ?: 60.0).toFloat())
    }

    ToolPanel(stringResource(R.string.phoneCommon_volume), onClose = onClose, onConfirm = onClose) {
        ValueSlider(
            stringResource(R.string.phoneCommon_volume),
            value,
            0f..2f,
            { "${(it * 100).toInt()}%" },
            onChange = { value = it },
            onDone = { onApply(value.toDouble()) },
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            for (preset in listOf(0.0, 0.5, 1.0, 1.5, 2.0)) {
                ChoiceChip("${(preset * 100).toInt()}%", selected = abs(clip.volume - preset) < 1e-3, onClick = {
                    value = preset.toFloat()
                    onApply(preset)
                })
            }
        }
        if (clip.kind == ClipKind.Video) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                ChoiceChip(stringResource(if (clip.muted) R.string.phonePanels_mutedTap else R.string.phonePanels_muteClip), selected = clip.muted, onClick = onMute)
                ChoiceChip(stringResource(R.string.studio_detachAudio), selected = false, onClick = onDetachAudio)
            }
        }
        PanelLabel(stringResource(R.string.phonePanels_audioCleanup))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ChoiceChip(
                stringResource(R.string.clipInspector_reduceNoise),
                selected = denoise != null,
                onClick = {
                    onAudioProcessor("concat.denoise", denoise == null, mapOf("strength" to denoiseStrength.toDouble()))
                },
            )
            ChoiceChip(
                stringResource(R.string.clipInspector_enhanceVoice),
                selected = enhance != null,
                onClick = {
                    onAudioProcessor("concat.enhance-voice", enhance == null, mapOf("amount" to enhanceAmount.toDouble()))
                },
            )
            ChoiceChip(
                stringResource(R.string.clipInspector_normalizeLoudness),
                selected = loudness != null,
                onClick = {
                    onAudioProcessor("concat.loudness", loudness == null, mapOf("target" to -23.0))
                },
            )
            ChoiceChip(
                stringResource(R.string.vocalIso_title),
                selected = clip.hasVocalIsolation,
                onClick = onOpenVocalIsolation,
            )
        }
        if (denoise != null) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for ((labelRes, level) in listOf(
                    R.string.phonePanels_noiseLight to 35.0,
                    R.string.phonePanels_noiseMedium to 70.0,
                    R.string.phonePanels_noiseDeep to 100.0,
                )) {
                    ChoiceChip(
                        stringResource(labelRes),
                        selected = abs(denoiseStrength.toDouble() - level) <= 5.0,
                        onClick = {
                            denoiseStrength = level.toFloat()
                            onAudioProcessor("concat.denoise", true, mapOf("strength" to level))
                        },
                    )
                }
            }
            ValueSlider(
                "${stringResource(R.string.clipInspector_reduceNoise)} · ${stringResource(R.string.clipInspector_strength)}",
                denoiseStrength,
                0f..100f,
                { "${it.toInt()}%" },
                onChange = { denoiseStrength = it },
                onDone = { onAudioProcessor("concat.denoise", true, mapOf("strength" to denoiseStrength.toDouble())) },
            )
        }
        if (enhance != null) {
            ValueSlider(
                "${stringResource(R.string.clipInspector_enhanceVoice)} · ${stringResource(R.string.clipInspector_strength)}",
                enhanceAmount,
                0f..100f,
                { "${it.toInt()}%" },
                onChange = { enhanceAmount = it },
                onDone = { onAudioProcessor("concat.enhance-voice", true, mapOf("amount" to enhanceAmount.toDouble())) },
            )
        }
    }
}

/**
 * Flexible Vocal Isolation & Voice Filter studio:
 * - Row 1 (Engine): Fast (EQ / Real-time DSP, zero download) | AI (Offline ONNX 2-Stems, download-on-demand)
 * - Row 2 (Output): Keep Vocals | Instrumental | Split 2 Tracks (AI mode only)
 * - Strength slider (0%–100%), Apply, Reset, and non-blocking background progress + Cancel.
 */
@Composable
fun VocalIsolationPanel(
    clip: Clip,
    voiceStatus: VoiceStatusInfo,
    isolating: Pair<Boolean, Float>?,
    cancelling: Boolean,
    onRefreshStatus: () -> Unit,
    onDownloadModel: () -> Unit,
    onApply: (engineMode: String, isolationMode: String, strength: Int) -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    LaunchedEffect(Unit) { onRefreshStatus() }

    val existingFastKeep = clip.filters.firstOrNull { it.id == EditorViewModel.FAST_VOCAL_KEEP_ID && it.enabled }
    val existingFastRemove = clip.filters.firstOrNull { it.id == EditorViewModel.FAST_VOCAL_REMOVE_ID && it.enabled }
    val existingAi = clip.voice

    val initEngine = if (existingAi != null) "ai" else "fast"
    val initMode = when {
        existingAi != null -> {
            val v = existingAi.optDouble("voice", 1.0)
            val b = existingAi.optDouble("background", 0.0)
            if (v >= b) "keepVocals" else "keepInstrumental"
        }
        existingFastRemove != null -> "keepInstrumental"
        else -> "keepVocals"
    }
    val initStrength = when {
        existingAi != null -> {
            val v = existingAi.optDouble("voice", 1.0)
            val b = existingAi.optDouble("background", 0.0)
            ((1.0 - minOf(v, b)).coerceIn(0.0, 1.0) * 100.0).roundToInt().toFloat()
        }
        existingFastRemove != null -> (existingFastRemove.params["strength"] ?: 80.0).toFloat().coerceIn(0f, 100f)
        existingFastKeep != null -> (existingFastKeep.params["strength"] ?: 80.0).toFloat().coerceIn(0f, 100f)
        else -> 80f
    }

    var engineMode by remember(clip.id, initEngine) { mutableStateOf(initEngine) }
    var isolationMode by remember(clip.id, initMode) { mutableStateOf(initMode) }
    var strength by remember(clip.id, initStrength) { mutableFloatStateOf(initStrength) }

    val modelSizeMb = ((voiceStatus.sizeBytes / 1_000_000L).coerceAtLeast(1L)).toInt()
    val isBusy = isolating != null

    ToolPanel(stringResource(R.string.vocalIso_title), onClose = onClose, onConfirm = onClose) {
        // Row 1: Engine selection — Cepat (EQ) | AI (Offline)
        PanelLabel(stringResource(R.string.vocalIso_engineLabel))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            ChoiceChip(
                stringResource(R.string.vocalIso_engineFast),
                selected = engineMode == "fast",
                onClick = {
                    engineMode = "fast"
                    if (isolationMode == "splitBoth") isolationMode = "keepVocals"
                },
            )
            ChoiceChip(
                stringResource(R.string.vocalIso_engineAi),
                selected = engineMode == "ai",
                onClick = { engineMode = "ai" },
            )
        }

        // Row 2: Output mode — Simpan Vokal | Instrumental | Pisah 2 Track (AI only)
        PanelLabel(stringResource(R.string.vocalIso_outputLabel))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            ChoiceChip(
                stringResource(R.string.vocalIso_keepVocals),
                selected = isolationMode == "keepVocals",
                onClick = { isolationMode = "keepVocals" },
            )
            ChoiceChip(
                stringResource(R.string.vocalIso_keepInstrumental),
                selected = isolationMode == "keepInstrumental",
                onClick = { isolationMode = "keepInstrumental" },
            )
            if (engineMode == "ai") {
                ChoiceChip(
                    stringResource(R.string.vocalIso_splitBoth),
                    selected = isolationMode == "splitBoth",
                    onClick = { isolationMode = "splitBoth" },
                )
            }
        }

        Text(
            stringResource(
                when {
                    engineMode == "fast" -> R.string.vocalIso_fastHint
                    isolationMode == "splitBoth" -> R.string.vocalIso_splitHint
                    else -> R.string.vocalIso_aiHint
                },
            ),
            style = ConcatType.caption,
            color = ConcatColors.fgMuted,
        )

        // On-demand download notice when AI is selected and the 2-stems model isn't installed yet
        if (engineMode == "ai" && !voiceStatus.installed && !isBusy) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radii.md))
                    .background(ConcatColors.panel)
                    .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    stringResource(R.string.vocalIso_modelMissing, modelSizeMb),
                    style = ConcatType.caption,
                    color = ConcatColors.fg,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    AccentButton(
                        text = stringResource(R.string.vocalIso_downloadModel, modelSizeMb),
                        onClick = onDownloadModel,
                        height = 34.dp,
                        modifier = Modifier.weight(1f),
                    )
                    GhostButton(
                        text = stringResource(R.string.vocalIso_switchToFast),
                        onClick = {
                            engineMode = "fast"
                            if (isolationMode == "splitBoth") isolationMode = "keepVocals"
                        },
                        height = 34.dp,
                    )
                }
            }
        }

        // Background progress card (download or ONNX separation)
        if (isolating != null) {
            val (fetching, fraction) = isolating
            val pct = (fraction * 100f).toInt().coerceIn(0, 100)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radii.md))
                    .background(ConcatColors.panel)
                    .border(1.dp, ConcatColors.accent.copy(alpha = 0.5f), RoundedCornerShape(Radii.md))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        if (cancelling) {
                            stringResource(R.string.common_cancel) + "…"
                        } else {
                            stringResource(
                                if (fetching) R.string.vocalIso_downloading else R.string.vocalIso_separating,
                                pct,
                            )
                        },
                        style = ConcatType.caption,
                        color = ConcatColors.fg,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.common_cancel),
                        style = ConcatType.caption,
                        color = if (cancelling) ConcatColors.fgMuted else ConcatColors.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(Radii.sm))
                            .clickable(enabled = !cancelling, onClick = onCancel)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (fraction <= 0.005f && !cancelling) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = ConcatColors.accent,
                        trackColor = ConcatColors.raised,
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = ConcatColors.accent,
                        trackColor = ConcatColors.raised,
                    )
                }
            }
        }

        // Intensity / Strength slider (0%–100%)
        if (isolationMode != "splitBoth") {
            ValueSlider(
                label = stringResource(R.string.clipInspector_strength),
                value = strength,
                range = 0f..100f,
                describe = { "${it.roundToInt()}%" },
                onChange = { strength = it },
                onDone = {},
            )
        }

        // Apply & Reset action buttons
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            AccentButton(
                text = stringResource(R.string.common_apply),
                onClick = { onApply(engineMode, isolationMode, strength.roundToInt()) },
                enabled = !isBusy,
                height = 36.dp,
                modifier = Modifier.weight(1f),
            )
            GhostButton(
                text = stringResource(R.string.common_reset),
                onClick = {
                    strength = 80f
                    onReset()
                },
                enabled = !isBusy && clip.hasVocalIsolation,
                height = 36.dp,
            )
        }
    }
}

/** How see-through a picture or title is. */
@Composable
fun OpacityPanel(clip: Clip, onApply: (Double) -> Unit, onClose: () -> Unit) {
    var value by remember(clip.id) { mutableFloatStateOf(clip.opacity.toFloat()) }
    ToolPanel(stringResource(R.string.common_opacity), onClose = onClose, onConfirm = onClose) {
        ValueSlider(stringResource(R.string.common_opacity), value, 0f..1f, { "${(it * 100).toInt()}%" }, onChange = { value = it }, onDone = { onApply(value.toDouble()) })
    }
}

private data class SpliceOption(
    val id: String,
    val labelRes: Int,
    val backColor: Color,
    val frontColor: Color,
    val overlapColor: Color,
)

private val SPLICE_OPTIONS = listOf(
    SpliceOption("normal", R.string.clipInspector_normal, Color(0xFF3E4656), Color(0xFF8EA4C8), Color(0xFF8EA4C8)),
    SpliceOption("darken", R.string.clipInspector_darken, Color(0xFF6B7B94), Color(0xFF2B3240), Color(0xFF1A1E26)),
    SpliceOption("lighten", R.string.clipInspector_lighten, Color(0xFF384252), Color(0xFFCEDCF2), Color(0xFFEBF3FF)),
    SpliceOption("screen", R.string.clipInspector_screen, Color(0xFF3C4D66), Color(0xFF82B8FF), Color(0xFFD6ECFF)),
    SpliceOption("overlay", R.string.clipInspector_overlay, Color(0xFF283447), Color(0xFF6BA6FF), Color(0xFF3D7AE0)),
    SpliceOption("hard-light", R.string.clipInspector_hardLight, Color(0xFF212B3B), Color(0xFF9AC5FF), Color(0xFF1F5EC9)),
    SpliceOption("soft-light", R.string.clipInspector_softLight, Color(0xFF374354), Color(0xFF9BB4D6), Color(0xFF6C88B2)),
    SpliceOption("multiply", R.string.clipInspector_multiply, Color(0xFF607494), Color(0xFF475C7D), Color(0xFF1C273B)),
    SpliceOption("color-burn", R.string.clipInspector_colorBurn, Color(0xFF6E5346), Color(0xFF42271D), Color(0xFF1C0C08)),
    SpliceOption("color-dodge", R.string.clipInspector_colorDodge, Color(0xFF3B4E6B), Color(0xFFA8D4FF), Color(0xFFFFFFFF)),
    SpliceOption("add", R.string.clipInspector_add, Color(0xFF3A4963), Color(0xFF88BEFF), Color(0xFFF0F8FF)),
)

/**
 * CapCut-style Splice / Blend panel for overlays and visual clips:
 * offers Normal, Darken (Pergelap), Lighten (Percerah), Filter (Screen), Overlay,
 * Hard Light (Keras), Soft Light (Lembut), Multiply, Color Burn, Color Dodge, and Linear Dodge (Add),
 * paired with a live Opacity slider directly underneath.
 */
@Composable
fun SplicePanel(
    clip: Clip,
    onBlend: (String) -> Unit,
    onOpacity: (Double) -> Unit,
    onClose: () -> Unit,
) {
    var opacity by remember(clip.id, clip.opacity) { mutableFloatStateOf(clip.opacity.toFloat()) }
    ToolPanel(stringResource(R.string.splice_panelTitle), onClose = onClose, onConfirm = onClose) {
        PanelLabel(stringResource(R.string.splice_hint))
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(SPLICE_OPTIONS, key = { it.id }) { option ->
                val selected = clip.blend == option.id
                Column(
                    modifier = Modifier
                        .width(74.dp)
                        .clip(RoundedCornerShape(Radii.md))
                        .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
                        .border(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) ConcatColors.accent else ConcatColors.line,
                            shape = RoundedCornerShape(Radii.md),
                        )
                        .clickable { onBlend(option.id) }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Dual-disc blend swatch illustrating how the overlay meets the footage beneath.
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(Radii.sm))
                            .background(ConcatColors.well),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .align(Alignment.CenterStart)
                                .padding(start = 4.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(option.backColor),
                        )
                        Box(
                            Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 4.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(option.frontColor),
                        )
                        Box(
                            Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(option.overlapColor),
                        )
                    }
                    Text(
                        text = stringResource(option.labelRes),
                        style = ConcatType.badge,
                        color = if (selected) ConcatColors.accent else ConcatColors.fg,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        ValueSlider(
            label = stringResource(R.string.common_opacity),
            value = opacity,
            range = 0f..1f,
            describe = { "${(it * 100).toInt()}%" },
            onChange = { opacity = it },
            onDone = { onOpacity(opacity.toDouble()) },
        )
    }
}

/** Sound ramps in and out. */
@Composable
fun FadePanel(clip: Clip, onApply: (Double, Double) -> Unit, onClose: () -> Unit) {
    val most = (clip.duration / 2).coerceIn(0.1, 5.0).toFloat()
    var fadeIn by remember(clip.id) { mutableFloatStateOf(clip.fadeIn.toFloat().coerceAtMost(most)) }
    var fadeOut by remember(clip.id) { mutableFloatStateOf(clip.fadeOut.toFloat().coerceAtMost(most)) }
    ToolPanel(stringResource(R.string.motion_fade), onClose = onClose, onConfirm = onClose) {
        ValueSlider(stringResource(R.string.clipInspector_fadeIn), fadeIn, 0f..most, { "%.1fs".format(it) }, onChange = { fadeIn = it }, onDone = { onApply(fadeIn.toDouble(), fadeOut.toDouble()) })
        ValueSlider(stringResource(R.string.clipInspector_fadeOut), fadeOut, 0f..most, { "%.1fs".format(it) }, onChange = { fadeOut = it }, onDone = { onApply(fadeIn.toDouble(), fadeOut.toDouble()) })
    }
}

val TEXT_COLOURS = listOf(
    "#ffffff", "#000000", "#cbf53f", "#ffe01b", "#ff9f0a", "#ff6b1a",
    "#ff375f", "#ff4da6", "#bf5af2", "#0a84ff", "#00f5ff", "#30d158",
    "#f2cf7e", "#faf6ee",
)

private val PLATE_COLOURS = listOf(
    "#0e1015cc", "#000000a8", "#ffffffdd", "#d91e2ae8", "#c6f432ee",
    "#0a84ffdd", "#ff375fdd", "#bf5af2dd", "#ffe01bee",
)

fun colourOf(hex: String): Color = try {
    val clean = hex.trim()
    if (clean.startsWith("#") && clean.length == 9) {
        val rrggbb = clean.substring(1, 7)
        val aa = clean.substring(7, 9)
        Color(android.graphics.Color.parseColor("#$aa$rrggbb"))
    } else {
        Color(android.graphics.Color.parseColor(clean))
    }
} catch (_: Exception) {
    Color.White
}

@Composable
private fun SwatchRow(colors: List<String>, selected: String, onPick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (hex in colors) {
            val picked = hex.equals(selected, ignoreCase = true)
            Box(
                Modifier.size(32.dp).clip(CircleShape)
                    .border(if (picked) 2.dp else 1.dp, if (picked) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                    .padding(if (picked) 4.dp else 0.dp)
                    .clip(CircleShape)
                    .background(colourOf(hex))
                    .clickable { onPick(hex) },
            )
        }
    }
}

/**
 * CapCut-style rich title editor: 4 tabs (Text, Templates, Fonts with 110+ bundled typefaces,
 * and Style with bold/weight, italic, underline, strikethrough, case, alignment, shadow,
 * stroke width & color, background plate & radius, and opacity).
 */
@Composable
fun TextPanel(
    existing: Clip?,
    fonts: List<String>,
    onLiveChange: (style: JSONObject) -> Unit,
    onSave: (style: JSONObject) -> Unit,
    onApplyToAll: (style: JSONObject) -> Unit,
    onPerspective: (pitch: Double, yaw: Double, roll: Double, depth: Double, zoom: Double) -> Unit = { _, _, _, _, _ -> },
    perspectiveEditing: Boolean = false,
    onTogglePerspectiveOverlay: (Boolean) -> Unit = {},
    onCornerPin: (CornerPinState) -> Unit = {},
    onApplyCornerPinAll: (CornerPinState, Double, Double, Double, Double, Double) -> Unit = { _, _, _, _, _, _ -> },
    onOpenTranslate: (() -> Unit)? = null,
    onClose: () -> Unit,
    caption: Boolean = false,
) {
    val context = LocalContext.current
    val style = existing?.text
    var syncedId by remember { mutableStateOf(existing?.id) }
    var createdHere by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var content by remember { mutableStateOf(style?.optString("content") ?: "") }
    var fontFamily by remember { mutableStateOf(style?.optString("fontFamily")?.ifBlank { null } ?: "Hanken Grotesk") }
    var size by remember { mutableFloatStateOf((style?.optDouble("fontSize", 0.08) ?: 0.08).toFloat()) }
    var weight by remember { mutableStateOf(style?.optDouble("fontWeight", 700.0) ?: 700.0) }
    var italic by remember { mutableStateOf(style?.optBoolean("italic", false) ?: false) }
    var underline by remember { mutableStateOf(style?.optBoolean("underline", false) ?: false) }
    var strikethrough by remember { mutableStateOf(style?.optBoolean("strikethrough", false) ?: false) }
    var textCase by remember { mutableStateOf(style?.optString("textCase")?.ifBlank { null } ?: "original") }
    var align by remember { mutableStateOf(style?.optString("align")?.ifBlank { null } ?: "center") }
    var colour by remember { mutableStateOf(style?.optString("color")?.ifBlank { null } ?: "#ffffff") }
    var opacity by remember { mutableFloatStateOf((style?.optDouble("opacity", 1.0) ?: 1.0).toFloat()) }
    var shadow by remember { mutableStateOf(style?.optBoolean("shadow", true) ?: true) }
    var strokeWidth by remember { mutableFloatStateOf((style?.optDouble("strokeWidth", 0.0) ?: 0.0).toFloat()) }
    var strokeColor by remember { mutableStateOf(style?.optString("strokeColor")?.ifBlank { null } ?: "#000000") }
    var background by remember { mutableStateOf(style?.optString("background") ?: "") }
    var backgroundRadius by remember { mutableFloatStateOf((style?.optDouble("backgroundRadius", 0.015) ?: 0.015).toFloat()) }
    var fontSearch by remember { mutableStateOf("") }
    var userEditedText by remember { mutableStateOf(false) }

    // Keep active tab & in-progress edits when a newly added text clip gets its ID from live preview;
    // reload fields cleanly when switching to a genuinely different clip.
    LaunchedEffect(existing?.id) {
        val nextId = existing?.id
        if (nextId != syncedId) {
            if (syncedId == null && nextId != null && createdHere) {
                syncedId = nextId
            } else {
                syncedId = nextId
                createdHere = false
                userEditedText = false
                val s = existing?.text
                tab = 0
                content = s?.optString("content") ?: ""
                fontFamily = s?.optString("fontFamily")?.ifBlank { null } ?: "Hanken Grotesk"
                size = (s?.optDouble("fontSize", 0.08) ?: 0.08).toFloat()
                weight = s?.optDouble("fontWeight", 700.0) ?: 700.0
                italic = s?.optBoolean("italic", false) ?: false
                underline = s?.optBoolean("underline", false) ?: false
                strikethrough = s?.optBoolean("strikethrough", false) ?: false
                textCase = s?.optString("textCase")?.ifBlank { null } ?: "original"
                align = s?.optString("align")?.ifBlank { null } ?: "center"
                colour = s?.optString("color")?.ifBlank { null } ?: "#ffffff"
                opacity = (s?.optDouble("opacity", 1.0) ?: 1.0).toFloat()
                shadow = s?.optBoolean("shadow", true) ?: true
                strokeWidth = (s?.optDouble("strokeWidth", 0.0) ?: 0.0).toFloat()
                strokeColor = s?.optString("strokeColor")?.ifBlank { null } ?: "#000000"
                background = s?.optString("background") ?: ""
                backgroundRadius = (s?.optDouble("backgroundRadius", 0.015) ?: 0.015).toFloat()
            }
        }
    }

    val allFonts = remember(fonts) {
        if (fonts.isNotEmpty()) fonts else FontCatalog.familyNames(context)
    }
    val filteredFonts = remember(allFonts, fontSearch) {
        val q = fontSearch.trim()
        if (q.isEmpty()) allFonts else allFonts.filter { it.contains(q, ignoreCase = true) }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(syncedId) { if (syncedId == null && tab == 0) focus.requestFocus() }

    fun buildStyle(textOverride: String? = null): JSONObject {
        val clean = (textOverride ?: content).trim().ifBlank { "Text" }
        return Commands.textStyleFull(
            base = style,
            content = clean,
            fontFamily = fontFamily,
            fontSize = size.toDouble(),
            fontWeight = weight,
            italic = italic,
            underline = underline,
            strikethrough = strikethrough,
            textCase = textCase,
            align = align,
            color = colour,
            opacity = opacity.toDouble(),
            shadow = shadow,
            strokeWidth = strokeWidth.toDouble(),
            strokeColor = strokeColor,
            background = background,
            backgroundRadius = backgroundRadius.toDouble(),
        )
    }

    fun emitLive(ensureText: Boolean = true) {
        if (ensureText && content.isBlank()) {
            content = "Text"
        }
        if (content.isNotBlank()) {
            createdHere = true
            onLiveChange(buildStyle())
        }
    }

    // Debounced live update while typing words so the preview stays synchronized.
    LaunchedEffect(content) {
        if (!userEditedText || content.isBlank()) return@LaunchedEffect
        delay(160)
        createdHere = true
        onLiveChange(buildStyle())
    }

    fun save() {
        val clean = content.trim()
        if (clean.isNotBlank()) {
            onSave(buildStyle(clean))
        }
        onClose()
    }

    ToolPanel(
        stringResource(if (existing == null) R.string.phonePanels_addText else if (caption) R.string.phonePanels_caption else R.string.common_text),
        onClose = onClose,
        onConfirm = ::save,
    ) {
        if (caption) PanelLabel(stringResource(R.string.phonePanels_captionNote))

        // Tab strip: Text | Templates | Fonts (110+) | Style + Apply-to-all action
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChoiceChip(stringResource(R.string.common_text), selected = tab == 0, onClick = { tab = 0 })
            ChoiceChip(stringResource(R.string.mediaPane_templates), selected = tab == 1, onClick = { tab = 1 })
            ChoiceChip("${stringResource(R.string.lib_fonts)} (${allFonts.size})", selected = tab == 2, onClick = { tab = 2 })
            ChoiceChip(stringResource(R.string.textPanel_style), selected = tab == 3, onClick = { tab = 3 })
            ChoiceChip(stringResource(R.string.textPanel_perspective), selected = tab == 4, onClick = { tab = 4 })
            if (onOpenTranslate != null && existing != null) {
                GhostButton(
                    stringResource(R.string.translate_title),
                    onClick = onOpenTranslate,
                    height = 32.dp,
                )
            }
            GhostButton(
                stringResource(R.string.textPanel_applyToAll),
                onClick = { onApplyToAll(buildStyle()) },
                height = 32.dp,
            )
        }

        // Live styled preview strip when browsing templates/fonts/style
        if (tab != 0) {
            val previewRaw = content.ifBlank { stringResource(R.string.phonePanels_enterText) }
            val previewText = when (textCase) {
                "upper" -> previewRaw.uppercase()
                "lower" -> previewRaw.lowercase()
                "sentence" -> previewRaw.lowercase().replaceFirstChar { it.uppercase() }
                else -> previewRaw
            }
            val deco = when {
                underline && strikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                underline -> TextDecoration.Underline
                strikethrough -> TextDecoration.LineThrough
                else -> TextDecoration.None
            }
            val composeWeight = when {
                weight >= 850 -> FontWeight.Black
                weight >= 650 -> FontWeight.Bold
                weight >= 550 -> FontWeight.SemiBold
                weight >= 450 -> FontWeight.Medium
                else -> FontWeight.Normal
            }
            val previewAlign = when (align) {
                "left" -> TextAlign.Start
                "right" -> TextAlign.End
                else -> TextAlign.Center
            }
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(Radii.md))
                    .background(Color(0xFF101216))
                    .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                    .padding(horizontal = Spacing.md, vertical = 10.dp),
                contentAlignment = when (align) {
                    "left" -> Alignment.CenterStart
                    "right" -> Alignment.CenterEnd
                    else -> Alignment.Center
                },
            ) {
                Box(
                    Modifier
                        .alpha(opacity.coerceIn(0.15f, 1f))
                        .then(
                            if (background.isNotBlank()) {
                                Modifier
                                    .clip(RoundedCornerShape((backgroundRadius * 320f).coerceIn(2f, 20f).dp))
                                    .background(colourOf(background))
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            } else Modifier,
                        )
                        .then(
                            if (strokeWidth > 0.001f) {
                                Modifier.border(
                                    (strokeWidth * 120f).coerceIn(1f, 3f).dp,
                                    colourOf(strokeColor).copy(alpha = 0.75f),
                                    RoundedCornerShape(6.dp),
                                ).padding(horizontal = 6.dp, vertical = 2.dp)
                            } else Modifier,
                        ),
                ) {
                    Text(
                        text = previewText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = previewAlign,
                        style = ConcatType.title.copy(
                            fontFamily = FontCatalog.fontFamily(context, fontFamily),
                            fontWeight = composeWeight,
                            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                            fontSize = (size * 220f).coerceIn(14f, 26f).sp,
                            textDecoration = deco,
                            color = colourOf(colour),
                            shadow = if (shadow) Shadow(Color.Black.copy(alpha = 0.75f), Offset(0f, 3f), 6f) else null,
                        ),
                    )
                }
            }
        }

        when (tab) {
            0 -> {
                BasicTextField(
                    value = content,
                    onValueChange = {
                        content = it
                        userEditedText = true
                    },
                    textStyle = ConcatType.title.copy(
                        color = ConcatColors.fg,
                        fontFamily = FontCatalog.fontFamily(context, fontFamily),
                        fontWeight = if (weight >= 650) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                    ),
                    cursorBrush = SolidColor(ConcatColors.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    decorationBox = { field ->
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.launchField)
                                .padding(horizontal = Spacing.md, vertical = 10.dp),
                        ) {
                            if (content.isEmpty()) Text(stringResource(R.string.phonePanels_enterText), style = ConcatType.title, color = ConcatColors.fgDim)
                            field()
                        }
                    },
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_regular), selected = weight < 600, onClick = { weight = 400.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_bold), selected = weight >= 600 && weight < 800, onClick = { weight = 700.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_black), selected = weight >= 800, onClick = { weight = 900.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_italic), selected = italic, onClick = { italic = !italic; emitLive() })
                }
                ValueSlider(stringResource(R.string.common_size), size, 0.03f..0.22f, { "${(it * 100).toInt()}" }, onChange = { size = it; emitLive() })
                SwatchRow(TEXT_COLOURS, colour) { colour = it; emitLive() }
            }

            1 -> {
                // 24 CapCut-style Text Templates — applied immediately on tap!
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(TEXT_TEMPLATES, key = { it.id }) { tpl ->
                        val active = fontFamily.equals(tpl.fontFamily, ignoreCase = true) &&
                            colour.equals(tpl.color, ignoreCase = true) &&
                            background.equals(tpl.background, ignoreCase = true)
                        Column(
                            Modifier.width(96.dp)
                                .clip(RoundedCornerShape(Radii.md))
                                .background(ConcatColors.raised)
                                .border(if (active) 2.dp else 1.dp, if (active) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(Radii.md))
                                .clickable {
                                    fontFamily = tpl.fontFamily
                                    weight = tpl.fontWeight
                                    size = tpl.fontSize.toFloat()
                                    italic = tpl.italic
                                    underline = tpl.underline
                                    strikethrough = tpl.strikethrough
                                    textCase = tpl.textCase
                                    align = tpl.align
                                    colour = tpl.color
                                    opacity = tpl.opacity.toFloat()
                                    shadow = tpl.shadow
                                    strokeWidth = tpl.strokeWidth.toFloat()
                                    strokeColor = tpl.strokeColor
                                    background = tpl.background
                                    backgroundRadius = tpl.backgroundRadius.toFloat()
                                    if (content.isBlank()) content = tpl.sample
                                    emitLive(ensureText = true)
                                }
                                .padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier.fillMaxWidth().height(44.dp)
                                    .clip(RoundedCornerShape(Radii.sm))
                                    .background(if (tpl.background.isNotBlank()) colourOf(tpl.background) else Color(0xFF14161A))
                                    .then(
                                        if (tpl.strokeWidth > 0.001) Modifier.border(1.5.dp, colourOf(tpl.strokeColor), RoundedCornerShape(Radii.sm))
                                        else Modifier,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    tpl.sample,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = ConcatType.label.copy(
                                        fontFamily = FontCatalog.fontFamily(context, tpl.fontFamily),
                                        fontWeight = if (tpl.fontWeight >= 650) FontWeight.Bold else FontWeight.Normal,
                                        fontStyle = if (tpl.italic) FontStyle.Italic else FontStyle.Normal,
                                        fontSize = 14.sp,
                                        color = colourOf(tpl.color),
                                        shadow = if (tpl.shadow) Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, 2f), 4f) else null,
                                    ),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                tpl.name,
                                style = ConcatType.caption,
                                color = if (active) ConcatColors.accent else ConcatColors.fg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            2 -> {
                // 110+ Bundled Fonts with live search — tapping any font applies it immediately to the video preview!
                BasicTextField(
                    value = fontSearch,
                    onValueChange = { fontSearch = it },
                    singleLine = true,
                    textStyle = ConcatType.label.copy(color = ConcatColors.fg, fontSize = 14.sp),
                    cursorBrush = SolidColor(ConcatColors.accent),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { field ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.launchField)
                                .padding(horizontal = Spacing.md, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ConcatIcon(ConcatIcons.Search, tint = ConcatColors.fgMuted, size = 16.dp)
                            Spacer(Modifier.width(Spacing.sm))
                            Box(Modifier.weight(1f)) {
                                if (fontSearch.isEmpty()) Text(stringResource(R.string.textPanel_searchFonts), style = ConcatType.label, color = ConcatColors.fgDim)
                                field()
                            }
                            if (fontSearch.isNotEmpty()) {
                                ConcatIcon(ConcatIcons.Close, tint = ConcatColors.fgMuted, size = 16.dp, modifier = Modifier.clickable { fontSearch = "" })
                            }
                        }
                    },
                )
                if (filteredFonts.isEmpty()) {
                    PanelLabel(stringResource(R.string.textPanel_noFontsMatch))
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().height(188.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(filteredFonts, key = { it }) { family ->
                            val picked = family.equals(fontFamily, ignoreCase = true)
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(Radii.sm))
                                    .background(if (picked) ConcatColors.accentSoft else ConcatColors.raised)
                                    .border(1.dp, if (picked) ConcatColors.accent else Color.Transparent, RoundedCornerShape(Radii.sm))
                                    .clickable {
                                        fontFamily = family
                                        emitLive(ensureText = true)
                                    }
                                    .padding(horizontal = Spacing.md, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    family,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = ConcatType.title.copy(
                                        fontFamily = FontCatalog.fontFamily(context, family),
                                        fontSize = 16.sp,
                                        color = if (picked) ConcatColors.accent else ConcatColors.fg,
                                    ),
                                )
                                if (picked) ConcatIcon(ConcatIcons.Check, tint = ConcatColors.accent, size = 16.dp)
                            }
                        }
                    }
                }
            }

            3 -> {
                // Full Style controls — all changes update live on the preview canvas!
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_regular), selected = weight < 450, onClick = { weight = 400.0; emitLive() })
                    ChoiceChip(stringResource(R.string.common_medium), selected = weight >= 450 && weight < 550, onClick = { weight = 500.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_semibold), selected = weight >= 550 && weight < 650, onClick = { weight = 600.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_bold), selected = weight >= 650 && weight < 850, onClick = { weight = 700.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_black), selected = weight >= 850, onClick = { weight = 900.0; emitLive() })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip("B", selected = weight >= 650, onClick = { weight = if (weight >= 650) 400.0 else 700.0; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_italic), selected = italic, onClick = { italic = !italic; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_underline), selected = underline, onClick = { underline = !underline; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_strikethrough), selected = strikethrough, onClick = { strikethrough = !strikethrough; emitLive() })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_originalCase), selected = textCase == "original", onClick = { textCase = "original"; emitLive() })
                    ChoiceChip("AA", selected = textCase == "upper", onClick = { textCase = "upper"; emitLive() })
                    ChoiceChip("aa", selected = textCase == "lower", onClick = { textCase = "lower"; emitLive() })
                    ChoiceChip("Aa", selected = textCase == "sentence", onClick = { textCase = "sentence"; emitLive() })
                    ChoiceChip(stringResource(R.string.common_left), selected = align == "left", onClick = { align = "left"; emitLive() })
                    ChoiceChip(stringResource(R.string.textPanel_center), selected = align == "center", onClick = { align = "center"; emitLive() })
                    ChoiceChip(stringResource(R.string.common_right), selected = align == "right", onClick = { align = "right"; emitLive() })
                }
                ValueSlider(stringResource(R.string.common_size), size, 0.03f..0.22f, { "${(it * 100).toInt()}" }, onChange = { size = it; emitLive() })
                ValueSlider(stringResource(R.string.common_opacity), opacity, 0.05f..1f, { "${(it * 100).toInt()}%" }, onChange = { opacity = it; emitLive() })
                PanelLabel(stringResource(R.string.common_color))
                SwatchRow(TEXT_COLOURS, colour) { colour = it; emitLive() }

                // Shadow, Stroke, Background toggles
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_dropShadow), selected = shadow, onClick = { shadow = !shadow; emitLive() })
                    ChoiceChip(
                        stringResource(R.string.textPanel_stroke),
                        selected = strokeWidth > 0.0005f,
                        onClick = { strokeWidth = if (strokeWidth > 0.0005f) 0f else 0.012f; emitLive() },
                    )
                    ChoiceChip(
                        stringResource(R.string.textPanel_background),
                        selected = background.isNotBlank(),
                        onClick = { background = if (background.isNotBlank()) "" else "#0e1015cc"; emitLive() },
                    )
                }

                if (strokeWidth > 0.0005f) {
                    ValueSlider(
                        stringResource(R.string.textPanel_strokeWidth),
                        strokeWidth,
                        0.002f..0.03f,
                        { "${(it * 1000).toInt()}" },
                        onChange = { strokeWidth = it; emitLive() },
                    )
                    PanelLabel(stringResource(R.string.textPanel_strokeColor))
                    SwatchRow(TEXT_COLOURS, strokeColor) { strokeColor = it; emitLive() }
                }

                if (background.isNotBlank()) {
                    PanelLabel(stringResource(R.string.textPanel_backgroundColor))
                    SwatchRow(PLATE_COLOURS, background) { background = it; emitLive() }
                    ValueSlider(
                        stringResource(R.string.textPanel_cornerRadius),
                        backgroundRadius,
                        0f..0.05f,
                        { "${(it * 1000).toInt()}" },
                        onChange = { backgroundRadius = it; emitLive() },
                    )
                }
            }
            4 -> {
                val pinState = remember(existing?.id, existing?.videoEffects) { CornerPinState.fromClip(existing) }
                var pinEnabled by remember(existing?.id, pinState.enabled) { mutableStateOf(pinState.enabled) }
                val pfx = existing?.videoEffects?.firstOrNull { it.id == "concat.perspective-3d" && it.enabled }
                var pitch by remember(existing?.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("pitch") ?: 0.0).toFloat()) }
                var yaw by remember(existing?.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("yaw") ?: 0.0).toFloat()) }
                var roll by remember(existing?.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("roll") ?: 0.0).toFloat()) }
                var depth by remember(existing?.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("depth") ?: 55.0).toFloat()) }
                var zoom by remember(existing?.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("zoom") ?: 100.0).toFloat()) }
                fun pushPerspective() {
                    if (existing == null) emitLive()
                    onPerspective(pitch.toDouble(), yaw.toDouble(), roll.toDouble(), depth.toDouble(), zoom.toDouble())
                }
                PanelLabel(stringResource(R.string.textPanel_cornerPinHint))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChoiceChip(
                        stringResource(R.string.textPanel_cornerPinEnable),
                        selected = pinEnabled || perspectiveEditing,
                        onClick = {
                            if (existing == null) emitLive()
                            val nextOn = !pinEnabled
                            pinEnabled = nextOn
                            if (nextOn) {
                                val nextPin = if (pinState.isIdentity) {
                                    CornerPinState(enabled = true, tlX = 0.08f, tlY = 0.05f, trX = 0.92f, trY = 0.05f, brX = 1.0f, brY = 1.0f, blX = 0.0f, blY = 1.0f)
                                } else {
                                    pinState.copy(enabled = true)
                                }
                                onCornerPin(nextPin)
                                onTogglePerspectiveOverlay(true)
                            } else {
                                onTogglePerspectiveOverlay(false)
                                onCornerPin(CornerPinState.IDENTITY)
                            }
                        },
                    )
                    ChoiceChip(
                        stringResource(if (perspectiveEditing) R.string.phoneCommon_done else R.string.textPanel_cornerPinDrag),
                        selected = perspectiveEditing,
                        onClick = {
                            if (existing == null) emitLive()
                            onTogglePerspectiveOverlay(!perspectiveEditing)
                        },
                    )
                    GhostButton(
                        stringResource(R.string.phoneCommon_reset),
                        onClick = {
                            pinEnabled = false
                            onTogglePerspectiveOverlay(false)
                            onCornerPin(CornerPinState.IDENTITY)
                            pitch = 0f; yaw = 0f; roll = 0f; depth = 55f; zoom = 100f
                            pushPerspective()
                        },
                        height = 32.dp,
                    )
                    GhostButton(
                        stringResource(R.string.textPanel_perspectiveApplyAll),
                        onClick = {
                            onApplyCornerPinAll(
                                pinState.copy(enabled = pinEnabled || !pinState.isIdentity),
                                pitch.toDouble(),
                                yaw.toDouble(),
                                roll.toDouble(),
                                depth.toDouble(),
                                zoom.toDouble(),
                            )
                        },
                        height = 32.dp,
                    )
                }
                val cornerPresets = listOf(
                    R.string.textPanel_perspFlat to CornerPinState.IDENTITY,
                    R.string.textPanel_perspCinemaUp to CornerPinState(true, 0.14f, 0.05f, 0.86f, 0.05f, 1.0f, 1.0f, 0.0f, 1.0f),
                    R.string.textPanel_perspCinemaDown to CornerPinState(true, 0.0f, 0.0f, 1.0f, 0.0f, 0.86f, 0.95f, 0.14f, 0.95f),
                    R.string.textPanel_perspTiltLeft to CornerPinState(true, 0.02f, -0.06f, 0.95f, 0.14f, 0.95f, 0.86f, 0.02f, 1.06f),
                    R.string.textPanel_perspTiltRight to CornerPinState(true, 0.05f, 0.14f, 0.98f, -0.06f, 0.98f, 1.06f, 0.05f, 0.86f),
                    R.string.textPanel_perspCrawl to CornerPinState(true, 0.24f, 0.12f, 0.76f, 0.12f, 1.12f, 1.02f, -0.12f, 1.02f),
                    R.string.textPanel_perspIsoLeft to CornerPinState(true, 0.08f, -0.08f, 0.96f, 0.12f, 0.88f, 1.05f, 0.0f, 0.85f),
                    R.string.textPanel_perspIsoRight to CornerPinState(true, 0.04f, 0.12f, 0.92f, -0.08f, 1.0f, 0.85f, 0.12f, 1.05f),
                )
                PanelLabel(stringResource(R.string.textPanel_perspectivePresets))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    for ((labelRes, presetPin) in cornerPresets) {
                        val isMatch = !presetPin.enabled && pinState.isIdentity ||
                            (presetPin.enabled && abs(pinState.tlX - presetPin.tlX) < 0.03f && abs(pinState.trY - presetPin.trY) < 0.03f)
                        ChoiceChip(stringResource(labelRes), selected = isMatch, onClick = {
                            if (existing == null) emitLive()
                            pinEnabled = presetPin.enabled
                            onCornerPin(presetPin)
                            if (presetPin.enabled) onTogglePerspectiveOverlay(true)
                        })
                    }
                }
                ValueSlider(
                    stringResource(R.string.textPanel_perspPitch),
                    pitch,
                    -65f..65f,
                    { "${it.toInt()}°" },
                    onChange = { pitch = it },
                    onDone = { pushPerspective() },
                )
                ValueSlider(
                    stringResource(R.string.textPanel_perspYaw),
                    yaw,
                    -65f..65f,
                    { "${it.toInt()}°" },
                    onChange = { yaw = it },
                    onDone = { pushPerspective() },
                )
                ValueSlider(
                    stringResource(R.string.textPanel_perspRoll),
                    roll,
                    -45f..45f,
                    { "${it.toInt()}°" },
                    onChange = { roll = it },
                    onDone = { pushPerspective() },
                )
                ValueSlider(
                    stringResource(R.string.textPanel_perspDepth),
                    depth,
                    0f..100f,
                    { "${it.toInt()}%" },
                    onChange = { depth = it },
                    onDone = { pushPerspective() },
                )
                ValueSlider(
                    stringResource(R.string.common_scale),
                    zoom,
                    50f..180f,
                    { "${it.toInt()}%" },
                    onChange = { zoom = it },
                    onDone = { pushPerspective() },
                )
            }
        }
    }
}

/**
 * PixelLab-style 4-Point Corner Pin & 3D Perspective studio for images, overlays,
 * videos, and shapes: draggable 4 corners on preview + unclipped presets + 3D Pitch/Yaw/Roll
 * sliders + one-tap "Apply to all images/clips".
 */
@Composable
fun ImagePerspectivePanel(
    clip: Clip,
    perspectiveEditing: Boolean,
    onTogglePerspectiveOverlay: (Boolean) -> Unit,
    onCornerPin: (CornerPinState) -> Unit,
    onPerspective: (pitch: Double, yaw: Double, roll: Double, depth: Double, zoom: Double) -> Unit,
    onApplyAll: (CornerPinState, Double, Double, Double, Double, Double) -> Unit,
    onClose: () -> Unit,
) {
    val pinState = remember(clip.id, clip.videoEffects) { CornerPinState.fromClip(clip) }
    var pinEnabled by remember(clip.id, pinState.enabled) { mutableStateOf(pinState.enabled) }
    val pfx = clip.videoEffects.firstOrNull { it.id == "concat.perspective-3d" && it.enabled }
    var pitch by remember(clip.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("pitch") ?: 0.0).toFloat()) }
    var yaw by remember(clip.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("yaw") ?: 0.0).toFloat()) }
    var roll by remember(clip.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("roll") ?: 0.0).toFloat()) }
    var depth by remember(clip.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("depth") ?: 55.0).toFloat()) }
    var zoom by remember(clip.id, pfx?.raw?.toString()) { mutableFloatStateOf((pfx?.params?.get("zoom") ?: 100.0).toFloat()) }

    fun pushPerspective() {
        onPerspective(pitch.toDouble(), yaw.toDouble(), roll.toDouble(), depth.toDouble(), zoom.toDouble())
    }

    val applyAllLabel = if (clip.kind == ClipKind.Image) {
        stringResource(R.string.perspective_applyAllImages)
    } else {
        stringResource(R.string.perspective_applyAllClips)
    }

    ToolPanel(
        title = stringResource(R.string.textPanel_perspective),
        onClose = onClose,
        onConfirm = onClose,
        actions = {
            GhostButton(
                stringResource(R.string.phoneCommon_reset),
                onClick = {
                    pinEnabled = false
                    onTogglePerspectiveOverlay(false)
                    onCornerPin(CornerPinState.IDENTITY)
                    pitch = 0f
                    yaw = 0f
                    roll = 0f
                    depth = 55f
                    zoom = 100f
                    pushPerspective()
                },
                height = 30.dp,
                modifier = Modifier.padding(end = Spacing.sm),
            )
        },
    ) {
        PanelLabel(stringResource(R.string.perspective_imageHint))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChoiceChip(
                stringResource(R.string.textPanel_cornerPinEnable),
                selected = pinEnabled || perspectiveEditing,
                onClick = {
                    val nextOn = !pinEnabled
                    pinEnabled = nextOn
                    if (nextOn) {
                        val nextPin = if (pinState.isIdentity) {
                            CornerPinState(
                                enabled = true,
                                tlX = 0.10f, tlY = 0.06f,
                                trX = 0.90f, trY = 0.06f,
                                brX = 1.0f, brY = 1.0f,
                                blX = 0.0f, blY = 1.0f,
                            )
                        } else {
                            pinState.copy(enabled = true)
                        }
                        onCornerPin(nextPin)
                        onTogglePerspectiveOverlay(true)
                    } else {
                        onTogglePerspectiveOverlay(false)
                        onCornerPin(CornerPinState.IDENTITY)
                    }
                },
            )
            ChoiceChip(
                stringResource(if (perspectiveEditing) R.string.phoneCommon_done else R.string.textPanel_cornerPinDrag),
                selected = perspectiveEditing,
                onClick = { onTogglePerspectiveOverlay(!perspectiveEditing) },
            )
            GhostButton(
                applyAllLabel,
                onClick = {
                    onApplyAll(
                        pinState.copy(enabled = pinEnabled || !pinState.isIdentity),
                        pitch.toDouble(),
                        yaw.toDouble(),
                        roll.toDouble(),
                        depth.toDouble(),
                        zoom.toDouble(),
                    )
                },
                height = 32.dp,
            )
        }

        // Strictly inside [0..1]^2 so media textures never clip at the shader boundary.
        val imagePresets = listOf(
            R.string.textPanel_perspFlat to CornerPinState.IDENTITY,
            R.string.textPanel_perspCinemaUp to CornerPinState(true, 0.14f, 0.06f, 0.86f, 0.06f, 1.0f, 1.0f, 0.0f, 1.0f),
            R.string.textPanel_perspCinemaDown to CornerPinState(true, 0.0f, 0.0f, 1.0f, 0.0f, 0.86f, 0.94f, 0.14f, 0.94f),
            R.string.textPanel_perspTiltLeft to CornerPinState(true, 0.02f, 0.0f, 0.94f, 0.14f, 0.94f, 0.86f, 0.02f, 1.0f),
            R.string.textPanel_perspTiltRight to CornerPinState(true, 0.06f, 0.14f, 0.98f, 0.0f, 0.98f, 1.0f, 0.06f, 0.86f),
            R.string.textPanel_perspCrawl to CornerPinState(true, 0.22f, 0.16f, 0.78f, 0.16f, 1.0f, 0.98f, 0.0f, 0.98f),
            R.string.textPanel_perspIsoLeft to CornerPinState(true, 0.08f, 0.04f, 0.92f, 0.18f, 0.92f, 0.96f, 0.08f, 0.82f),
            R.string.textPanel_perspIsoRight to CornerPinState(true, 0.08f, 0.18f, 0.92f, 0.04f, 0.92f, 0.82f, 0.08f, 0.96f),
        )
        PanelLabel(stringResource(R.string.textPanel_perspectivePresets))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            for ((labelRes, presetPin) in imagePresets) {
                val isMatch = (!presetPin.enabled && pinState.isIdentity) ||
                    (presetPin.enabled && abs(pinState.tlX - presetPin.tlX) < 0.03f && abs(pinState.trY - presetPin.trY) < 0.03f)
                ChoiceChip(stringResource(labelRes), selected = isMatch, onClick = {
                    pinEnabled = presetPin.enabled
                    onCornerPin(presetPin)
                    if (presetPin.enabled) onTogglePerspectiveOverlay(true)
                })
            }
        }

        ValueSlider(
            label = stringResource(R.string.textPanel_perspPitch),
            value = pitch,
            range = -65f..65f,
            describe = { "${it.roundToInt()}°" },
            onChange = { pitch = it },
            onDone = { pushPerspective() },
        )
        ValueSlider(
            label = stringResource(R.string.textPanel_perspYaw),
            value = yaw,
            range = -65f..65f,
            describe = { "${it.roundToInt()}°" },
            onChange = { yaw = it },
            onDone = { pushPerspective() },
        )
        ValueSlider(
            label = stringResource(R.string.textPanel_perspRoll),
            value = roll,
            range = -45f..45f,
            describe = { "${it.roundToInt()}°" },
            onChange = { roll = it },
            onDone = { pushPerspective() },
        )
        ValueSlider(
            label = stringResource(R.string.textPanel_perspDepth),
            value = depth,
            range = 0f..100f,
            describe = { "${it.roundToInt()}%" },
            onChange = { depth = it },
            onDone = { pushPerspective() },
        )
        ValueSlider(
            label = stringResource(R.string.common_scale),
            value = zoom,
            range = 50f..180f,
            describe = { "${it.roundToInt()}%" },
            onChange = { zoom = it },
            onDone = { pushPerspective() },
        )
    }
}

/**
 * Effects, filters or transitions as a row of tiles over the clip:
 * "None" first, a tap applies, and the newest of this shelf's links
 * gets its strength slider beneath. "All" opens the full catalogue sheet
 * with search, categories and every knob.
 */
@Composable
fun PackagePanel(
    shelf: Shelf,
    catalogue: CatalogueViewModel,
    editor: EditorViewModel,
    onMore: () -> Unit,
    onClose: () -> Unit,
) {
    val state by catalogue.ui.collectAsStateWithLifecycle()
    val editorUi by editor.ui.collectAsStateWithLifecycle()
    val clip = editorUi.view?.clip(editorUi.selected)
    val kinds = shelf.kinds(clip)
    LaunchedEffect(Unit) { catalogue.load() }
    val offered = state.packages.filter { it.kind in kinds }
    val shelfIds = remember(offered) { offered.map { it.id }.toSet() }
    val isOverlayClip = clip?.kind == ClipKind.Layer || clip?.kind == ClipKind.SoundLayer
    var overlayMode by remember(shelf) { mutableStateOf(false) }
    var forceNewOverlay by remember(shelf, clip?.id) { mutableStateOf(false) }
    val effectiveOverlay = isOverlayClip || overlayMode || forceNewOverlay

    // The chain's links this shelf owns, as (field, index, link).
    val links = clip?.let { c ->
        buildList {
            if ("audio" in kinds) c.filters.forEachIndexed { i, link -> add(Triple("filters", i, link)) }
            c.videoEffects.forEachIndexed { i, link ->
                val kind = catalogue.find(link.id)?.kind
                if (c.kind == ClipKind.Transition || kind in kinds || (kind == null && "effect" in kinds)) add(Triple("videoEffects", i, link))
            }
        }
    }.orEmpty()
    val applied = links.map { it.third.id }.toSet()
    var focusedKey by remember(clip?.id, shelf) { mutableStateOf<String?>(null) }

    val activeLink = links.firstOrNull { "${it.first}:${it.second}:${it.third.id}" == focusedKey }
        ?: links.maxByOrNull { if (it.first == "videoEffects") 1000 + it.second else it.second }
    val videoLinks = links.filter { it.first == "videoEffects" }
    val canApplyAll = shelf != Shelf.Transitions && links.isNotEmpty()
    val canPromoteOverlay = shelf != Shelf.Transitions && clip != null && !isOverlayClip && videoLinks.isNotEmpty()

    ToolPanel(
        stringResource(shelf.title),
        onClose = onClose,
        onConfirm = onClose,
        scroll = shelf != Shelf.Filters,
        actions = { GhostButton(stringResource(R.string.common_all), onMore, icon = ConcatIcons.Search, height = 32.dp, modifier = Modifier.padding(end = Spacing.sm)) },
        padding = PaddingValues(vertical = Spacing.xs),
    ) {
        if (shelf != Shelf.Transitions) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isOverlayClip) {
                    ChoiceChip(
                        stringResource(R.string.phoneCatalogue_targetClip),
                        selected = !overlayMode && !forceNewOverlay,
                        onClick = {
                            overlayMode = false
                            forceNewOverlay = false
                        },
                    )
                    ChoiceChip(
                        stringResource(R.string.phoneCatalogue_targetOverlay),
                        selected = overlayMode || forceNewOverlay,
                        onClick = { overlayMode = true },
                    )
                } else {
                    ChoiceChip(
                        stringResource(R.string.phoneCatalogue_targetOverlay),
                        selected = !forceNewOverlay,
                        onClick = { forceNewOverlay = false },
                    )
                    ChoiceChip(
                        stringResource(R.string.phoneCatalogue_newOverlay),
                        selected = forceNewOverlay,
                        onClick = { forceNewOverlay = !forceNewOverlay },
                    )
                }
                if (canApplyAll && shelf != Shelf.Filters) {
                    val primaryField = if (videoLinks.isNotEmpty()) "videoEffects" else "filters"
                    val shareLinks = links.filter { it.first == primaryField }.map { it.third }
                    GhostButton(
                        stringResource(R.string.phoneCatalogue_applyAllClips),
                        onClick = { editor.applyShelfToAllClips(shelfIds, shareLinks, primaryField) },
                        height = 32.dp,
                    )
                }
                if (canPromoteOverlay && clip != null) {
                    val clipId = clip.id
                    val overlayName = videoLinks.joinToString(" + ") { (_, _, l) -> catalogue.find(l.id)?.name ?: l.id }
                    GhostButton(
                        stringResource(R.string.phoneCatalogue_toOverlay),
                        onClick = {
                            editor.promoteLinksToOverlay(
                                sourceClipId = clipId,
                                links = videoLinks.map { it.third },
                                sourceIndices = videoLinks.map { it.first to it.second },
                                name = overlayName,
                            )
                            overlayMode = true
                        },
                        height = 32.dp,
                    )
                }
            }
        }

        // Combined / stacked active filters & effects bar: tap to tune individual strength, tap X to remove one.
        if (shelf != Shelf.Transitions && clip != null && links.isNotEmpty()) {
            val clipId = clip.id
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((field, idx, link) in links) {
                    val key = "$field:$idx:${link.id}"
                    val selected = activeLink != null && activeLink.first == field && activeLink.second == idx
                    val label = catalogue.find(link.id)?.name ?: link.id
                    Row(
                        Modifier.height(28.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
                            .border(1.dp, if (selected) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(14.dp))
                            .clickable { focusedKey = key }
                            .padding(start = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            label,
                            style = ConcatType.caption,
                            color = if (selected) ConcatColors.accent else ConcatColors.fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ConcatIcon(
                            ConcatIcons.Close,
                            tint = if (selected) ConcatColors.accent else ConcatColors.fgMuted,
                            size = 13.dp,
                            modifier = Modifier.clickable { editor.removeLink(clipId, field, idx) },
                        )
                    }
                }
            }
        }

        when {
            !state.loaded -> PanelLabel(stringResource(R.string.phoneCommon_loading), Modifier.padding(horizontal = Spacing.lg))
            state.error != null -> PanelLabel(state.error ?: "", Modifier.padding(horizontal = Spacing.lg))
            clip == null && shelf != Shelf.Transitions && !effectiveOverlay ->
                PanelLabel(stringResource(R.string.phoneCatalogue_selectOrOverlay), Modifier.padding(horizontal = Spacing.lg))
        }
        // The focused (or newest) link's strength, live as the finger moves.
        // Format-2 filters receive an implicit 0..100% intensity knob from the engine.
        val pkg = activeLink?.let { catalogue.find(it.third.id) }
        val intensityLabel = stringResource(R.string.studio_intensity)
        val knob = pkg?.params?.firstOrNull { it.key == pkg.intensity }
            ?: pkg?.params?.firstOrNull { it.type == "float" || it.type == "int" }
            ?: pkg?.takeIf { it.kind == "filter" }?.let {
                ParamInfo("intensity", intensityLabel, "float", 0.0, 100.0, 100.0, 1.0, "%", emptyList(), emptyList())
            }

        if (shelf == Shelf.Filters) {
            val primaryField = if (videoLinks.isNotEmpty()) "videoEffects" else "filters"
            val shareLinks = links.filter { it.first == primaryField }.map { it.third }
            CapCutFilterGrid(
                packages = offered,
                view = editorUi.view,
                selectedClip = clip,
                position = editorUi.position,
                appliedIds = applied,
                focusedFilterId = activeLink?.third?.id,
                enabled = clip != null || effectiveOverlay,
                hasActiveLinks = links.isNotEmpty(),
                showApplyAll = true,
                onApplyAll = {
                    if (shareLinks.isNotEmpty()) {
                        editor.applyShelfToAllClips(shelfIds, shareLinks, primaryField)
                    }
                },
                onClearAll = {
                    clip?.let { c -> editor.removeLinks(c.id, links.map { it.first to it.second }) }
                },
                onPickFilter = { picked ->
                    val existingEntry = links.firstOrNull { it.third.id == picked.id }
                    when {
                        forceNewOverlay -> {
                            forceNewOverlay = false
                            editor.addFilterOverlay(picked.kind, picked.id, picked.name, fullTimeline = false)
                        }
                        existingEntry != null -> {
                            focusedKey = "${existingEntry.first}:${existingEntry.second}:${existingEntry.third.id}"
                        }
                        else -> {
                            focusedKey = null
                            editor.applyPackage(picked.kind, picked.id, picked.name, asOverlay = effectiveOverlay)
                        }
                    }
                },
                gridMaxHeight = 250.dp,
                fillHeight = true,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                intensitySlot = if (clip != null && clip.kind != ClipKind.Transition && activeLink != null && pkg != null && knob != null) {
                    { LinkStrength(clip, activeLink.first, activeLink.second, activeLink.third, pkg, knob, editor) }
                } else null,
            )
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(horizontal = Spacing.lg),
            ) {
                if (shelf != Shelf.Transitions) {
                    item(key = "none") {
                        PackageTileSmall(
                            name = stringResource(R.string.phoneCommon_none),
                            tint = null,
                            selected = links.isEmpty(),
                            enabled = clip != null && links.isNotEmpty(),
                        ) {
                            clip?.let { c -> editor.removeLinks(c.id, links.map { it.first to it.second }) }
                        }
                    }
                }
                items(offered, key = { it.id }) { pkgItem ->
                    val existingEntry = links.firstOrNull { it.third.id == pkgItem.id }
                    PackageTileSmall(
                        name = pkgItem.name,
                        tint = tileColour(pkgItem),
                        selected = pkgItem.id in applied,
                        enabled = clip != null || shelf == Shelf.Transitions || effectiveOverlay,
                    ) {
                        when {
                            forceNewOverlay -> {
                                forceNewOverlay = false
                                editor.addFilterOverlay(pkgItem.kind, pkgItem.id, pkgItem.name, fullTimeline = false)
                            }
                            existingEntry != null && shelf != Shelf.Transitions -> {
                                focusedKey = "${existingEntry.first}:${existingEntry.second}:${existingEntry.third.id}"
                            }
                            else -> {
                                focusedKey = null
                                editor.applyPackage(pkgItem.kind, pkgItem.id, pkgItem.name, asOverlay = effectiveOverlay)
                            }
                        }
                    }
                }
            }
            // A transition's knobs are the clip itself, changed by picking another.
            if (clip != null && clip.kind != ClipKind.Transition && activeLink != null && pkg != null && knob != null) {
                LinkStrength(clip, activeLink.first, activeLink.second, activeLink.third, pkg, knob, editor)
            }
        }
    }
}

/**
 * Full-height live-thumbnail CapCut Filter tab embedded directly inside the unified
 * Color Studio / Sesuaikan sheet so switching between `Preset | Filter | Sesuaikan | Kualitas video`
 * is seamless and expands smoothly when dragged upward.
 */
@Composable
fun EmbeddedFilterTab(
    catalogue: CatalogueViewModel,
    editor: EditorViewModel,
    onMore: () -> Unit,
    onPickLut: () -> Unit,
) {
    val state by catalogue.ui.collectAsStateWithLifecycle()
    val editorUi by editor.ui.collectAsStateWithLifecycle()
    val clip = editorUi.view?.clip(editorUi.selected)
    val kinds = Shelf.Filters.kinds(clip)
    LaunchedEffect(Unit) { catalogue.load() }
    val offered = state.packages.filter { it.kind in kinds }
    val shelfIds = remember(offered) { offered.map { it.id }.toSet() }
    val isOverlayClip = clip?.kind == ClipKind.Layer || clip?.kind == ClipKind.SoundLayer
    var overlayMode by remember { mutableStateOf(false) }
    var forceNewOverlay by remember(clip?.id) { mutableStateOf(false) }
    val effectiveOverlay = isOverlayClip || overlayMode || forceNewOverlay

    val links = clip?.let { c ->
        buildList {
            c.videoEffects.forEachIndexed { i, link ->
                val kind = catalogue.find(link.id)?.kind
                if (kind in kinds) add(Triple("videoEffects", i, link))
            }
        }
    }.orEmpty()
    val applied = links.map { it.third.id }.toSet()
    var focusedKey by remember(clip?.id) { mutableStateOf<String?>(null) }
    val activeLink = links.firstOrNull { "${it.first}:${it.second}:${it.third.id}" == focusedKey }
        ?: links.lastOrNull()
    val videoLinks = links.filter { it.first == "videoEffects" }
    val canPromoteOverlay = clip != null && !isOverlayClip && videoLinks.isNotEmpty()
    val pkg = activeLink?.let { catalogue.find(it.third.id) }
    val intensityLabel = stringResource(R.string.studio_intensity)
    val knob = pkg?.params?.firstOrNull { it.key == pkg.intensity }
        ?: pkg?.params?.firstOrNull { it.type == "float" || it.type == "int" }
        ?: pkg?.takeIf { it.kind == "filter" }?.let {
            ParamInfo("intensity", intensityLabel, "float", 0.0, 100.0, 100.0, 1.0, "%", emptyList(), emptyList())
        }

    Column(
        Modifier.fillMaxSize().padding(top = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isOverlayClip) {
                ChoiceChip(
                    stringResource(R.string.phoneCatalogue_targetClip),
                    selected = !overlayMode && !forceNewOverlay,
                    onClick = {
                        overlayMode = false
                        forceNewOverlay = false
                    },
                )
                ChoiceChip(
                    stringResource(R.string.phoneCatalogue_targetOverlay),
                    selected = overlayMode || forceNewOverlay,
                    onClick = { overlayMode = true },
                )
            } else {
                ChoiceChip(
                    stringResource(R.string.phoneCatalogue_targetOverlay),
                    selected = !forceNewOverlay,
                    onClick = { forceNewOverlay = false },
                )
                ChoiceChip(
                    stringResource(R.string.phoneCatalogue_newOverlay),
                    selected = forceNewOverlay,
                    onClick = { forceNewOverlay = !forceNewOverlay },
                )
            }
            if (canPromoteOverlay && clip != null) {
                val clipId = clip.id
                val overlayName = videoLinks.joinToString(" + ") { (_, _, l) -> catalogue.find(l.id)?.name ?: l.id }
                GhostButton(
                    stringResource(R.string.phoneCatalogue_toOverlay),
                    onClick = {
                        editor.promoteLinksToOverlay(
                            sourceClipId = clipId,
                            links = videoLinks.map { it.third },
                            sourceIndices = videoLinks.map { it.first to it.second },
                            name = overlayName,
                        )
                        overlayMode = true
                    },
                    height = 30.dp,
                )
            }
            GhostButton(
                stringResource(R.string.colorStudio_pickLut),
                onClick = onPickLut,
                height = 30.dp,
            )
            GhostButton(
                stringResource(R.string.common_all),
                onClick = onMore,
                icon = ConcatIcons.Search,
                height = 30.dp,
            )
        }

        if (clip != null && links.isNotEmpty()) {
            val clipId = clip.id
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((field, idx, link) in links) {
                    val key = "$field:$idx:${link.id}"
                    val selected = activeLink != null && activeLink.first == field && activeLink.second == idx
                    val label = catalogue.find(link.id)?.name ?: link.id
                    Row(
                        Modifier.height(26.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
                            .border(1.dp, if (selected) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(13.dp))
                            .clickable { focusedKey = key }
                            .padding(start = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            label,
                            style = ConcatType.caption,
                            color = if (selected) ConcatColors.accent else ConcatColors.fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        androidx.compose.material3.Icon(
                            imageVector = ConcatIcons.Close,
                            contentDescription = null,
                            tint = if (selected) ConcatColors.accent else ConcatColors.fgMuted,
                            modifier = Modifier.size(13.dp).clickable { editor.removeLink(clipId, field, idx) },
                        )
                    }
                }
            }
        }

        when {
            !state.loaded -> PanelLabel(stringResource(R.string.phoneCommon_loading), Modifier.padding(horizontal = Spacing.lg))
            state.error != null -> PanelLabel(state.error ?: "", Modifier.padding(horizontal = Spacing.lg))
        }

        CapCutFilterGrid(
            packages = offered,
            view = editorUi.view,
            selectedClip = clip,
            position = editorUi.position,
            appliedIds = applied,
            focusedFilterId = activeLink?.third?.id,
            enabled = clip != null || effectiveOverlay,
            hasActiveLinks = links.isNotEmpty(),
            showApplyAll = true,
            onApplyAll = {
                if (videoLinks.isNotEmpty()) {
                    editor.applyShelfToAllClips(shelfIds, videoLinks.map { it.third }, "videoEffects")
                }
            },
            onClearAll = {
                clip?.let { c -> editor.removeLinks(c.id, links.map { it.first to it.second }) }
            },
            onPickFilter = { picked ->
                val existingEntry = links.firstOrNull { it.third.id == picked.id }
                when {
                    forceNewOverlay -> {
                        forceNewOverlay = false
                        editor.addFilterOverlay(picked.kind, picked.id, picked.name, fullTimeline = false)
                    }
                    existingEntry != null -> {
                        focusedKey = "${existingEntry.first}:${existingEntry.second}:${existingEntry.third.id}"
                    }
                    else -> {
                        focusedKey = null
                        editor.applyPackage(picked.kind, picked.id, picked.name, asOverlay = effectiveOverlay)
                    }
                }
            },
            fillHeight = true,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            intensitySlot = if (clip != null && clip.kind != ClipKind.Transition && activeLink != null && pkg != null && knob != null) {
                { LinkStrength(clip, activeLink.first, activeLink.second, activeLink.third, pkg, knob, editor) }
            } else null,
        )
    }
}

@Composable
private fun LinkStrength(
    clip: Clip,
    field: String,
    index: Int,
    link: AppliedEffect,
    pkg: PackageInfo,
    knob: ParamInfo,
    editor: EditorViewModel,
) {
    var value by remember(clip.id, field, index, link.id) { mutableFloatStateOf((link.params[knob.key] ?: knob.default).toFloat()) }
    val low = knob.min.toFloat()
    val high = knob.max.toFloat().coerceAtLeast(low + 1e-3f)
    Column(Modifier.padding(horizontal = Spacing.lg)) {
        ValueSlider(
            // The effect's name says what its strength is; another knob is named after it.
            if (knob.key == pkg.intensity || knob.key == "intensity") pkg.name else "${pkg.name} ${knob.label.lowercase()}",
            value,
            low..high,
            { if (knob.type == "int" || knob.step >= 1) "%.0f%s".format(it, knob.unit) else "%.2f%s".format(it, knob.unit) },
            onChange = {
                value = it
                editor.setLink(clip.id, field, index, link.withParam(knob.key, it.toDouble()))
            },
        )
    }
}

/** Expressive colour-graded swatch per filter, transition, or effect. */
private fun tileColour(pkg: PackageInfo): Brush {
    val pair: Pair<Color, Color> = when (pkg.id) {
        "concat.hd-4k" -> Color(0xFF00C2FF) to Color(0xFF1A2845)
        "concat.dracula" -> Color(0xFF9B111E) to Color(0xFF19122B)
        "concat.low-exposure" -> Color(0xFF3A4152) to Color(0xFF0D0F14)
        "concat.sicily" -> Color(0xFFF5B041) to Color(0xFF2874A6)
        "concat.oppenheimer" -> Color(0xFFE67E22) to Color(0xFF1F2D3A)
        "concat.orange-green" -> Color(0xFFFF7B29) to Color(0xFF136F52)
        "concat.fuji" -> Color(0xFF2E8B78) to Color(0xFFD8C6A8)
        "concat.warm" -> Color(0xFFFFB347) to Color(0xFF7B3F00)
        "concat.clear" -> Color(0xFF9BE7FF) to Color(0xFF4A7D9B)
        "concat.misty" -> Color(0xFFA7B8C8) to Color(0xFF3E4B59)
        "concat.burgundy" -> Color(0xFF8C1D40) to Color(0xFF2B0A18)
        "concat.black-forest" -> Color(0xFF1E5631) to Color(0xFF0B1F13)
        "concat.miami" -> Color(0xFFFF4D9E) to Color(0xFF00C9C8)
        "concat.tokyo" -> Color(0xFF00D2FF) to Color(0xFF7F00FF)
        "concat.paris" -> Color(0xFFFFB7C5) to Color(0xFF7A5980)
        "concat.portra" -> Color(0xFFE8B898) to Color(0xFF6B5B53)
        "concat.dark-academia" -> Color(0xFF7D5A38) to Color(0xFF1E1712)
        "concat.vibrant-hd" -> Color(0xFFFF5F6D) to Color(0xFFFFC371)
        "concat.pastel-peach" -> Color(0xFFFFD1B3) to Color(0xFFB57C7C)
        "concat.fade-black", "concat.black-flash" -> Color(0xFF2E3138) to Color(0xFF050507)
        "concat.burn-transition", "concat.light-leak" -> Color(0xFFFF6A00) to Color(0xFF3D0C02)
        else -> {
            val hue = ((pkg.id.hashCode() and 0xFF) * 360f) / 256f
            Color.hsv(hue, 0.55f, 0.62f) to Color.hsv((hue + 38f) % 360f, 0.65f, 0.28f)
        }
    }
    return Brush.linearGradient(listOf(pair.first, pair.second))
}

@Composable
private fun PackageTileSmall(name: String, tint: Brush?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val shape = RoundedCornerShape(Radii.md)
        Box(
            Modifier.size(64.dp).clip(shape)
                .then(if (tint != null) Modifier.background(tint) else Modifier.background(ConcatColors.raised))
                .border(if (selected) 2.dp else 0.dp, if (selected) ConcatColors.accent else Color.Transparent, shape)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (tint == null) {
                ConcatIcon(ConcatIcons.EyeOff, tint = ConcatColors.fgMuted, size = 22.dp)
            } else if (selected) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(ConcatColors.accent), contentAlignment = Alignment.Center) {
                    ConcatIcon(ConcatIcons.Check, tint = ConcatColors.onAccent, size = 14.dp)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            name,
            style = ConcatType.caption,
            color = if (selected) ConcatColors.accent else if (enabled) ConcatColors.fg else ConcatColors.fgDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** The frame's shapes. */
enum class AspectChoice(val label: String, val width: Int, val height: Int) {
    Portrait("9:16", 1080, 1920),
    Landscape("16:9", 1920, 1080),
    Square("1:1", 1080, 1080),
    Feed("4:5", 1080, 1350),
    Classic("3:4", 1080, 1440),
    Cinema("21:9", 2520, 1080),
}

@Composable
fun AspectPanel(
    view: ProjectView,
    onPick: (AspectChoice) -> Unit,
    onFrameMask: (ProjectFrameMask) -> Unit,
    onClose: () -> Unit,
) {
    ToolPanel(stringResource(R.string.phonePanels_aspectRatio), onClose = onClose, onConfirm = onClose) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            for (choice in AspectChoice.entries) {
                val picked = view.width * choice.height == view.height * choice.width
                Column(
                    Modifier.clip(RoundedCornerShape(Radii.md)).clickable { onPick(choice) }.padding(Spacing.xs),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val tall = 44.dp
                    val ratio = choice.width.toFloat() / choice.height
                    val w = if (ratio >= 1) tall else tall * ratio
                    val h = if (ratio >= 1) tall / ratio else tall
                    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(w, h).clip(RoundedCornerShape(4.dp))
                                .border(2.dp, if (picked) ConcatColors.accent else ConcatColors.fgMuted, RoundedCornerShape(4.dp)),
                        )
                    }
                    Text(choice.label, style = ConcatType.caption, color = if (picked) ConcatColors.accent else ConcatColors.fg)
                }
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        ProjectFrameMaskControls(view.frameMask, onFrameMask)
    }
}

private val BACKGROUNDS = listOf("#000000", "#ffffff", "#1e1e22", "#cbf53f", "#ff375f", "#0a84ff", "#ffd60a", "#bf5af2")

@Composable
fun BackgroundPanel(onPick: (JSONObject) -> Unit, onClose: () -> Unit) {
    ToolPanel(stringResource(R.string.clipInspector_background), onClose = onClose, onConfirm = onClose) {
        PanelLabel(stringResource(R.string.phonePanels_backgroundNote))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(Radii.sm)).background(ConcatColors.raised)
                    .clickable { onPick(JSONObject().put("kind", "blur").put("amount", 0.6)) },
                contentAlignment = Alignment.Center,
            ) { Text(stringResource(R.string.clipInspector_backgroundBlur), style = ConcatType.caption, color = ConcatColors.fg) }
            for (hex in BACKGROUNDS) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(Radii.sm)).background(colourOf(hex))
                        .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.sm))
                        .clickable { onPick(JSONObject().put("kind", "color").put("color", hex)) },
                )
            }
        }
    }
}

/**
 * Pro CapCut / After Effects Keyframe studio for video, text, overlays, and audio:
 * per-property channels (All, Position, Scale, Rotation, Opacity, Volume), clickable
 * keyframe diamond strip, live playhead sliders that auto-keyframe, and 8 cubic-bezier
 * easing graph cards with drawn curve previews.
 */
@Composable
fun KeyframePanel(
    clip: Clip,
    position: Double,
    fps: Double,
    onToggleChannel: (String, List<Double>) -> Unit,
    onSetValue: (String, Double, List<Double>) -> Unit,
    onJumpTo: (Double) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onEaseChannel: (String, List<Double>) -> Unit,
    onClearChannel: (String) -> Unit,
    onClose: () -> Unit,
) {
    val dur = clip.duration.coerceAtLeast(1e-6)
    val at = ((position - clip.start) / dur).coerceIn(0.0, 1.0)
    val tol = 0.5 / (fps.coerceAtLeast(1.0) * dur)

    val channels = remember(clip.id, clip.kind) {
        buildList {
            add("all" to R.string.phoneKeyframe_chAll)
            if (clip.placeable) {
                add("position" to R.string.phoneKeyframe_chPosition)
                add("scale" to R.string.phoneKeyframe_chScale)
                add("rotation" to R.string.phoneKeyframe_chRotation)
                add("opacity" to R.string.common_opacity)
            } else if (clip.kind == ClipKind.Layer) {
                add("opacity" to R.string.common_opacity)
            }
            if (clip.kind.hasSound) {
                add("volume" to R.string.phoneCommon_volume)
            }
        }
    }
    var channel by remember(clip.id) { mutableStateOf("all") }
    if (channels.none { it.first == channel }) channel = "all"

    fun propsOf(ch: String): List<String> = when (ch) {
        "position" -> listOf("offsetX", "offsetY")
        "scale" -> listOf("scale")
        "rotation" -> listOf("rotation")
        "opacity" -> listOf("opacity")
        "volume" -> listOf("volume")
        else -> clip.keys.keys.toList()
    }

    val channelTimes = remember(clip.keys, channel) {
        if (channel == "all") {
            clip.allKeyTimes()
        } else {
            propsOf(channel)
                .flatMap { clip.keys[it].orEmpty() }
                .sorted()
                .fold(mutableListOf<Double>()) { acc, t ->
                    if (acc.isEmpty() || abs(acc.last() - t) > 1e-4) acc += t
                    acc
                }
        }
    }
    val keyedNow = if (channel == "all") {
        clip.keyedAt(at, tol)
    } else {
        propsOf(channel).any { p -> clip.keys[p]?.any { abs(it - at) <= tol } == true }
    }
    val hasPrev = channelTimes.any { it < at - tol }
    val hasNext = channelTimes.any { it > at + tol }
    val activeEase = clip.easeAt(at, tol)

    val presets = listOf(
        R.string.phoneKeyframe_linear to EditorViewModel.EASE_LINEAR,
        R.string.phoneKeyframe_easeIn to EditorViewModel.EASE_IN,
        R.string.phoneKeyframe_easeOut to EditorViewModel.EASE_OUT,
        R.string.phoneKeyframe_smooth to EditorViewModel.EASE_SMOOTH,
        R.string.phoneKeyframe_fastSnap to EditorViewModel.EASE_FAST_SNAP,
        R.string.phoneKeyframe_sharpIn to EditorViewModel.EASE_SHARP_IN,
        R.string.phoneKeyframe_bounce to EditorViewModel.EASE_BOUNCE,
        R.string.phoneKeyframe_elastic to EditorViewModel.EASE_ELASTIC,
    )
    var chosenEase by remember(clip.id, activeEase) { mutableStateOf(activeEase) }

    fun sameEase(a: List<Double>, b: List<Double>): Boolean =
        a.size == 4 && b.size == 4 && (0 until 4).all { abs(a[it] - b[it]) < 0.02 }

    // Live interpolated values at current playhead for numeric sliders.
    val liveScale = clip.valueAt("scale", at, clip.scale).toFloat().coerceIn(0.1f, 3.0f)
    val livePosX = clip.valueAt("offsetX", at, clip.offsetX).toFloat().coerceIn(-1.0f, 1.0f)
    val livePosY = clip.valueAt("offsetY", at, clip.offsetY).toFloat().coerceIn(-1.0f, 1.0f)
    val liveRot = clip.valueAt("rotation", at, clip.rotation).toFloat().coerceIn(-180f, 180f)
    val liveOpacity = clip.valueAt("opacity", at, clip.opacity).toFloat().coerceIn(0f, 1f)
    val liveVolume = clip.valueAt("volume", at, clip.volume).toFloat().coerceIn(0f, 2f)

    var sScale by remember(clip.id, position, liveScale) { mutableFloatStateOf(liveScale) }
    var sPosX by remember(clip.id, position, livePosX) { mutableFloatStateOf(livePosX) }
    var sPosY by remember(clip.id, position, livePosY) { mutableFloatStateOf(livePosY) }
    var sRot by remember(clip.id, position, liveRot) { mutableFloatStateOf(liveRot) }
    var sOpacity by remember(clip.id, position, liveOpacity) { mutableFloatStateOf(liveOpacity) }
    var sVolume by remember(clip.id, position, liveVolume) { mutableFloatStateOf(liveVolume) }

    ToolPanel(stringResource(R.string.phoneEditor_keyframe), onClose = onClose, onConfirm = onClose) {
        // Channel selector bar
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            for ((chId, chLabel) in channels) {
                val hasKeys = if (chId == "all") clip.hasKeyframes else propsOf(chId).any { clip.keys[it]?.isNotEmpty() == true }
                val label = stringResource(chLabel) + if (hasKeys && chId != "all") " •" else ""
                ChoiceChip(label, selected = channel == chId, onClick = { channel = chId })
            }
        }

        // Primary keyframe actions
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChoiceChip(
                stringResource(if (keyedNow) R.string.phoneKeyframe_removeHere else R.string.phoneKeyframe_addHere),
                selected = keyedNow,
                onClick = { onToggleChannel(channel, chosenEase) },
            )
            GhostButton(
                stringResource(R.string.phoneKeyframe_prev),
                onClick = {
                    val prev = channelTimes.lastOrNull { it < at - tol }
                    if (prev != null) onJumpTo(prev) else onPrev()
                },
                enabled = hasPrev,
                icon = ConcatIcons.ChevronLeft,
                height = 32.dp,
            )
            GhostButton(
                stringResource(R.string.phoneKeyframe_next),
                onClick = {
                    val next = channelTimes.firstOrNull { it > at + tol }
                    if (next != null) onJumpTo(next) else onNext()
                },
                enabled = hasNext,
                icon = ConcatIcons.ChevronRight,
                height = 32.dp,
            )
            if (channelTimes.isNotEmpty()) {
                GhostButton(
                    stringResource(R.string.phoneKeyframe_clearAll),
                    onClick = { onClearChannel(channel) },
                    icon = ConcatIcons.Trash,
                    height = 32.dp,
                )
            }
        }

        // Clickable keyframe timeline strip
        if (channelTimes.isEmpty()) {
            PanelLabel(stringResource(R.string.phoneKeyframe_hint))
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.phoneKeyframe_count, channelTimes.size),
                    style = ConcatType.caption,
                    color = ConcatColors.fgDim,
                    modifier = Modifier.padding(end = 4.dp),
                )
                for (kt in channelTimes) {
                    val active = abs(kt - at) <= tol
                    val sec = kt * clip.duration
                    ChoiceChip(
                        "◆ %.2fs".format(sec),
                        selected = active,
                        onClick = { onJumpTo(kt) },
                    )
                }
            }
        }

        // Live playhead numeric value sliders (dragging auto-writes a keyframe at playhead)
        if (clip.placeable && (channel == "position")) {
            ValueSlider(
                label = stringResource(R.string.phoneKeyframe_posX),
                value = sPosX,
                range = -1f..1f,
                describe = { "${(it * 100f).roundToInt()}%" },
                onChange = { sPosX = it },
                onDone = { onSetValue("offsetX", sPosX.toDouble(), chosenEase) },
            )
            ValueSlider(
                label = stringResource(R.string.phoneKeyframe_posY),
                value = sPosY,
                range = -1f..1f,
                describe = { "${(it * 100f).roundToInt()}%" },
                onChange = { sPosY = it },
                onDone = { onSetValue("offsetY", sPosY.toDouble(), chosenEase) },
            )
        }
        if (clip.placeable && (channel == "all" || channel == "scale")) {
            ValueSlider(
                label = stringResource(R.string.phoneKeyframe_chScale),
                value = sScale,
                range = 0.1f..3.0f,
                describe = { "${(it * 100f).roundToInt()}%" },
                onChange = { sScale = it },
                onDone = { onSetValue("scale", sScale.toDouble(), chosenEase) },
            )
        }
        if (clip.placeable && (channel == "all" || channel == "rotation")) {
            ValueSlider(
                label = stringResource(R.string.phoneKeyframe_chRotation),
                value = sRot,
                range = -180f..180f,
                describe = { "${it.roundToInt()}°" },
                onChange = { sRot = it },
                onDone = { onSetValue("rotation", sRot.toDouble(), chosenEase) },
            )
        }
        if ((clip.placeable || clip.kind == ClipKind.Layer) && (channel == "all" || channel == "opacity")) {
            ValueSlider(
                label = stringResource(R.string.common_opacity),
                value = sOpacity,
                range = 0f..1f,
                describe = { "${(it * 100f).roundToInt()}%" },
                onChange = { sOpacity = it },
                onDone = { onSetValue("opacity", sOpacity.toDouble(), chosenEase) },
            )
        }
        if (clip.kind.hasSound && (channel == "volume" || (channel == "all" && clip.kind == ClipKind.Audio))) {
            ValueSlider(
                label = stringResource(R.string.phoneCommon_volume),
                value = sVolume,
                range = 0f..2f,
                describe = { "${(it * 100f).roundToInt()}%" },
                onChange = { sVolume = it },
                onDone = { onSetValue("volume", sVolume.toDouble(), chosenEase) },
            )
        }

        // Pro easing curve graphs
        PanelLabel(stringResource(R.string.phoneKeyframe_curve))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            for ((labelRes, curve) in presets) {
                val chosen = sameEase(chosenEase, curve)
                Column(
                    Modifier
                        .width(68.dp)
                        .clip(RoundedCornerShape(Radii.md))
                        .background(if (chosen) ConcatColors.accent.copy(alpha = 0.14f) else ConcatColors.panel)
                        .border(
                            width = if (chosen) 1.5.dp else 1.dp,
                            color = if (chosen) ConcatColors.accent else ConcatColors.line,
                            shape = RoundedCornerShape(Radii.md),
                        )
                        .clickable {
                            chosenEase = curve
                            onEaseChannel(channel, curve)
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BezierCurveMiniGraph(
                        ease = curve,
                        active = chosen,
                        modifier = Modifier.fillMaxWidth().height(28.dp),
                    )
                    Text(
                        stringResource(labelRes),
                        style = ConcatType.caption.copy(fontSize = 10.sp),
                        color = if (chosen) ConcatColors.accent else ConcatColors.fgMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Miniature cubic-bezier graph preview for each pro easing curve card. */
@Composable
private fun BezierCurveMiniGraph(ease: List<Double>, active: Boolean, modifier: Modifier = Modifier) {
    val x1 = ease.getOrElse(0) { 0.0 }.toFloat()
    val y1 = ease.getOrElse(1) { 0.0 }.toFloat()
    val x2 = ease.getOrElse(2) { 1.0 }.toFloat()
    val y2 = ease.getOrElse(3) { 1.0 }.toFloat()
    val strokeColor = if (active) ConcatColors.accent else ConcatColors.fgMuted
    val guideColor = ConcatColors.line
    Canvas(modifier) {
        val pad = 4.dp.toPx()
        val w = (size.width - pad * 2f).coerceAtLeast(1f)
        val h = (size.height - pad * 2f).coerceAtLeast(1f)
        // Diagonal reference & bounds
        drawLine(guideColor, Offset(pad, pad + h), Offset(pad + w, pad), strokeWidth = 1f)
        val path = Path()
        val steps = 20
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val omt = 1f - t
            val bx = 3f * omt * omt * t * x1 + 3f * omt * t * t * x2 + t * t * t
            val by = (3f * omt * omt * t * y1 + 3f * omt * t * t * y2 + t * t * t).coerceIn(-0.35f, 1.35f)
            val px = pad + bx * w
            val py = pad + (1f - (by + 0.15f) / 1.3f).coerceIn(0f, 1f) * h
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, strokeColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}
