package dev.tickstage.model;

import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;
import org.joml.Matrix4f;

/** Paper main thread only. The caller owns the returned instance, never the host. */
public interface ModelApi {
    Set<String> models();
    Instance spawn(String model, Location location);
    Instance attach(String model, LivingEntity host);

    enum Mode { ONCE, LOOP, HOLD }

    interface Instance extends AutoCloseable {
        UUID id();
        boolean valid();
        boolean play(int layer, String animation, Mode mode);
        default boolean play(int layer, String animation, boolean loop) {
            return play(layer,animation,loop ? Mode.LOOP : Mode.ONCE);
        }
        void stop(int layer);
        /** World transform in blocks, or null for a missing locator or closed instance. */
        Matrix4f locator(String name);
        @Override void close();
    }
}
