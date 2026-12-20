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
    let sag = 0.14 * cos(b.x * 3.5);
    let along = b.x * mix(12.0, 6.0, sp);
    let idx = floor(along);
    let bulb = vec2<f32>(fract(along) - 0.5, (b.y - sag) * mix(12.0, 6.0, sp));
    let d = length(bulb);
    let twinkle = 0.65 + 0.35 * sin(frame.time * 4.0 + idx * 2.3);
    let glow = (exp(-d * d / 0.03) * 1.4 + exp(-d * d / 0.25) * 0.35) * twinkle;
    let col = lt_tint(vec3<f32>(0.88, 0.94, 1.0), vec3<f32>(1.0, 0.78, 0.38));
    return vec4<f32>(c.rgb + col * glow * (params.amount / 100.0), c.a);
}
