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
        var bones = new Bone[]{new Bone("root",-1, new float[3], new float[3])};
        var clip = new Clip(0, 1, new float[]{1}, 0, false, new Track[]{new Track(0,0,new float[]{0,16,0})});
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

    @Test void loopBoundaryAndHold() {
        var bones = new Bone[]{new Bone("root",-1, new float[3], new float[3])};
        float[] track = new float[25*3];
        float[] weights = new float[25];
        java.util.Arrays.fill(weights, 1);
        for (int i=0; i<=24; i++) track[i*3+1]=i*16;
        var clip = new Clip(24,24,weights,0,false,new Track[]{new Track(0,0,track)});
        var delayed = new Clip(24,26,weights,0,false,clip.tracks());
        var socket = new Socket(0,new Matrix4f().get(new float[16]));
        var pose = new Pose(new Rig(bones,new Part[0],Map.of("tip",socket),Map.of("cast",clip,"delay",delayed)));
        pose.play(0,"cast",true,0);
        pose.sample(23);
        assertEquals(23,pose.locator("tip").m31());
        pose.sample(24);
        assertEquals(0,pose.locator("tip").m31());
        pose.play(0,"delay",true,0);
        pose.sample(25);
        assertEquals(24,pose.locator("tip").m31());
        pose.sample(26);
        assertEquals(0,pose.locator("tip").m31());
        pose.play(0,"delay",false,0);
        pose.sample(25);
        assertEquals(0,pose.locator("tip").m31());
        pose.play(0,"delay",ModelApi.Mode.HOLD,0);
        pose.sample(100);
        assertEquals(24,pose.locator("tip").m31());
    }

    @Test void malformedCatalogFailsAsIo(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        Files.writeString(root.resolve("models.json"),"{\"version\":2,\"models\":null}");
        assertThrows(java.io.IOException.class,()->Catalog.load(root));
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
