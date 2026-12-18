// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Black Forest: deep pine emerald greens and moody woodland shadows.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = hsl_band(c.rgb, 115.0, 55.0, 18.0, 0.92, 0.82);
    out = hsl_band(out, 55.0, 35.0, -14.0, 0.80, 0.92);
    out = lift_gamma_gain(out, vec3<f32>(-0.02, 0.0, -0.01), vec3<f32>(0.90), vec3<f32>(0.96));
    out = split_tone(out, vec3<f32>(-0.04, 0.03, 0.01), vec3<f32>(0.02, 0.02, -0.01), 0.75);
    out = film_curve(out, 0.30, 0.20);
    return vec4<f32>(out, c.a);
}
