// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Vibrant HD: crisp high-definition colour punch with protected skin.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let blur = soften(uv, 1.6);
    var out = c.rgb + (c.rgb - blur) * 0.40;
    let keep = 1.0 - skin_mask(out) * 0.45;
    out = vibrance(out, 0.45 * keep);
    out = s_curve(out, 0.26);
    out = contrast(out, 1.10);
    return vec4<f32>(out, c.a);
}
