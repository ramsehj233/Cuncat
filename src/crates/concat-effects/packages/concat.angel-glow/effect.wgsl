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
    let dist = b.z;
    let theta = b.w;
    let sp = clamp(params.spread, 10.0, 100.0) / 100.0;
    let halo_r = mix(0.10, 0.28, sp);
    let halo = exp(-pow((dist - halo_r) / 0.032, 2.0)) * 0.85;
    let aura = exp(-dist * dist / mix(0.05, 0.28, sp)) * 0.72;
    let feather = (0.6 + 0.4 * sin(theta * 14.0 + frame.time * 0.8)) * smoothstep(1.3, 0.0, abs(theta)) * exp(-dist * 1.6);
    let luma_boost = smoothstep(0.35, 1.0, luma(clamp(c.rgb, vec3<f32>(0.0), vec3<f32>(2.0)))) * 0.22;
    let col = lt_tint(vec3<f32>(0.90, 0.95, 1.0), vec3<f32>(1.0, 0.92, 0.74));
    let light = col * (halo + aura + feather * 0.65 + luma_boost);
    return vec4<f32>(c.rgb + light * (params.amount / 100.0) * 0.95, c.a);
}
