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
    let sc = mix(18.0, 8.0, sp);
    let cell = floor(vec2<f32>(b.x, b.y) * sc);
    let f = fract(vec2<f32>(b.x, b.y) * sc) - vec2<f32>(0.5);
    let star = (exp(-abs(f.x) * 26.0) * exp(-abs(f.y) * 5.0) + exp(-abs(f.y) * 26.0) * exp(-abs(f.x) * 5.0));
    let gate = smoothstep(0.76, 0.98, hash(cell, floor(frame.time * 6.0) * 0.1 + 1.0));
    let env = exp(-b.z * 0.9);
    let col = lt_tint(vec3<f32>(0.85, 0.95, 1.0), vec3<f32>(1.0, 0.92, 0.72));
    return vec4<f32>(c.rgb + col * star * gate * env * 1.4 * (params.amount / 100.0), c.a);
}
