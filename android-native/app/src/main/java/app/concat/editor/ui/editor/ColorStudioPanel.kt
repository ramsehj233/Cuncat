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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import app.concat.editor.ui.components.GhostButton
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

/** Top-level CapCut-style Color Studio tabs. */
enum class CapCutColorTab(val labelRes: Int) {
    Preset(R.string.colorStudio_tabPreset),
    Filter(R.string.mediaPane_filters),
    Adjust(R.string.common_adjust),
    Quality(R.string.colorStudio_tabQuality),
}

/** Sub-tabs inside "Sesuaikan" (Adjust): Pintar (Auto Enhance & Color Match) vs Sesuaikan (Manual 18-param). */
private enum class AdjustSubTab(val labelRes: Int) {
    Smart(R.string.colorStudio_subSmart),
    Manual(R.string.common_adjust),
}

/** All 18 CapCut adjustment tools in exact order. */
private enum class AdjustParam(val labelRes: Int, val icon: ImageVector) {
    Brightness(R.string.colorStudio_brightness, ConcatIcons.Sun),
    Contrast(R.string.colorStudio_contrast, ConcatIcons.Sliders),
    Saturation(R.string.colorStudio_saturation, ConcatIcons.Pipette),
    Brilliance(R.string.colorStudio_brilliance, ConcatIcons.Sparkle),
    Sharpen(R.string.colorStudio_sharpen, ConcatIcons.Fit),
    Clarity(R.string.colorStudio_clarity, ConcatIcons.Eye),
    Hsl(R.string.colorStudio_tabHsl, ConcatIcons.Filter),
    Curves(R.string.colorStudio_curvesCapCut, ConcatIcons.Curves),
    Wheels(R.string.colorStudio_wheelsCapCut, ConcatIcons.Transition),
    Highlights(R.string.colorStudio_highlights, ConcatIcons.Sun),
    Shadows(R.string.colorStudio_shadows, ConcatIcons.Moon),
    Blacks(R.string.colorStudio_blacks, ConcatIcons.MaskCircle),
    Whites(R.string.colorStudio_whites, ConcatIcons.Maximize),
    Temperature(R.string.colorStudio_temperature, ConcatIcons.Wand),
    Tint(R.string.colorStudio_tint, ConcatIcons.Brush),
    Fade(R.string.colorStudio_fadeCapCut, ConcatIcons.EyeOff),
    Vignette(R.string.colorStudio_vignette, ConcatIcons.Frame),
    Grain(R.string.colorStudio_grain, ConcatIcons.Sparkle),
}

