package dev.tickstage.model.wire;

import io.netty.channel.Channel;
import java.util.function.IntPredicate;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** All Minecraft-version-specific symbols stay behind this boundary. */
public interface HostProtocol {
    static HostProtocol resolve(String version) throws ReflectiveOperationException {
        return switch (version) {
            case "1.21.11" -> new Paper12111();
            default -> throw new UnsupportedOperationException("No host protocol for " + version);
        };
    }

    // Server thread
    String encoder();
    Channel channel(Player player) throws ReflectiveOperationException;
    Object snapshot(LivingEntity host, boolean hidden) throws ReflectiveOperationException;

    // Netty event loop, after bundle expansion. Never mutate a shared server packet.
    Object mask(Object packet, IntPredicate hidden) throws ReflectiveOperationException;
    Object afterSpawn(Object packet, IntPredicate hidden) throws ReflectiveOperationException;
}
