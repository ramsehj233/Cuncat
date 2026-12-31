// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

// Color Studio: single-pass, branchless professional color grading pipeline
// safe for mobile Vulkan & OpenGL ES drivers (Mali / Adreno).

// Basic Correction, 4 Wheels, 8-Channel HSL, Creative & Curves
struct Params {
    temperature: f32,
    tint: f32,
    exposure: f32,
    brightness: f32,
    contrast: f32,
    highlights: f32,
    shadows: f32,
    whites: f32,
    blacks: f32,
    saturation: f32,
    vibrance: f32,
    dehaze: f32,
    clarity: f32,
    // 4 Color Wheels (Lift, Gamma, Gain, Offset)
    lift_r: f32,
    lift_g: f32,
    lift_b: f32,
    lift_luma: f32,
    gamma_r: f32,
    gamma_g: f32,
    gamma_b: f32,
    gamma_luma: f32,
    gain_r: f32,
    gain_g: f32,
    gain_b: f32,
    gain_luma: f32,
    offset_r: f32,
    offset_g: f32,
    offset_b: f32,
    offset_luma: f32,
    // 8-Channel HSL Secondary / Color Mixer
    hsl_red_h: f32,
    hsl_red_s: f32,
    hsl_red_l: f32,
    hsl_orange_h: f32,
    hsl_orange_s: f32,
    hsl_orange_l: f32,
    hsl_yellow_h: f32,
    hsl_yellow_s: f32,
    hsl_yellow_l: f32,
    hsl_green_h: f32,
    hsl_green_s: f32,
    hsl_green_l: f32,
    hsl_aqua_h: f32,
    hsl_aqua_s: f32,
    hsl_aqua_l: f32,
    hsl_blue_h: f32,
    hsl_blue_s: f32,
    hsl_blue_l: f32,
    hsl_purple_h: f32,
    hsl_purple_s: f32,
    hsl_purple_l: f32,
    hsl_magenta_h: f32,
    hsl_magenta_s: f32,
    hsl_magenta_l: f32,
    // Creative, Finishing & Compare
    faded_film: f32,
    sharpen: f32,
    vignette_amount: f32,
    vignette_feather: f32,
    film_grain: f32,
    lut_strength: f32,
    split_compare: f32,
    skin_protect: f32,
    match_strength: f32,
    // RGB & Hue Curves (16-byte aligned vec4 arrays)
    curve_rgb: array<vec4<f32>, 8>,
    curve_r: array<vec4<f32>, 8>,
    curve_g: array<vec4<f32>, 8>,
    curve_b: array<vec4<f32>, 8>,
    hue_vs_hue: array<vec4<f32>, 8>,
    hue_vs_sat: array<vec4<f32>, 8>,
    hue_vs_luma: array<vec4<f32>, 8>,
}

fn cs_lifted(encoded: vec3<f32>, by: f32) -> vec3<f32> {
    let moved = encoded + vec3<f32>(by);
    return select(moved, max(moved, vec3<f32>(0.0)), encoded >= vec3<f32>(0.0));
}

fn cs_rgb_to_hsl(rgb: vec3<f32>) -> vec3<f32> {
    let c = clamp(rgb, vec3<f32>(0.0), vec3<f32>(1.0));
    let mx = max(max(c.r, c.g), c.b);
    let mn = min(min(c.r, c.g), c.b);
    let l = (mx + mn) * 0.5;
    let delta = mx - mn;
    let safe_d = max(delta, 1e-5);
    let s = select(0.0, delta / max(1.0 - abs(2.0 * l - 1.0), 1e-5), delta > 1e-5);
    let hr = (c.g - c.b) / safe_d;
    let hg = (c.b - c.r) / safe_d + 2.0;
    let hb = (c.r - c.g) / safe_d + 4.0;
    var h = select(hb, hg, c.g >= c.b && c.g >= c.r);
    h = select(h, hr, c.r >= c.g && c.r >= c.b);
    h = select(0.0, fract(h / 6.0 + 1.0), delta > 1e-5);
    return vec3<f32>(h, clamp(s, 0.0, 1.0), l);
}

