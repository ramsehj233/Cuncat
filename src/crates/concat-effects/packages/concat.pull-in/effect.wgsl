// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Pull In: punchy forward push into the incoming shot with radial streak.
fn ease(p: f32) -> f32 {
    let q = clamp(p, 0.0, 1.0);
    return q * q * (3.0 - 2.0 * q);
}

fn fold(uv: vec2<f32>) -> vec2<f32> {
    let m = abs(uv - 2.0 * floor(uv * 0.5 + vec2<f32>(0.5)));
    return clamp(m, vec2<f32>(0.0), vec2<f32>(1.0));
}

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let e = ease(p);
    let span = 0.85;
    var zoom = 2.0 * span * e;
    var side = 0;
    if (e >= 0.5) {
        side = 1;
        zoom = zoom - 2.0 * span;
    }
    let reach = 0.14 * sin(p * 3.14159265);
    var acc = vec4<f32>(0.0);
    for (var k: i32 = 0; k < 8; k++) {
        let off = (f32(k) / 7.0 - 0.5) * reach;
        let at = fold((uv - vec2<f32>(0.5)) * exp(-(zoom + off)) + vec2<f32>(0.5));
        var col = from_at(at);
        if (side == 1) {
            col = to_at(at);
        }
        acc += vec4<f32>(col.rgb * col.a, col.a);
    }
    let m = acc / 8.0;
    return vec4<f32>(m.rgb / max(m.a, 1e-6), m.a);
}