private enum class CurveChannel(val labelRes: Int, val tint: Color) {
    Rgb(R.string.colorStudio_curveWhite, Color(0xFFF4F6FA)),
    Red(R.string.colorStudio_hslRed, Color(0xFFFF5252)),
    Green(R.string.colorStudio_hslGreen, Color(0xFF4CE08A)),
    Blue(R.string.colorStudio_hslBlue, Color(0xFF4DA6FF)),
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

private data class BuiltInColorPreset(
    val id: String,
    val nameRes: Int,
    val accent: Color,
    val params: ColorGradeParams,
)

private val BUILTIN_PRESETS = listOf(
    BuiltInColorPreset(
        "auto-hdr",
        R.string.colorStudio_presetHdr,
        Color(0xFF00E5FF),
        ColorGradeParams(brightness = 6.0, contrast = 18.0, saturation = 16.0, exposure = 0.15, sharpen = 24.0, clarity = 22.0, highlights = -18.0, shadows = 24.0),
    ),
    BuiltInColorPreset(
        "teal-orange",
        R.string.colorStudio_presetTealOrange,
        Color(0xFFFF7B00),
        ColorGradeParams(temperature = 7100.0, contrast = 22.0, saturation = 14.0, lift = WheelGrade(r = -0.18, g = 0.06, b = 0.22, luma = -0.05), gain = WheelGrade(r = 0.20, g = 0.08, b = -0.16, luma = 0.04), vignetteAmount = -24.0),
    ),
    BuiltInColorPreset(
        "fuji-clean",
        R.string.colorStudio_presetFuji,
        Color(0xFF4CE08A),
        ColorGradeParams(temperature = 6200.0, tint = -8.0, brightness = 4.0, contrast = 10.0, saturation = 8.0, shadows = 12.0, fadedFilm = 12.0, filmGrain = 10.0),
    ),
    BuiltInColorPreset(
        "warm-cinema",
        R.string.colorStudio_presetWarmCinema,
        Color(0xFFF6C453),
        ColorGradeParams(temperature = 7600.0, contrast = 16.0, highlights = -14.0, shadows = 8.0, fadedFilm = 14.0, vignetteAmount = -28.0, filmGrain = 14.0),
    ),
    BuiltInColorPreset(
        "moody-dark",
        R.string.colorStudio_presetMoodyDark,
        Color(0xFF7B8FA1),
        ColorGradeParams(brightness = -10.0, contrast = 26.0, saturation = -24.0, blacks = -20.0, highlights = -16.0, clarity = 18.0, vignetteAmount = -35.0),
    ),
    BuiltInColorPreset(
        "classic-bw",
        R.string.colorStudio_presetMono,
        Color(0xFFE0E0E0),
        ColorGradeParams(saturation = -100.0, contrast = 32.0, clarity = 20.0, blacks = -14.0, whites = 14.0, filmGrain = 18.0, vignetteAmount = -22.0),
    ),
)

/**
 * CapCut-style Color Studio / Sesuaikan panel:
 * - Main tab bar: Preset | Filter | Sesuaikan | Kualitas video + top-right Check (✓)
 * - Inside Sesuaikan: Pintar (Auto Enhance & Color Match) | Sesuaikan (Manual)
 * - Horizontal LazyRow of 18 dark circular icon buttons with 1 focused control above
 * - Bottom "Terapkan ke semua" button copying all 18 parameters to every main-track clip (undoable)
 * All 18 parameters render in ONE single branchless WGSL pass (`concat.color-studio`).
 */
@Composable
fun ColorStudioPanel(
    grade: ColorGradeParams,
    scopes: ColorScopes?,
    presets: List<ColorPreset>,
    busy: Boolean,
    initialTab: CapCutColorTab = CapCutColorTab.Adjust,
    openNonce: Int = 0,
    filterTabContent: (@Composable () -> Unit)? = null,
    onUpdate: (ColorGradeParams) -> Unit,
    onApplyAllClips: (ColorGradeParams) -> Unit,
    onOpenFilters: () -> Unit,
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
    var mainTab by remember(initialTab, openNonce) { mutableStateOf(initialTab) }
    var adjustSub by remember { mutableStateOf(AdjustSubTab.Manual) }
    var activeParam by remember { mutableStateOf(AdjustParam.Brightness) }
    var showScopes by remember { mutableStateOf(false) }
    var scopeMode by remember { mutableIntStateOf(0) }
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

    Column(
        Modifier
            .fillMaxSize()
            .background(ConcatColors.panel)
            .navigationBarsPadding(),
    ) {
        // ── Main Tab Row: Preset | Filter | Sesuaikan | Kualitas video + Check (✓) ──
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.sm, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (tab in CapCutColorTab.entries) {
                    val selected = mainTab == tab
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(Radii.sm))
                            .clickable { mainTab = tab }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(tab.labelRes),
                            style = ConcatType.label,
                            color = if (selected) ConcatColors.fg else ConcatColors.fgMuted,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(4.dp))
                        Box(
                            Modifier
                                .width(24.dp)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (selected) ConcatColors.accent else Color.Transparent),
                        )
                    }
                }
            }
            // Quick Before/After toggle pill
            Box(
                Modifier
                    .padding(end = 6.dp)
                    .height(28.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(if (splitOn) ConcatColors.accentSoft else ConcatColors.raised)
                    .border(1.dp, if (splitOn) ConcatColors.accent else ConcatColors.line, RoundedCornerShape(Radii.sm))
                    .clickable { commit(draft.copy(splitCompare = if (splitOn) 0.0 else 0.5)) }
                    .padding(horizontal = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.colorStudio_splitShort),
                    style = ConcatType.badge,
                    color = if (splitOn) ConcatColors.accent else ConcatColors.fgMuted,
                )
            }
            // Top-right Check (✓) button to save & close
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(ConcatColors.accent)
                    .clickable {
                        onUpdate(draft)
                        onClose()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ConcatIcons.Check,
                    contentDescription = stringResource(R.string.phoneCommon_done),
                    tint = ConcatColors.onAccent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(ConcatColors.line))

        // ── Tab Content Body (fills full expandable height cleanly) ──
        if (mainTab == CapCutColorTab.Filter && filterTabContent != null) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                filterTabContent()
            }
        } else {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (mainTab) {
                        CapCutColorTab.Preset -> ColorPresetTab(
                            presets = presets,
                            onApplyBuiltIn = { commit(it) },
                            onApplyUser = { onApplyPreset(it) },
                            onDeleteUser = onDeletePreset,
                            onSaveClick = {
                                presetName = ""
                                savingPreset = true
                            },
                        )
                        CapCutColorTab.Filter -> ColorFilterTab(
                            draft = draft,
                            onDraft = { draft = it },
                            onCommit = ::commit,
                            onPickLut = onPickLut,
                            onOpenFilters = onOpenFilters,
                        )
                        CapCutColorTab.Adjust -> Column(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // Sub-tabs: Pintar | Sesuaikan
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(Radii.md))
                                    .background(ConcatColors.raised)
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (sub in AdjustSubTab.entries) {
                                    val active = adjustSub == sub
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .height(30.dp)
                                            .clip(RoundedCornerShape(Radii.sm))
                                            .background(if (active) ConcatColors.panel else Color.Transparent)
                                            .border(1.dp, if (active) ConcatColors.accent else Color.Transparent, RoundedCornerShape(Radii.sm))
                                            .clickable { adjustSub = sub },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            stringResource(sub.labelRes),
                                            style = ConcatType.caption,
                                            color = if (active) ConcatColors.accent else ConcatColors.fgMuted,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                    }
                                }
                            }

                            if (adjustSub == AdjustSubTab.Smart) {
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    SmartEnhanceAndMatchView(
                                        draft = draft,
                                        busy = busy,
                                        onApplySmart = ::commit,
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
                                        onApplyMatch = { onApplyMatch(draft.matchStrength, draft.skinProtect) },
                                    )
                                }
                            } else {
                                Column(
                                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    // Single focused active parameter control above the 18-icon LazyRow
                                    FocusedParamControl(
                                        param = activeParam,
                                        draft = draft,
                                        onDraft = { draft = it },
                                        onCommit = ::commit,
                                    )

                                    // CapCut horizontal circular icon row (all 18 parameters in exact order)
                                    LazyRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        contentPadding = PaddingValues(horizontal = 2.dp),
                                    ) {
                                        items(AdjustParam.entries, key = { it.name }) { param ->
                                            val selected = activeParam == param
                                            val modified = isParamModified(param, draft)
                                            CircularParamItem(
                                                label = stringResource(param.labelRes),
                                                icon = param.icon,
                                                selected = selected,
                                                modified = modified,
                                                onClick = { activeParam = param },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        CapCutColorTab.Quality -> VideoQualityTab(
                            draft = draft,
                            scopes = scopes,
                            showScopes = showScopes,
                            scopeMode = scopeMode,
                            onToggleScopes = {
                                showScopes = !showScopes
                                if (showScopes) onRefreshScopes()
                            },
                            onScopeMode = { scopeMode = it },
                            onRefreshScopes = onRefreshScopes,
                            onDraft = { draft = it },
                            onCommit = ::commit,
                        )
                    }
                }

                // ── Bottom Bar: Reset + Terapkan ke semua klip (main track) ──
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Row(
                        Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(Radii.md))
                            .background(ConcatColors.raised)
                            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                            .clickable {
                                draft = ColorGradeParams()
                                onReset()
                            }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = ConcatIcons.Reset,
                            contentDescription = stringResource(R.string.phoneCommon_reset),
                            tint = ConcatColors.fgMuted,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            stringResource(R.string.phoneCommon_reset),
                            style = ConcatType.caption,
                            color = ConcatColors.fg,
                        )
                    }
                    Row(
                        Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(Radii.md))
                            .background(ConcatColors.accentSoft)
                            .border(1.dp, ConcatColors.accent, RoundedCornerShape(Radii.md))
                            .clickable(enabled = !busy) { onApplyAllClips(draft) }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = ConcatIcons.Copy,
                            contentDescription = null,
                            tint = ConcatColors.accent,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.colorStudio_applyAllClips),
                            style = ConcatType.label,
                            color = ConcatColors.accent,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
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
                    placeholder = { Text(stringResource(R.string.colorStudio_presetPlaceholder)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSavePreset(presetName)
                        savingPreset = false
                    },
                    enabled = presetName.isNotBlank(),
                ) { Text(stringResource(R.string.common_save)) }
            },
            dismissButton = {
                TextButton(onClick = { savingPreset = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun CircularParamItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modified: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(58.dp)
            .clip(RoundedCornerShape(Radii.sm))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
                .border(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) ConcatColors.accent else ConcatColors.lineStrong,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) ConcatColors.accent else Color.White,
                modifier = Modifier.size(21.dp),
            )
            if (modified) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(ConcatColors.accent),
                )
            }
        }
        Text(
            text = label,
            style = ConcatType.caption.copy(fontSize = 10.sp),
            color = if (selected) ConcatColors.accent else ConcatColors.fgMuted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

private fun isParamModified(param: AdjustParam, g: ColorGradeParams): Boolean = when (param) {
    AdjustParam.Brightness -> abs(g.brightness) > 0.4
    AdjustParam.Contrast -> abs(g.contrast) > 0.4
    AdjustParam.Saturation -> abs(g.saturation) > 0.4
    AdjustParam.Brilliance -> abs(g.exposure) > 0.02
    AdjustParam.Sharpen -> g.sharpen > 0.4
    AdjustParam.Clarity -> abs(g.clarity) > 0.4
    AdjustParam.Hsl -> (0..7).any { idx ->
        val c = g.hsl.channel(idx)
        abs(c.hue) > 0.4 || abs(c.saturation) > 0.4 || abs(c.luminance) > 0.4
    }
    AdjustParam.Curves -> g.curveRgb.size >= 2 || g.curveR.size >= 2 || g.curveG.size >= 2 || g.curveB.size >= 2
    AdjustParam.Wheels -> wheelChanged(g.lift) || wheelChanged(g.gamma) || wheelChanged(g.gain)
    AdjustParam.Highlights -> abs(g.highlights) > 0.4
    AdjustParam.Shadows -> abs(g.shadows) > 0.4
    AdjustParam.Blacks -> abs(g.blacks) > 0.4
    AdjustParam.Whites -> abs(g.whites) > 0.4
    AdjustParam.Temperature -> abs(g.temperature - 6500.0) > 25.0
    AdjustParam.Tint -> abs(g.tint) > 0.4
    AdjustParam.Fade -> g.fadedFilm > 0.4
    AdjustParam.Vignette -> abs(g.vignetteAmount) > 0.4
    AdjustParam.Grain -> g.filmGrain > 0.4
}

private fun wheelChanged(w: WheelGrade): Boolean =
    abs(w.r) > 0.01 || abs(w.g) > 0.01 || abs(w.b) > 0.01 || abs(w.luma) > 0.01

/** Focused single-parameter control displayed above the horizontal circular icon strip. */
@Composable
private fun FocusedParamControl(
    param: AdjustParam,
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(ConcatColors.raised)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (param) {
            AdjustParam.Brightness -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_brightness),
                value = draft.brightness.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(brightness = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(brightness = 0.0)) },
            )
            AdjustParam.Contrast -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_contrast),
                value = draft.contrast.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(contrast = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(contrast = 0.0)) },
            )
            AdjustParam.Saturation -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_saturation),
                value = draft.saturation.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(saturation = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(saturation = 0.0)) },
            )
            AdjustParam.Brilliance -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_brilliance),
                value = draft.exposure.toFloat(),
                range = -3f..3f,
                display = { String.format(Locale.US, "%+.2f EV", it) },
                onValue = { onDraft(draft.copy(exposure = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(exposure = 0.0)) },
            )
            AdjustParam.Sharpen -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_sharpen),
                value = draft.sharpen.toFloat(),
                range = 0f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(sharpen = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(sharpen = 0.0)) },
            )
            AdjustParam.Clarity -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_clarity),
                value = draft.clarity.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(clarity = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(clarity = 0.0)) },
            )
            AdjustParam.Hsl -> HslMixerControl(draft, onDraft, onCommit)
            AdjustParam.Curves -> CurvesControl(draft, onCommit)
            AdjustParam.Wheels -> ColorWheels3WayControl(draft, onDraft, onCommit)
            AdjustParam.Highlights -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_highlights),
                value = draft.highlights.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(highlights = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(highlights = 0.0)) },
            )
            AdjustParam.Shadows -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_shadows),
                value = draft.shadows.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(shadows = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(shadows = 0.0)) },
            )
            AdjustParam.Blacks -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_blacks),
                value = draft.blacks.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(blacks = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(blacks = 0.0)) },
            )
            AdjustParam.Whites -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_whites),
                value = draft.whites.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(whites = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(whites = 0.0)) },
            )
            AdjustParam.Temperature -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_temperature),
                value = draft.temperature.toFloat(),
                range = 2000f..11000f,
                display = { "${it.roundToInt()}K" },
                onValue = { onDraft(draft.copy(temperature = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(temperature = 6500.0)) },
            )
            AdjustParam.Tint -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_tint),
                value = draft.tint.toFloat(),
                range = -100f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(tint = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(tint = 0.0)) },
            )
            AdjustParam.Fade -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_fadeCapCut),
                value = draft.fadedFilm.toFloat(),
                range = 0f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(fadedFilm = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(fadedFilm = 0.0)) },
            )
            AdjustParam.Vignette -> {
                SingleSliderControl(
                    label = stringResource(R.string.colorStudio_vignette),
                    value = draft.vignetteAmount.toFloat(),
                    range = -100f..100f,
                    display = { "${it.roundToInt()}" },
                    onValue = { onDraft(draft.copy(vignetteAmount = it.toDouble())) },
                    onDone = { onCommit(draft) },
                    onReset = { onCommit(draft.copy(vignetteAmount = 0.0, vignetteFeather = 50.0)) },
                )
                ValueSlider(
                    label = stringResource(R.string.colorStudio_vignetteFeather),
                    value = draft.vignetteFeather.toFloat(),
                    range = 0f..100f,
                    describe = { "${it.roundToInt()}%" },
                    onChange = { onDraft(draft.copy(vignetteFeather = it.toDouble())) },
                    onDone = { onCommit(draft) },
                )
            }
            AdjustParam.Grain -> SingleSliderControl(
                label = stringResource(R.string.colorStudio_grain),
                value = draft.filmGrain.toFloat(),
                range = 0f..100f,
                display = { "${it.roundToInt()}" },
                onValue = { onDraft(draft.copy(filmGrain = it.toDouble())) },
                onDone = { onCommit(draft) },
                onReset = { onCommit(draft.copy(filmGrain = 0.0)) },
            )
        }
    }
}

