// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

//! Desktop Color Grading & Color Match Studio inspector wiring.

use std::path::{Path, PathBuf};

use concat_host::color_studio::{
    self, ColorGradeParams, ColorPreset, ColorScopes, CurvePoint, HslChannel, WheelGrade,
};

use super::*;

/// Ephemeral inspector state for the Color Studio panel on desktop.
#[derive(Default)]
pub struct ColorStudioUi {
    /// Currently selected HSL band (`0..=7`).
    pub hsl_band: usize,
    /// Whether the collapsible Scopes card is shown.
    pub scopes_shown: bool,
    /// `0` = RGB Histogram, `1` = Luma Waveform.
    pub scopes_mode: i32,
    /// Last computed scopes snapshot.
    pub scopes: Option<ColorScopes>,
    /// True while CPU Color Match is analysing a frame.
    pub busy: bool,
    /// Cached presets loaded from `<data_dir>/color-presets/`.
    pub presets: Vec<ColorPreset>,
}

const CURVE_KEYS: [(&str, &str, bool); 7] = [
    ("curve_rgb", "RGB", false),
    ("curve_r", "R", false),
    ("curve_g", "G", false),
    ("curve_b", "B", false),
    ("hue_vs_sat", "H/S", true),
    ("hue_vs_hue", "H/H", true),
    ("hue_vs_luma", "H/L", true),
];

/// Converts desktop `ColorWheel` `(dx, dy)` (0 deg top = Red, 120 deg CW = Green,
/// 240 deg CW = Blue) into balanced RGB chromatic offsets with `r + g + b == 0`.
fn wheel_xy_to_rgb(dx: f64, dy: f64) -> (f64, f64, f64) {
    let r = dy.clamp(-1.0, 1.0);
    let g = (0.866_025_4 * dx - 0.5 * dy).clamp(-1.0, 1.0);
    let b = (-0.866_025_4 * dx - 0.5 * dy).clamp(-1.0, 1.0);
    (r, g, b)
}

/// Exact inverse of [`wheel_xy_to_rgb`].
fn rgb_to_wheel_xy(r: f64, g: f64, b: f64) -> (f32, f32) {
    let mut dy = (2.0 * r - g - b) / 3.0;
    let mut dx = (g - b) / 1.732_050_8;
    let len = dx.hypot(dy);
    if len > 1.0 {
        dx /= len;
        dy /= len;
    }
    (dx as f32, dy as f32)
}

fn hsl_channel(grade: &ColorGradeParams, band: usize) -> HslChannel {
    match band {
        0 => grade.hsl.red,
        1 => grade.hsl.orange,
        2 => grade.hsl.yellow,
        3 => grade.hsl.green,
        4 => grade.hsl.aqua,
        5 => grade.hsl.blue,
        6 => grade.hsl.purple,
        _ => grade.hsl.magenta,
    }
}

fn hsl_channel_mut(grade: &mut ColorGradeParams, band: usize) -> &mut HslChannel {
    match band {
        0 => &mut grade.hsl.red,
        1 => &mut grade.hsl.orange,
        2 => &mut grade.hsl.yellow,
        3 => &mut grade.hsl.green,
        4 => &mut grade.hsl.aqua,
        5 => &mut grade.hsl.blue,
        6 => &mut grade.hsl.purple,
        _ => &mut grade.hsl.magenta,
    }
}

fn wheel_mut(grade: &mut ColorGradeParams, which: i32) -> &mut WheelGrade {
    match which {
        0 => &mut grade.lift,
        1 => &mut grade.gamma,
        2 => &mut grade.gain,
        _ => &mut grade.offset,
    }
}

fn curve_vec_mut<'a>(grade: &'a mut ColorGradeParams, key: &str) -> &'a mut Vec<CurvePoint> {
    match key {
        "curve_r" => &mut grade.curve_r,
        "curve_g" => &mut grade.curve_g,
        "curve_b" => &mut grade.curve_b,
        "hue_vs_hue" => &mut grade.hue_vs_hue,
        "hue_vs_sat" => &mut grade.hue_vs_sat,
        "hue_vs_luma" => &mut grade.hue_vs_luma,
        _ => &mut grade.curve_rgb,
    }
}

