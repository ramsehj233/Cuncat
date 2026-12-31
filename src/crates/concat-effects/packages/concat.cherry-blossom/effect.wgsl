// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Sakura Pink: pastel cherry blossom highlights, airy bright shadows and soft luminous portrait tone.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 6250.0, a));
    out = lift_gamma_gain(out, vec3<f32>(0.025 * a, 0.015 * a, 0.025 * a), vec3<f32>(1.0 + 0.07 * a), vec3<f32>(1.02));
    out = hsl_band(out, 340.0, 45.0, 4.0 * a, 1.0 + 0.26 * a, 1.0 + 0.05 * a);
    out = split_tone(out, vec3<f32>(0.03, 0.01, 0.04), vec3<f32>(0.09, 0.04, 0.07), 0.72 * a);
    out = contrast(out, 1.0 - 0.08 * a);
    out = matte(out, 0.04 * a, 1.0);
    return vec4<f32>(out, c.a);
}
