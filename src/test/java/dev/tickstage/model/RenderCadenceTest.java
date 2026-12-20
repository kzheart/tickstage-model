package dev.tickstage.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RenderCadenceTest {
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
}
