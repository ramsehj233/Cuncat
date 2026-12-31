// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

package app.concat.editor.api

import org.json.JSONArray
import org.json.JSONObject

/** One 3-way or global color wheel (RGB tint + luminance offset, each `-1..1`). */
data class WheelGrade(
    val r: Double = 0.0,
    val g: Double = 0.0,
    val b: Double = 0.0,
    val luma: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("r", r)
        .put("g", g)
        .put("b", b)
        .put("luma", luma)

    companion object {
        fun from(json: JSONObject?): WheelGrade = if (json == null) {
            WheelGrade()
        } else {
            WheelGrade(
                r = json.optDouble("r", 0.0),
                g = json.optDouble("g", 0.0),
                b = json.optDouble("b", 0.0),
                luma = json.optDouble("luma", 0.0),
            )
        }
    }
}

/** One curve control point in `[0.0, 1.0]` normalized coordinates. */
data class CurvePoint(val x: Double, val y: Double) {
    fun toJson(): JSONObject = JSONObject().put("x", x).put("y", y)

    companion object {
        fun from(json: JSONObject): CurvePoint = CurvePoint(
            x = json.optDouble("x", 0.0).coerceIn(0.0, 1.0),
            y = json.optDouble("y", 0.0).coerceIn(0.0, 1.0),
        )

        fun listFrom(array: JSONArray?): List<CurvePoint> =
            array?.objects()?.map(::from) ?: emptyList()

        fun listToJson(points: List<CurvePoint>): JSONArray = JSONArray().apply {
            points.forEach { put(it.toJson()) }
        }
    }
}

/** One channel of the 8-band HSL Secondary / Color Mixer (`-100..100`). */
data class HslChannel(
    val hue: Double = 0.0,
    val saturation: Double = 0.0,
    val luminance: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("hue", hue)
        .put("saturation", saturation)
        .put("luminance", luminance)

    companion object {
        fun from(json: JSONObject?): HslChannel = if (json == null) {
            HslChannel()
        } else {
            HslChannel(
                hue = json.optDouble("hue", 0.0),
                saturation = json.optDouble("saturation", 0.0),
                luminance = json.optDouble("luminance", 0.0),
            )
        }
    }
}

