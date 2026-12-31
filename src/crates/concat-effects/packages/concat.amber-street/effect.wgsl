// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Amber Street: neon tungsten street highlights paired with deep cinema cyan-teal shadows.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5600.0, a));
    out = hsl_band(out, 35.0, 40.0, -5.0 * a, 1.0 + 0.30 * a, 1.0 + 0.06 * a);
    out = hsl_band(out, 175.0, 55.0, 8.0 * a, 1.0 + 0.26 * a, 0.94);
    out = split_tone(out, vec3<f32>(-0.07, 0.035, 0.075), vec3<f32>(0.13, 0.065, -0.07), 0.90 * a);
    out = film_curve(out, 0.32 * a, 0.26 * a);
    out = contrast(out, 1.0 + 0.16 * a);
    out = vignette(out, uv, 0.26 * a);
    return vec4<f32>(out, c.a);
}
