// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Portra: warm natural portrait film stock.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = white_balance(c.rgb, 5900.0);
    out = hsl_band(out, 115.0, 45.0, -10.0, 0.85, 1.02);
    out = split_tone(out, vec3<f32>(0.01, 0.02, 0.02), vec3<f32>(0.06, 0.04, -0.02), 0.65);
    out = film_curve(out, 0.12, 0.28);
    out = matte(out, 0.03, 0.99);
    return vec4<f32>(out, c.a);
}
