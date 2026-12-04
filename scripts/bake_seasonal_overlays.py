#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
"""Bake finalized v3 seasonal pre-exposure overlays and 3D canisters into android/seasonal/.

Outputs:
  - android/seasonal/overlays/<overlay_id>_p.png  (540x720 companded HDR E_mask)
  - android/seasonal/overlays/<overlay_id>_l.png  (720x480 companded HDR E_mask)
  - android/seasonal/canisters/seasonal_xmas.png  (360px height 3D canister)
  - android/seasonal/canisters/seasonal_ny.png    (360px height 3D canister)
  - /tmp/seasonal_bake_check.jpg                  (visual verification grid via C++-exact decode)
"""
from __future__ import annotations

import math
import shutil
import sys
from pathlib import Path
from typing import Dict, Tuple

import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
DELIV = ROOT / "deliverables/holiday-effect-film-2026-12-03"
BENCH_DIR = DELIV / "v3_benchmark"
FULL6_DIR = DELIV / "v3_full6"
CANISTER_SRC = DELIV / "assets/canisters"

OUT_OVERLAYS = ROOT / "android/seasonal/overlays"
OUT_CANISTERS = ROOT / "android/seasonal/canisters"
OUT_OVERLAYS.mkdir(parents=True, exist_ok=True)
OUT_CANISTERS.mkdir(parents=True, exist_ok=True)

sys.path.insert(0, str(BENCH_DIR))
sys.path.insert(0, str(FULL6_DIR))
import build_v3_benchmarks as v3b  # noqa: E402
import build_v3_full6 as v3f  # noqa: E402

LW, LH = v3f.LW, v3f.LH  # 1440 x 960 (3:2)
BAKE_PORTRAIT = (540, 720)
BAKE_LANDSCAPE = (720, 480)

# Exact HDR companding constants mirrored in android/app/src/main/cpp/seasonal_overlay.cpp.
COMPAND_K = 0.65
COMPAND_MAX_E = 5.50
COMPAND_Y_MAX = COMPAND_MAX_E / (COMPAND_MAX_E + COMPAND_K)


