// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { strength: f32 }

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let s = (params.strength / 100.0) * 0.45 * sin(p * 3.14159265);
    let dir = uv - vec2<f32>(0.5);
    var acc = vec4<f32>(0.0);
    let blend = smoothstep(0.15, 0.85, p);
    for (var k: i32 = 0; k < 8; k++) {
        let t = f32(k) / 7.0;
        let at = clamp(vec2<f32>(0.5) + dir * (1.0 - s * t), vec2<f32>(0.0), vec2<f32>(1.0));
        acc += mix(from_at(at), to_at(at), blend);
    }
    return acc / 8.0;
}
