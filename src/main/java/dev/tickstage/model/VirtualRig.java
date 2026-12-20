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

    void hide(Player player) {
        if (shown.remove(player.getUniqueId()) && player.isOnline()) wire.send(player, destroy);
    }

    void flush(Set<UUID> eligible, LivingEntity host, Location at, Matrix4f[] poses) {
        Object full = null, delta = null;
        long chunk = Chunk.getChunkKey(at.getBlockX() >> 4, at.getBlockZ() >> 4);
        for (UUID id : eligible) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) { shown.remove(id); continue; }
            if (at.getWorld() != player.getWorld() || !player.isChunkSent(chunk)
                || (host != null ? !host.isTrackedBy(player) : player.getLocation().distanceSquared(at) > 64 * 64)) {
                hide(player);
            } else if (shown.add(id)) {
                if (full == null) full = snapshot(at, poses);
                wire.send(player, full);
            } else if (!changes.isEmpty()) {
                if (delta == null) delta = wire.bundle(changes);
                wire.send(player, delta);
            }
        }
        changes.clear();
    }
}
