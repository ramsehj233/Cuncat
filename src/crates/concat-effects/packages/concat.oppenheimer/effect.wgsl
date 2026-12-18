// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { amber: f32, contrast: f32 }

// Oppenheimer: 70mm dramatic tungsten-amber highlights, deep slate shadows, bold contrast.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amber / 100.0;
    let k = params.contrast / 100.0;
    let keep = 1.0 - skin_mask(c.rgb) * 0.25;
    var out = saturation(c.rgb, 1.0 - 0.18 * a);
    out = white_balance(out, 6500.0 - 700.0 * a);
    out = split_tone(out, vec3<f32>(-0.08, -0.01, 0.07), vec3<f32>(0.14, 0.06, -0.10), 0.90 * a * keep);
    out = film_curve(out, 0.34 * k, 0.28 * k);
    out = contrast(out, 1.0 + 0.20 * k);
    out = vignette(out, uv, 0.34 * a);
    return vec4<f32>(out, c.a);
}
