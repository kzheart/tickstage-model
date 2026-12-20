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
    private final Set<UUID> shown = new HashSet<>();
    private final List<Object> changes = new ArrayList<>();
    private final Object destroy;
    private final Consumer<Runnable> nextTick;
    private Object full, delta;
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

    void change(int i, Matrix4f pose, int ticks) {
        full = null;
        if (!shown.isEmpty()) changes.add(wire.transform(ids[i], pose, ticks, null, false));
    }

    void move(Location at) {
        full = null;
        if (!shown.isEmpty()) for (int id : ids) changes.add(wire.move(id, at));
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

    boolean shown(UUID id) { return shown.contains(id); }

    void hide(Player player) {
        rescan = 0;
        if (player.isOnline()) remove(player.getUniqueId(), player);
        else shown.remove(player.getUniqueId());
    }

    void remove(UUID id, Player player) {
        if (shown.remove(id)) destroy(id, player);
    }

    private void destroy(UUID id, Player player) {
        if (send(player, destroy)) return;
        // One bounded retry. A successful re-entry must never be removed by an old task.
        nextTick.accept(() -> {
            if (!shown.contains(id) && player.isOnline()) send(player, destroy);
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

    boolean sendFrame(UUID id, Player player, Location at, Matrix4f[] poses) {
        if (!shown.contains(id)) {
            if (frozen) return false;
            if (full == null) full = snapshot(at, poses);
            if (!send(player, full)) return false;
            shown.add(id);
            return true;
        }
        if (changes.isEmpty()) return true;
        if (delta == null) delta = wire.bundle(changes);
        return send(player, delta);
    }

    void endFrame() {
        changes.clear();
        full = delta = null;
    }

    boolean canWatch(Player p, LivingEntity host, Location at) {
        return at.getWorld() == p.getWorld()
            && p.isChunkSent(Chunk.getChunkKey(at.getBlockX() >> 4, at.getBlockZ() >> 4))
            && (frozen || (host != null ? host.isTrackedBy(p) : inRange(p, at)));
    }

    List<Player> flush(Set<UUID> eligible, LivingEntity host, Location at, Matrix4f[] poses) {
        List<Player> failed = null;
        // Only active viewers need per-tick updates. Discover entrants separately.
        for (var it = shown.iterator(); it.hasNext();) {
            UUID id = it.next();
            Player player = Bukkit.getPlayer(id);
            if (player == null || !eligible.contains(id) || !canWatch(player, host, at)) {
                it.remove();
                if (player != null) destroy(id, player);
                continue;
            }
            if (!sendFrame(id, player, at, poses)) {
                if (failed == null) failed = new ArrayList<>();
                failed.add(player);
            }
        }
        if (!frozen && shown.size() < eligible.size() && (host != null || --rescan <= 0)) {
            rescan = 5;
            var nearby = host == null ? at.getNearbyPlayers(64) : host.getTrackedBy();
            for (Player player : nearby) {
                UUID id = player.getUniqueId();
                if (!eligible.contains(id) || shown.contains(id) || !canWatch(player, host, at)) continue;
                if (!sendFrame(id, player, at, poses)) {
                    if (failed == null) failed = new ArrayList<>();
                    failed.add(player);
                }
            }
        }
        endFrame();
        return failed == null ? List.of() : failed;
    }

    private boolean inRange(Player player, Location at) {
        double x = player.getX() - at.getX(), y = player.getY() - at.getY(), z = player.getZ() - at.getZ();
        return x*x + y*y + z*z <= 64 * 64;
    }
}
