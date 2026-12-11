// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

public final class SceneLatitudePolicyTest {
    public static void main(String[] args) {
        testBypassWhenZero();
        testSchemaBoundsAndKneeOrdering();
        testHighlightMonotonicityAndMidgreyPreservation();
        testShadowMonotonicityAndBoundedLift();
        testInvalidInputsClampedSafely();
        System.out.println("SceneLatitudePolicyTest OK");
    }

    private static void testBypassWhenZero() {
        SceneLatitudePolicy.Params p = SceneLatitudePolicy.fromSliders(0.0, 0.0);
        check(!p.active, "0/0 must disable scene_latitude_active");
        check(p.highlightRoom == 0.0 && p.shadowRoom == 0.0, "0/0 rooms must be zero");
        check(SceneLatitudePolicy.stopDelta(4.5, p) == 0.0, "bypass highlight delta must be 0");
        check(SceneLatitudePolicy.stopDelta(-5.0, p) == 0.0, "bypass shadow delta must be 0");
    }

    private static void testSchemaBoundsAndKneeOrdering() {
        for (int h = 0; h <= 100; h += 10) {
            for (int s = 0; s <= 100; s += 10) {
                SceneLatitudePolicy.Params p = SceneLatitudePolicy.fromSliders(h, s);
                check(p.active == (h > 0 || s > 0), "active flag mismatch at " + h + "/" + s);
                check("power".equals(p.norm), "norm must be power");
                check(p.highlightKnee >= -24.0 && p.highlightKnee <= 24.0, "highlightKnee out of schema bounds");
                check(p.highlightRoom >= 0.0 && p.highlightRoom <= 24.0, "highlightRoom out of schema bounds");
                check(p.shadowKnee >= -24.0 && p.shadowKnee <= 24.0, "shadowKnee out of schema bounds");
                check(p.shadowRoom >= 0.0 && p.shadowRoom <= 24.0, "shadowRoom out of schema bounds");
                check(p.rolloff >= 1.0 && p.rolloff <= 4.0, "rolloff out of schema bounds");
                check(p.maxLift >= 0.25 && p.maxLift <= 12.0, "maxLift out of schema bounds");
                check(p.shadowKnee < p.highlightKnee, "shadowKnee must stay strictly below highlightKnee");
            }
        }
    }

    private static void testHighlightMonotonicityAndMidgreyPreservation() {
        double prevSrgb = 0.0;
        double prevRaw = 0.0;
        for (int h = 10; h <= 100; h += 10) {
            SceneLatitudePolicy.Params p = SceneLatitudePolicy.fromSliders(h, 0.0);
            check(p.shadowRoom == 0.0, "shadow branch must stay off when shadow=0");
            check(SceneLatitudePolicy.stopDelta(0.0, p) == 0.0, "mid-grey must remain exact 0");
            check(SceneLatitudePolicy.stopDelta(-4.0, p) == 0.0, "shadows untouched when shadow=0");
            double dSrgb = SceneLatitudePolicy.stopDelta(2.44, p);
            double dRaw = SceneLatitudePolicy.stopDelta(4.5, p);
            check(dSrgb < prevSrgb, "sRGB highlight compression must strengthen monotonically at " + h);
            check(dRaw < prevRaw, "RAW highlight compression must strengthen monotonically at " + h);
            check(dRaw < dSrgb, "stronger highlights must compress more than sRGB white");
            prevSrgb = dSrgb;
            prevRaw = dRaw;
        }
        SceneLatitudePolicy.Params full = SceneLatitudePolicy.fromSliders(100.0, 0.0);
        double dWhite = SceneLatitudePolicy.stopDelta(2.44, full);
        check(dWhite < -1.2 && dWhite > -1.8, "full highlight latitude should pull +2.44 stops by ~1.45 stops, got " + dWhite);
    }

    private static void testShadowMonotonicityAndBoundedLift() {
        double prevDark = 0.0;
        double prevDeep = 0.0;
        for (int s = 10; s <= 100; s += 10) {
            SceneLatitudePolicy.Params p = SceneLatitudePolicy.fromSliders(0.0, s);
            check(p.highlightRoom == 0.0, "highlight branch must stay off when highlight=0");
            check(SceneLatitudePolicy.stopDelta(0.0, p) == 0.0, "mid-grey must remain exact 0");
            check(SceneLatitudePolicy.stopDelta(3.0, p) == 0.0, "highlights untouched when highlight=0");
            double dDark = SceneLatitudePolicy.stopDelta(-4.0, p);
            double dDeep = SceneLatitudePolicy.stopDelta(-6.0, p);
            check(dDark > prevDark, "dark shadow lift must strengthen monotonically at " + s);
            check(dDeep > prevDeep, "deep shadow lift must strengthen monotonically at " + s);
            check(dDeep < p.maxLift, "bounded shadow lift must stay strictly below maxLift");
            prevDark = dDark;
            prevDeep = dDeep;
        }
        SceneLatitudePolicy.Params full = SceneLatitudePolicy.fromSliders(0.0, 100.0);
        double dDark = SceneLatitudePolicy.stopDelta(-4.0, full);
        check(dDark > 1.5 && dDark < 2.3, "full shadow latitude should lift -4 stops by ~1.9 stops, got " + dDark);
    }

    private static void testInvalidInputsClampedSafely() {
        SceneLatitudePolicy.Params nan = SceneLatitudePolicy.fromSliders(Double.NaN, -50.0);
        check(!nan.active, "NaN and negative inputs must clamp to 0/0 bypass");
        SceneLatitudePolicy.Params over = SceneLatitudePolicy.fromSliders(250.0, 250.0);
        SceneLatitudePolicy.Params exact = SceneLatitudePolicy.fromSliders(100.0, 100.0);
        check(over.highlightRoom == exact.highlightRoom && over.shadowRoom == exact.shadowRoom,
                "values above 100 must clamp to 100");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
