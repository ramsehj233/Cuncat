// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Split Horizontal: outgoing halves slide apart left and right.
fn ease(p: f32) -> f32 {
    let q = clamp(p, 0.0, 1.0);
    return q * q * (3.0 - 2.0 * q);
}

fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let open = ease(progress) * 0.5;
    let dx = abs(uv.x - 0.5);
    if (dx < open) {
        return to_at(uv);
    }
    let sx = select(uv.x - open, uv.x + open, uv.x < 0.5);
    return from_at(clamp(vec2<f32>(sx, uv.y), vec2<f32>(0.0), vec2<f32>(1.0)));
}