@Composable
private fun SingleSliderControl(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: (Float) -> String,
    onValue: (Float) -> Unit,
    onDone: () -> Unit,
    onReset: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = ConcatType.label, color = ConcatColors.fg, modifier = Modifier.weight(1f))
        Text(display(value), style = ConcatType.label, color = ConcatColors.accent, modifier = Modifier.padding(end = 8.dp))
        SmallResetPill(onReset)
    }
    Slider(
        value = value.coerceIn(range.start, range.endInclusive),
        onValueChange = onValue,
        onValueChangeFinished = onDone,
        valueRange = range,
        colors = SliderDefaults.colors(
            thumbColor = ConcatColors.fgHot,
            activeTrackColor = ConcatColors.accent,
            inactiveTrackColor = ConcatColors.fieldActive,
        ),
        modifier = Modifier.fillMaxWidth().height(32.dp),
    )
}

@Composable
private fun SmallResetPill(onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(Radii.sm))
            .background(ConcatColors.panel)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.sm))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = ConcatIcons.Reset,
            contentDescription = stringResource(R.string.phoneCommon_reset),
            tint = ConcatColors.fgMuted,
            modifier = Modifier.size(12.dp),
        )
        Text(stringResource(R.string.phoneCommon_reset), style = ConcatType.badge, color = ConcatColors.fgMuted)
    }
}

