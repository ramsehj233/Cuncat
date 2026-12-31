// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

//! Professional Color Grading & Color Match Studio engine.
//!
//! All heavy analysis (reference image color matching, RGB/Waveform scopes,
//! and preset persistence) runs cleanly on the CPU in Rust using small
//! downsampled frames (<= 160x90), while all real-time rendering happens
//! inside the single branchless `concat.color-studio` WGSL shader pass.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use concat_core::frame::Frame;
use concat_core::time::Rational;
use concat_doc::commands::{Command, ItemPatch, placeholder};
use concat_doc::model::{Animated, Effect, Entry, Item, ItemId, Raw};
use concat_media::{DecodeOptions, Decoder, FrameSource};
use serde::{Deserialize, Serialize};

/// Package identifier of the single-pass WGSL Color Studio shader.
pub const COLOR_STUDIO_PACKAGE: &str = "concat.color-studio";

/// One 3-way or global color wheel: independent RGB chromatic offsets and a
/// luminance offset, each in `-1.0..=1.0`.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, Copy, PartialEq, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WheelGrade {
    /// Red channel offset (`-1.0..=1.0`).
    #[serde(default)]
    pub r: f64,
    /// Green channel offset (`-1.0..=1.0`).
    #[serde(default)]
    pub g: f64,
    /// Blue channel offset (`-1.0..=1.0`).
    #[serde(default)]
    pub b: f64,
    /// Luminance / master offset (`-1.0..=1.0`).
    #[serde(default)]
    pub luma: f64,
}

/// One control point on an RGB or Hue curve in unit `[0.0, 1.0]` coordinates.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, Copy, PartialEq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CurvePoint {
    /// Horizontal input position (`0.0..=1.0`).
    pub x: f64,
    /// Vertical output value (`0.0..=1.0`).
    pub y: f64,
}

/// One color channel of the 8-band HSL Secondary / Color Mixer (`-100..=100`).
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, Copy, PartialEq, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HslChannel {
    /// Hue shift (`-100.0..=100.0`).
    #[serde(default)]
    pub hue: f64,
    /// Saturation shift (`-100.0..=100.0`).
    #[serde(default)]
    pub saturation: f64,
    /// Luminance shift (`-100.0..=100.0`).
    #[serde(default)]
    pub luminance: f64,
}

/// Eight-channel HSL Secondary / Color Mixer controls.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, Copy, PartialEq, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HslMixer {
    /// Red hue band (~0 deg).
    #[serde(default)]
    pub red: HslChannel,
    /// Orange / skin hue band (~30 deg).
    #[serde(default)]
    pub orange: HslChannel,
    /// Yellow hue band (~60 deg).
    #[serde(default)]
    pub yellow: HslChannel,
    /// Green hue band (~120 deg).
    #[serde(default)]
    pub green: HslChannel,
    /// Aqua / cyan hue band (~180 deg).
    #[serde(default)]
    pub aqua: HslChannel,
    /// Blue hue band (~235 deg).
    #[serde(default)]
    pub blue: HslChannel,
    /// Purple hue band (~275 deg).
    #[serde(default)]
    pub purple: HslChannel,
    /// Magenta hue band (~315 deg).
    #[serde(default)]
    pub magenta: HslChannel,
}

fn default_temperature() -> f64 {
    6500.0
}

fn default_vignette_feather() -> f64 {
    50.0
}

fn default_lut_strength() -> f64 {
    100.0
}

fn default_match_strength() -> f64 {
    1.0
}

fn default_skin_protect() -> bool {
    true
}

