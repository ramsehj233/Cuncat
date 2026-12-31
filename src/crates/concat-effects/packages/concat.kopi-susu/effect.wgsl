// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Kopi Susu: soft cafe latte aesthetic with creamy highlights and gentle mocha lift.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5600.0, a));
    out = saturation(out, 1.0 - 0.22 * a);
    out = hsl_band(out, 120.0, 55.0, -18.0 * a, 1.0 - 0.35 * a, 0.97);
    out = split_tone(out, vec3<f32>(0.06, 0.04, 0.02), vec3<f32>(0.07, 0.055, 0.03), 0.80 * a);
    out = contrast(out, 1.0 - 0.12 * a);
    out = matte(out, 0.07 * a, 1.0 - 0.03 * a);
    return vec4<f32>(out, c.a);
}
