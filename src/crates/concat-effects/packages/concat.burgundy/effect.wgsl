// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Burgundy: rich wine-red shadows and warm editorial contrast.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = saturation(c.rgb, 0.86);
    out = hsl_band(out, 355.0, 35.0, -6.0, 1.35, 0.96);
    out = split_tone(out, vec3<f32>(0.09, -0.04, 0.01), vec3<f32>(0.05, 0.02, -0.04), 0.80);
    out = film_curve(out, 0.28, 0.20);
    out = contrast(out, 1.12);
    return vec4<f32>(out, c.a);
}
