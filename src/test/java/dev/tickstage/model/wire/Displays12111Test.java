package dev.tickstage.model.wire;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Displays12111Test {
    @Test void quantizedPositionsDoNotDriftAcrossZero() {
        double start = -7.12345, last = start;
        long accumulated = 0;
        for (int i = 1; i <= 10000; i++) {
            double next = start + i * .001532;
            accumulated += Displays12111.delta(last, next);
            last = next;
        }
        assertEquals(Displays12111.delta(start, last), accumulated);
        assertEquals(0, Displays12111.delta(-.0001, .0001));
    }

    @Test void largeStepsUseAbsoluteTeleport() {
        assertTrue(Displays12111.fits(-32768));
        assertTrue(Displays12111.fits(32767));
        assertFalse(Displays12111.fits(Displays12111.delta(0, 8)));
        assertFalse(Displays12111.fits(-32769));
    }
}
