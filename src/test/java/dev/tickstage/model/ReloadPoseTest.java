package dev.tickstage.model;

import java.util.Map;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import dev.tickstage.model.Catalog.*;

class ReloadPoseTest {
    private Rig rig(String bone, int distance) {
        var bones = new Bone[]{new Bone(bone, -1, new float[3], new float[3])};
        var socket = new Socket(0, new Matrix4f().get(new float[16]));
        var track = new Track(0, 0, new float[]{0,0,0, 0,distance * 16,0});
        var clip = new Clip(1, 2, new float[]{1,1}, 0, false, new Track[]{track});
        return new Rig(bones, new Part[0], Map.of("tip", socket), Map.of("walk", clip));
    }

    @Test void reloadUsesNewSamplesWithoutRestartingLoopsOrReplayingOneShots() {
        Pose pose = new Pose(rig("root", 2));
        pose.play(0, "walk", true, 4);
        pose.play(1, "walk", false, 4);
        pose.sample(5);
        assertEquals(4, pose.locator("tip").m31());
        Pose next = pose.rebind(rig("root", 3), 5);
        assertEquals(3, next.locator("tip").m31());
        next.sample(6);
        assertEquals(0, next.locator("tip").m31());
    }

    @Test void missingMaskNeverWidensToWholeRig() {
        Pose pose = new Pose(rig("wing", 2));
        pose.play(2, "walk", ModelApi.Mode.LOOP, 0, 0, "wing");
        assertEquals(2, pose.rebind(rig("wing", 2), 1).locator("tip").m31());
        assertEquals(0, pose.rebind(rig("arm", 2), 1).locator("tip").m31());
    }
}
