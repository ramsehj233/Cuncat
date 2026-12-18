// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Clear: bright crisp daylight clarity.
fn effect(uv: vec2<f32>) -> vec4<f32> {
    let c = sample(uv);
    let blur = soften(uv, 1.5);
    var out = c.rgb + (c.rgb - blur) * 0.32;
    out = white_balance(out, 6850.0);
    out = lift_gamma_gain(out, vec3<f32>(0.01), vec3<f32>(1.06), vec3<f32>(1.03));
    out = s_curve(out, 0.20);
    out = vibrance(out, 0.22);
    return vec4<f32>(out, c.a);
}
