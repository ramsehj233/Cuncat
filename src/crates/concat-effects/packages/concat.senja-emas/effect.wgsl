// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Senja Emas: dramatic golden hour dusk with peach-amber highlights and warm twilight shadows.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 4750.0, a));
    out = hsl_band(out, 24.0, 45.0, -4.0 * a, 1.0 + 0.30 * a, 1.0 + 0.05 * a);
    out = hsl_band(out, 220.0, 50.0, 12.0 * a, 1.0 - 0.12 * a, 0.93);
    out = split_tone(out, vec3<f32>(0.05, 0.0, 0.04), vec3<f32>(0.12, 0.055, -0.05), 0.85 * a);
    out = film_curve(out, 0.24 * a, 0.26 * a);
    out = vignette(out, uv, 0.22 * a);
    return vec4<f32>(out, c.a);
}
