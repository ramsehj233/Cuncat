// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Tokyo: midnight cyan shadows and neon magenta city glow.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = white_balance(c.rgb, 7600.0);
    out = split_tone(out, vec3<f32>(-0.07, 0.02, 0.11), vec3<f32>(0.10, -0.02, 0.09), 0.85);
    out = film_curve(out, 0.30, 0.18);
    out = vibrance(out, 0.25);
    out = contrast(out, 1.16);
    return vec4<f32>(out, c.a);
}
