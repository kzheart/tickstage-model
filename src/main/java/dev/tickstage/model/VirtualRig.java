package dev.tickstage.model;

import dev.tickstage.model.wire.DisplayProtocol;
import dev.tickstage.model.wire.DisplayProtocol.Origin;
import java.util.*;
import java.util.function.Consumer;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.joml.Matrix4f;

/** One set of virtual IDs per rig. Only clients in shown have received a full snapshot. */
final class VirtualRig {
    private final DisplayProtocol wire;
    private final int[] ids;
    private final UUID[] uuids;
    private final ItemStack[] items;
    private final boolean[] bright;
    private static final class Viewer {
        Origin origin;
        long pending;
        boolean moved;
        boolean fresh = true;
        int smoothing = 1;
        int step = 1;
        long last;
    }
    private record Batch(long mask, int ticks, Origin from, int smoothing) {}
    private final Map<UUID, Viewer> shown = new HashMap<>();
    private boolean moving;
    private long recentPose = -10, recentMove = -10, blocked;
    private final Map<Batch, Object> batches = new HashMap<>();
    private long dirty, tick, snapshots, deltas, transforms;
    private final Object destroy;
    private final Consumer<Runnable> nextTick;
    private Object full;
    private Origin current;
    private boolean warned;
    private boolean frozen;
    private int rescan;

    VirtualRig(DisplayProtocol wire, int count, Consumer<Runnable> nextTick) {
        this.nextTick = nextTick;
        this.wire = wire;
        ids = new int[count];
        uuids = new UUID[count];
        items = new ItemStack[count];
        bright = new boolean[count];
        for (int i = 0; i < count; i++) {
            ids[i] = wire.allocate();
            uuids[i] = UUID.randomUUID();
        }
        destroy = wire.remove(ids);
    }

    void part(int i, ItemStack stack, boolean lit) {
        items[i] = stack;
        bright[i] = lit;
    }

    void change(int i) {
        full = null;
        dirty |= 1L << i;
        recentPose = tick;
    }

    void move() {
        current = null;
        full = null;
        moving = true;
        recentMove = tick;
    }

    private Origin origin(Location at) {
        if (current == null) current = new Origin(at.getX(), at.getY(), at.getZ());
        return current;
    }

    private Object snapshot(Location at, Matrix4f[] poses) {
        var packets = new ArrayList<>(ids.length * 2);
        for (int i = 0; i < ids.length; i++) {
            packets.add(wire.spawn(ids[i], uuids[i], at));
            packets.add(wire.transform(ids[i], poses[i], 0, items[i], bright[i]));
        }
        return wire.bundle(packets);
    }

    int audience() { return shown.size(); }

    // Detached outros retain only their last observers, independent of prop range.
    void freezeAudience() { frozen = true; }

    boolean shown(UUID id) { return shown.containsKey(id); }

    void hide(Player player) {
        rescan = 0;
        if (player.isOnline()) remove(player.getUniqueId(), player);
        else shown.remove(player.getUniqueId());
    }

    void remove(UUID id, Player player) {
        if (shown.remove(id) != null) destroy(id, player);
    }

    private void destroy(UUID id, Player player) {
        if (send(player, destroy)) return;
        // One bounded retry. A successful re-entry must never be removed by an old task.
        nextTick.accept(() -> {
            if (!shown.containsKey(id) && player.isOnline()) send(player, destroy);
        });
    }

    private boolean send(Player player, Object packet) {
        try {
            wire.send(player, packet);
            return true;
        } catch (RuntimeException e) {
            if (!warned) java.util.logging.Logger.getLogger("TickstageModel").warning("Display delivery failed: " + e);
            warned = true;
            return false;
        }
    }

    String stats() {
        return " snapshots=" + snapshots + " deltas=" + deltas + " transforms=" + transforms + " blocked=" + blocked;
    }

    boolean sendFrame(UUID id, Player player, Location at, Matrix4f[] poses) {
        return sendFrame(id, player, at, poses, 0);
    }

    boolean sendFrame(UUID id, Player player, Location at, Matrix4f[] poses, double distanceSquared) {
        return sendFrame(id, player, at, poses, distanceSquared, 1);
    }

