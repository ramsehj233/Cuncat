// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Jernih HD: crisp clear daylight clarity with natural skin tone protection and bright clean highlights.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    let sk = skin_mask(c.rgb);
    var out = white_balance(c.rgb, mix(6500.0, 6850.0, a));
    out = contrast(out, 1.0 + 0.14 * a);
    out = s_curve(out, 0.18 * a);
    out = vibrance(out, 0.28 * a * (1.0 - sk * 0.45));
    out = hsl_band(out, 205.0, 48.0, -4.0 * a, 1.0 + 0.20 * a, 1.0 + 0.03 * a);
    out = lift_gamma_gain(out, vec3<f32>(0.0), vec3<f32>(1.0 + 0.04 * a), vec3<f32>(1.0 + 0.05 * a));
    return vec4<f32>(out, c.a);
}
