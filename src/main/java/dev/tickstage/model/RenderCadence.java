package dev.tickstage.model;

/** Visual updates only. Approach thresholds avoid oscillation at a distance boundary. */
final class RenderCadence {
    private long last, next;

    void reset(long age) { last = next = age; }

    boolean forced() { return next == 0; }

    boolean started(boolean playing) {
        if (playing) next = 0;
        return playing;
    }

    int sample(long age, int step, boolean changed) {
        if (!changed && age < next) return 0;
        int elapsed = (int) (age - last);
        last = age;
        next = age + step;
        return step == 1 ? 1 : Math.clamp(elapsed, 1, step);
    }

    static float turn(float from, float to, float limit) {
        float delta = (float) Math.IEEEremainder((double) to - from, 360);
        return from + Math.clamp(delta, -limit, limit);
    }

    static int interval(double nearestSquared, int previous) {
        if (nearestSquared < 32 * 32) return 1;
        if (nearestSquared >= 50 * 50) return 4;
        if (previous == 1 && nearestSquared < 34 * 34) return 1;
        if (previous == 4 && nearestSquared >= 48 * 48) return 4;
        return 2;
    }
}