def build_xmas_heartbeat_landscape() -> Tuple[np.ndarray, np.ndarray]:
    """3:2 landscape (1440x960) layout matching 02 圣诞心动 neon two-tone style."""
    c = v3b.LinearOverlayCanvas(LW, LH)
    rng = np.random.default_rng(20261224 + 99)

    STRAWBERRY = "#FF629A"
    CORAL_PNK = "#FF7496"
    CORAL_ORG = "#FF7E46"
    BUTTER_YLW = "#FFEE84"
    MINT_AQUA = "#8AF5D4"
    SKY_BLUE = "#9AE4FF"
    BLUSH_PNK = "#FFB4CF"
    CREAM_WHT = "#FFFDF4"

    # Top-left cropped strawberry heart + mint mini heart
    c.paint_neon_stroke(
        v3b.hand_heart_pts(92, 146, 110, angle_deg=-16),
        STRAWBERRY, width=8.8, rng=rng, closed=True, opacity=0.94, wobble=1.6, hot_core=0.54,
    )
    v3f._paint_two_tone_star(
        c, rng, 558, 92, 44, 20, -14, BUTTER_YLW, CORAL_ORG, (3.0, -2.2), 6.8, fill_op=0.66
    )
    c.paint_neon_stroke(
        v3b.hand_heart_pts(744, 112, 32, angle_deg=18),
        MINT_AQUA, width=6.0, rng=rng, closed=True, opacity=0.88, wobble=1.1, hot_core=0.48,
    )

    # Top-right "Merry Xmas!" hand script
    def draw_script_word(word: str, x0: float, y0: float, ang_deg: float, step_x: float, sc: float, col: str, lw: float) -> None:
        rad = math.radians(ang_deg)
        ca, sa = math.cos(rad), math.sin(rad)
        for idx, ch in enumerate(word):
            gx = x0 + idx * step_x * ca
            gy = y0 + idx * step_x * sa + rng.uniform(-2.5, 2.5)
            ga = ang_deg + rng.uniform(-4.5, 4.5)
            for st in v3f.HAND_SCRIPT_STROKES[ch]:
                c.paint_neon_stroke(
                    v3b.xform_pts(st, gx, gy, sc, ga),
                    col, width=lw, rng=rng, closed=False, opacity=0.94, wobble=1.0, hot_core=0.56,
                )
            if ch == "!":
                dot_p = v3b.xform_pts([(0.0, 0.38)], gx, gy, sc, ga)[0]
                c.paint_neon_stroke([dot_p, (dot_p[0] + 1, dot_p[1] + 1)], col, width=lw * 1.25, rng=rng, opacity=0.95, wobble=0.3, hot_core=0.62)

    draw_script_word("Merry", 1106, 98, -9.0, 44.0, 50.0, CORAL_PNK, 7.2)
    draw_script_word("Xmas!", 1152, 162, -7.0, 46.0, 50.0, BUTTER_YLW, 7.4)

    # Mid-left Santa-hatted red-nose reindeer
    rx, ry, rs, ra = 92, 512, 82, 10
    reindeer_head = v3b.xform_pts([
        (-0.38, -0.34), (-0.52, -0.02), (-0.42, 0.34), (0.0, 0.48),
        (0.42, 0.34), (0.52, -0.02), (0.38, -0.34), (0.0, -0.38),
    ], rx, ry, rs, ra)
    c.paint_neon_stroke(reindeer_head, BUTTER_YLW, width=6.8, rng=rng, closed=True, opacity=0.92, wobble=1.3, hot_core=0.54)
    for side in (-1.0, 1.0):
        c.paint_neon_stroke(
            v3b.xform_pts([(side * 0.24, -0.36), (side * 0.42, -0.72), (side * 0.56, -0.94)], rx, ry, rs, ra),
            BUTTER_YLW, width=5.8, rng=rng, opacity=0.90, wobble=1.1, hot_core=0.50,
        )
        c.paint_neon_stroke(
            v3b.xform_pts([(side * 0.36, -0.60), (side * 0.62, -0.58)], rx, ry, rs, ra),
            BUTTER_YLW, width=5.2, rng=rng, opacity=0.88, wobble=1.0, hot_core=0.45,
        )
        c.paint_neon_stroke(
            v3b.xform_pts([(side * 0.46, -0.78), (side * 0.28, -0.90)], rx, ry, rs, ra),
            BUTTER_YLW, width=5.2, rng=rng, opacity=0.88, wobble=1.0, hot_core=0.45,
        )
    hat_pts = v3b.xform_pts([(-0.32, -0.30), (-0.42, -0.78), (-0.06, -0.66), (-0.02, -0.34)], rx, ry, rs, ra)
    c.paint_neon_stroke(hat_pts, CORAL_PNK, width=6.0, rng=rng, closed=True, opacity=0.92, wobble=1.1, hot_core=0.50)
    pom = v3b.xform_pts([(-0.04, -0.70)], rx, ry, rs, ra)[0]
    c.paint_neon_stroke([pom, (pom[0] + 1.5, pom[1] + 1.5)], CREAM_WHT, width=13.5, rng=rng, opacity=0.94, wobble=0.5, hot_core=0.65)
    for ex, ey in [(-0.16, -0.05), (0.16, -0.05)]:
        ep = v3b.xform_pts([(ex, ey)], rx, ry, rs, ra)[0]
        c.paint_neon_stroke([ep, (ep[0] + 1.2, ep[1] + 1.2)], BUTTER_YLW, width=8.0, rng=rng, opacity=0.95, wobble=0.3, hot_core=0.65)
    nose = v3b.xform_pts([(0.0, 0.14)], rx, ry, rs, ra)[0]
    c.paint_neon_stroke([nose, (nose[0] + 1.5, nose[1] + 1.5)], "#FF5238", width=16.5, rng=rng, opacity=0.95, wobble=0.4, hot_core=0.42)

    # Mid-right mint heart + blush star
    c.paint_neon_stroke(
        v3b.hand_heart_pts(1366, 488, 92, angle_deg=22),
        MINT_AQUA, width=8.4, rng=rng, closed=True, opacity=0.93, wobble=1.5, hot_core=0.52,
    )
    v3f._paint_two_tone_star(
        c, rng, 1296, 326, 46, 21, 18, BLUSH_PNK, BUTTER_YLW, (-3.0, 2.0), 6.8, fill_op=0.64
    )

    # Bottom-left double ribbon bow
    bx, by, bs, ba = 148, 828, 94, -14
    c.paint_neon_stroke(v3b.xform_pts([(0.0, 0.0), (-0.42, -0.34), (-0.82, -0.22), (-0.74, 0.18), (-0.28, 0.14)], bx, by, bs, ba), STRAWBERRY, width=7.5, rng=rng, closed=True, opacity=0.94, wobble=1.4, hot_core=0.52)
    c.paint_neon_stroke(v3b.xform_pts([(0.0, 0.0), (0.42, -0.34), (0.82, -0.22), (0.74, 0.18), (0.28, 0.14)], bx, by, bs, ba), STRAWBERRY, width=7.5, rng=rng, closed=True, opacity=0.94, wobble=1.4, hot_core=0.52)
    c.paint_neon_stroke(v3b.xform_pts([(-0.04, 0.08), (-0.34, 0.42), (-0.54, 0.78)], bx, by, bs, ba), CORAL_PNK, width=6.8, rng=rng, opacity=0.92, wobble=1.3, hot_core=0.50)
    c.paint_neon_stroke(v3b.xform_pts([(0.06, 0.08), (0.36, 0.44), (0.58, 0.74)], bx, by, bs, ba), CORAL_PNK, width=6.8, rng=rng, opacity=0.92, wobble=1.3, hot_core=0.50)

    # Bottom-right spiral Christmas tree + star + bell + mini charms
    tx, ty, ts = 1324, 816, 118
    tree_spiral = v3b.xform_pts([
        (0.0, -0.78), (-0.24, -0.44), (0.22, -0.44), (-0.42, -0.06), (0.40, -0.06),
        (-0.62, 0.38), (0.58, 0.38), (0.08, 0.40), (0.04, 0.74), (-0.10, 0.76), (-0.08, 0.42),
    ], tx, ty, ts, -6)
    c.paint_neon_stroke(tree_spiral, MINT_AQUA, width=7.2, rng=rng, opacity=0.93, wobble=1.6, hot_core=0.52)
    v3f._paint_two_tone_star(c, rng, tx - 6, ty - 118, 30, 14, -8, BUTTER_YLW, CORAL_ORG, (2.2, -1.8), 5.4, fill_op=0.72)

    # Bottom center coral-orange cropped heart
    c.paint_neon_stroke(v3b.hand_heart_pts(760, 932, 82, angle_deg=10), CORAL_ORG, width=8.0, rng=rng, closed=True, opacity=0.92, wobble=1.4, hot_core=0.52)

    # Dense perimeter mini hearts, stars, <3, bell, sparkles & glints
    for hx, hy, hs, ha, hcol in [
        (322, 94, 22, -18, BUTTER_YLW),
        (56, 316, 20, 14, CORAL_PNK),
        (1386, 242, 22, -16, "#DDA8FF"),
        (1062, 882, 24, -14, STRAWBERRY),
        (444, 892, 21, 18, MINT_AQUA),
    ]:
        c.paint_neon_stroke(v3b.hand_heart_pts(hx, hy, hs, angle_deg=ha), hcol, width=5.0, rng=rng, closed=True, opacity=0.90, wobble=0.9, hot_core=0.50)

    v3f._paint_two_tone_star(c, rng, 962, 108, 25, 11, 16, SKY_BLUE, BUTTER_YLW, (-2.0, 1.5), 4.8, fill_op=0.66)
    v3f._paint_two_tone_star(c, rng, 1344, 636, 24, 11, -14, CORAL_ORG, STRAWBERRY, (2.0, -1.5), 4.8, fill_op=0.66)
    v3f._paint_two_tone_star(c, rng, 588, 896, 23, 10, 10, MINT_AQUA, CREAM_WHT, (-1.8, 1.8), 4.6, fill_op=0.68)

    # Mini '<3' & bell
    c.paint_neon_stroke(v3b.xform_pts([(0.34, -0.34), (-0.28, 0.0), (0.34, 0.34)], 194, 344, 24, -8), BLUSH_PNK, width=4.8, rng=rng, opacity=0.88, wobble=0.8, hot_core=0.48)
    c.paint_neon_stroke(v3b.xform_pts([(0.48, -0.34), (0.86, -0.22), (0.58, -0.02), (0.90, 0.16), (0.50, 0.34)], 194, 344, 24, -8), BLUSH_PNK, width=4.8, rng=rng, opacity=0.88, wobble=0.8, hot_core=0.48)
    bell_pts = v3b.xform_pts([(-0.26, -0.50), (0.26, -0.50), (0.44, 0.16), (0.62, 0.44), (-0.62, 0.44), (-0.44, 0.16)], 68, 692, 30, -12)
    c.paint_neon_stroke(bell_pts, BUTTER_YLW, width=5.2, rng=rng, closed=True, opacity=0.90, wobble=0.9, hot_core=0.50)
    cl_p = v3b.xform_pts([(0.0, 0.56)], 68, 692, 30, -12)[0]
    c.paint_neon_stroke([cl_p, (cl_p[0] + 1.0, cl_p[1] + 1.0)], CORAL_PNK, width=8.0, rng=rng, opacity=0.94, wobble=0.3, hot_core=0.60)

    for sx, sy, srad, sang, scol in [
        (246, 214, 24, 8, CORAL_ORG),
        (434, 72, 16, 14, CORAL_ORG),
        (884, 134, 16, -12, BUTTER_YLW),
        (1384, 396, 22, -9, CORAL_ORG),
        (332, 876, 28, 12, CORAL_ORG),
        (934, 886, 20, -6, BUTTER_YLW),
    ]:
        v3f._paint_four_point_sparkle(c, rng, sx, sy, srad, sang, scol, width=7.0 if srad >= 22 else 5.4)

    for px, py, pr, col in [
        (172, 434, 13, SKY_BLUE), (664, 152, 12, CREAM_WHT), (1034, 156, 13, BUTTER_YLW),
        (1248, 686, 13, MINT_AQUA), (262, 744, 12, BLUSH_PNK), (1162, 884, 13, SKY_BLUE),
    ]:
        v3f._paint_plus_glint(c, rng, px, py, pr, col, width=5.4)

    return c.rgb, c.a


