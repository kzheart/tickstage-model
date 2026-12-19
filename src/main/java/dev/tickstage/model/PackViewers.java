package dev.tickstage.model;

import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;

final class PackViewers implements Listener {
    private final ModelPlugin plugin;
    private final Set<UUID> loaded = new HashSet<>();
    private UUID pack;
    private String url;
    private byte[] hash;
    private boolean assume;

    PackViewers(ModelPlugin plugin) { this.plugin = plugin; }

    void reset(String sha1) {
        clear();
        hash = HexFormat.of().parseHex(sha1);
        url = plugin.getConfig().getString("pack-url", "").replace("{sha1}", sha1);
        assume = plugin.getConfig().getBoolean("assume-pack-loaded");
        pack = UUID.randomUUID();
        for (Player p : Bukkit.getOnlinePlayers()) offer(p);
    }

    void clear() {
        if (pack != null && !url.isBlank() && !assume)
            for (Player p : Bukkit.getOnlinePlayers()) p.removeResourcePack(pack);
        loaded.clear();
        pack = null;
    }

    private void offer(Player p) {
        if (pack == null) return;
        if (assume) update(p, true);
        else if (!url.isBlank()) p.addResourcePack(pack, url, hash, "Tickstage Model", false);
    }

    void show(DisplayInstance model) {
        for (UUID id : loaded) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) model.visible(p, true);
        }
    }

    private void update(Player p, boolean ready) {
        if (ready) loaded.add(p.getUniqueId());
        else loaded.remove(p.getUniqueId());
        plugin.visibility(p, ready);
    }

    @EventHandler public void join(PlayerJoinEvent e) { offer(e.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent e) { update(e.getPlayer(), false); }

    @EventHandler public void status(PlayerResourcePackStatusEvent e) {
        if (pack != null && pack.equals(e.getID()) && !assume)
            update(e.getPlayer(), e.getStatus() == PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED);
    }
}
