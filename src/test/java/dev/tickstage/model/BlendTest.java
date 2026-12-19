package dev.tickstage.model;

import java.util.Map;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import dev.tickstage.model.Catalog.*;

class BlendTest {
    private Bone bone(String name, int parent) {
        return new Bone(name, parent, new float[3], new float[3]);
    }

    private Clip lift(float blocks, boolean replace, float weight) {
        Track[] tracks = new Track[3];
        for (int i=0; i<3; i++) tracks[i] = new Track(i,0,new float[]{0,blocks*16,0});
        return new Clip(0,1,new float[]{weight},0,replace,tracks);
    }

    private Pose pose() {
        var bones = new Bone[]{bone("arm",-1), bone("hand",0), bone("leg",-1)};
        float[] identity = new Matrix4f().get(new float[16]);
        var sockets = Map.of("tip",new Socket(1,identity),"foot",new Socket(2,identity));
        return new Pose(new Rig(bones,new Part[0],sockets,Map.of(
            "base",lift(1,false,1), "full",lift(5,true,1), "half",lift(5,true,.5f))));
    }

    @Test void maskIncludesDescendantsAndProtectsSibling() {
        Pose p = pose();
        p.play(0,"base",true,0);
        assertTrue(p.play(1,"full",ModelApi.Mode.HOLD,0,4,"arm"));
        assertFalse(p.play(1,"full",ModelApi.Mode.HOLD,1,1,"typo"));
        for (int tick=0; tick<=4; tick++) {
            p.sample(tick);
            assertEquals(2+2*tick,p.locator("tip").m31(),1e-5f);
            assertEquals(1,p.locator("foot").m31(),1e-5f);
        }
        p.stop(1,4,4);
        for (int tick=4; tick<=8; tick++) {
            p.sample(tick);
            assertEquals(10-2*(tick-4),p.locator("tip").m31(),1e-5f);
        }
    }

    @Test void interruptionPreservesCurrentWeight() {
        Pose p=pose();
        p.play(0,"base",true,0);
        p.play(1,"full",ModelApi.Mode.HOLD,0,4,"arm");
        p.sample(2);
        assertEquals(6,p.locator("tip").m31(),1e-5f);
        p.stop(1,2,2);
        p.sample(2);
        assertEquals(6,p.locator("tip").m31(),1e-5f);
        p.sample(3);
        assertEquals(4,p.locator("tip").m31(),1e-5f);
        p.sample(4);
        assertEquals(2,p.locator("tip").m31(),1e-5f);
    }

    @Test void replacementWeightRetainsLowerLayerAndSwitchDoesNotPop() {
        Pose p=pose();
        p.play(0,"base",true,0);
        p.play(1,"half",true,0);
        p.sample(1);
        assertEquals(6,p.locator("tip").m31(),1e-5f);
        p.play(1,"full",ModelApi.Mode.LOOP,2,4,"arm");
        for (int tick=2; tick<=6; tick++) {
            p.sample(tick);
            assertEquals(6+tick-2,p.locator("tip").m31(),1e-5f);
            assertEquals(3-(tick-2)*.5f,p.locator("foot").m31(),1e-5f);
        }
    }
}