fn cs_hsl_to_rgb(hsl: vec3<f32>) -> vec3<f32> {
    let h = fract(hsl.x + 1.0);
    let s = clamp(hsl.y, 0.0, 1.0);
    let l = clamp(hsl.z, 0.0, 1.0);
    let c = (1.0 - abs(2.0 * l - 1.0)) * s;
    let hue_rgb = clamp(
        abs(fract(vec3<f32>(h) + vec3<f32>(1.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - vec3<f32>(3.0))
            - vec3<f32>(1.0),
        vec3<f32>(0.0),
        vec3<f32>(1.0),
    );
    return vec3<f32>(l - c * 0.5) + hue_rgb * c;
}

// Smooth circular hue weight centered at `center` (0..1) with half-width `width`.
fn cs_hue_weight(h: f32, center: f32, width: f32) -> f32 {
    let diff = abs(fract(h - center + 0.5) - 0.5);
    let t = clamp(1.0 - diff / width, 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

fn cs_wheels(d: vec3<f32>) -> vec3<f32> {
    let lift_v = vec3<f32>(params.lift_r, params.lift_g, params.lift_b) * 0.25 + vec3<f32>(params.lift_luma * 0.35);
    let gamma_v = vec3<f32>(params.gamma_r, params.gamma_g, params.gamma_b) * 0.45 + vec3<f32>(params.gamma_luma * 0.65);
    let gain_v = vec3<f32>(params.gain_r, params.gain_g, params.gain_b) * 0.45 + vec3<f32>(params.gain_luma * 0.65);
    let offset_v = vec3<f32>(params.offset_r, params.offset_g, params.offset_b) * 0.22 + vec3<f32>(params.offset_luma * 0.30);

    let below = min(d, vec3<f32>(1.0));
    let over = d - below;
    // Lift shifts shadows without moving white.
    var g = below + lift_v * (vec3<f32>(1.0) - below);
    // Gamma bends midtones smoothly (branchless power, exact identity at 0).
    let g_exp = exp2(-gamma_v);
    let g_pow = sign(g) * pow(max(abs(g), vec3<f32>(1e-6)), g_exp);
    g = select(g, g_pow, abs(g) > vec3<f32>(1e-6));
    // Gain scales highlights & overall top end, then Offset adds global shift.
    return (g + over) * exp2(gain_v) + offset_v;
}

fn cs_hsl_and_hue_curves(d: vec3<f32>) -> vec3<f32> {
    let inside = clamp(d, vec3<f32>(0.0), vec3<f32>(1.0));
    let over = d - inside;
    let hsl = cs_rgb_to_hsl(inside);
    let h = hsl.x;
    let s = hsl.y;
    let l = hsl.z;

    // 8-channel hue weights (Red 0, Orange 30, Yellow 60, Green 120, Aqua 180, Blue 235, Purple 275, Magenta 315)
    let w_red = cs_hue_weight(h, 0.0 / 360.0, 0.085);
    let w_ora = cs_hue_weight(h, 30.0 / 360.0, 0.085);
    let w_yel = cs_hue_weight(h, 60.0 / 360.0, 0.11);
    let w_grn = cs_hue_weight(h, 120.0 / 360.0, 0.16);
    let w_aqu = cs_hue_weight(h, 180.0 / 360.0, 0.15);
    let w_blu = cs_hue_weight(h, 235.0 / 360.0, 0.13);
    let w_pur = cs_hue_weight(h, 275.0 / 360.0, 0.11);
    let w_mag = cs_hue_weight(h, 315.0 / 360.0, 0.12);

    var dh = (
        w_red * params.hsl_red_h
        + w_ora * params.hsl_orange_h
        + w_yel * params.hsl_yellow_h
        + w_grn * params.hsl_green_h
        + w_aqu * params.hsl_aqua_h
        + w_blu * params.hsl_blue_h
        + w_pur * params.hsl_purple_h
        + w_mag * params.hsl_magenta_h
    ) / 100.0 * 0.1667;

    var ds = (
        w_red * params.hsl_red_s
        + w_ora * params.hsl_orange_s
        + w_yel * params.hsl_yellow_s
        + w_grn * params.hsl_green_s
        + w_aqu * params.hsl_aqua_s
        + w_blu * params.hsl_blue_s
        + w_pur * params.hsl_purple_s
        + w_mag * params.hsl_magenta_s
    ) / 100.0;

    var dl = (
        w_red * params.hsl_red_l
        + w_ora * params.hsl_orange_l
        + w_yel * params.hsl_yellow_l
        + w_grn * params.hsl_green_l
        + w_aqu * params.hsl_aqua_l
        + w_blu * params.hsl_blue_l
        + w_pur * params.hsl_purple_l
        + w_mag * params.hsl_magenta_l
    ) / 100.0 * 0.35;

    // Hue curves (neutral at y = 0.5 when edited, zero-op when straight identity)
    let hh_delta = select((curve_at(params.hue_vs_hue, h) - 0.5) * 0.5, 0.0, curve_is_straight(params.hue_vs_hue));
    let hs_mult = select(curve_at(params.hue_vs_sat, h) * 2.0, 1.0, curve_is_straight(params.hue_vs_sat));
    let hl_delta = select((curve_at(params.hue_vs_luma, h) - 0.5) * 0.55, 0.0, curve_is_straight(params.hue_vs_luma));

    // Chroma weight prevents noise on neutral greys; exact identity when all controls are 0.
    let hsl_active = (abs(dh) + abs(ds) + abs(dl) + abs(hh_delta) + abs(hs_mult - 1.0) + abs(hl_delta)) > 1e-5;
    let chroma_mask = smoothstep(0.02, 0.14, s);
    let next_h = fract(h + (dh + hh_delta) * chroma_mask + 1.0);
    let next_s = clamp(s * max(0.0, (1.0 + ds) * hs_mult), 0.0, 1.0);
    let next_l = clamp(l + (dl + hl_delta) * chroma_mask, 0.0, 1.0);
    return select(d, cs_hsl_to_rgb(vec3<f32>(next_h, next_s, next_l)) + over, hsl_active);
}

fn effect(uv: vec2<f32>) -> vec4<f32> {
    let t = texel();
    let src = sample(uv);

    // 1. Scene-linear exposure, white balance (temperature + tint), and contrast
    var c = exposure(src.rgb, params.exposure);
    c = white_balance(c, params.temperature, params.tint);
    c = contrast(c, max(0.05, 1.0 + params.contrast / 100.0));

    // 2. Display-space brightness & tonal bands (shadows, highlights, whites, blacks, dehaze)
    var d = to_display(c);
    d = cs_lifted(d, params.brightness / 100.0 * 0.35);
    let lum = luma(clamp(d, vec3<f32>(0.0), vec3<f32>(1.0)));
    let low = (1.0 - smoothstep(0.0, 0.52, lum)) * params.shadows / 100.0 * 0.20;
    let high = smoothstep(0.48, 1.0, lum) * params.highlights / 100.0 * 0.20;
    let black = (1.0 - smoothstep(0.0, 0.26, lum)) * params.blacks / 100.0 * 0.12;
    let white = smoothstep(0.74, 1.0, lum) * params.whites / 100.0 * 0.12;
    d = cs_lifted(d, low + high + black + white);

    // Dehaze: adjusts black floor + midtone contrast + subtle saturation recovery.
    let hz = params.dehaze / 100.0;
    let hz_floor = hz * 0.12 * (1.0 - smoothstep(0.0, 0.65, lum));
    d = cs_lifted(d, -hz_floor) * (1.0 + hz * 0.18);
    d = saturation(d, max(0.0, 1.0 + hz * 0.22));

    // 3. Saturation + Smart Vibrance (boosts muted hues more while protecting skin tones)
    let sat = params.saturation / 100.0;
    let sat_factor = select((1.0 + sat) * (1.0 + sat), 1.0 + 1.8 * sat, sat > 0.0);
    d = saturation(d, max(0.0, sat_factor));

    let vib = params.vibrance / 100.0;
    let d_clamped = clamp(d, vec3<f32>(0.0), vec3<f32>(1.0));
    let c_max = max(max(d_clamped.r, d_clamped.g), d_clamped.b);
    let c_min = min(min(d_clamped.r, d_clamped.g), d_clamped.b);
    let cur_sat = c_max - c_min;
    // Softly protect skin-tone hues (~15..45 deg) during positive vibrance boost.
    let skin_gate = smoothstep(0.0, 0.15, d_clamped.r - d_clamped.b)
        * smoothstep(0.0, 0.08, d_clamped.r - d_clamped.g)
        * clamp(params.skin_protect, 0.0, 1.0);
    let vib_weight = (1.0 - cur_sat) * (1.0 - skin_gate * 0.45);
    d = saturation(d, max(0.0, 1.0 + vib * vib_weight * 1.35));

    // 4. 4-Way Color Wheels (Lift / Gamma / Gain / Offset)
    d = cs_wheels(d);

    // 5. RGB Curves (Master, Red, Green, Blue)
    d = grade_curves(d, params.curve_rgb, params.curve_r, params.curve_g, params.curve_b);

    // 6. 8-Channel HSL Secondary + Hue Curves
    d = cs_hsl_and_hue_curves(d);

    // 7. Creative: 3D .cube LUT (identity when none loaded), Faded Film
    let lut_w = clamp(params.lut_strength / 100.0, 0.0, 1.0);
    d = mix(d, look(d), lut_w);

    let matte = clamp(params.faded_film, 0.0, 100.0) / 100.0 * 0.24;
    let below_fade = min(d, vec3<f32>(1.0));
    d = below_fade * (1.0 - matte) + vec3<f32>(matte) + (d - below_fade);

    // 8. Single-pass Sharpen & Clarity (4+4 tap local contrast, skipped cleanly when both 0)
    let want_detail = params.sharpen > 0.001 || abs(params.clarity) > 0.001;
    if (want_detail) {
        let src_d = to_display(src.rgb);
        let n1 = to_display(sample(uv + vec2<f32>(t.x, 0.0)).rgb);
        let n2 = to_display(sample(uv - vec2<f32>(t.x, 0.0)).rgb);
        let n3 = to_display(sample(uv + vec2<f32>(0.0, t.y)).rgb);
        let n4 = to_display(sample(uv - vec2<f32>(0.0, t.y)).rgb);
        let blur_fine = (n1 + n2 + n3 + n4) * 0.25;
        let shp = clamp(params.sharpen, 0.0, 100.0) / 100.0 * 1.65;
        d = d + (src_d - blur_fine) * shp;

        let wide = t * 2.5;
        let w1 = to_display(sample(uv + vec2<f32>(wide.x, wide.y)).rgb);
        let w2 = to_display(sample(uv + vec2<f32>(-wide.x, wide.y)).rgb);
        let w3 = to_display(sample(uv + vec2<f32>(wide.x, -wide.y)).rgb);
        let w4 = to_display(sample(uv + vec2<f32>(-wide.x, -wide.y)).rgb);
        let blur_wide = (blur_fine + (w1 + w2 + w3 + w4) * 0.25) * 0.5;
        let mid_mask = 4.0 * lum * (1.0 - lum);
        let clar = clamp(params.clarity, -100.0, 100.0) / 100.0 * 0.85 * mid_mask;
        d = d + (src_d - blur_wide) * clar;
    }

    // 9. Film Grain (deterministic pixel hash, midtone-weighted)
    let grain_amt = clamp(params.film_grain, 0.0, 100.0) / 100.0;
    let px = floor(uv * frame.size);
    let g_noise = (hash(px, floor(frame.time * 30.0)) - 0.5) * 0.16 * grain_amt;
    let grain_mask = 0.35 + 0.65 * (4.0 * lum * (1.0 - lum));
    d = d + vec3<f32>(g_noise * grain_mask);

    c = from_display(d);

    // 10. Vignette (Amount: negative darkens corners, positive brightens; Feather softens edge)
    let vig = clamp(params.vignette_amount, -100.0, 100.0) / 100.0;
    let vig_f = clamp(params.vignette_feather, 0.0, 100.0) / 100.0;
    let dist = length((uv - vec2<f32>(0.5)) * vec2<f32>(2.0));
    let inner = mix(0.85, 0.35, vig_f);
    let outer = mix(1.25, 1.75, vig_f);
    let fall = smoothstep(inner, outer, dist);
    let vig_dark = pow(max(1.0 - fall * abs(vig) * 0.88, 0.05), 2.2);
    let vig_light = 1.0 + fall * abs(vig) * 0.55;
    let vig_scale = select(vig_dark, vig_light, vig >= 0.0);
    c = c * mix(1.0, vig_scale, step(0.001, abs(vig)));

    // 11. Branchless Before/After Split Compare (0.0 = off, 0.01..0.99 = wipe position)
    let sp = clamp(params.split_compare, 0.0, 1.0);
    let split_active = sp > 0.005 && sp < 0.995;
    let show_before = split_active && uv.x < sp;
    let on_line = split_active && abs(uv.x - sp) < (1.5 / max(frame.size.x, 1.0));
    var out_rgb = select(c, src.rgb, show_before);
    out_rgb = select(out_rgb, vec3<f32>(1.0, 1.0, 1.0), on_line);
    return vec4<f32>(out_rgb, src.a);
}
