package dev.tickstage.model;

import java.util.*;
import org.bukkit.entity.Player;

/** One main-thread estimate per connection. All rigs see the same previous-tick total. */
final class ViewerBudget {
    private static final class Load {
        int parts;
        int interval = 1;
    }
    private final Map<UUID, Load> loads = new HashMap<>();
    int target = 256;

    static int interval(int cost, int target) {
        if (target <= 0 || cost <= target) return 1;
        return cost <= 2L * target ? 2 : 4;
    }

    void beginTick() {
        loads.values().removeIf(load -> load.parts == 0);
        for (Load load : loads.values()) {
            load.interval = interval(load.parts, target);
            load.parts = 0;
        }
    }

    int record(Player player, int cost) {
        if (cost == 0) return 1;
        var load = loads.computeIfAbsent(player.getUniqueId(), ignored -> new Load());
        load.parts += cost;
        return load.interval;
    }
}
