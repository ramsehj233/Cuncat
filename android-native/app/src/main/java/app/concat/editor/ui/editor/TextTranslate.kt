// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Source languages offered for text & caption translation (auto-detect first, Bahasa Indonesia second). */
val TRANSLATE_SOURCE_LANGUAGES: List<Pair<String, Int>> = listOf(
    "auto" to R.string.common_auto,
    "id" to R.string.phoneCaptions_indonesian,
    "en" to R.string.phoneCaptions_english,
    "ms" to R.string.translate_malay,
    "ja" to R.string.speech_japanese,
    "ko" to R.string.phoneCaptions_korean,
    "zh-CN" to R.string.speech_chinese,
    "ar" to R.string.phoneCaptions_arabic,
    "es" to R.string.speech_spanish,
    "fr" to R.string.speech_french,
    "de" to R.string.phoneCaptions_german,
    "pt" to R.string.speech_portuguese,
    "it" to R.string.speech_italian,
    "nl" to R.string.phoneCaptions_dutch,
    "ru" to R.string.phoneCaptions_russian,
    "hi" to R.string.speech_hindi,
    "tr" to R.string.phoneCaptions_turkish,
    "th" to R.string.translate_thai,
    "vi" to R.string.translate_vietnamese,
)

/** Target languages offered (Bahasa Indonesia & English right at the front). */
val TRANSLATE_TARGET_LANGUAGES: List<Pair<String, Int>> = TRANSLATE_SOURCE_LANGUAGES.drop(1)

/**
 * Lightweight, cancellation-safe translator for generated captions and text clips.
 * Runs off the main thread with short timeouts and falls back cleanly between endpoints.
 */
object TextTranslator {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val DELIM = "\n[[[CC_SPLIT]]]\n"

    suspend fun translateLines(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
        onProgress: (Float) -> Unit = {},
    ): List<String> = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext emptyList()
        val result = MutableList(lines.size) { lines[it] }
        val nonBlankIndices = lines.indices.filter { lines[it].isNotBlank() }
        if (nonBlankIndices.isEmpty()) {
            onProgress(1f)
            return@withContext result
        }

        // Batch short lines together for speed, staying well within URL length limits.
        val batches = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var currentChars = 0
        for (idx in nonBlankIndices) {
            val len = lines[idx].length + DELIM.length
            if (current.isNotEmpty() && (current.size >= 8 || currentChars + len > 900)) {
                batches += current
                current = mutableListOf()
                currentChars = 0
            }
            current += idx
            currentChars += len
        }
        if (current.isNotEmpty()) batches += current