def build_xmas_snow_landscape() -> Tuple[np.ndarray, np.ndarray]:
    """3:2 landscape (1440x960) layout matching 03 圣诞雪夜 frost + ring bokeh style."""
    c = v3b.LinearOverlayCanvas(LW, LH)
    rng = np.random.default_rng(20261225 + 98)

    ICE_WHT = "#EEF6FF"
    ICE_BLUE = "#86D8FF"
    GOLD_BOK = "#FFDF86"
    PINK_BOK = "#FFA6C4"
    CREAM_BOK = "#FFF5E0"
    QUARTZ_AMB = "#FF9248"

    # 6 organic defocused frost crystals around landscape perimeter
    v3f._paint_organic_frost_crystal(c, rng, 112, 158, 108, 16, ICE_WHT, ICE_BLUE, 12.0)
    v3f._paint_organic_frost_crystal(c, rng, 1340, 442, 78, -12, ICE_WHT, ICE_BLUE, 10.5)
    v3f._paint_organic_frost_crystal(c, rng, 108, 796, 72, 28, ICE_BLUE, ICE_WHT, 10.0)
    v3f._paint_organic_frost_crystal(c, rng, 712, 88, 48, -8, ICE_WHT, ICE_BLUE, 8.6)
    v3f._paint_organic_frost_crystal(c, rng, 62, 472, 44, 22, ICE_BLUE, ICE_WHT, 8.4)
    v3f._paint_organic_frost_crystal(c, rng, 688, 876, 46, 12, ICE_WHT, ICE_BLUE, 8.6)

    # Ring bokeh clusters
    bokeh_specs = [
        (1262, 118, 46, GOLD_BOK, 0.56), (1182, 198, 32, PINK_BOK, 0.52),
        (1344, 242, 50, CREAM_BOK, 0.50), (1106, 94, 22, GOLD_BOK, 0.46),
        (372, 92, 34, GOLD_BOK, 0.46), (294, 164, 20, PINK_BOK, 0.44),
        (224, 848, 42, PINK_BOK, 0.54), (322, 896, 28, GOLD_BOK, 0.52),
        (986, 864, 38, GOLD_BOK, 0.54), (1076, 798, 24, PINK_BOK, 0.48),
        (194, 304, 24, ICE_BLUE, 0.46), (68, 368, 18, GOLD_BOK, 0.46),
        (1342, 336, 26, PINK_BOK, 0.48), (1264, 624, 24, GOLD_BOK, 0.48),
        (838, 904, 28, ICE_BLUE, 0.48), (528, 876, 20, PINK_BOK, 0.46),
    ]
    for bx, by, br, bcol, bop in bokeh_specs:
        v3f._paint_ring_bokeh(c, bx, by, br, bcol, bop, rng)

    # Drifting snow flecks & mini 4-point sparkles
    for dx, dy, dr in [
        (258, 72, 8), (546, 68, 6), (866, 98, 6), (1034, 192, 7),
        (78, 336, 9), (144, 578, 6), (58, 654, 8), (1346, 692, 9),
        (422, 842, 7), (766, 904, 7), (146, 908, 8), (618, 916, 6),
        (456, 174, 5), (968, 134, 5), (1222, 272, 6), (254, 718, 6),
        (1378, 562, 6), (1142, 886, 5),
    ]:
        v3f._paint_ring_bokeh(c, dx, dy, dr, ICE_WHT, rng.uniform(0.55, 0.78), rng)

    for sx, sy, srad, sang, scol in [
        (292, 236, 16, 8, ICE_BLUE), (1224, 314, 18, -6, GOLD_BOK),
        (244, 698, 16, 14, ICE_BLUE), (524, 142, 13, -10, ICE_BLUE),
        (932, 146, 14, 16, GOLD_BOK), (1338, 574, 15, -8, ICE_BLUE),
        (194, 566, 13, 12, PINK_BOK), (916, 892, 14, -14, GOLD_BOK),
    ]:
        v3f._paint_four_point_sparkle(c, rng, sx, sy, srad, sang, scol, width=5.2)

    # Bottom-right quartz 12·25
    q_x, q_y, q_ang = 1178, 884, -3.0
    rad_q = math.radians(q_ang)
    for ch, dx_q in [("1", 0), ("2", 34), (".", 66), ("2", 96), ("5", 136)]:
        gx = q_x + dx_q * math.cos(rad_q)
        gy = q_y + dx_q * math.sin(rad_q)
        if ch == ".":
            c.paint_neon_stroke([(gx, gy + 2), (gx + 1.5, gy + 3.5)], QUARTZ_AMB, width=10.0, rng=rng, opacity=0.94, wobble=0.3, hot_core=0.60)
        elif ch in v3f.HAND_SCRIPT_STROKES:
            for st in v3f.HAND_SCRIPT_STROKES[ch]:
                c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, 36.0, q_ang), QUARTZ_AMB, width=6.6, rng=rng, opacity=0.94, wobble=0.7, hot_core=0.58)
        else:
            for st in v3b.MARKER_DIGITS["2"]:
                c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, 36.0, q_ang), QUARTZ_AMB, width=6.6, rng=rng, opacity=0.94, wobble=0.7, hot_core=0.58)

    return c.rgb, c.a


