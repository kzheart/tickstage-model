package dev.tickstage.model;

import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeleeBoxTest {
    @Test void optionalAndBounded() {
        var config = new MemoryConfiguration();
        assertNull(MeleeBox.read(config, "owl"));
        config.set("melee-boxes.owl.width", 3);
        assertThrows(IllegalArgumentException.class, () -> MeleeBox.read(config, "owl"));
        config.set("melee-boxes.owl.height", 5);
        assertEquals(new MeleeBox(6,8), MeleeBox.read(config, "owl").scaled(2));
    }

    @Test void requiresReachAndAimEvenIfServerAcceptsPacket() {
        var box = new BoundingBox(-2,0,-2,2,4,2);
        var eye = new Vector(1,1.6,4.9);
        assertTrue(MeleeBox.aimed(box, eye, new Vector(0,0,-1),3));
        assertFalse(MeleeBox.aimed(box, eye, new Vector(0,0,-1),2.5));
        assertFalse(MeleeBox.aimed(box, eye, new Vector(0,0,1),3));
        assertTrue(MeleeBox.aimed(box, new Vector(0,1,0), new Vector(0,0,1),3));
    }
}
