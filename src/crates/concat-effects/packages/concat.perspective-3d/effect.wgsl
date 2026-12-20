// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

// 3D Perspective Projection: true pinhole ray-plane homography with
// anti-aliased quad edges and premultiplied alpha preservation.

struct Params {
    pitch: f32,
    yaw: f32,
    roll: f32,
    depth: f32,
    zoom: f32,
}

fn effect(uv: vec2<f32>) -> vec4<f32> {
    let rad = 0.01745329252;
    let rx = clamp(params.pitch, -65.0, 65.0) * rad;
    let ry = clamp(params.yaw, -65.0, 65.0) * rad;
    let rz = clamp(params.roll, -45.0, 45.0) * rad;
    let sc = clamp(params.zoom, 50.0, 180.0) / 100.0;

    // Rotation matrix R = Rz * Ry * Rx applied to plane basis U=(1,0,0), V=(0,1,0).
    let cx = cos(rx);
    let sx = sin(rx);
    let cy = cos(ry);
    let sy = sin(ry);
    let cz = cos(rz);
    let sz = sin(rz);

    let u_axis = vec3<f32>(cz * cy, sz * cy, -sy);
    let v_axis = vec3<f32>(cz * sy * sx - sz * cx, sz * sy * sx + cz * cx, cy * sx);
    let normal = cross(u_axis, v_axis);

    let aspect = max(frame.size.x / max(frame.size.y, 1.0), 0.1);
    let p = (uv - vec2<f32>(0.5)) * vec2<f32>(aspect, 1.0) / max(sc, 0.1);
    let d = mix(4.2, 1.15, clamp(params.depth, 0.0, 100.0) / 100.0);

    let origin = vec3<f32>(0.0, 0.0, d);
    let ray = vec3<f32>(p.x, p.y, -d);
    let denom = dot(ray, normal);
    let safe_denom = select(denom, -1e-4, abs(denom) < 1e-4);
    let t = -dot(origin, normal) / safe_denom;
    let hit = origin + ray * t;

    let src_uv = vec2<f32>(dot(hit, u_axis) / aspect, dot(hit, v_axis)) + vec2<f32>(0.5);
    let px = texel() * 1.5;
    let mask_x = smoothstep(-px.x, px.x, src_uv.x) * (1.0 - smoothstep(1.0 - px.x, 1.0 + px.x, src_uv.x));
    let mask_y = smoothstep(-px.y, px.y, src_uv.y) * (1.0 - smoothstep(1.0 - px.y, 1.0 + px.y, src_uv.y));
    let valid = select(0.0, mask_x * mask_y, t > 0.0 && abs(denom) >= 1e-4);

    let clamped = clamp(src_uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let premul = sample_premultiplied(clamped);
    let rgb = select(vec3<f32>(0.0), premul.rgb / max(premul.a, 1e-5), premul.a > 1e-5);
    return vec4<f32>(rgb, premul.a * valid);
}
