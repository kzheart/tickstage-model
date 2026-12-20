package dev.tickstage.model;

import dev.tickstage.model.wire.DisplayProtocol;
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
        long pending;
        int step = 1;
        long last;
    }
    private record Batch(long mask, int ticks) {}
    private final Map<UUID, Viewer> shown = new HashMap<>();
    private final List<Object> moves = new ArrayList<>();
    private final Map<Batch, Object> batches = new HashMap<>();
    private long dirty, tick, snapshots, deltas, transforms;
    private final Object destroy;
    private final Consumer<Runnable> nextTick;
    private Object full;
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
    }

    void move(Location at) {
        full = null;
        if (!shown.isEmpty()) for (int id : ids) moves.add(wire.move(id, at));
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
        return " snapshots=" + snapshots + " deltas=" + deltas + " transforms=" + transforms;
    }

    boolean sendFrame(UUID id, Player player, Location at, Matrix4f[] poses) {
        return sendFrame(id, player, at, poses, 0);
    }

    boolean sendFrame(UUID id, Player player, Location at, Matrix4f[] poses, double distanceSquared) {
        Viewer viewer = shown.get(id);
        if (viewer == null) {
            if (frozen) return false;
            if (full == null) full = snapshot(at, poses);
            if (!send(player, full)) return false;
            viewer = new Viewer();
            viewer.last = tick;
            shown.put(id, viewer);
            snapshots++;
            return true;
        }
        // Catalog limits rigs to 64 parts. Retain indices, never queue stale matrices.
        viewer.pending |= dirty;
        int step = RenderCadence.interval(distanceSquared, viewer.step);
        long elapsed = tick - viewer.last;
        boolean due = elapsed >= step || step != viewer.step;
        viewer.step = step;
        long mask = due ? viewer.pending : 0;
        if (moves.isEmpty() && mask == 0) return true;
        int ticks = mask == 0 ? 0 : Math.clamp(elapsed, 1, step);
        var key = new Batch(mask, ticks);
        Object packet = batches.get(key);
        if (packet == null) {
            var packets = new ArrayList<Object>(moves.size() + Long.bitCount(mask));
            packets.addAll(moves);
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
        if (mask != 0) {
            viewer.pending = 0;
            viewer.last = tick;
        }
        return true;
    }

    void endFrame() {
        tick++;
        dirty = 0;
        moves.clear();
        batches.clear();
        full = null;
    }

    boolean canWatch(Player p, LivingEntity host, Location at) {
        return at.getWorld() == p.getWorld()
            && p.isChunkSent(Chunk.getChunkKey(at.getBlockX() >> 4, at.getBlockZ() >> 4))
            && (frozen || (host != null ? host.isTrackedBy(p) : distanceSquared(p, at) <= 64 * 64));
    }

    List<Player> flush(Set<UUID> eligible, LivingEntity host, Location at, Matrix4f[] poses, boolean lod) {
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
            if (!sendFrame(id, player, at, poses, lod ? distanceSquared(player, at) : 0)) {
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
