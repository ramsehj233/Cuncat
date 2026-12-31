// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Misty Teal: cool cinematic teal-emerald grade with misty lifted shadows and skin protection.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    let keep = 1.0 - skin_mask(c.rgb) * 0.45;
    var out = white_balance(c.rgb, mix(6500.0, 7700.0, a * keep));
    out = hsl_band(out, 130.0, 55.0, 26.0 * a, 1.0 - 0.15 * a, 0.94);
    out = hsl_band(out, 210.0, 50.0, -16.0 * a, 1.0 + 0.14 * a, 0.96);
    out = split_tone(out, vec3<f32>(-0.04, 0.035, 0.055), vec3<f32>(0.02, 0.04, 0.035), 0.85 * a);
    out = matte(out, 0.045 * a, 1.0 - 0.025 * a);
    out = film_curve(out, 0.22 * a, 0.26 * a);
    return vec4<f32>(out, c.a);
}
