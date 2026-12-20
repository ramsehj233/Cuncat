// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = contrast(c.rgb, 1.0 + 0.28 * a);
    out = hsl_band(out, 315.0, 55.0, 6.0 * a, 1.0 + 0.55 * a, 1.0 + 0.06 * a);
    out = hsl_band(out, 190.0, 55.0, -5.0 * a, 1.0 + 0.55 * a, 1.0 + 0.05 * a);
    out = split_tone(out, vec3<f32>(-0.03, 0.04, 0.11), vec3<f32>(0.10, -0.02, 0.09), 0.9 * a);
    out = vibrance(out, 0.32 * a);
    out = vignette(out, uv, 0.25 * a);
    return vec4<f32>(out, c.a);
}
