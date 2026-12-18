// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

struct Params { clarity: f32, vibrance: f32 }

// 4K HD clarity: unsharp micro-contrast, crisp S-curve and clean vibrance.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let cl = params.clarity / 100.0;
    let vb = params.vibrance / 100.0;
    let blur = soften(uv, 1.8);
    var out = c.rgb + (c.rgb - blur) * (0.55 * cl);
    out = s_curve(out, 0.28 * cl);
    out = contrast(out, 1.0 + 0.14 * cl);
    out = vibrance(out, 0.35 * vb);
    out = white_balance(out, 6500.0 + 250.0 * cl);
    return vec4<f32>(out, c.a);
}
