// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

/**
 * Closed-form neutral white-balance solver matching {@code edit_pipeline.cpp}'s Grade WB model:
 *
 * <pre>
 *   wb_r(t, m) = 1 + 0.18 * t + 0.06 * m
 *   wb_g(t, m) = 1 - 0.12 * m
 *   wb_b(t, m) = 1 - 0.18 * t + 0.06 * m
 * </pre>
 *
 * Given a sampled sRGB pixel {@code (r, g, b)} that already reflects the current {@code (curTemp,
 * curTint)} sliders, removes the current WB gains in linear sRGB space and solves for new {@code
 * (temp, tint)} in {@code [-100, +100]} that pull the sampled spot toward neutral grey (R = G = B).
 */
final class NeutralWbSolver {
  private NeutralWbSolver() {}

  static final class Result {
    final int temperature;
    final int tint;
    final boolean clamped;

    Result(int temperature, int tint, boolean clamped) {
      this.temperature = temperature;
      this.tint = tint;
      this.clamped = clamped;
    }
  }

  /**
   * Solves updated {@code (grade_temperature, grade_tint)} from an sRGB sample in {@code [0, 255]}.
   */
  static Result solve(
      double sampleR255,
      double sampleG255,
      double sampleB255,
      double currentTemp,
      double currentTint) {
    double lr = srgbToLinear(clamp01(sampleR255 / 255.0));
    double lg = srgbToLinear(clamp01(sampleG255 / 255.0));
    double lb = srgbToLinear(clamp01(sampleB255 / 255.0));

    // Guard against near-black samples that would blow up gain ratios.
    double floor = 1e-4;
    lr = Math.max(lr, floor);
    lg = Math.max(lg, floor);
    lb = Math.max(lb, floor);

    // Undo current WB gains to recover pre-WB neutral reference ratios.
    double ct = clamp(currentTemp, -100.0, 100.0) / 100.0;
    double cm = clamp(currentTint, -100.0, 100.0) / 100.0;
    double curWr = Math.max(0.2, 1.0 + 0.18 * ct + 0.06 * cm);
    double curWg = Math.max(0.2, 1.0 - 0.12 * cm);
    double curWb = Math.max(0.2, 1.0 - 0.18 * ct + 0.06 * cm);

    double r0 = lr / curWr;
    double g0 = lg / curWg;
    double b0 = lb / curWb;

    // Target neutral gains are proportional to (1/r0, 1/g0, 1/b0).
    // Since wb_r + wb_g + wb_b = 3 identically for all (t, m), normalize so sum = 3.
    double invR = 1.0 / r0;
    double invG = 1.0 / g0;
    double invB = 1.0 / b0;
    double sum = invR + invG + invB;
    double targetWr = 3.0 * invR / sum;
    double targetWg = 3.0 * invG / sum;
    double targetWb = 3.0 * invB / sum;

    // Invert linear system:
    //   wb_g = 1 - 0.12 * m           => m = (1 - wb_g) / 0.12
    //   wb_r - wb_b = 0.36 * t        => t = (wb_r - wb_b) / 0.36
    double rawT = (targetWr - targetWb) / 0.36 * 100.0;
    double rawM = (1.0 - targetWg) / 0.12 * 100.0;

    boolean clamped = Math.abs(rawT) > 100.0 || Math.abs(rawM) > 100.0;
    int temp = (int) Math.round(clamp(rawT, -100.0, 100.0));
    int tint = (int) Math.round(clamp(rawM, -100.0, 100.0));
    return new Result(temp, tint, clamped);
  }

  private static double srgbToLinear(double c) {
    return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  }

  private static double clamp01(double v) {
    return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
  }

  private static double clamp(double v, double lo, double hi) {
    return v < lo ? lo : (v > hi ? hi : v);
  }
}
