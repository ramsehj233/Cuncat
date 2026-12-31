// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Sunkissed: sun-warmed golden skin glow with teal-azure skies and luminous highlights.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5350.0, a));
    out = hsl_band(out, 25.0, 40.0, -2.0 * a, 1.0 + 0.24 * a, 1.0 + 0.05 * a);
    out = hsl_band(out, 205.0, 45.0, -14.0 * a, 1.0 + 0.22 * a, 1.0 + 0.02 * a);
    out = split_tone(out, vec3<f32>(0.03, 0.01, -0.01), vec3<f32>(0.10, 0.06, -0.02), 0.78 * a);
    out = vibrance(out, 0.20 * a);
    out = film_curve(out, 0.14 * a, 0.22 * a);
    return vec4<f32>(out, c.a);
}
