package dev.tickstage.model;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import dev.tickstage.model.Catalog.*;

class CueTest {
    private final Cue first = new Cue(0, "minecraft:flash", false, "");
    private final Cue last = new Cue(2, "minecraft:enchant", false, "");
    private final Rig rig = new Rig(new Bone[0], new Part[0], Map.of(), Map.of(
            "a", new Clip(2, 2, new float[]{1,1,1}, 1, false, new Track[0], new Cue[]{first,last})));
    private final List<Cue> log = new ArrayList<>();

    @Test void delayedLoopKeepsBothBoundaryKeysWithoutReplayOnReload() {
        Pose p = new Pose(rig);
        p.play(1,"a",true,0);
        p.cues(0,log::add);
        assertTrue(log.isEmpty());
        p.cues(1,log::add);
        p.cues(1,log::add);
        p = p.rebind(rig,1);
        p.cues(2,log::add);
        p.cues(3,log::add);
        assertEquals(List.of(first,first,last),log);
        p.stop(1,3,4);
        p.cues(5,log::add);
        assertEquals(3,log.size());
    }

    @Test void holdAndOneShotNeverRepeatWhileSampling() {
        for (var mode : List.of(ModelApi.Mode.HOLD, ModelApi.Mode.ONCE)) {
            var p = new Pose(rig);
            p.play(0,"a",mode,0);
            for (int i=0;i<10;i++) {
                p.sample(i);
                p.sample(i);
                p.cues(i,log::add);
            }
            assertEquals(List.of(first,last),log);
            log.clear();
        }
    }
}
