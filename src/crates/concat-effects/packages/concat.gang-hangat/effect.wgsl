// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Gang Hangat: CapCut-style warm amber alleyway grade with rich bronze shadows and soft matte rolloff.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    let keep = 1.0 - skin_mask(c.rgb) * 0.20;
    var out = white_balance(c.rgb, mix(6500.0, 5050.0, a));
    out = hsl_band(out, 32.0, 42.0, -4.0 * a, 1.0 + 0.16 * a, 1.0 + 0.04 * a);
    out = hsl_band(out, 118.0, 55.0, -24.0 * a, 1.0 - 0.36 * a, 0.94);
    out = hsl_band(out, 215.0, 50.0, -14.0 * a, 1.0 - 0.24 * a, 0.95);
    out = split_tone(out, vec3<f32>(0.05, 0.02, -0.03), vec3<f32>(0.10, 0.05, -0.05), 0.85 * a * keep);
    out = tint_midtones(out, vec3<f32>(0.04, 0.015, -0.025), 0.70 * a);
    out = film_curve(out, 0.26 * a, 0.30 * a);
    out = matte(out, 0.045 * a, 1.0 - 0.025 * a);
    out = vignette(out, uv, 0.20 * a);
    return vec4<f32>(out, c.a);
}
