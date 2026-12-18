// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Dark Academia: antique mahogany shadows and muted gold tones.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = saturation(c.rgb, 0.68);
    out = white_balance(out, 5400.0);
    out = lift_gamma_gain(out, vec3<f32>(0.01, -0.01, -0.03), vec3<f32>(0.92), vec3<f32>(0.96));
    out = split_tone(out, vec3<f32>(0.06, 0.02, -0.04), vec3<f32>(0.07, 0.05, -0.03), 0.75);
    out = film_curve(out, 0.26, 0.22);
    out = vignette(out, uv, 0.30);
    return vec4<f32>(out, c.a);
}
