// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = hsl_band(c.rgb, 115.0, 55.0, 16.0 * a, 1.0 + 0.18 * a, 0.84);
    out = hsl_band(out, 55.0, 40.0, -14.0 * a, 1.0 - 0.25 * a, 0.92);
    out = split_tone(out, vec3<f32>(-0.03, 0.04, 0.02), vec3<f32>(0.04, 0.03, -0.01), 0.8 * a);
    out = film_curve(out, 0.32 * a, 0.22 * a);
    out = vignette(out, uv, 0.30 * a);
    return vec4<f32>(out, c.a);
}
