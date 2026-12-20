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
    let wave = sin(b.y * 5.5 + frame.time * 0.9) * 0.12 + cos(b.y * 11.0 - frame.time * 0.6) * 0.05;
    let curtain = exp(-pow((b.x - 0.18 - wave) / mix(0.10, 0.34, sp), 2.0));
    let shimmer = 0.65 + 0.35 * sin(b.y * 24.0 + b.x * 8.0 + frame.time * 1.4);
    let col = mix(vec3<f32>(0.12, 0.95, 0.62), vec3<f32>(0.48, 0.32, 1.0), smoothstep(-0.35, 0.45, b.y));
    let tinted = mix(col, col * lt_tint(vec3<f32>(0.85, 1.05, 1.1), vec3<f32>(1.1, 0.95, 0.85)), 0.45);
    return vec4<f32>(c.rgb + tinted * curtain * shimmer * 0.95 * (params.amount / 100.0), c.a);
}
