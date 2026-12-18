// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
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
import app.concat.editor.api.ProjectView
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
    onAudioProcessor: (packageId: String, enabled: Boolean, params: Map<String, Double>) -> Unit,
    onClose: () -> Unit,
) {
    var value by remember(clip.id) { mutableFloatStateOf(clip.volume.toFloat()) }
    val denoise = clip.filters.firstOrNull { it.id == "concat.denoise" && it.enabled }
    val enhance = clip.filters.firstOrNull { it.id == "concat.enhance-voice" && it.enabled }
    val loudness = clip.filters.firstOrNull { it.id == "concat.loudness" && it.enabled }
    var denoiseStrength by remember(clip.id, denoise?.params?.get("strength")) {
        mutableFloatStateOf((denoise?.params?.get("strength") ?: 50.0).toFloat())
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
            ChoiceChip(stringResource(if (clip.muted) R.string.phonePanels_mutedTap else R.string.phonePanels_muteClip), selected = clip.muted, onClick = onMute)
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
        }
        if (denoise != null) {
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

/** How see-through a picture or title is. */
@Composable
fun OpacityPanel(clip: Clip, onApply: (Double) -> Unit, onClose: () -> Unit) {
    var value by remember(clip.id) { mutableFloatStateOf(clip.opacity.toFloat()) }
    ToolPanel(stringResource(R.string.common_opacity), onClose = onClose, onConfirm = onClose) {
        ValueSlider(stringResource(R.string.common_opacity), value, 0f..1f, { "${(it * 100).toInt()}%" }, onChange = { value = it }, onDone = { onApply(value.toDouble()) })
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
    onSave: (style: JSONObject) -> Unit,
    onClose: () -> Unit,
    caption: Boolean = false,
) {
    val context = LocalContext.current
    val style = existing?.text
    var tab by remember(existing?.id) { mutableIntStateOf(0) }
    var content by remember(existing?.id) { mutableStateOf(style?.optString("content") ?: "") }
    var fontFamily by remember(existing?.id) { mutableStateOf(style?.optString("fontFamily")?.ifBlank { null } ?: "Hanken Grotesk") }
    var size by remember(existing?.id) { mutableFloatStateOf((style?.optDouble("fontSize", 0.08) ?: 0.08).toFloat()) }
    var weight by remember(existing?.id) { mutableStateOf(style?.optDouble("fontWeight", 700.0) ?: 700.0) }
    var italic by remember(existing?.id) { mutableStateOf(style?.optBoolean("italic", false) ?: false) }
    var underline by remember(existing?.id) { mutableStateOf(style?.optBoolean("underline", false) ?: false) }
    var strikethrough by remember(existing?.id) { mutableStateOf(style?.optBoolean("strikethrough", false) ?: false) }
    var textCase by remember(existing?.id) { mutableStateOf(style?.optString("textCase")?.ifBlank { null } ?: "original") }
    var align by remember(existing?.id) { mutableStateOf(style?.optString("align")?.ifBlank { null } ?: "center") }
    var colour by remember(existing?.id) { mutableStateOf(style?.optString("color")?.ifBlank { null } ?: "#ffffff") }
    var opacity by remember(existing?.id) { mutableFloatStateOf((style?.optDouble("opacity", 1.0) ?: 1.0).toFloat()) }
    var shadow by remember(existing?.id) { mutableStateOf(style?.optBoolean("shadow", true) ?: true) }
    var strokeWidth by remember(existing?.id) { mutableFloatStateOf((style?.optDouble("strokeWidth", 0.0) ?: 0.0).toFloat()) }
    var strokeColor by remember(existing?.id) { mutableStateOf(style?.optString("strokeColor")?.ifBlank { null } ?: "#000000") }
    var background by remember(existing?.id) { mutableStateOf(style?.optString("background") ?: "") }
    var backgroundRadius by remember(existing?.id) { mutableFloatStateOf((style?.optDouble("backgroundRadius", 0.015) ?: 0.015).toFloat()) }
    var fontSearch by remember { mutableStateOf("") }

    val allFonts = remember(fonts) {
        if (fonts.isNotEmpty()) fonts else FontCatalog.familyNames(context)
    }
    val filteredFonts = remember(allFonts, fontSearch) {
        val q = fontSearch.trim()
        if (q.isEmpty()) allFonts else allFonts.filter { it.contains(q, ignoreCase = true) }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(existing?.id) { if (existing == null && tab == 0) focus.requestFocus() }

    fun save() {
        val clean = content.trim()
        if (clean.isNotBlank()) {
            onSave(
                Commands.textStyleFull(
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
                ),
            )
        }
        onClose()
    }

    ToolPanel(
        stringResource(if (existing == null) R.string.phonePanels_addText else if (caption) R.string.phonePanels_caption else R.string.common_text),
        onClose = onClose,
        onConfirm = ::save,
    ) {
        if (caption) PanelLabel(stringResource(R.string.phonePanels_captionNote))

        // Tab strip: Text | Templates | Fonts (110+) | Style
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ChoiceChip(stringResource(R.string.common_text), selected = tab == 0, onClick = { tab = 0 })
            ChoiceChip(stringResource(R.string.mediaPane_templates), selected = tab == 1, onClick = { tab = 1 })
            ChoiceChip("${stringResource(R.string.lib_fonts)} (${allFonts.size})", selected = tab == 2, onClick = { tab = 2 })
            ChoiceChip(stringResource(R.string.textPanel_style), selected = tab == 3, onClick = { tab = 3 })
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
                    onValueChange = { content = it },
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
                    ChoiceChip(stringResource(R.string.textPanel_regular), selected = weight < 600, onClick = { weight = 400.0 })
                    ChoiceChip(stringResource(R.string.textPanel_bold), selected = weight >= 600 && weight < 800, onClick = { weight = 700.0 })
                    ChoiceChip(stringResource(R.string.textPanel_black), selected = weight >= 800, onClick = { weight = 900.0 })
                    ChoiceChip(stringResource(R.string.textPanel_italic), selected = italic, onClick = { italic = !italic })
                }
                ValueSlider(stringResource(R.string.common_size), size, 0.03f..0.22f, { "${(it * 100).toInt()}" }, onChange = { size = it })
                SwatchRow(TEXT_COLOURS, colour) { colour = it }
            }

            1 -> {
                // 24 CapCut-style Text Templates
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
                // 110+ Bundled Fonts with live search and genuine typeface rendering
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
                                    .clickable { fontFamily = family }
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
                // Full Style controls: Weight, Format, Case, Align, Size, Opacity, Color, Shadow, Stroke, Background Plate
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_regular), selected = weight < 450, onClick = { weight = 400.0 })
                    ChoiceChip(stringResource(R.string.common_medium), selected = weight >= 450 && weight < 550, onClick = { weight = 500.0 })
                    ChoiceChip(stringResource(R.string.textPanel_semibold), selected = weight >= 550 && weight < 650, onClick = { weight = 600.0 })
                    ChoiceChip(stringResource(R.string.textPanel_bold), selected = weight >= 650 && weight < 850, onClick = { weight = 700.0 })
                    ChoiceChip(stringResource(R.string.textPanel_black), selected = weight >= 850, onClick = { weight = 900.0 })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip("B", selected = weight >= 650, onClick = { weight = if (weight >= 650) 400.0 else 700.0 })
                    ChoiceChip(stringResource(R.string.textPanel_italic), selected = italic, onClick = { italic = !italic })
                    ChoiceChip(stringResource(R.string.textPanel_underline), selected = underline, onClick = { underline = !underline })
                    ChoiceChip(stringResource(R.string.textPanel_strikethrough), selected = strikethrough, onClick = { strikethrough = !strikethrough })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_originalCase), selected = textCase == "original", onClick = { textCase = "original" })
                    ChoiceChip("AA", selected = textCase == "upper", onClick = { textCase = "upper" })
                    ChoiceChip("aa", selected = textCase == "lower", onClick = { textCase = "lower" })
                    ChoiceChip("Aa", selected = textCase == "sentence", onClick = { textCase = "sentence" })
                    ChoiceChip(stringResource(R.string.common_left), selected = align == "left", onClick = { align = "left" })
                    ChoiceChip(stringResource(R.string.textPanel_center), selected = align == "center", onClick = { align = "center" })
                    ChoiceChip(stringResource(R.string.common_right), selected = align == "right", onClick = { align = "right" })
                }
                ValueSlider(stringResource(R.string.common_size), size, 0.03f..0.22f, { "${(it * 100).toInt()}" }, onChange = { size = it })
                ValueSlider(stringResource(R.string.common_opacity), opacity, 0.05f..1f, { "${(it * 100).toInt()}%" }, onChange = { opacity = it })
                PanelLabel(stringResource(R.string.common_color))
                SwatchRow(TEXT_COLOURS, colour) { colour = it }

                // Shadow, Stroke, Background toggles
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.textPanel_dropShadow), selected = shadow, onClick = { shadow = !shadow })
                    ChoiceChip(
                        stringResource(R.string.textPanel_stroke),
                        selected = strokeWidth > 0.0005f,
                        onClick = { strokeWidth = if (strokeWidth > 0.0005f) 0f else 0.012f },
                    )
                    ChoiceChip(
                        stringResource(R.string.textPanel_background),
                        selected = background.isNotBlank(),
                        onClick = { background = if (background.isNotBlank()) "" else "#0e1015cc" },
                    )
                }

                if (strokeWidth > 0.0005f) {
                    ValueSlider(
                        stringResource(R.string.textPanel_strokeWidth),
                        strokeWidth,
                        0.002f..0.03f,
                        { "${(it * 1000).toInt()}" },
                        onChange = { strokeWidth = it },
                    )
                    PanelLabel(stringResource(R.string.textPanel_strokeColor))
                    SwatchRow(TEXT_COLOURS, strokeColor) { strokeColor = it }
                }

                if (background.isNotBlank()) {
                    PanelLabel(stringResource(R.string.textPanel_backgroundColor))
                    SwatchRow(PLATE_COLOURS, background) { background = it }
                    ValueSlider(
                        stringResource(R.string.textPanel_cornerRadius),
                        backgroundRadius,
                        0f..0.05f,
                        { "${(it * 1000).toInt()}" },
                        onChange = { backgroundRadius = it },
                    )
                }
            }
        }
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

    ToolPanel(
        stringResource(shelf.title),
        onClose = onClose,
        onConfirm = onClose,
        actions = { GhostButton(stringResource(R.string.common_all), onMore, icon = ConcatIcons.Search, height = 32.dp, modifier = Modifier.padding(end = Spacing.sm)) },
        padding = PaddingValues(vertical = Spacing.xs),
    ) {
        when {
            !state.loaded -> PanelLabel(stringResource(R.string.phoneCommon_loading), Modifier.padding(horizontal = Spacing.lg))
            state.error != null -> PanelLabel(state.error ?: "", Modifier.padding(horizontal = Spacing.lg))
            clip == null && shelf != Shelf.Transitions -> PanelLabel(stringResource(R.string.phoneCatalogue_selectToApply), Modifier.padding(horizontal = Spacing.lg))
        }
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
            items(offered, key = { it.id }) { pkg ->
                PackageTileSmall(
                    name = pkg.name,
                    tint = tileColour(pkg),
                    selected = pkg.id in applied,
                    enabled = clip != null || shelf == Shelf.Transitions,
                ) { editor.applyPackage(pkg.kind, pkg.id, pkg.name) }
            }
        }
        // The newest link's strength, live as the finger moves.
        // Format-2 filters receive an implicit 0..100% intensity knob from the engine.
        val newest = links.maxByOrNull { if (it.first == "videoEffects") 1000 + it.second else it.second }
        val pkg = newest?.let { catalogue.find(it.third.id) }
        val intensityLabel = stringResource(R.string.studio_intensity)
        val knob = pkg?.params?.firstOrNull { it.key == pkg.intensity }
            ?: pkg?.params?.firstOrNull { it.type == "float" || it.type == "int" }
            ?: pkg?.takeIf { it.kind == "filter" }?.let {
                ParamInfo("intensity", intensityLabel, "float", 0.0, 100.0, 100.0, 1.0, "%", emptyList(), emptyList())
            }
        // A transition's knobs are the clip itself, changed by picking another.
        if (clip != null && clip.kind != ClipKind.Transition && newest != null && pkg != null && knob != null) {
            LinkStrength(clip, newest.first, newest.second, newest.third, pkg, knob, editor)
        }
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
fun AspectPanel(view: ProjectView, onPick: (AspectChoice) -> Unit, onClose: () -> Unit) {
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