/// Complete Lumetri + DaVinci Resolve style grading state applied in a single
/// branchless WGSL shader pass.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ColorGradeParams {
    // ── Basic Correction (Lumetri Style) ──
    /// White balance color temperature in Kelvin (`2000..=11000`, `6500` neutral).
    #[serde(default = "default_temperature")]
    pub temperature: f64,
    /// Green-to-magenta tint (`-100..=100`).
    #[serde(default)]
    pub tint: f64,
    /// Exposure / Brilliance in stops (`-3.0..=3.0` EV).
    #[serde(default)]
    pub exposure: f64,
    /// Display-space brightness lift (`-100..=100`).
    #[serde(default)]
    pub brightness: f64,
    /// Contrast (`-100..=100`).
    #[serde(default)]
    pub contrast: f64,
    /// Highlights recovery / boost (`-100..=100`).
    #[serde(default)]
    pub highlights: f64,
    /// Shadows lift / crush (`-100..=100`).
    #[serde(default)]
    pub shadows: f64,
    /// Whites extreme top end (`-100..=100`).
    #[serde(default)]
    pub whites: f64,
    /// Blacks extreme low end (`-100..=100`).
    #[serde(default)]
    pub blacks: f64,
    /// Global saturation (`-100..=100`).
    #[serde(default)]
    pub saturation: f64,
    /// Smart vibrance (`-100..=100`).
    #[serde(default)]
    pub vibrance: f64,
    /// Atmospheric dehaze (`-100..=100`).
    #[serde(default)]
    pub dehaze: f64,
    /// Midtone local contrast / clarity (`-100..=100`).
    #[serde(default)]
    pub clarity: f64,

    // ── 4 Color Wheels (3-Way + Global Offset) ──
    /// Shadows color wheel & luma offset.
    #[serde(default)]
    pub lift: WheelGrade,
    /// Midtones color wheel & luma offset.
    #[serde(default)]
    pub gamma: WheelGrade,
    /// Highlights color wheel & luma offset.
    #[serde(default)]
    pub gain: WheelGrade,
    /// Global color wheel & luma offset.
    #[serde(default)]
    pub offset: WheelGrade,

    // ── RGB & Hue Curves ──
    /// Master RGB / Luma curve control points (empty = identity).
    #[serde(default)]
    pub curve_rgb: Vec<CurvePoint>,
    /// Red channel curve control points (empty = identity).
    #[serde(default)]
    pub curve_r: Vec<CurvePoint>,
    /// Green channel curve control points (empty = identity).
    #[serde(default)]
    pub curve_g: Vec<CurvePoint>,
    /// Blue channel curve control points (empty = identity).
    #[serde(default)]
    pub curve_b: Vec<CurvePoint>,
    /// Hue vs Hue curve control points (neutral y = 0.5).
    #[serde(default)]
    pub hue_vs_hue: Vec<CurvePoint>,
    /// Hue vs Saturation curve control points (neutral y = 0.5).
    #[serde(default)]
    pub hue_vs_sat: Vec<CurvePoint>,
    /// Hue vs Luminance curve control points (neutral y = 0.5).
    #[serde(default)]
    pub hue_vs_luma: Vec<CurvePoint>,

    // ── 8-Channel HSL Secondary / Color Mixer ──
    /// Eight-band HSL mixer.
    #[serde(default)]
    pub hsl: HslMixer,

    // ── Creative & Finishing ──
    /// Lifted matte black floor (`0..=100`).
    #[serde(default)]
    pub faded_film: f64,
    /// Crisp edge sharpening (`0..=100`).
    #[serde(default)]
    pub sharpen: f64,
    /// Vignette amount (`-100..=100`, negative darkens corners).
    #[serde(default)]
    pub vignette_amount: f64,
    /// Vignette falloff softness (`0..=100`).
    #[serde(default = "default_vignette_feather")]
    pub vignette_feather: f64,
    /// Organic film grain (`0..=100`).
    #[serde(default)]
    pub film_grain: f64,
    /// Optional path to a `.cube` 3D LUT file.
    #[serde(default)]
    pub lut_path: Option<String>,
    /// Strength of the `.cube` LUT (`0..=100`).
    #[serde(default = "default_lut_strength")]
    pub lut_strength: f64,

    // ── Color Match & Split Comparison ──
    /// Color Match blend strength (`0.0..=1.0`).
    #[serde(default = "default_match_strength")]
    pub match_strength: f64,
    /// Preserves natural skin tones during Color Match and Vibrance.
    #[serde(default = "default_skin_protect")]
    pub skin_protect: bool,
    /// Optional path to the reference image used for Color Match.
    #[serde(default)]
    pub ref_image_path: Option<String>,
    /// Split Before/After divider position (`0.0` = off, `0.01..=0.99` = active wipe).
    #[serde(default)]
    pub split_compare: f64,
}

impl Default for ColorGradeParams {
    fn default() -> Self {
        Self {
            temperature: default_temperature(),
            tint: 0.0,
            exposure: 0.0,
            brightness: 0.0,
            contrast: 0.0,
            highlights: 0.0,
            shadows: 0.0,
            whites: 0.0,
            blacks: 0.0,
            saturation: 0.0,
            vibrance: 0.0,
            dehaze: 0.0,
            clarity: 0.0,
            lift: WheelGrade::default(),
            gamma: WheelGrade::default(),
            gain: WheelGrade::default(),
            offset: WheelGrade::default(),
            curve_rgb: Vec::new(),
            curve_r: Vec::new(),
            curve_g: Vec::new(),
            curve_b: Vec::new(),
            hue_vs_hue: Vec::new(),
            hue_vs_sat: Vec::new(),
            hue_vs_luma: Vec::new(),
            hsl: HslMixer::default(),
            faded_film: 0.0,
            sharpen: 0.0,
            vignette_amount: 0.0,
            vignette_feather: default_vignette_feather(),
            film_grain: 0.0,
            lut_path: None,
            lut_strength: default_lut_strength(),
            match_strength: default_match_strength(),
            skin_protect: default_skin_protect(),
            ref_image_path: None,
            split_compare: 0.0,
        }
    }
}

/// Lightweight CPU-computed RGB Histogram & Luma Waveform scopes data.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ColorScopes {
    /// 64 normalized bins (`0.0..=1.0`) for the Red channel histogram.
    pub hist_r: Vec<f32>,
    /// 64 normalized bins (`0.0..=1.0`) for the Green channel histogram.
    pub hist_g: Vec<f32>,
    /// 64 normalized bins (`0.0..=1.0`) for the Blue channel histogram.
    pub hist_b: Vec<f32>,
    /// 64 normalized bins (`0.0..=1.0`) for the Luma histogram.
    pub hist_luma: Vec<f32>,
    /// Flattened `waveform_cols * waveform_rows` normalized luma density (`0.0..=1.0`).
    pub waveform: Vec<f32>,
    /// Number of horizontal columns in `waveform` (32).
    pub waveform_cols: u32,
    /// Number of vertical brightness rows in `waveform` (16, bottom=0 to top=15).
    pub waveform_rows: u32,
}

/// Named Color Studio preset persisted on disk.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ColorPreset {
    /// Display name of the preset.
    pub name: String,
    /// Saved grading parameters.
    pub params: ColorGradeParams,
}