    boolean sendFrame(UUID id, Player player, Location at, Matrix4f[] poses, double distanceSquared, int minimum) {
        Viewer viewer = shown.get(id);
        if (viewer == null) {
            if (frozen) return false;
            if (full == null) full = snapshot(at, poses);
            if (!send(player, full)) return false;
            viewer = new Viewer();
            viewer.last = tick - 1;
            viewer.origin = origin(at);
            shown.put(id, viewer);
            snapshots++;
            return true;
        }
        // Catalog limits rigs to 64 parts. Retain indices, never queue stale matrices.
        viewer.pending |= dirty;
        viewer.moved |= moving;
        if (viewer.pending == 0 && !viewer.moved) return true;
        if (!wire.writable(player)) {
            blocked++;
            return true;
        }
        int step = Math.max(minimum, RenderCadence.interval(distanceSquared, viewer.step));
        long elapsed = tick - viewer.last;
        boolean due = elapsed >= step || step != viewer.step;
        viewer.step = step;
        if (!due) return true;
        long mask = viewer.pending;
        boolean teleport = viewer.moved && wire.requiresTeleport(viewer.origin, at);
        int ticks = viewer.fresh || elapsed > step || teleport ? 1 : Math.clamp(elapsed, 1, step);
        viewer.fresh = false;
        boolean smooth = viewer.moved && viewer.smoothing != ticks;
        var key = new Batch(mask, ticks, viewer.moved ? viewer.origin : null, smooth ? ticks : 0);
        Object packet = batches.get(key);
        if (packet == null) {
            var packets = new ArrayList<Object>(Long.bitCount(mask) + (viewer.moved ? ids.length : 0));
            if (viewer.moved) for (int part : ids) {
                if (smooth) packets.add(wire.smoothing(part, ticks));
                packets.add(wire.move(part, viewer.origin, at));
            }
            for (long m = mask; m != 0; m &= m - 1) {
                int i = Long.numberOfTrailingZeros(m);
                packets.add(wire.transform(ids[i], poses[i], ticks, null, false));
            }
            packet = wire.bundle(packets);
            batches.put(key, packet);
        }
        if (!send(player, packet)) return false;
        deltas++;
        transforms += Long.bitCount(mask);
        if (smooth) viewer.smoothing = ticks;
        if (viewer.moved) viewer.origin = origin(at);
        viewer.moved = false;
        viewer.pending = 0;
        viewer.last = tick;
        return true;
    }

    void endFrame() {
        tick++;
        dirty = 0;
        moving = false;
        batches.clear();
        full = null;
    }

    boolean canWatch(Player p, LivingEntity host, Location at) {
        return at.getWorld() == p.getWorld()
            && p.isChunkSent(Chunk.getChunkKey(at.getBlockX() >> 4, at.getBlockZ() >> 4))
            && (frozen || (host != null ? host.isTrackedBy(p) : distanceSquared(p, at) <= 64 * 64));
    }

    List<Player> flush(Set<UUID> eligible, LivingEntity host, Location at, Matrix4f[] poses, boolean lod, ViewerBudget budget) {
        // Count recently changing bones and root motion separately; stationary rigs cost nothing.
        int cost = ids.length * ((tick - recentPose <= 5 ? 1 : 0) + (tick - recentMove <= 5 ? 1 : 0));
        List<Player> failed = null;
        // Only active viewers need per-tick updates. Discover entrants separately.
        for (var it = shown.keySet().iterator(); it.hasNext();) {
            UUID id = it.next();
            Player player = Bukkit.getPlayer(id);
            if (player == null || !eligible.contains(id) || !canWatch(player, host, at)) {
                it.remove();
                if (player != null) destroy(id, player);
                continue;
            }
            int minimum = budget.record(player, cost);
            if (!sendFrame(id, player, at, poses, lod ? distanceSquared(player, at) : 0, lod ? minimum : 1)) {
                if (failed == null) failed = new ArrayList<>();
                failed.add(player);
            }
        }
        if (!frozen && shown.size() < eligible.size() && (host != null || --rescan <= 0)) {
            rescan = 5;
            var nearby = host == null ? at.getNearbyPlayers(64) : host.getTrackedBy();
            for (Player player : nearby) {
                UUID id = player.getUniqueId();
                if (!eligible.contains(id) || shown.containsKey(id) || !canWatch(player, host, at)) continue;
                if (!wire.writable(player)) { blocked++; continue; }
                if (!sendFrame(id, player, at, poses, lod ? distanceSquared(player, at) : 0)) {
                    if (failed == null) failed = new ArrayList<>();
                    failed.add(player);
                }
            }
        }
        endFrame();
        return failed == null ? List.of() : failed;
    }

    private static double distanceSquared(Player player, Location at) {
        double x = player.getX() - at.getX(), y = player.getY() - at.getY(), z = player.getZ() - at.getZ();
        return x*x + y*y + z*z;
    }
}