def build_ny_wish_landscape() -> Tuple[np.ndarray, np.ndarray]:
    """3:2 landscape (1440x960) layout matching 04 元旦星愿 neon doodle style."""
    c = v3b.LinearOverlayCanvas(LW, LH)
    rng = np.random.default_rng(20270101 + 97)

    BUTTER_YLW = "#FFEE84"
    STRAWBERRY = "#FF6AA2"
    CORAL_ORG = "#FF8446"
    SKY_BLUE = "#9AE4FF"
    MINT_AQUA = "#8FF5DC"
    BLUSH_PNK = "#FFB8D0"
    CREAM_WHT = "#FFFDF4"
    LILAC_PNK = "#E2AEFF"

    def paint_flower(fx: float, fy: float, rad: float, col: str, angle: float, w: float = 6.8) -> None:
        pts = []
        for p in range(10):
            ang = math.radians(angle) + p * (math.pi / 5) + rng.normal(0.0, 0.06)
            rr = rad * (1.0 if p % 2 == 0 else 0.42) * rng.uniform(0.90, 1.12)
            pts.append((fx + rr * math.cos(ang), fy + rr * math.sin(ang)))
        c.paint_neon_stroke(pts, col, width=w, rng=rng, closed=True, opacity=0.90, wobble=1.3, hot_core=0.45)

    # Top-left two-tone hero star + butter squiggle + sky-blue star + crescent moon
    v3f._paint_two_tone_star(c, rng, 128, 128, 64, 30, -14, BUTTER_YLW, STRAWBERRY, (4.0, -3.0), 7.8, fill_op=0.68)
    c.paint_neon_stroke(
        v3b.xform_pts([
            (-0.85, -0.18), (-0.52, -0.48), (-0.18, -0.32), (0.04, 0.06),
            (-0.12, 0.34), (-0.34, 0.14), (-0.10, -0.22), (0.28, -0.12), (0.55, 0.24), (0.85, 0.02),
        ], 464, 92, 84, -12),
        BUTTER_YLW, width=7.0, rng=rng, wobble=1.4, opacity=0.90, hot_core=0.50,
    )
    v3f._paint_two_tone_star(c, rng, 728, 92, 36, 17, 20, SKY_BLUE, BUTTER_YLW, (-2.8, 2.2), 6.0, fill_op=0.66)
    c.paint_neon_stroke(
        v3b.xform_pts([
            (0.28, -0.78), (-0.18, -0.62), (-0.42, -0.20), (-0.38, 0.28),
            (-0.08, 0.68), (0.38, 0.78), (0.04, 0.44), (-0.06, 0.04), (0.04, -0.40),
        ], 884, 96, 26, 18),
        BUTTER_YLW, width=5.4, rng=rng, closed=True, opacity=0.90, wobble=1.0, hot_core=0.52,
    )

    # Top-right hollow "HELLO 2027! :)"
    hello_x, hello_y, hello_ang = 1138, 98, -10.0
    rad_h = math.radians(hello_ang)
    for ch, dx_l, dy_l, sc_l in [("H", 0, 0, 50), ("E", 50, 3, 48), ("L", 98, 1, 46), ("L", 142, 4, 46), ("O", 192, -2, 50)]:
        gx = hello_x + dx_l * math.cos(rad_h) - dy_l * math.sin(rad_h)
        gy = hello_y + dx_l * math.sin(rad_h) + dy_l * math.cos(rad_h)
        ga = hello_ang + rng.uniform(-5.0, 5.0)
        if ch == "O":
            c.paint_neon_stroke(v3b.xform_pts(v3b.HOLLOW_GLYPHS["O_OUTER"], gx, gy, sc_l, ga), STRAWBERRY, width=5.4, rng=rng, closed=True, opacity=0.92, wobble=0.9, hot_core=0.50)
            c.paint_neon_stroke(v3b.xform_pts(v3b.HOLLOW_GLYPHS["O_INNER"], gx, gy, sc_l, ga), STRAWBERRY, width=4.8, rng=rng, closed=True, opacity=0.90, wobble=0.8, hot_core=0.45)
        else:
            c.paint_neon_stroke(v3b.xform_pts(v3b.HOLLOW_GLYPHS[ch], gx, gy, sc_l, ga), STRAWBERRY, width=5.4, rng=rng, closed=True, opacity=0.92, wobble=0.9, hot_core=0.50)

    dx0, dy0, dang = 1184, 162, -7.5
    rad_d = math.radians(dang)
    for ch, dx_d, dy_d in [("2", 0, 0), ("0", 42, 2), ("2", 84, -2), ("7", 126, 1), ("!", 162, -1)]:
        gx = dx0 + dx_d * math.cos(rad_d) - dy_d * math.sin(rad_d)
        gy = dy0 + dx_d * math.sin(rad_d) + dy_d * math.cos(rad_d)
        ga = dang + rng.uniform(-4.5, 4.5)
        for st in v3b.MARKER_DIGITS[ch]:
            c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, 42, ga), BUTTER_YLW, width=6.6, rng=rng, closed=(ch == "0"), opacity=0.95, wobble=0.8, hot_core=0.60)
        if ch == "!":
            dp = v3b.xform_pts([(0.0, 0.36)], gx, gy, 42, ga)[0]
            c.paint_neon_stroke([dp, (dp[0] + 1.0, dp[1] + 1.0)], BUTTER_YLW, width=8.2, rng=rng, opacity=0.95, wobble=0.3, hot_core=0.65)
    scx, scy = dx0 + 200 * math.cos(rad_d), dy0 + 200 * math.sin(rad_d)
    for ex_l, ey_l in [(-9, -9), (-9, 9)]:
        ep = (scx + ex_l * math.cos(rad_d) - ey_l * math.sin(rad_d), scy + ex_l * math.sin(rad_d) + ey_l * math.cos(rad_d))
        c.paint_neon_stroke([ep, (ep[0] + 1, ep[1] + 1)], BUTTER_YLW, width=7.0, rng=rng, opacity=0.95, wobble=0.2, hot_core=0.60)
    c.paint_neon_stroke(v3b.xform_pts([(0.06, -0.30), (0.28, 0.0), (0.06, 0.30)], scx + 4, scy, 34, dang - 6), BUTTER_YLW, width=6.0, rng=rng, opacity=0.95, wobble=0.7, hot_core=0.55)

    # Left-side bunny & lower-left sky star; right-side coral heart & bottom-right bear head
    bx, by, bs, ba = 62, 412, 82, 84
    bunny = v3b.xform_pts([
        (-0.46, 0.36), (-0.54, 0.02), (-0.42, -0.34), (-0.28, -0.82), (-0.18, -1.04),
        (-0.06, -0.80), (-0.12, -0.38), (0.06, -0.40), (0.14, -0.84), (0.26, -1.06),
        (0.36, -0.80), (0.24, -0.36), (0.46, -0.10), (0.50, 0.24), (0.34, 0.44), (0.0, 0.50),
    ], bx, by, bs, ba)
    c.paint_neon_stroke(bunny, BUTTER_YLW, width=6.8, rng=rng, closed=True, opacity=0.92, wobble=1.4, hot_core=0.55)
    for ex, ey in [(-0.12, -0.02), (0.14, -0.01)]:
        ep = v3b.xform_pts([(ex, ey)], bx, by, bs, ba)[0]
        c.paint_neon_stroke([ep, (ep[0] + 1.2, ep[1] + 1.2)], BUTTER_YLW, width=8.2, rng=rng, opacity=0.95, wobble=0.3, hot_core=0.65)
    for w_pts in [[(0.28, 0.14), (0.56, 0.08)], [(0.30, 0.24), (0.58, 0.28)], [(-0.26, 0.15), (-0.54, 0.10)]]:
        c.paint_neon_stroke(v3b.xform_pts(w_pts, bx, by, bs, ba), BUTTER_YLW, width=4.4, rng=rng, opacity=0.88, wobble=0.7, hot_core=0.45)

    c.paint_neon_stroke(v3b.hand_heart_pts(1392, 434, 96, angle_deg=-22), CORAL_ORG, width=8.6, rng=rng, closed=True, opacity=0.93, wobble=1.6, hot_core=0.55)
    v3f._paint_two_tone_star(c, rng, 134, 804, 56, 26, 14, SKY_BLUE, BUTTER_YLW, (-3.6, 2.6), 7.4, fill_op=0.66)

    bear_x, bear_y, bear_s, bear_a = 1324, 834, 78, -16
    bear_head = v3b.xform_pts([
        (-0.56, 0.14), (-0.52, -0.22), (-0.64, -0.38), (-0.52, -0.56), (-0.30, -0.46),
        (0.0, -0.42), (0.30, -0.46), (0.52, -0.56), (0.64, -0.38), (0.52, -0.22),
        (0.56, 0.14), (0.38, 0.42), (0.0, 0.48), (-0.38, 0.42),
    ], bear_x, bear_y, bear_s, bear_a)
    c.paint_neon_stroke(bear_head, BUTTER_YLW, width=7.0, rng=rng, closed=True, opacity=0.92, wobble=1.4, hot_core=0.55)
    for ex, ey in [(-0.16, -0.02), (0.16, -0.02)]:
        ep = v3b.xform_pts([(ex, ey)], bear_x, bear_y, bear_s, bear_a)[0]
        c.paint_neon_stroke([ep, (ep[0] + 1.2, ep[1] + 1.2)], BUTTER_YLW, width=8.2, rng=rng, opacity=0.95, wobble=0.3, hot_core=0.65)
    c.paint_neon_stroke(v3b.xform_pts([(-0.10, 0.14), (0.0, 0.22), (0.10, 0.14)], bear_x, bear_y, bear_s, bear_a), CORAL_ORG, width=5.2, rng=rng, opacity=0.90, wobble=0.7, hot_core=0.45)

    # Extra flowers, hearts, mini stars & sparkles along safe margins
    paint_flower(78, 636, 30, STRAWBERRY, -18, 6.4)
    paint_flower(1332, 622, 28, CORAL_ORG, 26, 6.2)
    paint_flower(582, 162, 18, CORAL_ORG, 12, 5.2)
    paint_flower(756, 898, 20, LILAC_PNK, 20, 5.4)
    v3f._paint_two_tone_star(c, rng, 982, 888, 38, 18, -22, BLUSH_PNK, CORAL_ORG, (2.6, -1.8), 6.0, fill_op=0.66)
    v3f._paint_two_tone_star(c, rng, 68, 246, 22, 10, -18, LILAC_PNK, BUTTER_YLW, (2.0, -1.4), 4.6, fill_op=0.66)
    v3f._paint_two_tone_star(c, rng, 1346, 266, 20, 9, 24, STRAWBERRY, MINT_AQUA, (-1.8, 1.8), 4.6, fill_op=0.66)
    v3f._paint_two_tone_star(c, rng, 344, 884, 22, 10, -12, BUTTER_YLW, STRAWBERRY, (1.8, -1.8), 4.6, fill_op=0.66)
    c.paint_neon_stroke(v3b.hand_heart_pts(264, 208, 30, 14), MINT_AQUA, width=5.6, rng=rng, closed=True, opacity=0.86, wobble=1.0, hot_core=0.48)
    c.paint_neon_stroke(v3b.hand_heart_pts(1152, 864, 22, 18), SKY_BLUE, width=5.0, rng=rng, closed=True, opacity=0.88, wobble=0.9, hot_core=0.50)

    for sx, sy, srad, sang, scol in [
        (244, 148, 22, 8, CORAL_ORG), (1338, 342, 26, -6, CORAL_ORG), (266, 886, 30, 12, CORAL_ORG),
        (1002, 148, 16, -14, BUTTER_YLW), (484, 868, 16, 10, BUTTER_YLW),
    ]:
        v3f._paint_four_point_sparkle(c, rng, sx, sy, srad, sang, scol, width=7.5 if srad >= 22 else 5.2)

    for px, py, pr, col in [
        (648, 144, 14, MINT_AQUA), (894, 892, 14, SKY_BLUE), (402, 898, 15, BUTTER_YLW), (1244, 522, 12, CREAM_WHT),
    ]:
        v3f._paint_plus_glint(c, rng, px, py, pr, col, width=5.4)

    return c.rgb, c.a


