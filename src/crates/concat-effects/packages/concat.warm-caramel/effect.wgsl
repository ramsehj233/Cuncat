// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }

// Warm Caramel: creamy caramel-gold midtones, honey highlights, softened foliage and velvety espresso lift.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 5200.0, a));
    let sk = skin_mask(out);
    out = mix(out, out * vec3<f32>(1.04, 1.01, 0.96) + vec3<f32>(0.015, 0.008, 0.0), sk * 0.45 * a);
    out = hsl_band(out, 36.0, 40.0, -3.0 * a, 1.0 + 0.20 * a, 1.0 + 0.03 * a);
    out = hsl_band(out, 115.0, 55.0, -22.0 * a, 1.0 - 0.40 * a, 0.95);
    out = hsl_band(out, 210.0, 50.0, -10.0 * a, 1.0 - 0.28 * a, 0.98);
    out = split_tone(out, vec3<f32>(0.06, 0.03, -0.01), vec3<f32>(0.09, 0.055, -0.025), 0.80 * a);
    out = film_curve(out, 0.22 * a, 0.28 * a);
    out = matte(out, 0.04 * a, 1.0 - 0.02 * a);
    return vec4<f32>(out, c.a);
}