impl ColorGradeParams {
    /// Converts into the flat numeric parameter map consumed by `concat.color-studio`.
    pub fn to_shader_map(&self) -> BTreeMap<String, f64> {
        let mut m = BTreeMap::new();
        let mut set = |k: &str, v: f64| {
            if v.is_finite() {
                m.insert(k.to_owned(), v);
            }
        };
        set("temperature", self.temperature.clamp(2000.0, 11000.0));
        set("tint", self.tint.clamp(-100.0, 100.0));
        set("exposure", self.exposure.clamp(-3.0, 3.0));
        set("brightness", self.brightness.clamp(-100.0, 100.0));
        set("contrast", self.contrast.clamp(-100.0, 100.0));
        set("highlights", self.highlights.clamp(-100.0, 100.0));
        set("shadows", self.shadows.clamp(-100.0, 100.0));
        set("whites", self.whites.clamp(-100.0, 100.0));
        set("blacks", self.blacks.clamp(-100.0, 100.0));
        set("saturation", self.saturation.clamp(-100.0, 100.0));
        set("vibrance", self.vibrance.clamp(-100.0, 100.0));
        set("dehaze", self.dehaze.clamp(-100.0, 100.0));
        set("clarity", self.clarity.clamp(-100.0, 100.0));

        set("lift_r", self.lift.r.clamp(-1.0, 1.0));
        set("lift_g", self.lift.g.clamp(-1.0, 1.0));
        set("lift_b", self.lift.b.clamp(-1.0, 1.0));
        set("lift_luma", self.lift.luma.clamp(-1.0, 1.0));
        set("gamma_r", self.gamma.r.clamp(-1.0, 1.0));
        set("gamma_g", self.gamma.g.clamp(-1.0, 1.0));
        set("gamma_b", self.gamma.b.clamp(-1.0, 1.0));
        set("gamma_luma", self.gamma.luma.clamp(-1.0, 1.0));
        set("gain_r", self.gain.r.clamp(-1.0, 1.0));
        set("gain_g", self.gain.g.clamp(-1.0, 1.0));
        set("gain_b", self.gain.b.clamp(-1.0, 1.0));
        set("gain_luma", self.gain.luma.clamp(-1.0, 1.0));
        set("offset_r", self.offset.r.clamp(-1.0, 1.0));
        set("offset_g", self.offset.g.clamp(-1.0, 1.0));
        set("offset_b", self.offset.b.clamp(-1.0, 1.0));
        set("offset_luma", self.offset.luma.clamp(-1.0, 1.0));

        let mut put_hsl = |prefix: &str, ch: HslChannel| {
            set(&format!("hsl_{prefix}_h"), ch.hue.clamp(-100.0, 100.0));
            set(
                &format!("hsl_{prefix}_s"),
                ch.saturation.clamp(-100.0, 100.0),
            );
            set(&format!("hsl_{prefix}_l"), ch.luminance.clamp(-100.0, 100.0));
        };
        put_hsl("red", self.hsl.red);
        put_hsl("orange", self.hsl.orange);
        put_hsl("yellow", self.hsl.yellow);
        put_hsl("green", self.hsl.green);
        put_hsl("aqua", self.hsl.aqua);
        put_hsl("blue", self.hsl.blue);
        put_hsl("purple", self.hsl.purple);
        put_hsl("magenta", self.hsl.magenta);

        set("faded_film", self.faded_film.clamp(0.0, 100.0));
        set("sharpen", self.sharpen.clamp(0.0, 100.0));
        set("vignette_amount", self.vignette_amount.clamp(-100.0, 100.0));
        set("vignette_feather", self.vignette_feather.clamp(0.0, 100.0));
        set("film_grain", self.film_grain.clamp(0.0, 100.0));
        set("lut_strength", self.lut_strength.clamp(0.0, 100.0));
        set("split_compare", self.split_compare.clamp(0.0, 1.0));
        set("skin_protect", if self.skin_protect { 1.0 } else { 0.0 });
        set("match_strength", self.match_strength.clamp(0.0, 1.0));

        let mut put_curve = |prefix: &str, pts: &[CurvePoint]| {
            if pts.len() >= 2 {
                for (i, pt) in pts.iter().take(8).enumerate() {
                    set(&format!("{prefix}.{i}.x"), pt.x.clamp(0.0, 1.0));
                    set(&format!("{prefix}.{i}.y"), pt.y.clamp(0.0, 1.0));
                }
            }
        };
        put_curve("curve_rgb", &self.curve_rgb);
        put_curve("curve_r", &self.curve_r);
        put_curve("curve_g", &self.curve_g);
        put_curve("curve_b", &self.curve_b);
        put_curve("hue_vs_hue", &self.hue_vs_hue);
        put_curve("hue_vs_sat", &self.hue_vs_sat);
        put_curve("hue_vs_luma", &self.hue_vs_luma);
        m
    }