def build_ny_filmroll_landscape() -> Tuple[np.ndarray, np.ndarray]:
    """3:2 landscape (1440x960) layout matching 06 元旦胶卷 Ref-16 canisters + leaders + rings."""
    c = v3b.LinearOverlayCanvas(LW, LH)
    rng = np.random.default_rng(20270101 + 116)

    # Whisper-thin overlapping rings
    for rx, ry, rr, rcol, rw in [
        (824, 152, 58, "#FFF4E4", 5.0),
        (874, 200, 36, "#FFE2A4", 4.2),
        (274, 738, 62, "#FFF6EC", 4.8),
        (322, 786, 38, "#96E8FF", 4.0),
        (164, 342, 30, "#FFE6B2", 3.8),
        (1192, 712, 32, "#FFF4E4", 3.8),
    ]:
        ring_pts = [(rx + rr * math.cos(t), ry + rr * math.sin(t)) for t in np.linspace(0, 2 * math.pi, 22, endpoint=False)]
        c.paint_neon_stroke(ring_pts, rcol, width=rw, rng=rng, closed=True, opacity=0.72, wobble=0.9, hot_core=0.55)

    # Glowing amber 35mm filmstrip leaders
    v3f._draw_filmstrip_leader(c, 58, 434, 138, 56, -26, "#FF8A38")
    v3f._draw_filmstrip_leader(c, 1188, 286, 132, 54, 16, "#FF9A46")
    v3f._draw_filmstrip_leader(c, 1326, 764, 148, 58, -18, "#FF8434")
    v3f._draw_filmstrip_leader(c, 1086, 68, 110, 46, 22, "#FF9A46")
    v3f._draw_filmstrip_leader(c, 488, 892, 114, 46, -9, "#FF8A38")

    # 6 soft-focus cylindrical mini 35mm canisters (ZERO brand names!)
    v3f._draw_rotated_mini_canister(c, 154, 166, 136, -19, "#F6BACB", "#FCEEF2", "#DFB974", "2027", "800", rng)
    v3f._draw_rotated_mini_canister(c, 1296, 174, 130, 24, "#86E4C6", "#F6FAF5", "#FF7898", "36 EXP", "200", rng)
    v3f._draw_rotated_mini_canister(c, 1338, 496, 134, 32, "#FFE57E", "#FFF7EB", "#FF6450", "HAPPY", "2027", rng)
    v3f._draw_rotated_mini_canister(c, 108, 766, 136, -14, "#D2B4FF", "#FAF2FF", "#E8BE6C", "LUCKY", "400", rng)
    v3f._draw_rotated_mini_canister(c, 562, 58, 100, 15, "#FFA492", "#FFF4EE", "#FFE066", "27", "400", rng)
    v3f._draw_rotated_mini_canister(c, 962, 902, 100, -20, "#9EE0FF", "#F5FAFF", "#FF7BA8", "NEW", "800", rng)

    # Amber rebate stamps '36' & '27A'
    def draw_rebate(txt: str, rx0: float, ry0: float, ang: float, sc: float) -> None:
        rad_r = math.radians(ang)
        ca, sa = math.cos(rad_r), math.sin(rad_r)
        for idx, ch in enumerate(txt):
            gx = rx0 + idx * (sc * 0.85) * ca
            gy = ry0 + idx * (sc * 0.85) * sa
            if ch == "3":
                st = [(-0.22, -0.36), (0.18, -0.36), (-0.06, -0.02), (0.22, 0.16), (-0.02, 0.42), (-0.24, 0.34)]
                c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, sc, ang), "#FFB06A", width=4.4, rng=rng, opacity=0.84, wobble=0.6, hot_core=0.52)
            elif ch == "6":
                st = [(0.16, -0.40), (-0.18, -0.18), (-0.22, 0.24), (0.04, 0.40), (0.24, 0.18), (0.02, -0.02), (-0.20, 0.12)]
                c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, sc, ang), "#FFB06A", width=4.4, rng=rng, opacity=0.84, wobble=0.6, hot_core=0.52)
            elif ch.upper() == "A":
                for st in [[(-0.26, 0.40), (0.0, -0.42), (0.26, 0.40)], [(-0.16, 0.12), (0.16, 0.12)]]:
                    c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, sc, ang), "#FFB06A", width=4.4, rng=rng, opacity=0.84, wobble=0.6, hot_core=0.52)
            else:
                for st in v3b.MARKER_DIGITS[ch]:
                    c.paint_neon_stroke(v3b.xform_pts(st, gx, gy, sc, ang), "#FFB06A", width=4.4, rng=rng, closed=False, opacity=0.84, wobble=0.6, hot_core=0.52)

    draw_rebate("36", 704, 88, 4.0, 24.0)
    draw_rebate("27a", 1078, 862, -6.0, 24.0)

    for sx, sy, ro, ri, ang, fcol, rcol in [
        (364, 118, 30, 13, -18, "#FFEE84", "#FFF5CC"),
        (1148, 868, 34, 15, 22, "#9CE4FF", "#FFE884"),
        (78, 286, 20, 9, 12, "#FFB8D2", "#FFE688"),
        (964, 124, 19, 8, -14, "#A4F2DC", "#FFF4E4"),
        (1344, 346, 20, 9, 18, "#FFEE84", "#FF9A68"),
        (264, 892, 22, 10, -20, "#D8BAFF", "#FFF4E4"),
        (724, 902, 18, 8, -12, "#9CE4FF", "#FFF4E4"),
    ]:
        v3f._paint_two_tone_star(c, rng, sx, sy, ro, ri, ang, fcol, rcol, (1.8, -1.4), 4.2, fill_op=0.78)

    for sx, sy, srad, sang, scol in [
        (74, 594, 24, 6, "#FFF2DF"), (1246, 622, 25, -8, "#FFE296"),
        (612, 108, 18, 12, "#FFF4E4"), (1176, 178, 17, 14, "#FFF4E4"),
        (1378, 636, 17, -6, "#9CE4FF"), (102, 898, 18, 10, "#FFF4E4"),
    ]:
        v3f._paint_four_point_sparkle(c, rng, sx, sy, srad, sang, scol, width=6.0)

    for px, py, pr, col in [
        (1248, 434, 13, "#FFF6EA"), (246, 236, 11, "#FFE688"), (1022, 212, 11, "#A4F2DC"), (1134, 788, 11, "#FFE688"),
    ]:
        v3f._paint_plus_glint(c, rng, px, py, pr, col, width=5.0)

    return c.rgb, c.a


