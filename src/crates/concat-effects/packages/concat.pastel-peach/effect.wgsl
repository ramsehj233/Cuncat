// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Pastel Peach: airy soft peach warmth for lifestyle and portraits.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = white_balance(c.rgb, 5750.0);
    out = lift_gamma_gain(out, vec3<f32>(0.04, 0.02, 0.01), vec3<f32>(1.06), vec3<f32>(1.02));
    out = split_tone(out, vec3<f32>(0.04, 0.01, 0.02), vec3<f32>(0.08, 0.04, 0.0), 0.60);
    out = saturation(out, 0.92);
    out = matte(out, 0.05, 0.99);
    return vec4<f32>(out, c.a);
}