// ── Param 7: 8-Color HSL Secondary ─────────────────────────────────────────────────────────────────

@Composable
private fun HslMixerControl(
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
) {
    var selectedBand by remember { mutableIntStateOf(0) }
    val active = draft.hsl.channel(selectedBand)

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (band in HSL_BANDS) {
                val chosen = selectedBand == band.index
                val ch = draft.hsl.channel(band.index)
                val touched = abs(ch.hue) > 0.4 || abs(ch.saturation) > 0.4 || abs(ch.luminance) > 0.4
                Box(
                    Modifier
                        .size(if (chosen) 30.dp else 24.dp)
                        .clip(CircleShape)
                        .background(band.swatch)
                        .border(
                            width = if (chosen) 2.5.dp else if (touched) 1.5.dp else 1.dp,
                            color = if (chosen) Color.White else if (touched) ConcatColors.accent else ConcatColors.lineStrong,
                            shape = CircleShape,
                        )
                        .clickable { selectedBand = band.index },
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        SmallResetPill {
            onCommit(draft.copy(hsl = draft.hsl.withChannel(selectedBand, HslChannel())))
        }
    }

    ValueSlider(
        label = stringResource(R.string.colorStudio_hslHue),
        value = active.hue.toFloat(),
        range = -100f..100f,
        describe = { "${it.roundToInt()}" },
        onChange = { onDraft(draft.copy(hsl = draft.hsl.withChannel(selectedBand, active.copy(hue = it.toDouble())))) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_saturation),
        value = active.saturation.toFloat(),
        range = -100f..100f,
        describe = { "${it.roundToInt()}" },
        onChange = { onDraft(draft.copy(hsl = draft.hsl.withChannel(selectedBand, active.copy(saturation = it.toDouble())))) },
        onDone = { onCommit(draft) },
    )
    ValueSlider(
        label = stringResource(R.string.colorStudio_hslLuminance),
        value = active.luminance.toFloat(),
        range = -100f..100f,
        describe = { "${it.roundToInt()}" },
        onChange = { onDraft(draft.copy(hsl = draft.hsl.withChannel(selectedBand, active.copy(luminance = it.toDouble())))) },
        onDone = { onCommit(draft) },
    )
}

// ── Param 8: Interactive RGB Curves (White, Red, Green, Blue) ──────────────────────────────────────

@Composable
private fun CurvesControl(
    draft: ColorGradeParams,
    onCommit: (ColorGradeParams) -> Unit,
) {
    var channel by remember { mutableStateOf(CurveChannel.Rgb) }

    fun pointsFor(c: CurveChannel, g: ColorGradeParams): List<CurvePoint> = when (c) {
        CurveChannel.Rgb -> g.curveRgb
        CurveChannel.Red -> g.curveR
        CurveChannel.Green -> g.curveG
        CurveChannel.Blue -> g.curveB
    }

    fun withPoints(c: CurveChannel, g: ColorGradeParams, pts: List<CurvePoint>): ColorGradeParams = when (c) {
        CurveChannel.Rgb -> g.copy(curveRgb = pts)
        CurveChannel.Red -> g.copy(curveR = pts)
        CurveChannel.Green -> g.copy(curveG = pts)
        CurveChannel.Blue -> g.copy(curveB = pts)
    }

    val stored = pointsFor(channel, draft)
    val defaultPts = remember { listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.5), CurvePoint(1.0, 1.0)) }
    var livePts by remember(channel, stored) {
        mutableStateOf(if (stored.size >= 2) stored.sortedBy { it.x } else defaultPts)
    }
    val curChannel by rememberUpdatedState(channel)
    val curDraft by rememberUpdatedState(draft)
    val curCommit by rememberUpdatedState(onCommit)

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in CurveChannel.entries) {
                val active = channel == c
                Box(
                    Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(if (active) ConcatColors.panel else Color.Transparent)
                        .border(1.dp, if (active) c.tint else ConcatColors.line, RoundedCornerShape(Radii.sm))
                        .clickable { channel = c }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(c.tint))
                        Text(stringResource(c.labelRes), style = ConcatType.badge, color = if (active) c.tint else ConcatColors.fgMuted)
                    }
                }
            }
        }
        SmallResetPill {
            livePts = defaultPts
            onCommit(withPoints(channel, draft, emptyList()))
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(148.dp)
            .clip(RoundedCornerShape(Radii.md))
            .background(Color(0xFF0E1015))
            .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.md))
            .padding(8.dp),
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
                        val hitPx = 24.dp.toPx()

                        val working = livePts.toMutableList()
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
            for (i in 1..3) {
                val frac = i / 4f
                drawLine(Color.White.copy(alpha = 0.08f), Offset(w * frac, 0f), Offset(w * frac, h), 1.dp.toPx())
                drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, h * frac), Offset(w, h * frac), 1.dp.toPx())
            }
            drawLine(Color.White.copy(alpha = 0.22f), Offset(0f, h), Offset(w, 0f), 1.dp.toPx())
            val path = Path()
            val steps = 40
            for (s in 0..steps) {
                val x = s.toDouble() / steps
                val y = sampleCurve(livePts, x)
                val px = (x * w).toFloat()
                val py = ((1.0 - y) * h).toFloat()
                if (s == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color = channel.tint, style = Stroke(width = 2.dp.toPx()))
            for (pt in livePts) {
                val c = Offset((pt.x * w).toFloat(), ((1.0 - pt.y) * h).toFloat())
                drawCircle(Color(0xFF0E1015), 6.5.dp.toPx(), c)
                drawCircle(channel.tint, 5.dp.toPx(), c)
                drawCircle(Color.White, 2.dp.toPx(), c)
            }
        }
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
            val s = t * t * (3.0 - 2.0 * t)
            return (a.y + (b.y - a.y) * s).coerceIn(0.0, 1.0)
        }
    }
    return pts.last().y
}

