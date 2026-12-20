package dev.tickstage.model;

import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** Optional, host-centred melee proxy. Damage and threat stay on the mob. */
record MeleeBox(float width, float height) {
    static MeleeBox read(ConfigurationSection config, String model) {
        var section = config.getConfigurationSection("melee-boxes." + model);
        if (section == null) return null;
        float w = (float) section.getDouble("width"), h = (float) section.getDouble("height");
        if (!(w > 0 && w <= 8 && h > 0 && h <= 8))
            throw new IllegalArgumentException("Invalid melee box for " + model);
        return new MeleeBox(w, h);
    }

    MeleeBox scaled(float scale) {
        return new MeleeBox(Math.min(8, width * scale), Math.min(8, height * scale));
    }

    static boolean aimed(BoundingBox box, Vector eye, Vector direction, double reach) {
        return reach > 0 && (box.contains(eye) || box.rayTrace(eye, direction, reach) != null);
    }

    static boolean reachable(Player player, Mob mob, Interaction proxy) {
        var range = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        if (range == null || !mob.isValid() || mob.isDead() || mob.getWorld() != proxy.getWorld()
                || !mob.isTrackedBy(player) || !player.canSee(mob)
                || mob.getLocation().distanceSquared(proxy.getLocation()) > .25) return false;
        var eye = player.getEyeLocation();
        return aimed(proxy.getBoundingBox(), eye.toVector(), eye.getDirection(), range.getValue())
                && player.hasLineOfSight(mob);
    }
}
