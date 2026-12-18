// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

// Black Flash: fast sharp dip into pure black and punch back up.
fn transition(uv: vec2<f32>, progress: f32) -> vec4<f32> {
    let p = clamp(progress, 0.0, 1.0);
    let dist = abs(2.0 * p - 1.0);
    let gain = smoothstep(0.18, 0.85, dist);
    var shot: vec4<f32>;
    if (p < 0.5) {
        shot = from_at(uv);
    } else {
        shot = to_at(uv);
    }
    let seen = to_display(shot.rgb) * gain;
    return vec4<f32>(from_display(seen), shot.a);
}
