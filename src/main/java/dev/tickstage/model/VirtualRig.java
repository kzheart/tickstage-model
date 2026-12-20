package dev.tickstage.model;

import dev.tickstage.model.wire.DisplayProtocol;
import java.util.*;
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
    private Object full, delta;
    private boolean warned;

    VirtualRig(DisplayProtocol wire, int count) {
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
        if (!shown.isEmpty()) changes.add(wire.transform(ids[i], pose, ticks, null, false));
    }

    void move(Location at) {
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

    boolean shown(UUID id) { return shown.contains(id); }

    void hide(Player player) {
        if (player.isOnline()) remove(player.getUniqueId(), player);
        else shown.remove(player.getUniqueId());
    }

    void remove(UUID id, Player player) {
        if (shown.remove(id)) send(player, destroy);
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

    void sendFrame(UUID id, Player player, Location at, Matrix4f[] poses) {
        if (!shown.contains(id)) {
            if (full == null) full = snapshot(at, poses);
            if (send(player, full)) shown.add(id);
        } else if (!changes.isEmpty()) {
            if (delta == null) delta = wire.bundle(changes);
            if (!send(player, delta)) remove(id, player);
        }
    }

    void endFrame() {
        changes.clear();
        full = delta = null;
    }

    void flush(Set<UUID> eligible, LivingEntity host, Location at, Matrix4f[] poses) {
        long chunk = Chunk.getChunkKey(at.getBlockX() >> 4, at.getBlockZ() >> 4);
        for (UUID id : eligible) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) { shown.remove(id); continue; }
            if (at.getWorld() != player.getWorld() || !player.isChunkSent(chunk)
                || (host != null ? !host.isTrackedBy(player) : !inRange(player, at))) {
                hide(player);
            } else sendFrame(id, player, at, poses);
        }
        endFrame();
    }

    private boolean inRange(Player player, Location at) {
        double x = player.getX() - at.getX(), y = player.getY() - at.getY(), z = player.getZ() - at.getZ();
        return x*x + y*y + z*z <= 64 * 64;
    }
}