def compute_linear_emask(ov_rgb: np.ndarray, ov_a: np.ndarray, preset: str) -> np.ndarray:
    """Exact v3 Step A & B pre-exposure energy field in linear light."""
    cfg = v3f.OPTICAL_PRESETS[preset]
    h, w = ov_rgb.shape[:2]
    scale = min(w, h) / 1080.0
    ov_lin_raw = (np.clip(ov_rgb, 0.0, 1.0) ** 2.2) * np.clip(ov_a, 0.0, 1.0)[..., None]
    grain_var = v3b.multi_octave_grain_field(h, w, seed=cfg["seed"])
    ov_lin_raw = ov_lin_raw * (0.91 + 0.18 * grain_var[..., None])

    opt_sigma = tuple(s * scale for s in cfg["opt_sigma"])
    p_opt = v3b.gaussian_blur_f32(ov_lin_raw, opt_sigma)

    near_halo = (
        v3b.gaussian_blur_f32(p_opt, cfg["near_sigma"] * scale)
        * np.array(cfg["near_tint"], dtype=np.float32)
        * cfg["near_w"]
    )
    far_halo = (
        v3b.gaussian_blur_f32(p_opt, cfg["far_sigma"] * scale)
        * np.array(cfg["far_tint"], dtype=np.float32)
        * cfg["far_w"]
    )
    e_mask = cfg["core_gain"] * p_opt + near_halo + far_halo
    return np.maximum(e_mask, 0.0).astype(np.float32)


