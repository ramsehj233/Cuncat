// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { softness: f32 }

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let d = abs(uv.x - 0.5) + abs(uv.y - 0.5);
    let soft = max(params.softness, 0.001);
    let radius = p * (1.0 + soft * 2.0) - soft;
    let k = 1.0 - smoothstep(radius - soft, radius + soft, d);
    return mix(from_at(uv), to_at(uv), k);
}
