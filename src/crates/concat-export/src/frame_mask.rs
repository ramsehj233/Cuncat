// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

//! Global project-level rounded frame mask (`projectFrameMask`).
//!
//! Persisted as a forward-compatible residual field on a [`Sequence`] so it
//! round-trips cleanly through `project.concat` and `.cuncat` bundles, and
//! applied once at the very end of compositing via the branchless
//! `concat.project-frame-mask` SDF Rounded Box WGSL shader.

use std::collections::BTreeMap;

use concat_doc::model::{Raw, Sequence};
use concat_effects::AppliedFilter;
use serde::{Deserialize, Serialize};

/// Sequence residual key storing the serialized [`ProjectFrameMask`].
pub const RESIDUAL_KEY: &str = "projectFrameMask";

/// Built-in WGSL shader package id rendering the global rounded frame mask.
pub const PACKAGE_ID: &str = "concat.project-frame-mask";

/// Global rounded rectangle frame mask applied to the entire output canvas.
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectFrameMask {
    /// Whether the global rounded frame mask is active.
    #[serde(default)]
    pub enabled: bool,
    /// Corner radius as a fraction of the shortest half-side (`0.0..=1.0`).
    #[serde(default = "default_corner_radius")]
    pub corner_radius: f32,
    /// Margin/inset from screen edge as a fraction of the shortest side (`0.0..=0.45`).
    #[serde(default)]
    pub inset: f32,
    /// Edge softness/feather (`0.0..=0.25`).
    #[serde(default)]
    pub feather: f32,
    /// Optional inner border stroke width (`0.0..=0.05`).
    #[serde(default)]
    pub border_width: f32,
    /// Border stroke colour as hex `#rrggbb` or `#rrggbbaa`.
    #[serde(default = "default_border_color")]
    pub border_color: String,
    /// Outside background colour as hex `#rrggbb` or `#rrggbbaa` (`#00000000` for transparent).
    #[serde(default = "default_bg_color")]
    pub bg_color: String,
}

fn default_corner_radius() -> f32 {
    0.14
}

fn default_border_color() -> String {
    "#ffffff".to_owned()
}

fn default_bg_color() -> String {
    "#000000".to_owned()
}

impl Default for ProjectFrameMask {
    fn default() -> Self {
        Self {
            enabled: false,
            corner_radius: default_corner_radius(),
            inset: 0.0,
            feather: 0.0,
            border_width: 0.0,
            border_color: default_border_color(),
            bg_color: default_bg_color(),
        }
    }
}

impl ProjectFrameMask {
    /// Clamps every numeric knob into its safe GPU shader range.
    pub fn sanitized(&self) -> Self {
        let clamp_f = |v: f32, lo: f32, hi: f32, fb: f32| {
            if v.is_finite() {
                v.clamp(lo, hi)
            } else {
                fb
            }
        };
        Self {
            enabled: self.enabled,
            corner_radius: clamp_f(self.corner_radius, 0.0, 1.0, 0.14),
            inset: clamp_f(self.inset, 0.0, 0.45, 0.0),
            feather: clamp_f(self.feather, 0.0, 0.25, 0.0),
            border_width: clamp_f(self.border_width, 0.0, 0.05, 0.0),
            border_color: if self.border_color.trim().is_empty() {
                default_border_color()
            } else {
                self.border_color.trim().to_owned()
            },
            bg_color: if self.bg_color.trim().is_empty() {
                default_bg_color()
            } else {
                self.bg_color.trim().to_owned()
            },
        }
    }

    /// Encodes as a [`Raw`] JSON residual for `Sequence::residual`, or `None` when disabled.
    pub fn to_raw(&self) -> Option<Raw> {
        let clean = self.sanitized();
        if !clean.enabled {
            return None;
        }
        serde_json::to_string(&clean).ok().map(Raw)
    }

    /// Converts into the [`AppliedFilter`] run at the end of compositing.
    pub fn to_applied_filter(&self) -> AppliedFilter {
        let clean = self.sanitized();
        let bg = parse_hex_rgba(&clean.bg_color, [0.0, 0.0, 0.0, 1.0]);
        let border = parse_hex_rgba(&clean.border_color, [1.0, 1.0, 1.0, 0.85]);
        let mut params = BTreeMap::new();
        params.insert("corner_radius".to_owned(), f64::from(clean.corner_radius));
        params.insert("inset".to_owned(), f64::from(clean.inset));
        params.insert("feather".to_owned(), f64::from(clean.feather));
        params.insert("border_width".to_owned(), f64::from(clean.border_width));
        params.insert("border_r".to_owned(), border[0]);
        params.insert("border_g".to_owned(), border[1]);
        params.insert("border_b".to_owned(), border[2]);
        params.insert("border_a".to_owned(), border[3]);
        params.insert("bg_r".to_owned(), bg[0]);
        params.insert("bg_g".to_owned(), bg[1]);
        params.insert("bg_b".to_owned(), bg[2]);
        params.insert("bg_a".to_owned(), bg[3]);
        AppliedFilter {
            id: PACKAGE_ID.to_owned(),
            enabled: clean.enabled,
            params,
            keys: BTreeMap::new(),
            lut: None,
        }
    }
}

/// Reads the global [`ProjectFrameMask`] from a [`Sequence`]'s residual fields.
pub fn read_from_sequence(seq: &Sequence) -> ProjectFrameMask {
    seq.residual
        .fields
        .iter()
        .find(|(k, _)| k == RESIDUAL_KEY)
        .and_then(|(_, raw)| serde_json::from_str::<ProjectFrameMask>(raw.as_str()).ok())
        .map(|m| m.sanitized())
        .unwrap_or_default()
}

/// Safely parses `#rrggbb` or `#rrggbbaa` into `[r, g, b, a]` in `0.0..=1.0`.
fn parse_hex_rgba(hex: &str, fallback: [f64; 4]) -> [f64; 4] {
    let trimmed = hex.trim();
    if trimmed.eq_ignore_ascii_case("transparent") {
        return [0.0, 0.0, 0.0, 0.0];
    }
    let Some(s) = trimmed.strip_prefix('#') else {
        return fallback;
    };
    if !s.is_ascii() || (s.len() != 6 && s.len() != 8) {
        return fallback;
    }
    let byte = |at: usize| u8::from_str_radix(&s[at..at + 2], 16).ok();
    let (Some(r), Some(g), Some(b)) = (byte(0), byte(2), byte(4)) else {
        return fallback;
    };
    let a = if s.len() == 8 {
        match byte(6) {
            Some(v) => v,
            None => return fallback,
        }
    } else {
        255
    };
    [
        f64::from(r) / 255.0,
        f64::from(g) / 255.0,
        f64::from(b) / 255.0,
        f64::from(a) / 255.0,
    ]
}
