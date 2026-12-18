// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { depth: f32, contrast: f32 }

// Low Exposure: moody dark underexposed tone with soft rolled highlights.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let d = params.depth / 100.0;
    let k = params.contrast / 100.0;
    var out = lift_gamma_gain(
        c.rgb,
        vec3<f32>(-0.04 * d, -0.03 * d, -0.02 * d),
        vec3<f32>(1.0 - 0.26 * d),
        vec3<f32>(1.0 - 0.18 * d)
    );
    out = film_curve(out, 0.25 * k, 0.35 * d);
    out = saturation(out, 1.0 - 0.14 * d);
    out = split_tone(out, vec3<f32>(-0.02, 0.0, 0.04), vec3<f32>(0.02, 0.01, -0.01), 0.5 * d);
    out = vignette(out, uv, 0.28 * d);
    return vec4<f32>(out, c.a);
}
