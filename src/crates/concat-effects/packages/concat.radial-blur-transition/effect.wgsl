// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { strength: f32 }

fn fold(uv: vec2<f32>) -> vec2<f32> {
    let m = abs(uv - 2.0 * floor(uv * 0.5 + vec2<f32>(0.5)));
    return clamp(m, vec2<f32>(0.0), vec2<f32>(1.0));
}

fn rot(uv: vec2<f32>, a: f32) -> vec2<f32> {
    let d = uv - vec2<f32>(0.5);
    let ca = cos(a);
    let sa = sin(a);
    return fold(vec2<f32>(d.x * ca - d.y * sa, d.x * sa + d.y * ca) + vec2<f32>(0.5));
}

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let env = sin(p * 3.14159265);
    let twist = (params.strength / 100.0) * 1.1 * env;
    let blend = smoothstep(0.25, 0.75, p);
    var acc = vec4<f32>(0.0);
    for (var k: i32 = 0; k < 8; k++) {
        let off = (f32(k) / 7.0 - 0.5) * twist;
        let at = rot(uv, off);
        acc += mix(from_at(at), to_at(at), blend);
    }
    return acc / 8.0;
}