fn curve_vec<'a>(grade: &'a ColorGradeParams, key: &str) -> &'a [CurvePoint] {
    match key {
        "curve_r" => &grade.curve_r,
        "curve_g" => &grade.curve_g,
        "curve_b" => &grade.curve_b,
        "hue_vs_hue" => &grade.hue_vs_hue,
        "hue_vs_sat" => &grade.hue_vs_sat,
        "hue_vs_luma" => &grade.hue_vs_luma,
        _ => &grade.curve_rgb,
    }
}

fn sample_curve_points(pts: &[CurvePoint], x: f64, is_hue: bool) -> f64 {
    if pts.len() < 2 {
        return if is_hue { 0.5 } else { x };
    }
    if x <= pts[0].x {
        return pts[0].y;
    }
    if let Some(last) = pts.last()
        && x >= last.x
    {
        return last.y;
    }
    for pair in pts.windows(2) {
        let a = pair[0];
        let b = pair[1];
        if x <= b.x {
            let span = (b.x - a.x).max(1e-6);
            let t = ((x - a.x) / span).clamp(0.0, 1.0);
            let s = t * t * (3.0 - 2.0 * t);
            return (a.y + (b.y - a.y) * s).clamp(0.0, 1.0);
        }
    }
    pts.last().map_or(x, |p| p.y)
}

fn build_curve_svg(pts: &[CurvePoint], is_hue: bool) -> String {
    let mut path = String::new();
    for step in 0..=48 {
        let x = f64::from(step) / 48.0;
        let y = 1.0 - sample_curve_points(pts, x, is_hue).clamp(0.0, 1.0);
        let verb = if step == 0 { 'M' } else { 'L' };
        path.push_str(&format!("{verb} {x:.4} {y:.4} "));
    }
    path.trim_end().to_owned()
}

fn build_hist_svg(bins: &[f32]) -> String {
    if bins.len() < 2 {
        return String::new();
    }
    let last_idx = (bins.len() - 1) as f32;
    let mut path = String::from("M 0 100 ");
    for (i, &val) in bins.iter().enumerate() {
        let x = (i as f32 / last_idx) * 100.0;
        let y = (1.0 - val.clamp(0.0, 1.0)) * 100.0;
        path.push_str(&format!("L {x:.2} {y:.2} "));
    }
    path.push_str("L 100 100 Z");
    path
}

fn build_waveform_svg(scopes: &ColorScopes) -> String {
    let cols = scopes.waveform_cols.max(1) as usize;
    let rows = scopes.waveform_rows.max(1) as usize;
    let cw = 100.0 / cols as f32;
    let ch = 100.0 / rows as f32;
    let mut path = String::new();
    for c in 0..cols {
        for r in 0..rows {
            let idx = c * rows + r;
            let density = scopes.waveform.get(idx).copied().unwrap_or(0.0);
            if density > 0.08 {
                let x = c as f32 * cw;
                let y = (rows - 1 - r) as f32 * ch;
                let x2 = x + cw;
                let y2 = y + ch;
                path.push_str(&format!(
                    "M {x:.1} {y:.1} L {x2:.1} {y:.1} L {x2:.1} {y2:.1} L {x:.1} {y2:.1} Z "
                ));
            }
        }
    }
    path.trim_end().to_owned()
}

fn copy_asset_into_project(
    source: &Path,
    project_dir: &Path,
    prefix: &str,
    fallback_ext: &str,
) -> Result<PathBuf, String> {
    let ext = source
        .extension()
        .and_then(|e| e.to_str())
        .filter(|e| !e.is_empty() && e.len() <= 8)
        .unwrap_or(fallback_ext);
    let stamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_millis());
    let dir = project_dir.join("media").join("color");
    std::fs::create_dir_all(&dir)
        .map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    let dest = dir.join(format!("{prefix}_{stamp}.{ext}"));
    std::fs::copy(source, &dest)
        .map_err(|error| format!("could not copy {}: {error}", source.display()))?;
    Ok(dest)
}

impl Studio {
    /// Returns the active selected clip's `ColorGradeParams`, or neutral defaults.
    pub fn color_studio_grade(&self) -> ColorGradeParams {
        self.edit_targets()
            .first()
            .and_then(|id| self.clip(id))
            .map(ColorGradeParams::from_item)
            .unwrap_or_default()
    }