def compand_encode_u8(e_mask: np.ndarray) -> np.ndarray:
    """Encode non-negative HDR E_mask into companded 8-bit RGB with exact zero deadzone."""
    e = np.clip(e_mask, 0.0, COMPAND_MAX_E)
    y = e / (e + COMPAND_K)
    u = np.sqrt(np.clip(y / COMPAND_Y_MAX, 0.0, 1.0))
    q = np.rint(u * 255.0).astype(np.uint8)
    # Force strictly 0 where optical energy is below threshold so central frame stays untouched & tiny.
    q[e_mask < 1.2e-3] = 0
    return q


def compand_decode_f32(u8: np.ndarray) -> np.ndarray:
    """Exact inverse matching C++ 256-entry LUT."""
    lut = np.zeros(256, dtype=np.float32)
    for i in range(1, 256):
        u = i / 255.0
        y = (u * u) * COMPAND_Y_MAX
        lut[i] = (y * COMPAND_K) / max(1.0 - y, 1e-5)
    return lut[u8]


def apply_step_c_preview(base_img: Image.Image, e_mask_u8: np.ndarray, preset: str) -> Image.Image:
    """Simulate exact C++ runtime Step C decode + bilinear upsample + invertible film shoulder."""
    cfg = v3f.OPTICAL_PRESETS[preset]
    h, w = base_img.height, base_img.width
    e_low = compand_decode_f32(e_mask_u8)
    # Bilinear upsample on decoded linear energy (matches C++ bilinear_sample)
    e_imgs = [
        np.asarray(Image.fromarray(e_low[..., c]).resize((w, h), Image.Resampling.BILINEAR), dtype=np.float32)
        for c in range(3)
    ]
    e_mask = np.stack(e_imgs, axis=-1)

    base_srgb = np.asarray(base_img, dtype=np.float32) / 255.0
    kappa = 0.84
    l_s = np.clip(base_srgb, 0.0, 1.0) ** 2.2
    e_s = l_s / (1.0 - kappa * np.minimum(l_s, 0.905))
    e_tot = e_s + e_mask

    hi_wash = np.clip((l_s.mean(axis=-1, keepdims=True) - 0.58) / 0.42, 0.0, 1.0)
    chroma_shift = e_mask - e_mask.mean(axis=-1, keepdims=True) * 0.58
    e_tot = np.maximum(e_tot + chroma_shift * hi_wash * 0.24, 0.0)

    mask_presence = np.clip(e_mask.max(axis=-1, keepdims=True) * 0.65, 0.0, 1.0)
    excess = np.maximum(e_tot - cfg["spill_thresh"], 0.0)
    e_tot = e_tot + excess.mean(axis=-1, keepdims=True) * cfg["spill_strength"] * mask_presence

    l_out = e_tot / (1.0 + kappa * e_tot)
    out_srgb = np.clip(l_out, 0.0, 1.0) ** (1.0 / 2.2)
    return Image.fromarray((out_srgb * 255.0).round().astype(np.uint8))


