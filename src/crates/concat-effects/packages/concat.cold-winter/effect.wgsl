// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5000.0, a));
    out = saturation(out, 1.0 - 0.22 * a);
    out = hsl_band(out, 215.0, 55.0, 4.0 * a, 1.0 + 0.32 * a, 1.0 + 0.04 * a);
    out = split_tone(out, vec3<f32>(-0.04, 0.01, 0.09), vec3<f32>(-0.01, 0.02, 0.05), 0.82 * a);
    out = contrast(out, 1.0 + 0.14 * a);
    return vec4<f32>(out, c.a);
}