    /// Reads `ColorGradeParams` back from a clip's `concat.color-studio` effect.
    pub fn from_effect(effect: &Effect) -> Self {
        let mut out = Self::default();
        let get = |k: &str, default: f64| {
            effect
                .params
                .get(k)
                .and_then(|p| p.value)
                .filter(|v| v.is_finite())
                .unwrap_or(default)
        };
        out.temperature = get("temperature", 6500.0);
        out.tint = get("tint", 0.0);
        out.exposure = get("exposure", 0.0);
        out.brightness = get("brightness", 0.0);
        out.contrast = get("contrast", 0.0);
        out.highlights = get("highlights", 0.0);
        out.shadows = get("shadows", 0.0);
        out.whites = get("whites", 0.0);
        out.blacks = get("blacks", 0.0);
        out.saturation = get("saturation", 0.0);
        out.vibrance = get("vibrance", 0.0);
        out.dehaze = get("dehaze", 0.0);
        out.clarity = get("clarity", 0.0);

        out.lift = WheelGrade {
            r: get("lift_r", 0.0),
            g: get("lift_g", 0.0),
            b: get("lift_b", 0.0),
            luma: get("lift_luma", 0.0),
        };
        out.gamma = WheelGrade {
            r: get("gamma_r", 0.0),
            g: get("gamma_g", 0.0),
            b: get("gamma_b", 0.0),
            luma: get("gamma_luma", 0.0),
        };
        out.gain = WheelGrade {
            r: get("gain_r", 0.0),
            g: get("gain_g", 0.0),
            b: get("gain_b", 0.0),
            luma: get("gain_luma", 0.0),
        };
        out.offset = WheelGrade {
            r: get("offset_r", 0.0),
            g: get("offset_g", 0.0),
            b: get("offset_b", 0.0),
            luma: get("offset_luma", 0.0),
        };

        let get_hsl = |prefix: &str| HslChannel {
            hue: get(&format!("hsl_{prefix}_h"), 0.0),
            saturation: get(&format!("hsl_{prefix}_s"), 0.0),
            luminance: get(&format!("hsl_{prefix}_l"), 0.0),
        };
        out.hsl = HslMixer {
            red: get_hsl("red"),
            orange: get_hsl("orange"),
            yellow: get_hsl("yellow"),
            green: get_hsl("green"),
            aqua: get_hsl("aqua"),
            blue: get_hsl("blue"),
            purple: get_hsl("purple"),
            magenta: get_hsl("magenta"),
        };

        out.faded_film = get("faded_film", 0.0);
        out.sharpen = get("sharpen", 0.0);
        out.vignette_amount = get("vignette_amount", 0.0);
        out.vignette_feather = get("vignette_feather", 50.0);
        out.film_grain = get("film_grain", 0.0);
        out.lut_strength = get("lut_strength", 100.0);
        out.split_compare = get("split_compare", 0.0);
        out.skin_protect = get("skin_protect", 1.0) >= 0.5;
        out.match_strength = get("match_strength", 1.0);

        let get_curve = |prefix: &str| -> Vec<CurvePoint> {
            let mut pts = Vec::new();
            for i in 0..8 {
                let xk = format!("{prefix}.{i}.x");
                let yk = format!("{prefix}.{i}.y");
                if let (Some(x), Some(y)) = (
                    effect.params.get(&xk).and_then(|p| p.value),
                    effect.params.get(&yk).and_then(|p| p.value),
                ) {
                    pts.push(CurvePoint { x, y });
                }
            }
            pts
        };
        out.curve_rgb = get_curve("curve_rgb");
        out.curve_r = get_curve("curve_r");
        out.curve_g = get_curve("curve_g");
        out.curve_b = get_curve("curve_b");
        out.hue_vs_hue = get_curve("hue_vs_hue");
        out.hue_vs_sat = get_curve("hue_vs_sat");
        out.hue_vs_luma = get_curve("hue_vs_luma");

        out.lut_path = read_residual_string(effect, "lutPath");
        out.ref_image_path = read_residual_string(effect, "refImagePath");
        out
    }

    /// Reads `ColorGradeParams` from a timeline item if it has `concat.color-studio`.
    pub fn from_item(item: &Item) -> Self {
        item.effects
            .iter()
            .filter_map(Entry::known)
            .find(|effect| effect.package == COLOR_STUDIO_PACKAGE)
            .map(Self::from_effect)
            .unwrap_or_default()
    }

    /// Writes these parameters into an existing `Effect` (updating numeric
    /// knobs and storing `lutPath` / `refImagePath` safely in `residual`).
    pub fn write_into_effect(&self, effect: &mut Effect) {
        effect.package = COLOR_STUDIO_PACKAGE.to_owned();
        effect.enabled = true;
        let map = self.to_shader_map();
        effect.params.clear();
        for (k, v) in map {
            effect.params.insert(k, Animated::fixed(Some(v)));
        }
        write_residual_string(effect, "lutPath", self.lut_path.as_deref());
        write_residual_string(effect, "refImagePath", self.ref_image_path.as_deref());
    }

    /// Builds an undoable `Command::UpdateClip` that creates or updates the
    /// single `concat.color-studio` effect on `item` while preserving all
    /// other picture effects on its chain.
    pub fn set_grade_command(&self, item_id: ItemId, item: &Item) -> Command {
        let mut chain: Vec<Effect> = item
            .effects
            .iter()
            .filter_map(Entry::known)
            .cloned()
            .collect();
        if let Some(existing) = chain
            .iter_mut()
            .find(|effect| effect.package == COLOR_STUDIO_PACKAGE)
        {
            self.write_into_effect(existing);
        } else {
            let mut created = Effect::new(placeholder(), COLOR_STUDIO_PACKAGE);
            self.write_into_effect(&mut created);
            chain.insert(0, created);
        }
        Command::UpdateClip {
            item: item_id,
            patch: ItemPatch {
                effects: Some(chain),
                ..ItemPatch::default()
            },
        }
    }
}

