// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { heat: f32 }

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let h = params.heat / 100.0;
    let peak = pow(sin(p * 3.14159265), 1.6);
    let base = mix(from_at(uv), to_at(uv), smoothstep(0.2, 0.8, p));
    let glow = vec3<f32>(1.35, 1.05, 0.75) * (peak * h * 1.6);
    return vec4<f32>(base.rgb + glow, base.a);
}