/** Eight-band HSL Secondary / Color Mixer. */
data class HslMixer(
    val red: HslChannel = HslChannel(),
    val orange: HslChannel = HslChannel(),
    val yellow: HslChannel = HslChannel(),
    val green: HslChannel = HslChannel(),
    val aqua: HslChannel = HslChannel(),
    val blue: HslChannel = HslChannel(),
    val purple: HslChannel = HslChannel(),
    val magenta: HslChannel = HslChannel(),
) {
    fun channel(index: Int): HslChannel = when (index) {
        0 -> red
        1 -> orange
        2 -> yellow
        3 -> green
        4 -> aqua
        5 -> blue
        6 -> purple
        else -> magenta
    }

    fun withChannel(index: Int, value: HslChannel): HslMixer = when (index) {
        0 -> copy(red = value)
        1 -> copy(orange = value)
        2 -> copy(yellow = value)
        3 -> copy(green = value)
        4 -> copy(aqua = value)
        5 -> copy(blue = value)
        6 -> copy(purple = value)
        else -> copy(magenta = value)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("red", red.toJson())
        .put("orange", orange.toJson())
        .put("yellow", yellow.toJson())
        .put("green", green.toJson())
        .put("aqua", aqua.toJson())
        .put("blue", blue.toJson())
        .put("purple", purple.toJson())
        .put("magenta", magenta.toJson())

    companion object {
        fun from(json: JSONObject?): HslMixer = if (json == null) {
            HslMixer()
        } else {
            HslMixer(
                red = HslChannel.from(json.optJSONObject("red")),
                orange = HslChannel.from(json.optJSONObject("orange")),
                yellow = HslChannel.from(json.optJSONObject("yellow")),
                green = HslChannel.from(json.optJSONObject("green")),
                aqua = HslChannel.from(json.optJSONObject("aqua")),
                blue = HslChannel.from(json.optJSONObject("blue")),
                purple = HslChannel.from(json.optJSONObject("purple")),
                magenta = HslChannel.from(json.optJSONObject("magenta")),
            )
        }
    }
}

/** Complete Lumetri + DaVinci Resolve style Color Studio parameters (single-pass WGSL shader). */
data class ColorGradeParams(
    val temperature: Double = 6500.0,
    val tint: Double = 0.0,
    val exposure: Double = 0.0,
    val brightness: Double = 0.0,
    val contrast: Double = 0.0,
    val highlights: Double = 0.0,
    val shadows: Double = 0.0,
    val whites: Double = 0.0,
    val blacks: Double = 0.0,
    val saturation: Double = 0.0,
    val vibrance: Double = 0.0,
    val dehaze: Double = 0.0,
    val clarity: Double = 0.0,
    val lift: WheelGrade = WheelGrade(),
    val gamma: WheelGrade = WheelGrade(),
    val gain: WheelGrade = WheelGrade(),
    val offset: WheelGrade = WheelGrade(),
    val curveRgb: List<CurvePoint> = emptyList(),
    val curveR: List<CurvePoint> = emptyList(),
    val curveG: List<CurvePoint> = emptyList(),
    val curveB: List<CurvePoint> = emptyList(),
    val hueVsHue: List<CurvePoint> = emptyList(),
    val hueVsSat: List<CurvePoint> = emptyList(),
    val hueVsLuma: List<CurvePoint> = emptyList(),
    val hsl: HslMixer = HslMixer(),
    val fadedFilm: Double = 0.0,
    val sharpen: Double = 0.0,
    val vignetteAmount: Double = 0.0,
    val vignetteFeather: Double = 50.0,
    val filmGrain: Double = 0.0,
    val lutPath: String? = null,
    val lutStrength: Double = 100.0,
    val matchStrength: Double = 1.0,
    val skinProtect: Boolean = true,
    val refImagePath: String? = null,
    val splitCompare: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("temperature", temperature)
        put("tint", tint)
        put("exposure", exposure)
        put("brightness", brightness)
        put("contrast", contrast)
        put("highlights", highlights)
        put("shadows", shadows)
        put("whites", whites)
        put("blacks", blacks)
        put("saturation", saturation)
        put("vibrance", vibrance)
        put("dehaze", dehaze)
        put("clarity", clarity)
        put("lift", lift.toJson())
        put("gamma", gamma.toJson())
        put("gain", gain.toJson())
        put("offset", offset.toJson())
        put("curveRgb", CurvePoint.listToJson(curveRgb))
        put("curveR", CurvePoint.listToJson(curveR))
        put("curveG", CurvePoint.listToJson(curveG))
        put("curveB", CurvePoint.listToJson(curveB))
        put("hueVsHue", CurvePoint.listToJson(hueVsHue))
        put("hueVsSat", CurvePoint.listToJson(hueVsSat))
        put("hueVsLuma", CurvePoint.listToJson(hueVsLuma))
        put("hsl", hsl.toJson())
        put("fadedFilm", fadedFilm)
        put("sharpen", sharpen)
        put("vignetteAmount", vignetteAmount)
        put("vignetteFeather", vignetteFeather)
        put("filmGrain", filmGrain)
        put("lutPath", lutPath ?: JSONObject.NULL)
        put("lutStrength", lutStrength)
        put("matchStrength", matchStrength)
        put("skinProtect", skinProtect)
        put("refImagePath", refImagePath ?: JSONObject.NULL)
        put("splitCompare", splitCompare)
    }

    companion object {
        fun from(json: JSONObject): ColorGradeParams = ColorGradeParams(
            temperature = json.optDouble("temperature", 6500.0),
            tint = json.optDouble("tint", 0.0),
            exposure = json.optDouble("exposure", 0.0),
            brightness = json.optDouble("brightness", 0.0),
            contrast = json.optDouble("contrast", 0.0),
            highlights = json.optDouble("highlights", 0.0),
            shadows = json.optDouble("shadows", 0.0),
            whites = json.optDouble("whites", 0.0),
            blacks = json.optDouble("blacks", 0.0),
            saturation = json.optDouble("saturation", 0.0),
            vibrance = json.optDouble("vibrance", 0.0),
            dehaze = json.optDouble("dehaze", 0.0),
            clarity = json.optDouble("clarity", 0.0),
            lift = WheelGrade.from(json.optJSONObject("lift")),
            gamma = WheelGrade.from(json.optJSONObject("gamma")),
            gain = WheelGrade.from(json.optJSONObject("gain")),
            offset = WheelGrade.from(json.optJSONObject("offset")),
            curveRgb = CurvePoint.listFrom(json.optJSONArray("curveRgb")),
            curveR = CurvePoint.listFrom(json.optJSONArray("curveR")),
            curveG = CurvePoint.listFrom(json.optJSONArray("curveG")),
            curveB = CurvePoint.listFrom(json.optJSONArray("curveB")),
            hueVsHue = CurvePoint.listFrom(json.optJSONArray("hueVsHue")),
            hueVsSat = CurvePoint.listFrom(json.optJSONArray("hueVsSat")),
            hueVsLuma = CurvePoint.listFrom(json.optJSONArray("hueVsLuma")),
            hsl = HslMixer.from(json.optJSONObject("hsl")),
            fadedFilm = json.optDouble("fadedFilm", 0.0),
            sharpen = json.optDouble("sharpen", 0.0),
            vignetteAmount = json.optDouble("vignetteAmount", 0.0),
            vignetteFeather = json.optDouble("vignetteFeather", 50.0),
            filmGrain = json.optDouble("filmGrain", 0.0),
            lutPath = json.optString("lutPath").takeIf { it.isNotBlank() && !json.isNull("lutPath") },
            lutStrength = json.optDouble("lutStrength", 100.0),
            matchStrength = json.optDouble("matchStrength", 1.0),
            skinProtect = json.optBoolean("skinProtect", true),
            refImagePath = json.optString("refImagePath").takeIf { it.isNotBlank() && !json.isNull("refImagePath") },
            splitCompare = json.optDouble("splitCompare", 0.0),
        )
    }
}

