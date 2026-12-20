package dev.tickstage.model;

import java.net.URI;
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

    static String resolve(String template, String sha1) {
        String value = template.trim().replace("{sha1}", sha1);
        if (!value.isEmpty()) {
            URI uri = URI.create(value);
            if (uri.getHost() == null || !Set.of("http", "https").contains(uri.getScheme()))
                throw new IllegalArgumentException("Expected HTTP(S) pack-url");
        }
        return value;
    }

    void reset(String sha1, String nextUrl, boolean nextAssume) {
        byte[] nextHash = HexFormat.of().parseHex(sha1);
        if (Objects.equals(url, nextUrl) && Arrays.equals(hash, nextHash) && assume == nextAssume) return;
        clear();
        hash = nextHash;
        url = nextUrl;
        assume = nextAssume;
        pack = UUID.randomUUID();
        for (Player p : Bukkit.getOnlinePlayers()) offer(p);
    }

    void clear() {
        UUID previous = pack;
        pack = null;
        loaded.clear();
        if (previous != null && !url.isBlank() && !assume)
            for (Player p : Bukkit.getOnlinePlayers()) p.removeResourcePack(previous);
    }

    private void offer(Player p) {
        if (pack == null) return;
        if (assume) loaded.add(p.getUniqueId());
        else if (!url.isBlank()) p.addResourcePack(pack, url, hash, "Tickstage Model", false);
    }

    boolean loaded(Player player) { return loaded.contains(player.getUniqueId()); }

    // Shared invisibility is only safe when all online players have the pack.
    void show(DisplayInstance model) {
        boolean shared = !loaded.isEmpty() && loaded.size() == Bukkit.getOnlinePlayers().size();
        for (Player p : Bukkit.getOnlinePlayers()) {
            model.visible(p, model.hostId() == null || plugin.mask != null ? loaded(p) : shared);
        }
        if (plugin.mask == null) model.maskHost(shared);
    }

    @EventHandler public void join(PlayerJoinEvent e) {
        offer(e.getPlayer());
        plugin.refreshViewers();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void respawn(PlayerRespawnEvent e) { plugin.resetClient(e.getPlayer()); }

    @EventHandler public void world(PlayerChangedWorldEvent e) { plugin.resetClient(e.getPlayer()); }

    @EventHandler public void quit(PlayerQuitEvent e) {
        loaded.remove(e.getPlayer().getUniqueId());
        plugin.depart(e.getPlayer());
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, plugin::refreshViewers);
    }

    @EventHandler public void status(PlayerResourcePackStatusEvent e) {
        if (pack == null || !pack.equals(e.getID()) || assume) return;
        if (e.getStatus() == PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED)
            loaded.add(e.getPlayer().getUniqueId());
        else loaded.remove(e.getPlayer().getUniqueId());
        plugin.refreshViewers();
    }
}
