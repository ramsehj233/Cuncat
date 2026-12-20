// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = contrast(c.rgb, 1.0 + 0.22 * a);
    out = hsl_band(out, 115.0, 55.0, 18.0 * a, 1.0 - 0.32 * a, 0.94);
    out = hsl_band(out, 28.0, 35.0, 2.0 * a, 1.0 + 0.22 * a, 1.02);
    out = split_tone(out, vec3<f32>(-0.05, 0.02, 0.07), vec3<f32>(0.08, 0.04, -0.03), 0.9 * a);
    out = film_curve(out, 0.30 * a, 0.28 * a);
    out = vignette(out, uv, 0.26 * a);
    return vec4<f32>(out, c.a);
}