fn read_residual_string(effect: &Effect, key: &str) -> Option<String> {
    let raw = effect
        .residual
        .fields
        .iter()
        .find(|(k, _)| k == key)
        .map(|(_, v)| v.0.as_str())?;
    serde_json::from_str::<String>(raw)
        .ok()
        .filter(|s| !s.is_empty())
}

fn write_residual_string(effect: &mut Effect, key: &str, value: Option<&str>) {
    effect.residual.fields.retain(|(k, _)| k != key);
    if let Some(val) = value.filter(|s| !s.is_empty())
        && let Ok(serialized) = serde_json::to_string(val)
    {
        effect.residual.fields.push((key.to_owned(), Raw(serialized)));
    }
}

/// Decodes a single downsampled frame (`<= 160x90`) from an image or video file
/// on the CPU using FFmpeg.
fn decode_sample_frame(
    path: &str,
    timestamp_secs: f64,
    width: u32,
    height: u32,
) -> Result<Frame, String> {
    if path.is_empty() {
        return Err("file path is empty".to_owned());
    }
    let mut options = DecodeOptions::default().scaled_to(width, height).limited_to(1);
    if timestamp_secs > 0.01 && timestamp_secs.is_finite() {
        let ms = (timestamp_secs * 1000.0).round() as i64;
        options = options.starting_at(Rational::new(ms.max(0), 1000));
    }
    let mut decoder = Decoder::open(path, &options)
        .map_err(|error| format!("could not open {path}: {error}"))?;
    if let Some(frame) = decoder
        .next_frame()
        .map_err(|error| format!("could not decode {path}: {error}"))?
    {
        return Ok(frame);
    }
    // Retry at start (e.g. still images ignore timestamps past 0).
    let fallback = DecodeOptions::default().scaled_to(width, height).limited_to(1);
    let mut decoder = Decoder::open(path, &fallback)
        .map_err(|error| format!("could not open {path}: {error}"))?;
    decoder
        .next_frame()
        .map_err(|error| format!("could not decode {path}: {error}"))?
        .ok_or_else(|| format!("no decodable picture frame in {path}"))
}

/// Iterates every RGBA pixel in `frame` as normalized display `[0.0..=1.0]` `(r, g, b, a)`.
fn frame_rgb_pixels(frame: &Frame) -> Vec<[f64; 3]> {
    let bpp = frame.bytes_per_pixel();
    let bytes = frame.pixels();
    let mut out = Vec::with_capacity((frame.width() as usize) * (frame.height() as usize));
    if bpp == 8 {
        for chunk in bytes.chunks_exact(8) {
            let r = u16::from_le_bytes([chunk[0], chunk[1]]) as f64 / 65535.0;
            let g = u16::from_le_bytes([chunk[2], chunk[3]]) as f64 / 65535.0;
            let b = u16::from_le_bytes([chunk[4], chunk[5]]) as f64 / 65535.0;
            out.push([r.clamp(0.0, 1.0), g.clamp(0.0, 1.0), b.clamp(0.0, 1.0)]);
        }
    } else {
        for chunk in bytes.chunks_exact(4) {
            out.push([
                f64::from(chunk[0]) / 255.0,
                f64::from(chunk[1]) / 255.0,
                f64::from(chunk[2]) / 255.0,
            ]);
        }
    }
    out
}

#[derive(Default)]
struct ColorStats {
    mean_y: f64,
    std_y: f64,
    mean_cb: f64,
    std_cb: f64,
    mean_cr: f64,
    std_cr: f64,
    mean_sat: f64,
    shadow_rgb: [f64; 3],
    mid_rgb: [f64; 3],
    high_rgb: [f64; 3],
    shadow_luma: f64,
    mid_luma: f64,
    high_luma: f64,
}

fn rgb_to_ycbcr(rgb: [f64; 3]) -> (f64, f64, f64) {
    let y = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2];
    let cb = -0.168736 * rgb[0] - 0.331264 * rgb[1] + 0.5 * rgb[2];
    let cr = 0.5 * rgb[0] - 0.418688 * rgb[1] - 0.081312 * rgb[2];
    (y, cb, cr)
}

fn is_skin_pixel(cb: f64, cr: f64, y: f64) -> bool {
    // Classic Chai & Ngan YCbCr skin-tone locus normalized to [-0.5, 0.5] chroma.
    let cb_255 = cb * 255.0 + 128.0;
    let cr_255 = cr * 255.0 + 128.0;
    y > 0.15 && y < 0.92 && (77.0..=127.0).contains(&cb_255) && (133.0..=173.0).contains(&cr_255)
}

