// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

/**
 * Pure-Java mapping from user-facing darkroom latitude sliders (0..100 %) to
 * SpektraLab's pre-film linear Scene Latitude Mapping parameters (RFC-023).
 *
 * <p>When both sliders are 0, {@link Params#active} is {@code false} so the
 * engine skips the node structurally and renders byte-identically to legacy recipes.
 * When enabled, compression and bounded shadow lift act in linear space before
 * the film H&amp;D curve while keeping metered mid-grey (E = 0) strictly untouched.</p>
 */
final class SceneLatitudePolicy {
    static final String KEY_HIGHLIGHT = "scene_highlight_latitude";
    static final String KEY_SHADOW = "scene_shadow_latitude";

    static final String NORM_POWER = "power";
    static final double DEFAULT_ROLLOFF = 2.0;

    static final double HIGHLIGHT_KNEE_MIN = 0.20;
    static final double HIGHLIGHT_KNEE_MAX = 0.70;
    static final double HIGHLIGHT_ROOM_MIN = 0.85;

    static final double SHADOW_KNEE_MIN = -0.70;
    static final double SHADOW_KNEE_MAX = -0.30;
    static final double SHADOW_ROOM_MIN = 1.15;
    static final double MAX_LIFT_BASE = 0.45;
    static final double MAX_LIFT_SPAN = 2.35;

    static final double MAX_ROOM_STOPS = 24.0;

    static final class Params {
        final boolean active;
        final String norm;
        final double highlightKnee;
        final double highlightRoom;
        final double shadowKnee;
        final double shadowRoom;
        final double rolloff;
        final double maxLift;

        Params(boolean active, String norm, double highlightKnee, double highlightRoom,
               double shadowKnee, double shadowRoom, double rolloff, double maxLift) {
            this.active = active;
            this.norm = norm;
            this.highlightKnee = highlightKnee;
            this.highlightRoom = highlightRoom;
            this.shadowKnee = shadowKnee;
            this.shadowRoom = shadowRoom;
            this.rolloff = rolloff;
            this.maxLift = maxLift;
        }
    }

    private SceneLatitudePolicy() {}

    static double clampPercent(double percent) {
        if (!Double.isFinite(percent) || percent <= 0.0) return 0.0;
        if (percent >= 100.0) return 100.0;
        return percent;
    }

    static Params fromSliders(double highlightPercent, double shadowPercent) {
        double hi = clampPercent(highlightPercent);
        double sh = clampPercent(shadowPercent);
        if (hi <= 0.0 && sh <= 0.0) {
            return new Params(false, NORM_POWER, HIGHLIGHT_KNEE_MAX, 0.0,
                    SHADOW_KNEE_MIN, 0.0, DEFAULT_ROLLOFF, MAX_LIFT_BASE);
        }
        double th = hi / 100.0;
        double ts = sh / 100.0;

        double highlightKnee = HIGHLIGHT_KNEE_MAX - (HIGHLIGHT_KNEE_MAX - HIGHLIGHT_KNEE_MIN) * th;
        double highlightRoom = th <= 0.0 ? 0.0 : Math.min(MAX_ROOM_STOPS, HIGHLIGHT_ROOM_MIN / th);

        double shadowKnee = SHADOW_KNEE_MIN + (SHADOW_KNEE_MAX - SHADOW_KNEE_MIN) * ts;
        double shadowRoom = ts <= 0.0 ? 0.0 : Math.min(MAX_ROOM_STOPS, SHADOW_ROOM_MIN / ts);
        double maxLift = MAX_LIFT_BASE + MAX_LIFT_SPAN * ts;

        return new Params(true, NORM_POWER, highlightKnee, highlightRoom,
                shadowKnee, shadowRoom, DEFAULT_ROLLOFF, maxLift);
    }

    /**
     * Reference stop departure {@code d = f(E) - E} matching {@code spk_scene_latitude.comp}
     * and upstream {@code latitude_fit.cpp::delta}.
     */
    static double stopDelta(double stopE, Params p) {
        if (!p.active || !Double.isFinite(stopE)) return 0.0;
        double e = Math.max(-24.0, Math.min(24.0, stopE));
        double d = 0.0;
        if (p.highlightRoom > 0.0 && e > p.highlightKnee) {
            d = departure(e - p.highlightKnee, p.highlightRoom, p.rolloff);
        } else if (p.shadowRoom > 0.0 && e < p.shadowKnee) {
            d = -departure(p.shadowKnee - e, p.shadowRoom, p.rolloff);
        }
        if (d > 0.0) {
            double l = p.maxLift;
            d = d * l / Math.sqrt(l * l + d * d);
        }
        return d;
    }

    private static double departure(double excess, double room, double rolloff) {
        if (!(excess > 0.0)) return 0.0;
        if (rolloff == 2.0) {
            double r = Math.hypot(room, excess);
            return -(excess * excess * excess) / (r * (room + r));
        }
        if (rolloff == 1.0) {
            return -(excess * excess) / (room + excess);
        }
        return excess * (room / Math.pow(Math.pow(room, rolloff) + Math.pow(excess, rolloff), 1.0 / rolloff) - 1.0);
    }
}
