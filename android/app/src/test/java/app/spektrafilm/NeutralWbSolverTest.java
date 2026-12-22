// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

public final class NeutralWbSolverTest {
  public static void main(String[] args) {
    testNeutralGreyIsIdentity();
    testWarmCastCoolsDown();
    testCoolCastWarmsUp();
    testGreenCastAddsMagentaTint();
    testIncrementalReSampleFromExistingWb();
    testExtremeColorClampsCleanly();
    System.out.println("NeutralWbSolverTest: 6 tests passed");
  }

  private static void check(boolean cond, String msg) {
    if (!cond) throw new AssertionError(msg);
  }

  private static void testNeutralGreyIsIdentity() {
    NeutralWbSolver.Result r = NeutralWbSolver.solve(128, 128, 128, 0, 0);
    check(r.temperature == 0 && r.tint == 0 && !r.clamped,
        "Neutral grey must solve to (0, 0), got " + r.temperature + "," + r.tint);
  }

  private static void testWarmCastCoolsDown() {
    // Moderate warm cast (within ±18% linear WB range) reduces temperature without clamping.
    NeutralWbSolver.Result r = NeutralWbSolver.solve(168, 160, 152, 0, 0);
    check(r.temperature < -20, "Warm sample should reduce temperature, got " + r.temperature);
    check(!r.clamped, "Moderate warm cast should not clamp, got temp=" + r.temperature + " tint=" + r.tint);
  }

  private static void testCoolCastWarmsUp() {
    // Moderate cool cast (within ±18% linear WB range) increases temperature without clamping.
    NeutralWbSolver.Result r = NeutralWbSolver.solve(152, 160, 168, 0, 0);
    check(r.temperature > 20, "Cool sample should increase temperature, got " + r.temperature);
    check(!r.clamped, "Moderate cool cast should not clamp, got temp=" + r.temperature + " tint=" + r.tint);
  }

  private static void testGreenCastAddsMagentaTint() {
    // Moderate excess G requires positive tint (which reduces wb_g = 1 - 0.12*m) without clamping.
    NeutralWbSolver.Result r = NeutralWbSolver.solve(156, 162, 156, 0, 0);
    check(r.tint > 20, "Green cast should produce positive magenta tint, got " + r.tint);
    check(!r.clamped, "Moderate green cast should not clamp, got tint=" + r.tint);
    check(Math.abs(r.temperature) <= 2, "Pure green cast should keep temp near 0, got " + r.temperature);
  }

  private static void testIncrementalReSampleFromExistingWb() {
    // Suppose a neutral scene has current temp=+30, tint=+20 applied; sampling the resulting
    // shifted pixel must recover (0, 0) within rounding error.
    double t = 0.30, m = 0.20;
    double wr = 1.0 + 0.18 * t + 0.06 * m;
    double wg = 1.0 - 0.12 * m;
    double wb = 1.0 - 0.18 * t + 0.06 * m;
    double baseLin = 0.22;
    double sr = linearToSrgb(baseLin * wr) * 255.0;
    double sg = linearToSrgb(baseLin * wg) * 255.0;
    double sb = linearToSrgb(baseLin * wb) * 255.0;
    NeutralWbSolver.Result r = NeutralWbSolver.solve(sr, sg, sb, 30, 20);
    check(Math.abs(r.temperature) <= 1 && Math.abs(r.tint) <= 1,
        "Inverse WB solve must recover (0, 0), got " + r.temperature + "," + r.tint);
  }

  private static void testExtremeColorClampsCleanly() {
    NeutralWbSolver.Result r = NeutralWbSolver.solve(255, 20, 10, 0, 0);
    check(r.temperature == -100 && r.clamped,
        "Extreme red must clamp temperature to -100, got " + r.temperature + " clamped=" + r.clamped);
    check(r.tint >= -100 && r.tint <= 100, "Tint must remain in [-100, 100]");
  }

  private static double linearToSrgb(double l) {
    return l <= 0.0031308 ? 12.92 * l : 1.055 * Math.pow(l, 1.0 / 2.4) - 0.055;
  }
}
