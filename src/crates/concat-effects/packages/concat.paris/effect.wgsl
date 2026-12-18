// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Paris: editorial warm cream and delicate rose portrait finish.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = white_balance(c.rgb, 6050.0);
    out = saturation(out, 0.90);
    out = tint_midtones(out, vec3<f32>(0.05, 0.01, 0.02), 0.65);
    out = split_tone(out, vec3<f32>(0.02, 0.01, 0.03), vec3<f32>(0.05, 0.04, 0.01), 0.60);
    out = matte(out, 0.04, 0.98);
    return vec4<f32>(out, c.a);
}
