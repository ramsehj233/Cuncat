// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Mocha Film: deep roasted coffee shadows, warm ivory highlights and fine 35mm analog grain.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5450.0, a));
    out = saturation(out, 1.0 - 0.24 * a);
    out = split_tone(out, vec3<f32>(0.055, 0.025, 0.0), vec3<f32>(0.075, 0.05, 0.015), 0.82 * a);
    out = film_curve(out, 0.30 * a, 0.28 * a);
    out = matte(out, 0.05 * a, 1.0 - 0.03 * a);
    out = out + grain_at(uv, 0.03 * a);
    out = vignette(out, uv, 0.20 * a);
    return vec4<f32>(out, c.a);
}
