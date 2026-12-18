// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { mood: f32, red_pop: f32 }

// Dracula: moody gothic dark shadows, cool desaturation, rich crimson reds.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let m = params.mood / 100.0;
    let rp = params.red_pop / 100.0;
    var out = saturation(c.rgb, 1.0 - 0.38 * m);
    out = hsl_band(out, 0.0, 35.0, -4.0 * rp, 1.0 + 0.55 * rp, 1.0);
    out = hsl_band(out, 110.0, 50.0, 10.0 * m, 1.0 - 0.45 * m, 0.92);
    out = split_tone(out, vec3<f32>(-0.04, -0.06, 0.12), vec3<f32>(0.04, -0.02, 0.06), 0.85 * m);
    out = film_curve(out, 0.38 * m, 0.22 * m);
    out = contrast(out, 1.0 + 0.22 * m);
    out = vignette(out, uv, 0.32 * m);
    return vec4<f32>(out, c.a);
}
