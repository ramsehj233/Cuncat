// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Midnight Blue: deep cobalt-indigo shadows, cool silver highlights and dramatic night contrast.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 8800.0, a));
    out = saturation(out, 1.0 - 0.18 * a);
    out = hsl_band(out, 225.0, 55.0, 6.0 * a, 1.0 + 0.32 * a, 0.95);
    out = split_tone(out, vec3<f32>(-0.05, -0.01, 0.11), vec3<f32>(-0.01, 0.02, 0.05), 0.88 * a);
    out = film_curve(out, 0.34 * a, 0.24 * a);
    out = contrast(out, 1.0 + 0.18 * a);
    out = vignette(out, uv, 0.28 * a);
    return vec4<f32>(out, c.a);
}
