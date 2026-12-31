// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5200.0, a));
    out = hsl_band(out, 32.0, 40.0, 4.0 * a, 1.0 + 0.18 * a, 1.0 + 0.04 * a);
    out = hsl_band(out, 120.0, 55.0, -18.0 * a, 1.0 - 0.35 * a, 0.96);
    out = split_tone(out, vec3<f32>(0.05, 0.02, -0.02), vec3<f32>(0.07, 0.04, -0.01), 0.78 * a);
    out = matte(out, 0.04 * a, 1.0 - 0.02 * a);
    out = film_curve(out, 0.24 * a, 0.28 * a);
    return vec4<f32>(out, c.a);
}
