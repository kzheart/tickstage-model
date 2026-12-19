package dev.tickstage.model;

import com.google.gson.Gson;
import java.nio.file.*;
import java.util.Map;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;
import dev.tickstage.model.Catalog.*;

class PoseTest {
    @Test void overlayReleasesAndInvalidClipsDoNotReplaceBase() {
        var bones = new Bone[]{new Bone(-1, new float[3], new float[3])};
        var clip = new Clip(0, 0, false, new Track[]{new Track(0,0,new float[]{0,16,0})});
        var pose = new Pose(new Rig(bones,new Part[0],Map.of("test",new Socket(0,new Matrix4f().get(new float[16]))),Map.of("jump",clip)));
        assertTrue(pose.play(0,"jump",true,0));
        assertFalse(pose.play(0,"missing",false,0));
        assertTrue(pose.play(1,"jump",false,0));
        pose.sample(0);
        assertEquals(2,pose.locator("test").m31());
        pose.sample(1);
        assertEquals(1,pose.locator("test").m31());
        pose.stop(0);
        pose.sample(2);
        assertEquals(0,pose.locator("test").m31());
    }

    @Test @EnabledIfSystemProperty(named="parity", matches="true")
    void matchesRust() throws Exception {
        var catalog = Catalog.load(Path.of("target/compiled"));
        var rig = catalog.models().get("hero_guardian");
        var pose = new Pose(rig);
        assertTrue(pose.play(0,"walk",true,0));
        assertTrue(pose.play(1,"cast",false,0));
        var frames = new Gson().fromJson(Files.readString(Path.of("target/demo/reference.json")),float[][][].class);
        assertEquals(60,frames.length);
        for (int t=0;t<frames.length;t++) {
            pose.sample(t);
            int n=rig.parts().length;
            for (int i=0;i<=n;i++) {
                var actual=i==n?pose.locator("hand_r"):pose.part(i,new Matrix4f());
                assertArrayEquals(frames[t][i],actual.get(new float[16]),0.0001f,"tick="+t+" part="+i);
            }
        }
    }
}
