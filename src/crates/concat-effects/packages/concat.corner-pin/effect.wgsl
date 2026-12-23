// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

// PixelLab-style 4-Point Corner Pin perspective:
// Receives the 3x3 inverse homography matrix H_inv solved on the CPU (Rust)
// and performs branchless perspective-correct UV sampling with smooth edges.

struct Params {
    tl_x: f32,
    tl_y: f32,
    tr_x: f32,
    tr_y: f32,
    br_x: f32,
    br_y: f32,
    bl_x: f32,
    bl_y: f32,
    box_x: f32,
    box_y: f32,
    box_w: f32,
    box_h: f32,
    h00: f32,
    h01: f32,
    h02: f32,
    h10: f32,
    h11: f32,
    h12: f32,
    h20: f32,
    h21: f32,
    h22: f32,
    h_valid: f32,
}

fn effect(uv: vec2<f32>) -> vec4<f32> {
    // Perspective-correct projective mapping: q = H_inv * vec3(uv, 1.0)
    let q = vec3<f32>(
        params.h00 * uv.x + params.h01 * uv.y + params.h02,
        params.h10 * uv.x + params.h11 * uv.y + params.h12,
        params.h20 * uv.x + params.h21 * uv.y + params.h22,
    );
    let in_front = q.z > 1e-5;
    let safe_z = select(1.0, q.z, in_front);
    let local_uv = q.xy / safe_z;

    let bw = max(params.box_w, 0.02);
    let bh = max(params.box_h, 0.02);
    let px = texel() * 1.5;
    let ex = px.x / bw;
    let ey = px.y / bh;

    let mx = smoothstep(-ex, ex, local_uv.x) * (1.0 - smoothstep(1.0 - ex, 1.0 + ex, local_uv.x));
    let my = smoothstep(-ey, ey, local_uv.y) * (1.0 - smoothstep(1.0 - ey, 1.0 + ey, local_uv.y));
    let mask = select(0.0, mx * my, in_front && params.h_valid > 0.5);

    let src_uv = vec2<f32>(
        params.box_x + local_uv.x * bw,
        params.box_y + local_uv.y * bh,
    );
    let clamped = clamp(src_uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let premul = sample_premultiplied(clamped);
    let rgb = select(vec3<f32>(0.0), premul.rgb / max(premul.a, 1e-5), premul.a > 1e-5);
    return vec4<f32>(rgb, premul.a * mask);
}
