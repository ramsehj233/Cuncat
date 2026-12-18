// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { strength: f32 }

fn fold(uv: vec2<f32>) -> vec2<f32> {
    let m = abs(uv - 2.0 * floor(uv * 0.5 + vec2<f32>(0.5)));
    return clamp(m, vec2<f32>(0.0), vec2<f32>(1.0));
}

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let env = sin(p * 3.14159265);
    let amp = (params.strength / 100.0) * 0.08 * env * env;
    let dx = sin(p * 47.0) * amp;
    let dy = cos(p * 61.0) * amp * 0.65;
    let shift = vec2<f32>(dx, dy);
    let split = vec2<f32>(amp * 0.35, 0.0);
    let blend = smoothstep(0.35, 0.65, p);

    let fr = from_at(fold(uv + shift + split));
    let fg = from_at(fold(uv + shift));
    let fb = from_at(fold(uv + shift - split));
    let from_c = vec4<f32>(fr.r, fg.g, fb.b, fg.a);

    let tr = to_at(fold(uv - shift + split));
    let tg = to_at(fold(uv - shift));
    let tb = to_at(fold(uv - shift - split));
    let to_c = vec4<f32>(tr.r, tg.g, tb.b, tg.a);

    return mix(from_c, to_c, blend);
}