    fn apply_color_studio(&mut self, grade: &ColorGradeParams) {
        self.flush_commit();
        let targets = self.edit_targets();
        let mut commands = Vec::new();
        for id in targets {
            let (Some(item_id), Some(item)) = (doc_view::parse::<ItemId>(&id), self.clip(&id))
            else {
                continue;
            };
            commands.push(grade.set_grade_command(item_id, item));
        }
        if commands.is_empty() {
            return;
        }
        let command = if commands.len() == 1 {
            commands.remove(0)
        } else {
            Command::Batch { commands }
        };
        self.apply(command);
        if self.color_studio.scopes_shown {
            self.color_studio_refresh_scopes();
        }
    }

    /// Updates a single numeric Color Studio slider and applies it.
    pub fn color_studio_set_param(&mut self, key: &str, value: f32) {
        let mut grade = self.color_studio_grade();
        let v = f64::from(value);
        match key {
            "temperature" => grade.temperature = v.clamp(2000.0, 11000.0),
            "tint" => grade.tint = v.clamp(-100.0, 100.0),
            "exposure" => grade.exposure = v.clamp(-3.0, 3.0),
            "brightness" => grade.brightness = v.clamp(-100.0, 100.0),
            "contrast" => grade.contrast = v.clamp(-100.0, 100.0),
            "highlights" => grade.highlights = v.clamp(-100.0, 100.0),
            "shadows" => grade.shadows = v.clamp(-100.0, 100.0),
            "whites" => grade.whites = v.clamp(-100.0, 100.0),
            "blacks" => grade.blacks = v.clamp(-100.0, 100.0),
            "saturation" => grade.saturation = v.clamp(-100.0, 100.0),
            "vibrance" => grade.vibrance = v.clamp(-100.0, 100.0),
            "clarity" => grade.clarity = v.clamp(-100.0, 100.0),
            "dehaze" => grade.dehaze = v.clamp(-100.0, 100.0),
            "hsl_active_h" => {
                hsl_channel_mut(&mut grade, self.color_studio.hsl_band).hue =
                    v.clamp(-100.0, 100.0);
            }
            "hsl_active_s" => {
                hsl_channel_mut(&mut grade, self.color_studio.hsl_band).saturation =
                    v.clamp(-100.0, 100.0);
            }
            "hsl_active_l" => {
                hsl_channel_mut(&mut grade, self.color_studio.hsl_band).luminance =
                    v.clamp(-100.0, 100.0);
            }
            "faded_film" => grade.faded_film = v.clamp(0.0, 100.0),
            "sharpen" => grade.sharpen = v.clamp(0.0, 100.0),
            "vignette_amount" => grade.vignette_amount = v.clamp(-100.0, 100.0),
            "vignette_feather" => grade.vignette_feather = v.clamp(0.0, 100.0),
            "film_grain" => grade.film_grain = v.clamp(0.0, 100.0),
            "lut_strength" => grade.lut_strength = v.clamp(0.0, 100.0),
            "match_strength" => grade.match_strength = v.clamp(0.0, 1.0),
            "split_compare" => grade.split_compare = v.clamp(0.0, 1.0),
            _ => return,
        }
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_set_wheel(&mut self, which: i32, x: f32, y: f32) {
        let mut grade = self.color_studio_grade();
        let (r, g, b) = wheel_xy_to_rgb(f64::from(x), f64::from(y));
        let wheel = wheel_mut(&mut grade, which);
        wheel.r = r;
        wheel.g = g;
        wheel.b = b;
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_set_wheel_luma(&mut self, which: i32, luma: f32) {
        let mut grade = self.color_studio_grade();
        wheel_mut(&mut grade, which).luma = f64::from(luma).clamp(-1.0, 1.0);
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_set_skin_protect(&mut self, on: bool) {
        let mut grade = self.color_studio_grade();
        grade.skin_protect = on;
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_select_hsl(&mut self, band: i32) {
        self.color_studio.hsl_band = band.clamp(0, 7) as usize;
    }

    pub fn color_studio_reset_hsl(&mut self, band: i32) {
        let mut grade = self.color_studio_grade();
        *hsl_channel_mut(&mut grade, band.clamp(0, 7) as usize) = HslChannel::default();
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_curve_point(&mut self, key: &str, index: i32, x: f32, y: f32) {
        let mut grade = self.color_studio_grade();
        let is_hue = key.starts_with("hue_");
        let pts = curve_vec_mut(&mut grade, key);
        let cx = f64::from(x).clamp(0.0, 1.0);
        let cy = f64::from(y).clamp(0.0, 1.0);
        if index < 0 {
            if pts.len() < 2 {
                pts.clear();
                if is_hue {
                    pts.push(CurvePoint { x: 0.0, y: 0.5 });
                    pts.push(CurvePoint { x: 1.0, y: 0.5 });
                } else {
                    pts.push(CurvePoint { x: 0.0, y: 0.0 });
                    pts.push(CurvePoint { x: 1.0, y: 1.0 });
                }
            }
            if pts.len() < 7 {
                pts.push(CurvePoint { x: cx, y: cy });
                pts.sort_by(|a, b| a.x.total_cmp(&b.x));
            }
        } else if let Ok(idx) = usize::try_from(index)
            && idx < pts.len()
        {
            pts[idx] = CurvePoint { x: cx, y: cy };
            pts.sort_by(|a, b| a.x.total_cmp(&b.x));
        }
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_curve_remove(&mut self, key: &str, index: i32) {
        let mut grade = self.color_studio_grade();
        let pts = curve_vec_mut(&mut grade, key);
        if let Ok(idx) = usize::try_from(index)
            && idx < pts.len()
            && pts.len() > 2
        {
            pts.remove(idx);
            self.apply_color_studio(&grade);
        }
    }

    pub fn color_studio_reset_curve(&mut self, key: &str) {
        let mut grade = self.color_studio_grade();
        curve_vec_mut(&mut grade, key).clear();
        self.apply_color_studio(&grade);
    }

    /// Opens a native file dialog to pick a reference image and runs CPU Color Match.
    pub fn color_studio_pick_reference(&mut self) {
        let Some(session) = self.session.as_ref() else {
            return;
        };
        let project_dir = PathBuf::from(session.path());
        let title = t("colorStudio.pickRef");
        crate::host::after_dialog(
            move || {
                platform::pick_files(
                    &title,
                    Some(("Images", &["jpg", "jpeg", "png", "webp", "bmp"])),
                )
                .and_then(|files| files.into_iter().next())
            },
            move |studio, _, _, source| {
                match copy_asset_into_project(&source, &project_dir, "ref", "jpg") {
                    Ok(dest) => {
                        let mut grade = studio.color_studio_grade();
                        grade.ref_image_path = Some(dest.to_string_lossy().into_owned());
                        studio.apply_color_studio(&grade);
                        studio.color_studio_apply_match();
                    }
                    Err(error) => studio.notify(&error, true),
                }
            },
        );
    }

    /// Runs lightweight CPU Color Match analysis in the background and applies the grade.
    pub fn color_studio_apply_match(&mut self) {
        let grade = self.color_studio_grade();
        let Some(ref_path) = grade.ref_image_path.clone().filter(|p| !p.is_empty()) else {
            self.notify(&t("colorStudio.noReference"), true);
            return;
        };
        let Some((media_path, source_time)) = self.selected_media_sample() else {
            self.notify(&t("colorStudio.failed"), true);
            return;
        };
        let strength = grade.match_strength;
        let skin_protect = grade.skin_protect;
        let keep_split = grade.split_compare;
        let keep_lut = grade.lut_path.clone();
        let keep_lut_strength = grade.lut_strength;
        self.color_studio.busy = true;
        spawn_long(
            move || {
                color_studio::analyze_color_match(
                    &ref_path,
                    &media_path,
                    source_time,
                    strength,
                    skin_protect,
                )
            },
            move |studio, _, _, result| {
                studio.color_studio.busy = false;
                match result {
                    Ok(mut matched) => {
                        matched.split_compare = keep_split;
                        matched.lut_path = keep_lut;
                        matched.lut_strength = keep_lut_strength;
                        studio.apply_color_studio(&matched);
                        studio.notify(&t("colorStudio.matched"), false);
                    }
                    Err(error) => studio.notify(&error, true),
                }
            },
        );
    }

    /// Opens a native file dialog to pick a `.cube` 3D LUT and applies it.
    pub fn color_studio_pick_lut(&mut self) {
        let Some(session) = self.session.as_ref() else {
            return;
        };
        let project_dir = PathBuf::from(session.path());
        let title = t("colorStudio.pickLut");
        crate::host::after_dialog(
            move || {
                platform::pick_files(&title, Some(("3D LUT", &["cube"])))
                    .and_then(|files| files.into_iter().next())
            },
            move |studio, _, _, source| {
                match copy_asset_into_project(&source, &project_dir, "lut", "cube") {
                    Ok(dest) => {
                        let mut grade = studio.color_studio_grade();
                        grade.lut_path = Some(dest.to_string_lossy().into_owned());
                        grade.lut_strength = 100.0;
                        studio.apply_color_studio(&grade);
                    }
                    Err(error) => studio.notify(&error, true),
                }
            },
        );
    }

    pub fn color_studio_clear_lut(&mut self) {
        let mut grade = self.color_studio_grade();
        grade.lut_path = None;
        self.apply_color_studio(&grade);
    }

    pub fn color_studio_toggle_scopes(&mut self) {
        self.color_studio.scopes_shown = !self.color_studio.scopes_shown;
        if self.color_studio.scopes_shown {
            self.color_studio_refresh_scopes();
        }
    }

    pub fn color_studio_set_scope_mode(&mut self, mode: i32) {
        self.color_studio.scopes_mode = if mode == 1 { 1 } else { 0 };
    }

    pub fn color_studio_refresh_scopes(&mut self) {
        let Some((media_path, source_time)) = self.selected_media_sample() else {
            return;
        };
        let grade = self.color_studio_grade();
        spawn_long(
            move || color_studio::compute_color_scopes(&media_path, source_time, Some(&grade)),
            |studio, _, _, result| {
                if let Ok(scopes) = result {
                    studio.color_studio.scopes = Some(scopes);
                }
            },
        );
    }

    pub fn color_studio_save_preset(&mut self, name: &str) {
        let clean = name.trim();
        if clean.is_empty() {
            return;
        }
        let grade = self.color_studio_grade();
        match color_studio::save_color_preset(&self.host.dirs.data, clean, &grade) {
            Ok(saved) => {
                self.color_studio.presets = color_studio::list_color_presets(&self.host.dirs.data);
                self.notify(&tf("colorStudio.presetSaved", &[&saved.name]), false);
            }
            Err(error) => self.notify(&error, true),
        }
    }

    pub fn color_studio_apply_preset(&mut self, name: &str) {
        match color_studio::load_color_preset(&self.host.dirs.data, name) {
            Ok(preset) => self.apply_color_studio(&preset.params),
            Err(error) => self.notify(&error, true),
        }
    }

    pub fn color_studio_delete_preset(&mut self, name: &str) {
        if let Err(error) = color_studio::delete_color_preset(&self.host.dirs.data, name) {
            self.notify(&error, true);
            return;
        }
        self.color_studio.presets = color_studio::list_color_presets(&self.host.dirs.data);
    }

    pub fn color_studio_reset_all(&mut self) {
        self.apply_color_studio(&ColorGradeParams::default());
    }

    fn selected_media_sample(&self) -> Option<(String, f64)> {
        let item = self.edit_targets().first().and_then(|id| self.clip(id))?;
        let media = doc_view::media_of(self.doc(), item)?;
        let sec = doc_view::source_second(item, self.playhead);
        Some((media.path.clone(), sec))
    }

    /// Publishes Color Studio state, wheels, curves, scopes, and presets to Slint.
    pub(super) fn publish_color_studio(&self, app: &App) {
        let global = app.global::<ColorStudio>();
        let grade = self.color_studio_grade();
        let active_hsl = hsl_channel(&grade, self.color_studio.hsl_band);

        let ref_name = grade
            .ref_image_path
            .as_deref()
            .and_then(|p| Path::new(p).file_name().and_then(|s| s.to_str()))
            .unwrap_or_default()
            .to_owned();
        let lut_name = grade
            .lut_path
            .as_deref()
            .and_then(|p| Path::new(p).file_name().and_then(|s| s.to_str()))
            .unwrap_or_default()
            .to_owned();

        global.set_state(ColorStudioState {
            temperature: grade.temperature as f32,
            tint: grade.tint as f32,
            exposure: grade.exposure as f32,
            contrast: grade.contrast as f32,
            highlights: grade.highlights as f32,
            shadows: grade.shadows as f32,
            whites: grade.whites as f32,
            blacks: grade.blacks as f32,
            saturation: grade.saturation as f32,
            vibrance: grade.vibrance as f32,
            clarity: grade.clarity as f32,
            dehaze: grade.dehaze as f32,
            hsl_band: self.color_studio.hsl_band as i32,
            hsl_hue: active_hsl.hue as f32,
            hsl_sat: active_hsl.saturation as f32,
            hsl_luma: active_hsl.luminance as f32,
            faded_film: grade.faded_film as f32,
            sharpen: grade.sharpen as f32,
            vignette_amount: grade.vignette_amount as f32,
            vignette_feather: grade.vignette_feather as f32,
            film_grain: grade.film_grain as f32,
            lut_name: lut_name.into(),
            lut_strength: grade.lut_strength as f32,
            ref_name: ref_name.into(),
            match_strength: (grade.match_strength * 100.0) as f32,
            skin_protect: grade.skin_protect,
            split_compare: grade.split_compare as f32,
            busy: self.color_studio.busy,
        });

        let make_wheel = |key: &str, label: String, w: WheelGrade| -> WheelData {
            let (x, y) = rgb_to_wheel_xy(w.r, w.g, w.b);
            WheelData {
                entry: -1,
                key: key.into(),
                label: label.into(),
                group: SharedString::default(),
                x,
                y,
                master: w.luma as f32,
                min: -1.0,
                max: 1.0,
                default_value: 0.0,
                keyable: false,
                keyed: false,
                here: false,
                prev: false,
                next: false,
            }
        };
        let wheels = vec![
            make_wheel("lift", t("colorStudio.wheelLift"), grade.lift),
            make_wheel("gamma", t("colorStudio.wheelGamma"), grade.gamma),
            make_wheel("gain", t("colorStudio.wheelGain"), grade.gain),
            make_wheel("offset", t("colorStudio.wheelOffset"), grade.offset),
        ];
        global.set_wheels(ModelRc::from(Rc::new(VecModel::from(wheels))));

        let curves: Vec<CurveData> = CURVE_KEYS
            .iter()
            .map(|&(key, label, is_hue)| {
                let raw = curve_vec(&grade, key);
                let points: Vec<CurvePointData> = raw
                    .iter()
                    .enumerate()
                    .map(|(i, pt)| CurvePointData {
                        index: i as i32,
                        x: pt.x as f32,
                        y: pt.y as f32,
                    })
                    .collect();
                CurveData {
                    entry: -1,
                    key: key.into(),
                    label: label.into(),
                    group: SharedString::default(),
                    points: ModelRc::from(Rc::new(VecModel::from(points))),
                    path: build_curve_svg(raw, is_hue).into(),
                }
            })
            .collect();
        global.set_curves(ModelRc::from(Rc::new(VecModel::from(curves))));

        let scopes_state = match self.color_studio.scopes.as_ref() {
            Some(s) => ColorScopesState {
                shown: self.color_studio.scopes_shown,
                mode: self.color_studio.scopes_mode,
                hist_r: build_hist_svg(&s.hist_r).into(),
                hist_g: build_hist_svg(&s.hist_g).into(),
                hist_b: build_hist_svg(&s.hist_b).into(),
                hist_luma: build_hist_svg(&s.hist_luma).into(),
                waveform: build_waveform_svg(s).into(),
            },
            None => ColorScopesState {
                shown: self.color_studio.scopes_shown,
                mode: self.color_studio.scopes_mode,
                hist_r: SharedString::default(),
                hist_g: SharedString::default(),
                hist_b: SharedString::default(),
                hist_luma: SharedString::default(),
                waveform: SharedString::default(),
            },
        };
        global.set_scopes(scopes_state);

        let preset_names: Vec<SharedString> = self
            .color_studio
            .presets
            .iter()
            .map(|p| SharedString::from(p.name.as_str()))
            .collect();
        global.set_presets(ModelRc::from(Rc::new(VecModel::from(preset_names))));
    }
}