fn compute_stats(pixels: &[[f64; 3]], exclude_skin: bool) -> ColorStats {
    if pixels.is_empty() {
        return ColorStats::default();
    }
    let mut sum_y = 0.0;
    let mut sum_cb = 0.0;
    let mut sum_cr = 0.0;
    let mut sum_sat = 0.0;
    let mut count = 0.0;

    let mut sh_sum = [0.0; 3];
    let mut sh_cnt = 0.0;
    let mut md_sum = [0.0; 3];
    let mut md_cnt = 0.0;
    let mut hi_sum = [0.0; 3];
    let mut hi_cnt = 0.0;

    let mut ycbcr_list = Vec::with_capacity(pixels.len());
    for &rgb in pixels {
        let (y, cb, cr) = rgb_to_ycbcr(rgb);
        let weight = if exclude_skin && is_skin_pixel(cb, cr, y) {
            0.25
        } else {
            1.0
        };
        let mx = rgb[0].max(rgb[1]).max(rgb[2]);
        let mn = rgb[0].min(rgb[1]).min(rgb[2]);
        let sat = if mx > 1e-4 { (mx - mn) / mx } else { 0.0 };

        sum_y += y * weight;
        sum_cb += cb * weight;
        sum_cr += cr * weight;
        sum_sat += sat * weight;
        count += weight;
        ycbcr_list.push((y, cb, cr, weight));

        if y < 0.30 {
            sh_sum[0] += rgb[0] * weight;
            sh_sum[1] += rgb[1] * weight;
            sh_sum[2] += rgb[2] * weight;
            sh_cnt += weight;
        } else if y < 0.70 {
            md_sum[0] += rgb[0] * weight;
            md_sum[1] += rgb[1] * weight;
            md_sum[2] += rgb[2] * weight;
            md_cnt += weight;
        } else {
            hi_sum[0] += rgb[0] * weight;
            hi_sum[1] += rgb[1] * weight;
            hi_sum[2] += rgb[2] * weight;
            hi_cnt += weight;
        }
    }

    let n = count.max(1.0);
    let mean_y = sum_y / n;
    let mean_cb = sum_cb / n;
    let mean_cr = sum_cr / n;

    let mut var_y = 0.0;
    let mut var_cb = 0.0;
    let mut var_cr = 0.0;
    for (y, cb, cr, w) in ycbcr_list {
        var_y += (y - mean_y).powi(2) * w;
        var_cb += (cb - mean_cb).powi(2) * w;
        var_cr += (cr - mean_cr).powi(2) * w;
    }

    let zone_avg = |sum: [f64; 3], cnt: f64, fallback: f64| -> [f64; 3] {
        if cnt > 1.0 {
            [sum[0] / cnt, sum[1] / cnt, sum[2] / cnt]
        } else {
            [fallback, fallback, fallback]
        }
    };
    let shadow_rgb = zone_avg(sh_sum, sh_cnt, mean_y * 0.5);
    let mid_rgb = zone_avg(md_sum, md_cnt, mean_y);
    let high_rgb = zone_avg(hi_sum, hi_cnt, (mean_y + 0.3).min(0.95));
    let luma_of = |c: [f64; 3]| 0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2];

    ColorStats {
        mean_y,
        std_y: (var_y / n).sqrt().max(0.02),
        mean_cb,
        std_cb: (var_cb / n).sqrt().max(0.01),
        mean_cr,
        std_cr: (var_cr / n).sqrt().max(0.01),
        mean_sat: sum_sat / n,
        shadow_rgb,
        mid_rgb,
        high_rgb,
        shadow_luma: luma_of(shadow_rgb),
        mid_luma: luma_of(mid_rgb),
        high_luma: luma_of(high_rgb),
    }
}