// ── Param 9: 3 Interactive Color Wheels (Bayangan / Midtone / Sorotan) ────────────────────────────

@Composable
private fun ColorWheels3WayControl(
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactWheelCard(
            title = stringResource(R.string.colorStudio_shadows),
            wheel = draft.lift,
            modifier = Modifier.weight(1f),
            onDraft = { onDraft(draft.copy(lift = it)) },
            onCommit = { onCommit(draft.copy(lift = it)) },
        )
        CompactWheelCard(
            title = stringResource(R.string.colorStudio_midtonesCapCut),
            wheel = draft.gamma,
            modifier = Modifier.weight(1f),
            onDraft = { onDraft(draft.copy(gamma = it)) },
            onCommit = { onCommit(draft.copy(gamma = it)) },
        )
        CompactWheelCard(
            title = stringResource(R.string.colorStudio_highlights),
            wheel = draft.gain,
            modifier = Modifier.weight(1f),
            onDraft = { onDraft(draft.copy(gain = it)) },
            onCommit = { onCommit(draft.copy(gain = it)) },
        )
    }
}

@Composable
private fun CompactWheelCard(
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
            .clip(RoundedCornerShape(Radii.md))
            .background(ConcatColors.panel)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = ConcatType.badge,
                color = ConcatColors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = ConcatIcons.Reset,
                contentDescription = stringResource(R.string.phoneCommon_reset),
                tint = ConcatColors.fgDim,
                modifier = Modifier.size(13.dp).clickable { curCommit(WheelGrade()) },
            )
        }
        Canvas(
            Modifier
                .fillMaxWidth(0.92f)
                .aspectRatio(1f)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val radius = (min(size.width, size.height) / 2f - 5.dp.toPx()).coerceAtLeast(1f)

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
            val radius = (min(size.width, size.height) / 2f - 5.dp.toPx()).coerceAtLeast(1f)
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color(0xFFFF4040),
                        Color(0xFFFF40D0),
                        Color(0xFF4068FF),
                        Color(0xFF30E0F0),
                        Color(0xFF40E060),
                        Color(0xFFFFE040),
                        Color(0xFFFF4040),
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
            drawCircle(Color.White.copy(alpha = 0.18f), radius, center, style = Stroke(1.dp.toPx()))
            val px = center.x + (ux0.toFloat() * radius)
            val py = center.y - (uy0.toFloat() * radius)
            drawLine(Color.White.copy(alpha = 0.4f), center, Offset(px, py), 1.dp.toPx())
            drawCircle(Color.Black.copy(alpha = 0.65f), 7.dp.toPx(), Offset(px, py))
            drawCircle(Color.White, 5.5.dp.toPx(), Offset(px, py))
            drawCircle(ConcatColors.accent, 2.8.dp.toPx(), Offset(px, py))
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
            modifier = Modifier.fillMaxWidth().height(24.dp),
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

// ── Sub-Tab Pintar: Auto Enhance + Color Match ─────────────────────────────────────────────────────

@Composable
private fun SmartEnhanceAndMatchView(
    draft: ColorGradeParams,
    busy: Boolean,
    onApplySmart: (ColorGradeParams) -> Unit,
    onPickReference: () -> Unit,
    onStrengthChange: (Double) -> Unit,
    onStrengthDone: () -> Unit,
    onSkinProtectChange: (Boolean) -> Unit,
    onApplyMatch: () -> Unit,
) {
    val refPath = draft.refImagePath
    var thumb by remember(refPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(refPath) {
        thumb = if (refPath.isNullOrBlank()) null else withContext(Dispatchers.IO) { decodeThumb(refPath) }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // One-tap Auto Enhance cards
        Text(stringResource(R.string.colorStudio_autoEnhance), style = ConcatType.caption, color = ConcatColors.fgMuted)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (preset in BUILTIN_PRESETS.take(4)) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(Radii.md))
                        .background(ConcatColors.raised)
                        .border(1.dp, preset.accent.copy(alpha = 0.55f), RoundedCornerShape(Radii.md))
                        .clickable { onApplySmart(preset.params.copy(splitCompare = draft.splitCompare)) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(preset.accent))
                        Text(stringResource(preset.nameRes), style = ConcatType.caption, color = ConcatColors.fg)
                    }
                }
            }
        }

        // Color Match (Jiplak Gambar Referensi)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.md))
                .background(ConcatColors.raised)
                .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                .padding(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Box(
                Modifier
                    .size(60.dp)
                    .clip(RoundedCornerShape(Radii.sm))
                    .background(ConcatColors.well)
                    .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.sm))
                    .clickable(onClick = onPickReference),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(ConcatIcons.Image, contentDescription = null, tint = ConcatColors.fgDim, modifier = Modifier.size(24.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.colorStudio_tabMatch), style = ConcatType.label, color = ConcatColors.fg)
                Text(
                    if (refPath.isNullOrBlank()) stringResource(R.string.colorStudio_matchHint) else File(refPath).name,
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GhostButton(
                        text = stringResource(R.string.colorStudio_pickReference),
                        height = 30.dp,
                        onClick = onPickReference,
                    )
                    if (!refPath.isNullOrBlank()) {
                        AccentButton(
                            text = if (busy) stringResource(R.string.colorStudio_matching) else stringResource(R.string.colorStudio_applyMatch),
                            height = 30.dp,
                            enabled = !busy,
                            onClick = onApplyMatch,
                        )
                    }
                }
            }
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ConcatColors.accent)
            }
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
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.sm))
                .background(ConcatColors.raised)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.colorStudio_skinProtect), style = ConcatType.label, color = ConcatColors.fg, modifier = Modifier.weight(1f))
            Switch(checked = draft.skinProtect, onCheckedChange = onSkinProtectChange)
        }
    }
}

