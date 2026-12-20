// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

struct Params {
    amount: f32,
    light_x: f32,
    light_y: f32,
    angle: f32,
    spread: f32,
    warmth: f32,
}

fn lt_basis(uv: vec2<f32>) -> vec4<f32> {
    let aspect = max(frame.size.x / max(frame.size.y, 1.0), 0.1);
    let p = (uv - vec2<f32>(0.5)) * vec2<f32>(aspect, 1.0);
    let src_uv = clamp(vec2<f32>(params.light_x, params.light_y) / 100.0, vec2<f32>(0.0), vec2<f32>(1.0));
    let src = (src_uv - vec2<f32>(0.5)) * vec2<f32>(aspect, 1.0);
    let d = p - src;
    let rad = params.angle * 0.01745329252;
    let dir = vec2<f32>(cos(rad), sin(rad));
    let perp = vec2<f32>(-dir.y, dir.x);
    return vec4<f32>(dot(d, dir), dot(d, perp), length(d), atan2(dot(d, perp), dot(d, dir)));
}

fn lt_tint(cool: vec3<f32>, warm: vec3<f32>) -> vec3<f32> {
    return mix(cool, warm, clamp(params.warmth, 0.0, 100.0) / 100.0);
}

fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let b = lt_basis(uv);
    let sp = clamp(params.spread, 10.0, 100.0) / 100.0;
    let band_w = mix(0.06, 0.24, sp);
    let band = exp(-pow(b.y / band_w, 2.0)) * smoothstep(-0.1, 0.2, b.x) * exp(-b.z * 0.75);
    let phase = b.y / max(band_w, 0.02) * 3.14159 + 1.5;
    let spectrum = clamp(vec3<f32>(sin(phase), sin(phase + 2.094), sin(phase + 4.188)) * 0.5 + vec3<f32>(0.55), vec3<f32>(0.0), vec3<f32>(1.0));
    let col = mix(spectrum, spectrum * lt_tint(vec3<f32>(0.85, 0.95, 1.1), vec3<f32>(1.1, 0.95, 0.85)), 0.5);
    return vec4<f32>(c.rgb + col * band * 1.25 * (params.amount / 100.0), c.a);
}