/// CPU Color Match analyzer: reads a reference image (`.jpg`/`.png`/`.webp` or
/// video frame) and the target clip frame, compares YCbCr/Lab distribution and
/// Shadows/Midtones/Highlights RGB balances, and generates smooth Lumetri +
/// 3-Way Wheel grading parameters.
pub fn analyze_color_match(
    ref_image_path: &str,
    target_media_path: &str,
    target_timestamp: f64,
    match_strength: f64,
    skin_protect: bool,
) -> Result<ColorGradeParams, String> {
    let strength = match_strength.clamp(0.0, 1.0);
    let ref_frame = decode_sample_frame(ref_image_path, 0.0, 160, 90)?;
    let tgt_frame = decode_sample_frame(target_media_path, target_timestamp, 160, 90)?;

    let ref_px = frame_rgb_pixels(&ref_frame);
    let tgt_px = frame_rgb_pixels(&tgt_frame);
    let ref_st = compute_stats(&ref_px, skin_protect);
    let tgt_st = compute_stats(&tgt_px, skin_protect);

    // 1. Exposure & Contrast from luma mean & standard deviation ratio
    let y_diff = ref_st.mean_y - tgt_st.mean_y;
    let exposure = (y_diff * 2.1 * strength).clamp(-2.0, 2.0);
    let std_ratio = (ref_st.std_y / tgt_st.std_y).clamp(0.45, 2.1);
    let contrast = ((std_ratio - 1.0) * 65.0 * strength).clamp(-70.0, 70.0);

    // 2. White Balance (Temperature & Tint) from Cb/Cr chroma mean shift
    // Positive Cb is cooler (blue), negative Cb is warmer (yellow/amber).
    let d_cb = ref_st.mean_cb - tgt_st.mean_cb;
    let d_cr = ref_st.mean_cr - tgt_st.mean_cr;
    let skin_damp = if skin_protect { 0.72 } else { 1.0 };
    // Lower Kelvin = cooler blue adaptation, Higher Kelvin = warmer yellow in our Bradford WB.
    let temp_offset = (-d_cb * 14000.0 * strength * skin_damp).clamp(-2600.0, 2600.0);
    let temperature = (6500.0 + temp_offset).clamp(2800.0, 10200.0);
    // Green-to-magenta tint from Cr vs Cb balance
    let tint = ((d_cr * 0.85 + d_cb * 0.45) * 260.0 * strength * skin_damp).clamp(-55.0, 55.0);

    // 3. Saturation from chromatic std-dev & mean saturation comparison
    let ref_chroma = (ref_st.std_cb.powi(2) + ref_st.std_cr.powi(2)).sqrt();
    let tgt_chroma = (tgt_st.std_cb.powi(2) + tgt_st.std_cr.powi(2)).sqrt().max(0.01);
    let chroma_ratio = (ref_chroma / tgt_chroma).clamp(0.35, 2.2);
    let sat_ratio = ((ref_st.mean_sat + 0.05) / (tgt_st.mean_sat + 0.05)).clamp(0.35, 2.2);
    let combined_sat = 0.55 * chroma_ratio + 0.45 * sat_ratio;
    let saturation = ((combined_sat - 1.0) * 58.0 * strength * skin_damp).clamp(-75.0, 65.0);

    // 4. Shadows & Highlights tonal balance
    let shadows = ((ref_st.shadow_luma - tgt_st.shadow_luma) * 115.0 * strength).clamp(-65.0, 65.0);
    let highlights = ((ref_st.high_luma - tgt_st.high_luma) * 115.0 * strength).clamp(-65.0, 65.0);

    // 5. Per-zone 3-Way Color Wheels (Lift / Gamma / Gain) chromatic residual
    // Subtract mean luminance difference from each zone's RGB delta so wheels
    // steer hue split-toning cleanly without fighting exposure/shadows/highlights.
    let zone_wheel = |ref_rgb: [f64; 3], tgt_rgb: [f64; 3], scale: f64| -> WheelGrade {
        let dr = ref_rgb[0] - tgt_rgb[0];
        let dg = ref_rgb[1] - tgt_rgb[1];
        let db = ref_rgb[2] - tgt_rgb[2];
        let avg = (dr + dg + db) / 3.0;
        let wheel_scale = scale * strength * skin_damp;
        WheelGrade {
            r: ((dr - avg) * wheel_scale).clamp(-0.65, 0.65),
            g: ((dg - avg) * wheel_scale).clamp(-0.65, 0.65),
            b: ((db - avg) * wheel_scale).clamp(-0.65, 0.65),
            luma: (avg * 0.28 * strength).clamp(-0.35, 0.35),
        }
    };

    let lift = zone_wheel(ref_st.shadow_rgb, tgt_st.shadow_rgb, 1.45);
    let gamma = zone_wheel(ref_st.mid_rgb, tgt_st.mid_rgb, 1.15);
    let gain = zone_wheel(ref_st.high_rgb, tgt_st.high_rgb, 1.25);

    Ok(ColorGradeParams {
        temperature,
        tint,
        exposure,
        contrast,
        highlights,
        shadows,
        saturation,
        lift,
        gamma,
        gain,
        match_strength: strength,
        skin_protect,
        ref_image_path: Some(ref_image_path.to_owned()),
        ..ColorGradeParams::default()
    })
}

