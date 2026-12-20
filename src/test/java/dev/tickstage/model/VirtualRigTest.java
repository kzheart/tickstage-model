package dev.tickstage.model;

import dev.tickstage.model.wire.DisplayProtocol;
import java.util.*;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VirtualRigTest {
    private static final class Wire implements DisplayProtocol {
        int counter;
        int transforms;
        boolean reject;
        final List<Object> sent = new ArrayList<>();

        public int allocate() { return ++counter; }
        public Object spawn(int id, UUID uuid, Location at) { return "spawn" + id; }
        public Object transform(int id, Matrix4f pose, int ticks, ItemStack item, boolean bright) {
            transforms++;
            return "pose" + id + ":" + ticks;
        }
        public Object move(int id, Location at) { return "move" + id; }
        public Object remove(int[] ids) { return Arrays.toString(ids); }
        public Object bundle(List<Object> packets) { return List.copyOf(packets); }
        public void send(Player p, Object packet) {
            if (reject) throw new IllegalStateException("disconnected");
            sent.add(packet);
        }
    }

    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    private final Wire wire = new Wire();
    private final List<Runnable> retries = new ArrayList<>();
    private final VirtualRig rig = new VirtualRig(wire, 2, retries::add);
    private final Matrix4f[] poses = {new Matrix4f(), new Matrix4f()};
    private void show(UUID viewer) { rig.sendFrame(viewer, null, null, poses); }

    @Test void shareSnapshotsAndDeltasButNeverSendDeltasBeforeSpawn() {
        rig.change(1);
        assertEquals(0, wire.transforms);
        show(a);
        show(b);
        assertEquals(2, wire.transforms);
        assertEquals(List.of("spawn1", "pose1:0", "spawn2", "pose2:0"), wire.sent.getFirst());
        assertSame(wire.sent.getFirst(), wire.sent.getLast());
        rig.endFrame();
        show(a);
        assertEquals(2, wire.sent.size());
        rig.move(null);
        rig.change(1);
        show(a);
        show(b);
        show(UUID.randomUUID());
        rig.endFrame();
        assertEquals(List.of("move1", "move2", "pose2:1"), wire.sent.get(2));
        assertSame(wire.sent.get(2), wire.sent.get(3));
        assertEquals(wire.sent.getFirst(), wire.sent.getLast());
    }

    @Test void removalIsIdempotentAndReentryResendsEveryPart() {
        show(a);
        rig.endFrame();
        rig.remove(a, null);
        rig.remove(a, null);
        assertEquals(0, rig.audience());
        assertEquals(List.of(wire.sent.getFirst(), "[1, 2]"), wire.sent);
        show(a);
        assertEquals(wire.sent.getFirst(), wire.sent.getLast());
    }

    @Test void failedSpawnDoesNotCountAsVisible() {
        wire.reject = true;
        show(a);
        assertEquals(0, rig.audience());
        wire.reject = false;
        show(b);
        assertEquals(1, rig.audience());
        assertTrue(rig.shown(b));
        assertFalse(rig.shown(a));
    }

    @Test void immediateJoinSnapshotExpiresOnMotionBeforeNextFlush() {
        show(a);
        rig.move(null);
        show(b);
        assertNotSame(wire.sent.getFirst(), wire.sent.getLast());
        assertEquals(4, wire.transforms);
    }

    @Test void failedDeltaIsReportedToTheOwnerAndOtherClientsStillReceiveIt() {
        show(a);
        show(b);
        rig.endFrame();
        rig.change(0);
        wire.reject = true;
        assertFalse(rig.sendFrame(a, null, null, poses));
        rig.remove(a, null);
        wire.reject = false;
        assertTrue(rig.sendFrame(b, null, null, poses));
        assertEquals(List.of("pose1:1"), wire.sent.getLast());
        assertEquals(1, rig.audience());
    }

    @Test void deathKeepsOnlyExistingObserversAndDoesNotRespawnAfterReset() {
        show(a);
        rig.endFrame();
        rig.freezeAudience();
        rig.change(0);
        assertTrue(rig.sendFrame(a, null, null, poses));
        assertFalse(rig.sendFrame(b, null, null, poses));
        rig.remove(a, null);
        assertFalse(rig.sendFrame(a, null, null, poses));
        assertEquals(0, rig.audience());
        assertEquals("[1, 2]", wire.sent.getLast());
    }

    @Test void failedRemovalCannotDestroyAReenteredViewer() {
        show(a);
        wire.reject = true;
        rig.remove(a, null);
        assertEquals(1, retries.size());
        wire.reject = false;
        show(a);
        retries.getFirst().run();
        assertEquals(2, wire.sent.size());
        assertTrue(rig.shown(a));
    }

    @Test void nearbyViewerDoesNotForceDistantViewerToReceiveEveryPose() {
        show(a);
        show(b);
        rig.endFrame();
        for (int t = 1; t <= 9; t++) {
            if (t == 1 || t == 2) rig.change(1);
            else rig.change(0);
            show(a);
            rig.sendFrame(b, null, null, poses, 55 * 55);
            rig.endFrame();
        }
        assertEquals(2 + 9 + 3, wire.sent.size());
        assertEquals(List.of("pose2:1"), wire.sent.get(3));
        assertEquals(List.of("pose1:4", "pose2:4"), wire.sent.get(8));
        assertEquals(List.of("pose1:4"), wire.sent.getLast());
    }

    @Test void lastBoneAndMotionSurviveSkippedFrames() {
        var big = new VirtualRig(wire, 64, retries::add);
        var bones = new Matrix4f[64];
        big.sendFrame(a,null,null,bones);
        big.endFrame();
        big.sendFrame(a,null,null,bones,3000);
        big.endFrame();
        big.change(63);
        big.move(null);
        big.sendFrame(a,null,null,bones,3000);
        assertEquals(64, ((List<?>) wire.sent.getLast()).size());
        big.endFrame();
        big.sendFrame(a,null,null,bones,0);
        assertEquals(List.of("pose66:1"), wire.sent.getLast());
    }
}