// ── Main Tab: Preset ───────────────────────────────────────────────────────────────────────────────

@Composable
private fun ColorPresetTab(
    presets: List<ColorPreset>,
    onApplyBuiltIn: (ColorGradeParams) -> Unit,
    onApplyUser: (ColorPreset) -> Unit,
    onDeleteUser: (String) -> Unit,
    onSaveClick: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.colorStudio_presets), style = ConcatType.label, color = ConcatColors.fg, modifier = Modifier.weight(1f))
            GhostButton(text = stringResource(R.string.colorStudio_savePreset), icon = ConcatIcons.Save, height = 32.dp, onClick = onSaveClick)
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(BUILTIN_PRESETS, key = { it.id }) { p ->
                Column(
                    Modifier
                        .width(86.dp)
                        .clip(RoundedCornerShape(Radii.md))
                        .background(ConcatColors.raised)
                        .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                        .clickable { onApplyBuiltIn(p.params) }
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(p.accent, ConcatColors.panel)))
                            .border(1.dp, p.accent, CircleShape),
                    )
                    Text(
                        stringResource(p.nameRes),
                        style = ConcatType.caption.copy(fontSize = 10.sp),
                        color = ConcatColors.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (presets.isNotEmpty()) {
            Text(stringResource(R.string.colorStudio_savedPresets), style = ConcatType.caption, color = ConcatColors.fgMuted)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(presets, key = { it.name }) { p ->
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(Radii.md))
                            .background(ConcatColors.raised)
                            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                            .clickable { onApplyUser(p) }
                            .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(p.name, style = ConcatType.caption, color = ConcatColors.fg)
                        Icon(
                            imageVector = ConcatIcons.Close,
                            contentDescription = stringResource(R.string.common_delete),
                            tint = ConcatColors.fgDim,
                            modifier = Modifier.size(14.dp).clickable { onDeleteUser(p.name) },
                        )
                    }
                }
            }
        }
    }
}

