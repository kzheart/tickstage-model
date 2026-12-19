package dev.tickstage.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClickBoxTest {
    @Test void dimensionsMustBeFinitePositiveAndBounded() {
        for (float invalid : new float[]{0, -1, 8.1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new DisplayInstance.ClickBox(invalid, 1, "pulse"));
            assertThrows(IllegalArgumentException.class, () -> new DisplayInstance.ClickBox(1, invalid, "pulse"));
        }
        assertEquals("pulse", new DisplayInstance.ClickBox(1.2f, 8, "pulse").clip());
    }
}
