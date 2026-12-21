package dev.tickstage.model;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CombatMarkerTest {
    void validate(Map<String,Integer> markers) throws IOException {
        new Catalog.Clip(30, 30, new float[31], 2, false, new Catalog.Track[0], null, markers).validateCombat();
    }

    @Test void clipsMayBeDecorativeMeleeOrProjectile() throws IOException {
        validate(null);
        validate(Map.of("release", 8, "hit", 12, "end", 30));
        validate(Map.of("release", 16, "end", 28));
    }

    @Test void rejectInvalidOrIncompleteCombatClips() {
        assertThrows(IOException.class, () -> validate(Map.of("release", 5)));
        assertThrows(IOException.class, () -> validate(Map.of("release", 8, "hit", 4, "end", 30)));
        assertThrows(IOException.class, () -> validate(Map.of("release", 8, "hit", 30, "end", 30)));
        assertThrows(IOException.class, () -> validate(Map.of("release", 8, "end", 31)));
        assertThrows(IOException.class, () -> validate(Map.of("release", 8, "end", 30, "unknown", 20)));
    }
}