/** Lightweight CPU-computed RGB Histogram & Luma Waveform scopes. */
data class ColorScopes(
    val histR: FloatArray,
    val histG: FloatArray,
    val histB: FloatArray,
    val histLuma: FloatArray,
    val waveform: FloatArray,
    val waveformCols: Int,
    val waveformRows: Int,
) {
    companion object {
        private fun floats(arr: JSONArray?): FloatArray {
            if (arr == null) return FloatArray(0)
            return FloatArray(arr.length()) { arr.optDouble(it, 0.0).toFloat() }
        }

        fun from(json: JSONObject): ColorScopes = ColorScopes(
            histR = floats(json.optJSONArray("histR")),
            histG = floats(json.optJSONArray("histG")),
            histB = floats(json.optJSONArray("histB")),
            histLuma = floats(json.optJSONArray("histLuma")),
            waveform = floats(json.optJSONArray("waveform")),
            waveformCols = json.optInt("waveformCols", 32).coerceAtLeast(1),
            waveformRows = json.optInt("waveformRows", 16).coerceAtLeast(1),
        )
    }
}

/** One saved Color Studio preset on disk. */
data class ColorPreset(val name: String, val params: ColorGradeParams) {
    companion object {
        fun from(json: JSONObject): ColorPreset = ColorPreset(
            name = json.optString("name"),
            params = json.optJSONObject("params")?.let(ColorGradeParams::from) ?: ColorGradeParams(),
        )
    }
}

/** Summary returned by `project.exportBundle`. */
data class BundleReport(
    val output: String,
    val files: Int,
    val bytes: Long,
    val missing: List<String>,
) {
    companion object {
        fun from(json: JSONObject): BundleReport {
            val missingArr = json.optJSONArray("missing")
            val missing = if (missingArr == null) {
                emptyList()
            } else {
                List(missingArr.length()) { missingArr.optString(it) }
            }
            return BundleReport(
                output = json.optString("output"),
                files = json.optInt("files", 0),
                bytes = json.optLong("bytes", 0L),
                missing = missing,
            )
        }
    }
}
