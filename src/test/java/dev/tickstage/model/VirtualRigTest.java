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
        boolean writable = true;
        final List<Object> sent = new ArrayList<>();

        public int allocate() { return ++counter; }
        public Object spawn(int id, UUID uuid, Location at) { return "spawn" + id; }
        public Object transform(int id, Matrix4f pose, int ticks, ItemStack item, boolean bright) {
            transforms++;
            return "pose" + id + ":" + ticks;
        }
        public boolean writable(Player p) { return writable; }
        public Object smoothing(int id, int ticks) { return "smooth" + ticks; }
        public boolean requiresTeleport(Origin previous, Location at) {
            return Math.abs(previous.x() - at.getX()) >= 8;
        }
        final List<Origin> origins = new ArrayList<>();
        public Object move(int id, Origin previous, Location at) {
            origins.add(previous);
            return "move" + id;
        }
        public Object remove(int[] ids) { return Arrays.toString(ids); }
        public Object bundle(List<Object> packets) { return List.copyOf(packets); }
        public void send(Player p, Object packet) {
            if (reject) throw new IllegalStateException("disconnected");
            sent.add(packet);
        }
    }

    private final Location at = new Location(null, 0, 0, 0);
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    private final Wire wire = new Wire();
    private final List<Runnable> retries = new ArrayList<>();
    private final VirtualRig rig = new VirtualRig(wire, 2, retries::add);
    private final Matrix4f[] poses = {new Matrix4f(), new Matrix4f()};
    private void show(UUID viewer) { rig.sendFrame(viewer, null, at, poses); }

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
        rig.move();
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
        rig.move();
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
        assertFalse(rig.sendFrame(a, null, at, poses));
        rig.remove(a, null);
        wire.reject = false;
        assertTrue(rig.sendFrame(b, null, at, poses));
        assertEquals(List.of("pose1:1"), wire.sent.getLast());
        assertEquals(1, rig.audience());
    }

    @Test void deathKeepsOnlyExistingObserversAndDoesNotRespawnAfterReset() {
        show(a);
        rig.endFrame();
        rig.freezeAudience();
        rig.change(0);
        assertTrue(rig.sendFrame(a, null, at, poses));
        assertFalse(rig.sendFrame(b, null, at, poses));
        rig.remove(a, null);
        assertFalse(rig.sendFrame(a, null, at, poses));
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
            rig.sendFrame(b, null, at, poses, 55 * 55);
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
        big.sendFrame(a,null,at,bones);
        big.endFrame();
        big.change(1);
        big.sendFrame(a,null,at,bones,3000);
        big.endFrame();
        big.change(63);
        big.move();
        big.sendFrame(a,null,at,bones,3000);
        assertEquals(2, wire.sent.size());
        big.endFrame();
        big.sendFrame(a,null,at,bones,0);
        var last = (List<?>)wire.sent.getLast();
        assertEquals(65, last.size());
        assertEquals("pose66:1", last.getLast());
    }

    @Test void blockedViewerReceivesOnlyLatestPoseAndMotionOnRecovery() {
        show(a);
        show(b);
        rig.endFrame();
        for (int i = 0; i < 6; i++) {
            rig.change(i%2);
            rig.move();
            wire.writable = false;
            show(a);
            wire.writable = true;
            show(b);
            rig.endFrame();
        }
        assertEquals(8,wire.sent.size());
        show(a);
        assertEquals(List.of("move1","move2","pose1:1","pose2:1"),wire.sent.getLast());
        assertEquals(9,wire.sent.size());
    }

    @Test void budgetIsBoundedAndCanBeDisabled() {
        assertEquals(1,ViewerBudget.interval(256,256));
        assertEquals(2,ViewerBudget.interval(512,256));
        assertEquals(4,ViewerBudget.interval(513,256));
        assertEquals(1,ViewerBudget.interval(1024,0));
    }

    @Test void bindBetweenTicksDoesNotLoseTheNextMotionOrPose() {
        show(a);
        rig.change(1);
        rig.move();
        show(a);
        assertEquals(List.of("move1", "move2", "pose2:1"), wire.sent.getLast());
    }

    @Test void stationaryPendingPoseCannotBypassBackpressure() {
        show(a);
        rig.endFrame();
        wire.writable = false;
        rig.change(1);
        for (int i = 0; i < 10; i++) {
            show(a);
            rig.endFrame();
        }
        assertEquals(1, wire.sent.size());
        wire.writable = true;
        show(a);
        assertEquals(List.of("pose2:1"), wire.sent.getLast());
    }

    @Test void equalCadenceAfterSkippingMotionStillUsesEachViewersLastSentOrigin() {
        show(a);
        show(b);
        rig.endFrame();
        at.setX(2);
        rig.move();
        show(a);
        wire.writable = false;
        show(b);
        wire.writable = true;
        rig.endFrame();
        at.setX(3);
        rig.move();
        show(a);
        show(b);
        assertEquals(List.of(0d, 0d, 2d, 2d, 0d, 0d),
            wire.origins.stream().map(DisplayProtocol.Origin::x).toList());
    }

    @Test void teleportAndRecoveryKeepRootAndPoseOnTheSameClock() {
        show(a);
        rig.endFrame();
        for (int t = 1; t <= 22; t++) {
            at.setX(t * .1 + (t >= 9 ? 12 : 0));
            rig.move();
            rig.change(0);
            wire.writable = t < 14 || t >= 19;
            rig.sendFrame(a, null, at, poses, 55 * 55);
            if (t == 5 || t == 9 || t == 13 || t == 19) {
                int ticks = t == 9 || t == 19 ? 1 : 4;
                var packets = (List<?>) wire.sent.getLast();
                assertEquals("smooth" + ticks, packets.getFirst());
                assertEquals("pose1:" + ticks, packets.getLast());
            }
            rig.endFrame();
        }
    }
}
