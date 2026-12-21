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

    /** Last sampled socket on a live host, or null if unavailable. Main thread only. */
    default Location locator(UUID host, String name) { return null; }

    /** Main-thread, single-use lease on the bound host. Reload/removal invalidates it. */
    default CombatAnimation combat(UUID host, String clip) { return null; }

    interface CombatAnimation extends AutoCloseable {
        int releaseTick();
        /** -1 for a projectile whose collision determines impact. */
        int hitTick();
        int endTick();
        boolean start();
        boolean active();
        @Override void close();
    }

    enum Mode { ONCE, LOOP, HOLD }

    interface Instance extends AutoCloseable {
        record ClickBox(float width, float height, String clip) {
            public ClickBox {
                if (clip == null || clip.isBlank()) throw new IllegalArgumentException("Missing animation");
                if (!(width > 0 && width <= 8 && height > 0 && height <= 8))
                    throw new IllegalArgumentException("Width and height must be in (0,8]");
            }
        }

        /** Configure a standalone model's main-hand action. Pass null to disable it. */
        void configure(ClickBox box);
        UUID id();
        boolean valid();
        /** Detach and play an outro once. Returns false without changing an unavailable instance. */
        default boolean finish(String animation, int maxTicks) { return false; }
        /** Limit root yaw changes per tick for an attached rig. 180 (default) follows the host directly. */
        default boolean turnLimit(float degreesPerTick) { return false; }
        /** Add host head motion to a named bone. Null disables tracking. Limits are in degrees. */
        default boolean trackHead(String bone, float yawLimit, float pitchLimit) { return false; }
        boolean play(int layer, String animation, Mode mode);
        default boolean play(int layer, String animation, boolean loop) {
            return play(layer,animation,loop ? Mode.LOOP : Mode.ONCE);
        }
        /** Fade the current layer into a clip. A null root selects all bones. */
        boolean play(int layer, String animation, Mode mode, int fadeTicks, String rootBone);
        void stop(int layer);
        void stop(int layer, int fadeTicks);
        /** World transform in blocks, or null for a missing locator or closed instance. */
        Matrix4f locator(String name);
        @Override void close();
    }
}
