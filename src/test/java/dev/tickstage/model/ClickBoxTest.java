package dev.tickstage.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClickBoxTest {
    @Test void requireClipName() {
        for (String name : new String[]{null, "", "  "})
            assertThrows(IllegalArgumentException.class, () -> new ModelApi.Instance.ClickBox(1, 1, name));
    }

    @Test void dimensionsMustBeFinitePositiveAndBounded() {
        for (float invalid : new float[]{0, -1, 8.1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new ModelApi.Instance.ClickBox(invalid, 1, "pulse"));
            assertThrows(IllegalArgumentException.class, () -> new ModelApi.Instance.ClickBox(1, invalid, "pulse"));
        }
        assertEquals("pulse", new ModelApi.Instance.ClickBox(1.2f, 8, "pulse").clip());
    }
}
