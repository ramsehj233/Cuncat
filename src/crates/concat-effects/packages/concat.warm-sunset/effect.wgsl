// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 8200.0, a));
    out = hsl_band(out, 22.0, 45.0, -5.0 * a, 1.0 + 0.36 * a, 1.0 + 0.04 * a);
    out = split_tone(out, vec3<f32>(0.05, -0.01, 0.04), vec3<f32>(0.11, 0.04, -0.04), 0.85 * a);
    out = s_curve(out, 0.18 * a);
    out = vignette(out, uv, 0.22 * a);
    return vec4<f32>(out, c.a);
}
