// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { amplitude: f32 }

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let env = sin(p * 3.14159265);
    let amp = (params.amplitude / 100.0) * 0.06 * env;
    let dx = sin(uv.y * 18.0 + p * 9.0) * amp;
    let dy = cos(uv.x * 14.0 - p * 7.0) * amp * 0.6;
    let at = clamp(uv + vec2<f32>(dx, dy), vec2<f32>(0.0), vec2<f32>(1.0));
    let blend = smoothstep(0.15, 0.85, p);
    return mix(from_at(at), to_at(at), blend);
}
