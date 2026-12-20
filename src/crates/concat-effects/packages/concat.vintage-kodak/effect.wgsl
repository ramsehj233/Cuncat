// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 7400.0, a));
    out = hsl_band(out, 45.0, 45.0, -4.0 * a, 1.0 + 0.28 * a, 1.0 + 0.04 * a);
    out = hsl_band(out, 210.0, 50.0, -10.0 * a, 1.0 - 0.15 * a, 0.96);
    out = split_tone(out, vec3<f32>(0.02, 0.03, 0.01), vec3<f32>(0.08, 0.05, -0.03), 0.8 * a);
    out = film_curve(out, 0.26 * a, 0.30 * a);
    out = out + grain_at(uv, 0.035 * a);
    return vec4<f32>(out, c.a);
}
