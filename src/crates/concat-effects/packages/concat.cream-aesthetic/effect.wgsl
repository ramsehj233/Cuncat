// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params { amount: f32 }
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let a = params.amount / 100.0;
    var out = white_balance(c.rgb, mix(6500.0, 7050.0, a));
    out = saturation(out, 1.0 - 0.14 * a);
    let sk = skin_mask(out);
    out = mix(out, out * vec3<f32>(1.03, 1.01, 0.99) + vec3<f32>(0.02), sk * 0.45 * a);
    out = split_tone(out, vec3<f32>(0.04, 0.03, 0.02), vec3<f32>(0.05, 0.04, 0.02), 0.72 * a);
    out = fade(out, 0.07 * a);
    out = contrast(out, 1.0 - 0.10 * a);
    return vec4<f32>(out, c.a);
}
