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
    let grid = vec2<f32>(b.x, b.y) * mix(9.0, 4.5, sp) - vec2<f32>(frame.time * 0.25, 0.0);
    let cell = floor(grid);
    let local = fract(grid) - vec2<f32>(0.5);
    let jx = (hash(cell, 1.0) - 0.5) * 0.48;
    let jy = (hash(cell, 2.0) - 0.5) * 0.48;
    let rad = mix(0.14, 0.34, hash(cell, 3.0));
    let d = length(local - vec2<f32>(jx, jy));
    let disc = (1.0 - smoothstep(rad * 0.7, rad, d)) * smoothstep(0.45, 0.95, hash(cell, 4.0));
    let col = lt_tint(vec3<f32>(0.72, 0.88, 1.0), vec3<f32>(1.0, 0.76, 0.36));
    let env = exp(-b.z * 0.75);
    return vec4<f32>(c.rgb + col * disc * env * 0.95 * (params.amount / 100.0), c.a);
}