// ── Main Tab: Filter & 3D LUT ──────────────────────────────────────────────────────────────────────

@Composable
private fun ColorFilterTab(
    draft: ColorGradeParams,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
    onPickLut: () -> Unit,
    onOpenFilters: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radii.md))
                .background(ConcatColors.raised)
                .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.colorStudio_lutTitle), style = ConcatType.label, color = ConcatColors.fg)
                Text(
                    draft.lutPath?.let { File(it).name } ?: stringResource(R.string.colorStudio_lutNone),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            GhostButton(text = stringResource(R.string.colorStudio_loadLut), height = 32.dp, onClick = onPickLut)
            if (!draft.lutPath.isNullOrBlank()) {
                SmallResetPill { onCommit(draft.copy(lutPath = null, lutStrength = 100.0)) }
            }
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

        GhostButton(
            text = stringResource(R.string.colorStudio_openFullFilters),
            icon = ConcatIcons.Filter,
            height = 38.dp,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenFilters,
        )
    }
}

// ── Main Tab: Kualitas Video (Quality + Scopes) ────────────────────────────────────────────────────

@Composable
private fun VideoQualityTab(
    draft: ColorGradeParams,
    scopes: ColorScopes?,
    showScopes: Boolean,
    scopeMode: Int,
    onToggleScopes: () -> Unit,
    onScopeMode: (Int) -> Unit,
    onRefreshScopes: () -> Unit,
    onDraft: (ColorGradeParams) -> Unit,
    onCommit: (ColorGradeParams) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton(
                text = stringResource(R.string.colorStudio_hdEnhance),
                height = 34.dp,
                modifier = Modifier.weight(1f),
                onClick = {
                    onCommit(
                        draft.copy(
                            sharpen = max(draft.sharpen, 35.0),
                            clarity = max(draft.clarity, 24.0),
                            dehaze = max(draft.dehaze, 14.0),
                            vibrance = max(draft.vibrance, 16.0),
                            contrast = max(draft.contrast, 10.0),
                        ),
                    )
                },
            )
            GhostButton(
                text = stringResource(R.string.colorStudio_scopes),
                icon = ConcatIcons.Meter,
                height = 34.dp,
                onClick = onToggleScopes,
            )
        }

        if (showScopes) {
            ColorScopesCard(scopes, scopeMode, onScopeMode, onRefreshScopes)
        }

        ValueSlider(
            label = stringResource(R.string.colorStudio_sharpen),
            value = draft.sharpen.toFloat(),
            range = 0f..100f,
            describe = { "${it.roundToInt()}" },
            onChange = { onDraft(draft.copy(sharpen = it.toDouble())) },
            onDone = { onCommit(draft) },
        )
        ValueSlider(
            label = stringResource(R.string.colorStudio_clarity),
            value = draft.clarity.toFloat(),
            range = -100f..100f,
            describe = { "${it.roundToInt()}" },
            onChange = { onDraft(draft.copy(clarity = it.toDouble())) },
            onDone = { onCommit(draft) },
        )
        ValueSlider(
            label = stringResource(R.string.colorStudio_dehaze),
            value = draft.dehaze.toFloat(),
            range = -100f..100f,
            describe = { "${it.roundToInt()}" },
            onChange = { onDraft(draft.copy(dehaze = it.toDouble())) },
            onDone = { onCommit(draft) },
        )
        ValueSlider(
            label = stringResource(R.string.colorStudio_vibrance),
            value = draft.vibrance.toFloat(),
            range = -100f..100f,
            describe = { "${it.roundToInt()}" },
            onChange = { onDraft(draft.copy(vibrance = it.toDouble())) },
            onDone = { onCommit(draft) },
        )
    }
}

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
            .background(Color(0xFF0C0E13))
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChoiceChip(stringResource(R.string.colorStudio_histogram), selected = mode == 0, onClick = { onMode(0) })
            ChoiceChip(stringResource(R.string.colorStudio_waveform), selected = mode == 1, onClick = { onMode(1) })
            Spacer(Modifier.weight(1f))
            SmallResetPill(onRefresh)
        }
        Box(Modifier.fillMaxWidth().height(72.dp)) {
            if (scopes == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.colorStudio_loadingScopes), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
            } else if (mode == 0) {
                Canvas(Modifier.fillMaxSize()) {
                    fun drawHist(bins: FloatArray, color: Color) {
                        if (bins.size < 2) return
                        val p = Path()
                        val stepX = size.width / (bins.size - 1)
                        p.moveTo(0f, size.height)
                        for (i in bins.indices) {
                            val x = i * stepX
                            val y = size.height * (1f - bins[i].coerceIn(0f, 1f))
                            p.lineTo(x, y)
                        }
                        p.lineTo(size.width, size.height)
                        p.close()
                        drawPath(p, color = color.copy(alpha = 0.25f))
                        drawPath(p, color = color.copy(alpha = 0.85f), style = Stroke(1.2.dp.toPx()))
                    }
                    drawHist(scopes.histR, Color(0xFFFF5252))
                    drawHist(scopes.histG, Color(0xFF4CE08A))
                    drawHist(scopes.histB, Color(0xFF4DA6FF))
                }
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    val cols = scopes.waveformCols
                    val rows = scopes.waveformRows
                    val cw = size.width / cols
                    val rh = size.height / rows
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            val idx = r * cols + c
                            val v = scopes.waveform.getOrNull(idx) ?: 0f
                            if (v > 0.02f) {
                                drawRect(
                                    color = ConcatColors.accent.copy(alpha = v.coerceIn(0.05f, 0.95f)),
                                    topLeft = Offset(c * cw, size.height - (r + 1) * rh),
                                    size = Size(cw + 0.5f, rh + 0.5f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun decodeThumb(path: String): Bitmap? = try {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    val maxDim = max(opts.outWidth, opts.outHeight).coerceAtLeast(1)
    val sample = (maxDim / 180).coerceAtLeast(1)
    val read = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(path, read)
} catch (_: Exception) {
    null
}
