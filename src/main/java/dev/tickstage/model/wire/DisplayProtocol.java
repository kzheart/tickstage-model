package dev.tickstage.model.wire;

import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.joml.Matrix4f;

/** Immutable packet snapshots, built and submitted on the server thread. */
public interface DisplayProtocol {
    static DisplayProtocol resolve(String version) throws ReflectiveOperationException {
        return switch (version) {
            case "1.21.11" -> new Displays12111();
            default -> throw new UnsupportedOperationException("No display protocol for " + version);
        };
    }

    int allocate();
    Object spawn(int id, UUID uuid, Location at);
    Object transform(int id, Matrix4f pose, int ticks, ItemStack initialItem, boolean bright);
    boolean writable(Player player);
    Object smoothing(int id, int ticks);
    record Origin(double x, double y, double z) {}
    boolean requiresTeleport(Origin previous, Location at);
    Object move(int id, Origin previous, Location at);
    Object remove(int[] ids);
    Object bundle(List<Object> packets);
    void send(Player player, Object packet);
}
