package dev.tickstage.model;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Optional per-recipient projection. All lifecycle methods run on the server thread. */
interface HostMask {
    void set(Player viewer, LivingEntity host, boolean hidden);
    void release(LivingEntity host, boolean restore);
    void close();
}
