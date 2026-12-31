// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Rosewood: dusty rose-mahogany aesthetic with warm vintage shadows and gentle matte softness.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5850.0, a));
    out = saturation(out, 1.0 - 0.15 * a);
    out = hsl_band(out, 350.0, 45.0, 6.0 * a, 1.0 + 0.25 * a, 1.0 + 0.02 * a);
    out = hsl_band(out, 120.0, 55.0, -16.0 * a, 1.0 - 0.35 * a, 0.94);
    out = split_tone(out, vec3<f32>(0.05, 0.01, 0.03), vec3<f32>(0.08, 0.035, 0.045), 0.78 * a);
    out = matte(out, 0.05 * a, 1.0 - 0.03 * a);
    out = film_curve(out, 0.20 * a, 0.24 * a);
    return vec4<f32>(out, c.a);
}
