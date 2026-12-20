package dev.tickstage.model;

/** Visual updates only. Approach thresholds avoid oscillation at a distance boundary. */
final class RenderCadence {
    private RenderCadence() {}

    static int interval(double nearestSquared, int previous) {
        if (nearestSquared < 32 * 32) return 1;
        if (nearestSquared >= 50 * 50) return 4;
        if (previous == 1 && nearestSquared < 34 * 34) return 1;
        if (previous == 4 && nearestSquared >= 48 * 48) return 4;
        return 2;
    }
}
