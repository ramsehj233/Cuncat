// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Misty: soft cool morning fog and creamy lifted blacks.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    var out = saturation(c.rgb, 0.78);
    out = split_tone(out, vec3<f32>(-0.02, 0.01, 0.06), vec3<f32>(0.02, 0.02, 0.03), 0.75);
    out = contrast(out, 0.88);
    out = matte(out, 0.09, 0.96);
    return vec4<f32>(out, c.a);
}