/// Lightweight CPU Histogram RGB + Luma Waveform calculation for scopes UI.
pub fn compute_color_scopes(
    media_path: &str,
    timestamp: f64,
    grade: Option<&ColorGradeParams>,
) -> Result<ColorScopes, String> {
    const BINS: usize = 64;
    const COLS: usize = 32;
    const ROWS: usize = 16;

    let frame = decode_sample_frame(media_path, timestamp, 128, 72)?;
    let width = (frame.width() as usize).max(1);
    let height = (frame.height() as usize).max(1);
    let pixels = frame_rgb_pixels(&frame);

    let mut hr = [0u32; BINS];
    let mut hg = [0u32; BINS];
    let mut hb = [0u32; BINS];
    let mut hl = [0u32; BINS];
    let mut wf = vec![0u32; COLS * ROWS];

    let apply_grade = |mut rgb: [f64; 3], g: &ColorGradeParams| -> [f64; 3] {
        // Fast CPU mirror of primary grading controls so scopes respond live.
        let exp_mul = 2.0f64.powf(g.exposure * 0.42);
        let wb_r = 1.0 + ((g.temperature - 6500.0) / 4500.0) * 0.22 + (g.tint / 100.0) * 0.08;
        let wb_g = 1.0 - (g.tint / 100.0) * 0.14;
        let wb_b = 1.0 - ((g.temperature - 6500.0) / 4500.0) * 0.22 + (g.tint / 100.0) * 0.08;
        rgb[0] *= exp_mul * wb_r;
        rgb[1] *= exp_mul * wb_g;
        rgb[2] *= exp_mul * wb_b;

        let con = 1.0 + g.contrast / 100.0;
        let lift = [
            g.lift.r * 0.25 + g.lift.luma * 0.35,
            g.lift.g * 0.25 + g.lift.luma * 0.35,
            g.lift.b * 0.25 + g.lift.luma * 0.35,
        ];
        let gain = [
            2.0f64.powf(g.gain.r * 0.45 + g.gain.luma * 0.65),
            2.0f64.powf(g.gain.g * 0.45 + g.gain.luma * 0.65),
            2.0f64.powf(g.gain.b * 0.45 + g.gain.luma * 0.65),
        ];
        let off = [
            g.offset.r * 0.22 + g.offset.luma * 0.30,
            g.offset.g * 0.22 + g.offset.luma * 0.30,
            g.offset.b * 0.22 + g.offset.luma * 0.30,
        ];
        for ((slot, &l_off), (&g_mul, &o_add)) in rgb
            .iter_mut()
            .zip(lift.iter())
            .zip(gain.iter().zip(off.iter()))
        {
            let mut v = (*slot - 0.5) * con + 0.5 + g.brightness / 100.0 * 0.35;
            v += l_off * (1.0 - v.clamp(0.0, 1.0));
            v = v * g_mul + o_add;
            *slot = v.clamp(0.0, 1.0);
        }
        let y = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
        let sat = (1.0 + g.saturation / 100.0).max(0.0);
        for slot in &mut rgb {
            *slot = (y + (*slot - y) * sat).clamp(0.0, 1.0);
        }
        rgb
    };

    for (idx, &raw_rgb) in pixels.iter().enumerate() {
        let rgb = match grade {
            Some(g) => apply_grade(raw_rgb, g),
            None => raw_rgb,
        };
        let bin = |v: f64| ((v.clamp(0.0, 1.0) * (BINS - 1) as f64).round() as usize).min(BINS - 1);
        let luma = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
        hr[bin(rgb[0])] += 1;
        hg[bin(rgb[1])] += 1;
        hb[bin(rgb[2])] += 1;
        hl[bin(luma)] += 1;

        let x = idx % width;
        let col = (x * COLS / width).min(COLS - 1);
        let row = ((luma.clamp(0.0, 1.0) * (ROWS - 1) as f64).round() as usize).min(ROWS - 1);
        wf[col * ROWS + row] += 1;
    }

    let normalize = |counts: &[u32]| -> Vec<f32> {
        // Ignore single extreme clip spike at 0 / 63 when picking peak so midtones stay readable.
        let peak = counts
            .iter()
            .skip(1)
            .take(counts.len().saturating_sub(2))
            .copied()
            .max()
            .unwrap_or(1)
            .max(1) as f32;
        counts
            .iter()
            .map(|&c| (c as f32 / peak).clamp(0.0, 1.0))
            .collect()
    };

    let wf_peak = (height as f32 * (width as f32 / COLS as f32) * 0.28).max(1.0);
    let waveform: Vec<f32> = wf
        .into_iter()
        .map(|c| (c as f32 / wf_peak).clamp(0.0, 1.0))
        .collect();

    Ok(ColorScopes {
        hist_r: normalize(&hr),
        hist_g: normalize(&hg),
        hist_b: normalize(&hb),
        hist_luma: normalize(&hl),
        waveform,
        waveform_cols: COLS as u32,
        waveform_rows: ROWS as u32,
    })
}

fn presets_dir(data_dir: &Path) -> PathBuf {
    data_dir.join("color-presets")
}

fn preset_filename(name: &str) -> Result<String, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err("preset name cannot be empty".to_owned());
    }
    let safe: String = trimmed
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' || c == ' ' {
                c
            } else {
                '_'
            }
        })
        .collect();
    Ok(format!("{safe}.json"))
}

/// Saves a named Color Studio preset into `<data_dir>/color-presets/`.
pub fn save_color_preset(
    data_dir: &Path,
    name: &str,
    params: &ColorGradeParams,
) -> Result<ColorPreset, String> {
    let file_name = preset_filename(name)?;
    let dir = presets_dir(data_dir);
    std::fs::create_dir_all(&dir)
        .map_err(|error| format!("could not create presets folder: {error}"))?;
    let preset = ColorPreset {
        name: name.trim().to_owned(),
        params: params.clone(),
    };
    let json = serde_json::to_string_pretty(&preset)
        .map_err(|error| format!("could not encode preset: {error}"))?;
    std::fs::write(dir.join(file_name), json)
        .map_err(|error| format!("could not write preset: {error}"))?;
    Ok(preset)
}

/// Loads one named Color Studio preset from `<data_dir>/color-presets/`.
pub fn load_color_preset(data_dir: &Path, name: &str) -> Result<ColorPreset, String> {
    let file_name = preset_filename(name)?;
    let path = presets_dir(data_dir).join(file_name);
    let raw = std::fs::read_to_string(&path)
        .map_err(|error| format!("could not read preset '{name}': {error}"))?;
    serde_json::from_str(&raw).map_err(|error| format!("preset '{name}' is invalid: {error}"))
}

/// Lists all saved Color Studio presets in alphabetical order.
pub fn list_color_presets(data_dir: &Path) -> Vec<ColorPreset> {
    let dir = presets_dir(data_dir);
    let Ok(entries) = std::fs::read_dir(&dir) else {
        return Vec::new();
    };
    let mut presets: Vec<ColorPreset> = entries
        .filter_map(|entry| entry.ok())
        .filter(|entry| entry.path().extension().and_then(|e| e.to_str()) == Some("json"))
        .filter_map(|entry| std::fs::read_to_string(entry.path()).ok())
        .filter_map(|raw| serde_json::from_str::<ColorPreset>(&raw).ok())
        .collect();
    presets.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    presets
}

/// Deletes a named Color Studio preset if it exists.
pub fn delete_color_preset(data_dir: &Path, name: &str) -> Result<(), String> {
    let file_name = preset_filename(name)?;
    let path = presets_dir(data_dir).join(file_name);
    if path.exists() {
        std::fs::remove_file(&path)
            .map_err(|error| format!("could not delete preset '{name}': {error}"))?;
    }
    Ok(())
}
