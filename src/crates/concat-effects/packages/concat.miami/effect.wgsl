// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Miami: coastal coral warmth and electric aqua blues.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = hsl_band(c.rgb, 210.0, 50.0, -24.0, 1.32, 1.02);
    out = hsl_band(out, 15.0, 35.0, -8.0, 1.24, 1.04);
    out = split_tone(out, vec3<f32>(-0.05, 0.04, 0.08), vec3<f32>(0.09, 0.02, 0.05), 0.65);
    out = vibrance(out, 0.28);
    out = s_curve(out, 0.18);
    return vec4<f32>(out, c.a);
}
