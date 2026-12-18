// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { amount: f32, contrast: f32 }

// Orange Green: vibrant sunset orange highlights and deep forest emerald shadows.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    let k = params.contrast / 100.0;
    var out = hsl_band(c.rgb, 55.0, 40.0, -22.0 * a, 1.0 + 0.18 * a, 1.0);
    out = hsl_band(out, 130.0, 55.0, 14.0 * a, 1.0 + 0.22 * a, 0.92);
    out = split_tone(out, vec3<f32>(-0.07, 0.06, 0.01), vec3<f32>(0.12, 0.04, -0.09), 0.85 * a);
    out = film_curve(out, 0.24 * k, 0.22 * k);
    out = contrast(out, 1.0 + 0.14 * k);
    return vec4<f32>(out, c.a);
}
