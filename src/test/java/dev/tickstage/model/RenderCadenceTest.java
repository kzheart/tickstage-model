package dev.tickstage.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RenderCadenceTest {
    @Test void turnsAcrossTheYawBoundaryTakeTheShortWay() {
        assertEquals(181, RenderCadence.turn(179, -179, 18));
        assertEquals(-181, RenderCadence.turn(-179, 179, 18));
        assertEquals(355, RenderCadence.turn(355, -5, 18));
    }

    @Test void suddenPathfinderClampIsSpreadOverSuccessiveTicksWithoutOvershooting() {
        float yaw = 76;
        for (int i = 1; i <= 9; i++) {
            yaw = RenderCadence.turn(yaw, -132, 18);
            assertEquals(Math.min(228, 76 + i * 18), yaw);
        }
        assertEquals(yaw, RenderCadence.turn(yaw, -132, 18));
    }

    @Test void boundariesHaveHysteresisAndLargeMovesSwitchImmediately() {
        int step = 1;
        int[] distances = {33,34,33,32,31,80,49,48,47,2};
        int[] expected = {1,2,2,2,1,4,4,4,2,1};
        for (int i=0; i<distances.length; i++) {
            step = RenderCadence.interval(distances[i]*distances[i],step);
            assertEquals(expected[i],step);
        }
        assertEquals(4, RenderCadence.interval(Double.POSITIVE_INFINITY,1));
    }

    @Test void transitionReschedulesRelativeToLastSampleAndPlayForcesFirstFrame() {
        var c = new RenderCadence();
        c.reset(10);
        assertEquals(1, c.sample(11, 4, true));
        assertEquals(0, c.sample(12, 4, false));
        assertEquals(4, c.sample(15, 4, false));
        c.started(true);
        assertEquals(1, c.sample(16, 4, false));
        assertEquals(0, c.sample(17, 4, false));
        assertEquals(1, c.sample(18, 1, true));
    }
}
