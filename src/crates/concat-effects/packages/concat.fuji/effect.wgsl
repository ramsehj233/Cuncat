// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { amount: f32, fade: f32 }

// Fuji: classic Pro 400H / Classic Negative emerald greens, cool shadows, soft skin.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    let f = params.fade / 100.0;
    let skin = skin_mask(c.rgb);
    var out = hsl_band(c.rgb, 120.0, 50.0, 16.0 * a, 1.0 + 0.12 * a, 0.96);
    out = hsl_band(out, 215.0, 45.0, -10.0 * a, 1.0 + 0.10 * a, 0.98);
    out = split_tone(out, vec3<f32>(-0.04, 0.03, 0.05), vec3<f32>(0.05, 0.04, -0.02), 0.70 * a * (1.0 - skin * 0.35));
    out = film_curve(out, 0.18 * a, 0.24 * a);
    out = vibrance(out, 0.12 * a);
    out = matte(out, 0.04 * f, 1.0 - 0.02 * f);
    return vec4<f32>(out, c.a);
}