        var done = 0
        val total = nonBlankIndices.size
        for (batch in batches) {
            currentCoroutineContext().ensureActive()
            if (batch.size == 1) {
                val i = batch[0]
                result[i] = translateOne(lines[i].trim(), sourceLang, targetLang)
                done += 1
                onProgress(done.toFloat() / total)
            } else {
                val joined = batch.joinToString(DELIM) { lines[it].trim() }
                val batchOut = runCatching { translateViaGoogle(joined, sourceLang, targetLang) }.getOrNull()
                val split = batchOut?.split(Regex("""\s*\[\[\[\s*CC_SPLIT\s*\]\]\]\s*"""))
                if (split != null && split.size == batch.size) {
                    batch.forEachIndexed { pos, idx -> result[idx] = split[pos].trim() }
                    done += batch.size
                    onProgress(done.toFloat() / total)
                } else {
                    for (idx in batch) {
                        currentCoroutineContext().ensureActive()
                        result[idx] = translateOne(lines[idx].trim(), sourceLang, targetLang)
                        done += 1
                        onProgress(done.toFloat() / total)
                    }
                }
            }
        }
        result
    }

    private suspend fun translateOne(text: String, sourceLang: String, targetLang: String): String {
        currentCoroutineContext().ensureActive()
        val primary = runCatching { translateViaGoogle(text, sourceLang, targetLang) }.getOrNull()
        if (!primary.isNullOrBlank()) return primary.trim()
        currentCoroutineContext().ensureActive()
        return translateViaMyMemory(text, sourceLang, targetLang).trim()
    }

    private fun translateViaGoogle(text: String, sourceLang: String, targetLang: String): String {
        val sl = URLEncoder.encode(sourceLang.ifBlank { "auto" }, "UTF-8")
        val tl = URLEncoder.encode(targetLang, "UTF-8")
        val q = URLEncoder.encode(text, "UTF-8")
        val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&q=$q")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val outer = JSONArray(body)
            val segments = outer.optJSONArray(0) ?: throw IllegalStateException("empty response")
            val sb = StringBuilder()
            for (i in 0 until segments.length()) {
                val part = segments.optJSONArray(i)?.optString(0)
                if (!part.isNullOrEmpty() && part != "null") sb.append(part)
            }
            val out = sb.toString().trim()
            if (out.isEmpty()) throw IllegalStateException("empty translation")
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun translateViaMyMemory(text: String, sourceLang: String, targetLang: String): String {
        val src = if (sourceLang == "auto" || sourceLang.isBlank()) {
            if (targetLang == "en") "id" else "en"
        } else {
            sourceLang
        }
        val pair = URLEncoder.encode("$src|$targetLang", "UTF-8")
        val q = URLEncoder.encode(text, "UTF-8")
        val url = URL("https://api.mymemory.translated.net/get?q=$q&langpair=$pair")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Cuncat/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val translated = json.optJSONObject("responseData")?.optString("translatedText")?.trim().orEmpty()
            if (translated.isEmpty()) throw IllegalStateException("empty translation")
            return translated
        } finally {
            conn.disconnect()
        }
    }

    /** Formats single-language or bilingual text preserving clean two-line structure. */
    fun formatOutput(
        original: String,
        translated: String,
        bilingual: Boolean,
        originalFirst: Boolean,
    ): String {
        val orig = original.trim()
        val trans = translated.trim()
        if (trans.isEmpty()) return orig
        if (!bilingual) return trans
        if (orig.equals(trans, ignoreCase = true)) return orig
        return if (originalFirst) "$orig\n$trans" else "$trans\n$orig"
    }
}

/**
 * Dialog for translating generated captions or placed text clips — supports
 * single-language translation and Bilingual (2-language) subtitles that keep
 * the exact selected template, font, stroke, shadow, and plate styling.
 */