def main() -> None:
    specs = [
        ("xmas_doodle", v3b.build_xmas_doodle_overlay, v3f.build_xmas_doodle_landscape, "素材/petar-avramoski-fCDU6Mbu_sE-unsplash.jpg", (0.50, 0.45)),
        ("xmas_heartbeat", v3f.build_xmas_heartbeat_overlay, build_xmas_heartbeat_landscape, "素材/rishi-q43OMBo_9ik-unsplash.jpg", (0.50, 0.50)),
        ("xmas_snow", v3f.build_xmas_snow_overlay, build_xmas_snow_landscape, "burcin-ergunt-WhoIXlYkkBI-unsplash.jpg", (0.44, 0.50)),
        ("ny_wish", v3b.build_ny_wish_overlay, build_ny_wish_landscape, "素材/florian-hahn-lxZlMhDwGdk-unsplash.jpg", (0.50, 0.50)),
        ("ny_fireworks", lambda: v3f.build_ny_fireworks_overlay((v3b.W, v3b.H), False), lambda: v3f.build_ny_fireworks_overlay((LW, LH), True), "素材/christian-lue-qQT7l54ERZM-unsplash.jpg", (0.42, 0.50)),
        ("ny_filmroll", v3f.build_ny_filmroll_overlay, build_ny_filmroll_landscape, "keithen-schwahn--lUPqlaH7Q4-unsplash.jpg", (0.54, 0.50)),
    ]

    total_bytes = 0
    preview_p = []
    preview_l = []

    for ov_id, fn_p, fn_l, sample_photo, centering in specs:
        for orient, fn, bake_size in [("p", fn_p, BAKE_PORTRAIT), ("l", fn_l, BAKE_LANDSCAPE)]:
            ov_rgb, ov_a = fn()
            e_mask = compute_linear_emask(ov_rgb, ov_a, ov_id)
            max_e = float(e_mask.max())
            zero_frac = float(np.mean(e_mask.max(axis=-1) < 1.2e-3)) * 100.0

            # Smooth downsample in linear HDR E_mask space before companding
            bw, bh = bake_size
            e_ds = np.stack([
                np.asarray(Image.fromarray(e_mask[..., c]).resize((bw, bh), Image.Resampling.LANCZOS), dtype=np.float32)
                for c in range(3)
            ], axis=-1)
            e_ds = np.maximum(e_ds, 0.0)
            q_u8 = compand_encode_u8(e_ds)

            out_path = OUT_OVERLAYS / f"{ov_id}_{orient}.png"
            Image.fromarray(q_u8).save(out_path, optimize=True)
            sz = out_path.stat().st_size
            total_bytes += sz
            print(f"{out_path.name}: {bw}x{bh} maxE={max_e:.2f} zero={zero_frac:.1f}% size={sz:,} B")

            # Build visual self-check row from baked PNG decoded via C++-exact inverse
            if orient == "p":
                base = v3f.load_base_any(sample_photo, (540, 720), centering, tune_mode=ov_id)
                preview_p.append((ov_id + " (P)", apply_step_c_preview(base, q_u8, ov_id)))
            else:
                land_photo = "素材/christian-lue-qQT7l54ERZM-unsplash.jpg" if ov_id == "ny_fireworks" else "alex-4krY7MiYiss-unsplash.jpg"
                base = v3f.load_base_any(land_photo, (720, 480), (0.50, 0.50), tune_mode=ov_id)
                preview_l.append((ov_id + " (L)", apply_step_c_preview(base, q_u8, ov_id)))

    # Copy approved 360px 3D canisters
    for fname_src, fname_dst in [
        ("seasonal_xmas_360.png", "seasonal_xmas.png"),
        ("seasonal_ny_360.png", "seasonal_ny.png"),
    ]:
        src = CANISTER_SRC / fname_src
        dst = OUT_CANISTERS / fname_dst
        if not src.is_file():
            raise FileNotFoundError(src)
        shutil.copy2(src, dst)
        sz = dst.stat().st_size
        total_bytes += sz
        print(f"{dst.name}: copied from {src.name}, size={sz:,} B")

    print(f"TOTAL SEASONAL ASSETS: {total_bytes:,} B ({total_bytes / 1024.0 / 1024.0:.2f} MiB)")

    # Save visual check sheet (6 portraits row 1, 6 landscapes row 2)
    cell_w = 360
    p_h = 480
    l_h = 240
    board = Image.new("RGB", (6 * cell_w + 7 * 16, p_h + l_h + 110), (14, 14, 16))
    d = ImageDraw.Draw(board)
    for idx, (label, img) in enumerate(preview_p):
        x = 16 + idx * (cell_w + 16)
        board.paste(img.resize((cell_w, p_h), Image.Resampling.LANCZOS), (x, 36))
        d.text((x + 6, 12), label, fill=(240, 210, 150))
    for idx, (label, img) in enumerate(preview_l):
        x = 16 + idx * (cell_w + 16)
        y = 36 + p_h + 44
        board.paste(img.resize((cell_w, l_h), Image.Resampling.LANCZOS), (x, y))
        d.text((x + 6, y - 22), label, fill=(180, 220, 250))
    check_path = Path("/tmp/seasonal_bake_check.jpg")
    board.save(check_path, quality=92)
    print(f"Saved check board: {check_path}")


if __name__ == "__main__":
    main()
