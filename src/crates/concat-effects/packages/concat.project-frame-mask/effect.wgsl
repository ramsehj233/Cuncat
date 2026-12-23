// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

// Global Project Rounded Frame Mask:
// Single branchless Signed Distance Field (SDF Rounded Box) pass over the
// final composited canvas. Safe for mobile GPUs (Mali / Adreno).

struct Params {
    corner_radius: f32,
    inset: f32,
    feather: f32,
    border_width: f32,
    border_r: f32,
    border_g: f32,
    border_b: f32,
    border_a: f32,
    bg_r: f32,
    bg_g: f32,
    bg_b: f32,
    bg_a: f32,
}

fn srgb_to_lin(c: vec3<f32>) -> vec3<f32> {
    let cl = clamp(c, vec3<f32>(0.0), vec3<f32>(1.0));
    return select(
        vec3<f32>(0.0),
        pow(max(cl, vec3<f32>(1e-6)), vec3<f32>(2.4)),
        cl > vec3<f32>(0.0),
    );
}

fn effect(uv: vec2<f32>) -> vec4<f32> {
    let src = sample(uv);
    let res = max(frame.size, vec2<f32>(1.0));
    let short_side = min(res.x, res.y);
    let p = (uv - vec2<f32>(0.5)) * res;

    let margin = clamp(params.inset, 0.0, 0.45) * short_side;
    let half_size = max(res * 0.5 - vec2<f32>(margin), vec2<f32>(2.0));
    let max_r = min(half_size.x, half_size.y);
    let r = clamp(params.corner_radius, 0.0, 1.0) * max_r;

    // Exact Euclidean SDF for a rounded rectangle (negative inside, positive outside)
    let q = abs(p) - (half_size - vec2<f32>(r));
    let sdf = length(max(q, vec2<f32>(0.0))) + min(max(q.x, q.y), 0.0) - r;

    let aa = max(clamp(params.feather, 0.0, 0.25) * short_side * 0.5, 1.25);
    let inside = 1.0 - smoothstep(-aa, aa, sdf);

    // Optional crisp inner border along the rounded frame edge
    let bw = clamp(params.border_width, 0.0, 0.05) * short_side;
    let outer_edge = 1.0 - smoothstep(-1.0, 1.0, sdf);
    let inner_edge = smoothstep(-bw - 1.0, -bw + 1.0, sdf);
    let border_cov = select(0.0, outer_edge * inner_edge, bw > 0.25) * clamp(params.border_a, 0.0, 1.0);
    let border_lin = srgb_to_lin(vec3<f32>(params.border_r, params.border_g, params.border_b));
    let framed_rgb = mix(src.rgb, border_lin, border_cov);

    let bg_a = clamp(params.bg_a, 0.0, 1.0);
    let bg_lin = srgb_to_lin(vec3<f32>(params.bg_r, params.bg_g, params.bg_b));

    let out_rgb = mix(bg_lin, framed_rgb, inside);
    let out_a = mix(bg_a, max(src.a, border_cov), inside);
    return vec4<f32>(out_rgb, out_a);
}