@Composable
fun TranslateTextDialog(
    sourceTexts: List<String>,
    allTrackTexts: List<String> = emptyList(),
    defaultSourceLang: String = "auto",
    onApply: (texts: List<String>, applyToAllTrack: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sourceLang by remember(defaultSourceLang) {
        mutableStateOf(
            TRANSLATE_SOURCE_LANGUAGES.firstOrNull { it.first == defaultSourceLang }?.first ?: "auto",
        )
    }
    var targetLang by remember(defaultSourceLang) {
        mutableStateOf(if (defaultSourceLang == "id") "en" else "id")
    }
    var bilingual by remember { mutableStateOf(true) }
    var originalFirst by remember { mutableStateOf(true) }
    val hasTrackScope = allTrackTexts.size > 1 && sourceTexts.size == 1
    var applyAll by remember(hasTrackScope) { mutableStateOf(hasTrackScope) }
    var runningJob by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { runningJob?.cancel() }
    }

    val activeCount = if (hasTrackScope && applyAll) allTrackTexts.size else sourceTexts.size
    val sampleOriginal = (if (hasTrackScope && applyAll) allTrackTexts.firstOrNull() else sourceTexts.firstOrNull())
        ?.trim()?.ifBlank { "Hello world" } ?: "Hello world"

    AlertDialog(
        onDismissRequest = {
            runningJob?.cancel()
            onDismiss()
        },
        containerColor = ConcatColors.launchRaised,
        title = {
            Text(stringResource(R.string.translate_title), style = ConcatType.title, color = ConcatColors.fg)
        },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(
                    stringResource(R.string.translate_sourceLang),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
                ChoiceChips(
                    options = TRANSLATE_SOURCE_LANGUAGES,
                    selected = TRANSLATE_SOURCE_LANGUAGES.firstOrNull { it.first == sourceLang } ?: TRANSLATE_SOURCE_LANGUAGES.first(),
                    label = { stringResource(it.second) },
                    onSelect = { sourceLang = it.first },
                )

                Text(
                    stringResource(R.string.translate_targetLang),
                    style = ConcatType.caption,
                    color = ConcatColors.fgMuted,
                )
                ChoiceChips(
                    options = TRANSLATE_TARGET_LANGUAGES,
                    selected = TRANSLATE_TARGET_LANGUAGES.firstOrNull { it.first == targetLang } ?: TRANSLATE_TARGET_LANGUAGES.first(),
                    label = { stringResource(it.second) },
                    onSelect = { targetLang = it.first },
                )

                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radii.md))
                        .background(ConcatColors.surface)
                        .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.md))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.translate_bilingual), style = ConcatType.heading, color = ConcatColors.fg)
                        Text(stringResource(R.string.translate_bilingualHint), style = ConcatType.caption, color = ConcatColors.fgMuted)
                    }
                    Switch(checked = bilingual, onCheckedChange = { bilingual = it }, enabled = runningJob == null)
                }

                if (bilingual) {
                    val orderOptions = listOf(true to R.string.translate_originalTop, false to R.string.translate_translatedTop)
                    ChoiceChips(
                        options = orderOptions,
                        selected = orderOptions.first { it.first == originalFirst },
                        label = { stringResource(it.second) },
                        onSelect = { originalFirst = it.first },
                    )
                }

                if (hasTrackScope) {
                    val scopeOptions = listOf(
                        false to R.string.translate_scopeSingle,
                        true to R.string.translate_scopeTrack,
                    )
                    ChoiceChips(
                        options = scopeOptions,
                        selected = scopeOptions.first { it.first == applyAll },
                        label = { (all, res) ->
                            if (all) stringResource(res, allTrackTexts.size) else stringResource(res)
                        },
                        onSelect = { applyAll = it.first },
                    )
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radii.sm))
                        .background(ConcatColors.surface)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        stringResource(R.string.translate_templateKeepNote, activeCount),
                        style = ConcatType.caption,
                        color = ConcatColors.fgDim,
                    )
                    Text(
                        if (bilingual) {
                            if (originalFirst) "$sampleOriginal\n[${targetLang.uppercase()}] ..." else "[${targetLang.uppercase()}] ...\n$sampleOriginal"
                        } else {
                            "[${targetLang.uppercase()}] $sampleOriginal"
                        },
                        style = ConcatType.caption,
                        color = ConcatColors.fg,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (runningJob != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(R.string.translate_running, (progress * 100f).toInt().coerceIn(0, 100)),
                            style = ConcatType.caption,
                            color = ConcatColors.accent,
                        )
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = ConcatColors.accent,
                            trackColor = ConcatColors.raised,
                        )
                    }
                }
                error?.let { msg ->
                    Text(msg, style = ConcatType.caption, color = ConcatColors.warn)
                }
            }
        },
        confirmButton = {
            if (runningJob == null) {
                TextButton(
                    enabled = activeCount > 0 && sourceLang != targetLang,
                    onClick = {
                        val useTrack = hasTrackScope && applyAll
                        val input = if (useTrack) allTrackTexts else sourceTexts
                        error = null
                        progress = 0f
                        runningJob = scope.launch {
                            try {
                                val translated = TextTranslator.translateLines(input, sourceLang, targetLang) { p ->
                                    progress = p
                                }
                                val formatted = input.zip(translated) { orig, trans ->
                                    TextTranslator.formatOutput(orig, trans, bilingual, originalFirst)
                                }
                                runningJob = null
                                onApply(formatted, useTrack)
                            } catch (e: CancellationException) {
                                runningJob = null
                                throw e
                            } catch (e: Exception) {
                                runningJob = null
                                error = e.message ?: "Translation failed"
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.translate_apply), color = ConcatColors.accent)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    val active = runningJob
                    if (active != null) {
                        active.cancel()
                        runningJob = null
                    } else {
                        onDismiss()
                    }
                },
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
