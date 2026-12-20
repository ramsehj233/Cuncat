// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5600.0, a));
    out = hsl_band(out, 210.0, 55.0, -6.0 * a, 1.0 + 0.42 * a, 1.0 + 0.06 * a);
    out = hsl_band(out, 180.0, 45.0, 8.0 * a, 1.0 + 0.28 * a, 1.04);
    out = vibrance(out, 0.25 * a);
    out = s_curve(out, 0.22 * a);
    out = split_tone(out, vec3<f32>(-0.02, 0.01, 0.05), vec3<f32>(0.02, 0.03, 0.05), 0.65 * a);
    return vec4<f32>(out, c.a);
}
