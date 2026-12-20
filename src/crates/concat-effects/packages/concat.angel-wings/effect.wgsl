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
    let across = abs(b.y);
    let along = b.x;
    let dist = b.z;
    let sp = clamp(params.spread, 10.0, 100.0) / 100.0;
    let wing_curve = along - (0.35 * across * across - 0.22 * across);
    let feathers = 0.55 + 0.45 * sin(across * 42.0 - along * 14.0 + frame.time * 1.1);
    let envelope = exp(-pow(wing_curve / mix(0.08, 0.22, sp), 2.0)) * smoothstep(0.03, 0.16, across) * exp(-dist * 1.4);
    let core = exp(-dist * dist / 0.025) * 0.55;
    let col = lt_tint(vec3<f32>(0.82, 0.92, 1.0), vec3<f32>(1.0, 0.90, 0.72));
    let light = col * (envelope * feathers * 1.55 + core);
    return vec4<f32>(c.rgb + light * (params.amount / 100.0), c.a);
}
