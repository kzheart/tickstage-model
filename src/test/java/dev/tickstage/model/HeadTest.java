package dev.tickstage.model;

import java.util.Map;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import dev.tickstage.model.Catalog.*;

class HeadTest {
    private Rig rig(String name) {
        var bones = new Bone[]{new Bone("body",-1,new float[3],new float[3]),
            new Bone(name,0,new float[3],new float[3]),new Bone("eye",1,new float[3],new float[3])};
        var forward = new Matrix4f().translation(0,0,16).get(new float[16]);
        var nod = new Clip(0,1,new float[]{1},0,false,new Track[]{new Track(1,1,new float[]{-10,0,0})});
        return new Rig(bones,new Part[0],Map.of("eye",new Socket(2,forward),"chest",new Socket(0,forward)),
            Map.of("nod",nod));
    }

    @Test void wrapsAndClampsWithoutTurningBody() {
        var p = new Pose(rig("head"));
        assertTrue(p.trackHead("head",30,20));
        p.sample(1,340,0);
        assertEquals(Math.sin(Math.toRadians(20)),p.locator("eye").m30(),1e-5);
        p.sample(2,120,0);
        assertEquals(-.5,p.locator("eye").m30(),1e-5);
        assertEquals(0,p.locator("chest").m30());
        p.play(0,"nod",true,0);
        p.sample(3,0,80);
        assertEquals(-.5,p.locator("eye").m31(),1e-5);
        assertTrue(p.trackHead(null,0,0));
        p.sample(4,50,50);
        assertEquals(-Math.sin(Math.toRadians(10)),p.locator("eye").m31(),1e-5);
    }

    @Test void invalidSettingsDoNotOverwriteAndReloadRequiresUniqueName() {
        var p = new Pose(rig("head"));
        assertTrue(p.trackHead("head",45,30));
        assertFalse(p.trackHead("unknown",45,30));
        assertFalse(p.trackHead("head",Float.NaN,30));
        assertFalse(p.trackHead("head",45,91));
        assertTrue(p.rebind(rig("head"),1).tracking());
        assertFalse(p.rebind(rig("other"),1).tracking());
        assertFalse(new Pose(rig("body")).trackHead("body",45,30));
    }

    @Test void hostScaleAlsoChangesLocatorsAndSurvivesReload() {
        var p = new Pose(rig("head"));
        p.scale(2);
        p.sample(1);
        assertEquals(2, p.locator("eye").m32());
        assertEquals(2, p.rebind(rig("head"), 2).locator("chest").m32());
        assertThrows(IllegalArgumentException.class, () -> p.scale(Float.NaN));
    }
}
