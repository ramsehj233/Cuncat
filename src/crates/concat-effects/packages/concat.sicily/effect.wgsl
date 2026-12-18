// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { warmth: f32, fade: f32 }

// Sicily: warm Mediterranean sunshine, olive foliage, turquoise sea, creamy blacks.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let w = params.warmth / 100.0;
    let f = params.fade / 100.0;
    var out = white_balance(c.rgb, 6500.0 - 1150.0 * w);
    out = hsl_band(out, 115.0, 45.0, -18.0 * w, 1.0 - 0.22 * w, 0.96);
    out = hsl_band(out, 210.0, 45.0, -12.0 * w, 1.0 + 0.14 * w, 0.98);
    out = split_tone(out, vec3<f32>(0.02, 0.01, -0.02), vec3<f32>(0.08, 0.05, -0.05), 0.75 * w);
    out = film_curve(out, 0.14 * w, 0.22 * w);
    out = matte(out, 0.05 * f, 1.0 - 0.03 * f);
    return vec4<f32>(out, c.a);
}
