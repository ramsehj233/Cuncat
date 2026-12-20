// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = hsl_band(c.rgb, 195.0, 50.0, -8.0 * a, 1.0 + 0.38 * a, 1.0);
    out = hsl_band(out, 28.0, 38.0, 3.0 * a, 1.0 + 0.15 * a, 1.0 + 0.05 * a);
    out = split_tone(out, vec3<f32>(-0.04, 0.04, 0.07), vec3<f32>(0.07, 0.03, -0.02), 0.85 * a);
    out = film_curve(out, 0.18 * a, 0.25 * a);
    out = fade(out, 0.04 * a);
    return vec4<f32>(out, c.a);
}
