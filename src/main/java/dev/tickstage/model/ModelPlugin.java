package dev.tickstage.model;

import java.io.IOException;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.event.world.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffectType;
import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class ModelPlugin extends JavaPlugin implements ModelApi, Listener {
    private final Map<UUID, DisplayInstance> live = new LinkedHashMap<>();
    private final Map<UUID, DisplayInstance> byHost = new HashMap<>();
    private final Set<DisplayInstance> waiting = new LinkedHashSet<>();
    private boolean capacityChanged;
    private final PackViewers viewers = new PackViewers(this);
    HostMask mask;
    dev.tickstage.model.wire.DisplayProtocol displays;
    boolean distanceLod;
    final ViewerBudget viewerBudget = new ViewerBudget();
    private Catalog catalog;
    private Blueprints blueprints;
    private PackServer http;
    private boolean loading;
    private int reserved;
    NamespacedKey ownerKey;

    @Override public void onEnable() {
        ownerKey = new NamespacedKey(this, "instance");
        blueprints = new Blueprints(getDataFolder().toPath().toAbsolutePath());
        saveDefaultConfig();
        int port = getConfig().getInt("http-port");
        if (port != 0) {
            try { http = new PackServer(getConfig().getString("http-bind","127.0.0.1"), port); }
            catch (IOException | IllegalArgumentException e) {
                getLogger().severe("Cannot start pack server: " + e);
                Bukkit.getPluginManager().disablePlugin(this);
                return;
            }
        }
        if (getConfig().getBoolean("packet-mask", true)) {
            try {
                mask = new HostMask(dev.tickstage.model.wire.HostProtocol.resolve(Bukkit.getMinecraftVersion()), getLogger());
                getLogger().info("Using native per-player host masking on " + Bukkit.getMinecraftVersion());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                getLogger().warning("Using shared Paper visibility: " + e);
            }
        }
        if (getConfig().getBoolean("virtual-displays", true)) {
            try {
                displays = dev.tickstage.model.wire.DisplayProtocol.resolve(Bukkit.getMinecraftVersion());
                getLogger().info("Using virtual item displays on " + Bukkit.getMinecraftVersion());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                getLogger().warning("Using world item displays: " + e);
            }
        }
        getServer().getPluginManager().registerEvents(viewers, this);
        getServer().getPluginManager().registerEvents(this, this);
        for (World world : Bukkit.getWorlds()) for (var entity : world.getLivingEntities()) restore(entity, null);
        getServer().getServicesManager().register(ModelApi.class, this, this, ServicePriority.Normal);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1, 1);
        load(getServer().getConsoleSender());
    }

    private int networkTicks;
    private void tick() {
        viewerBudget.beginTick();
        if (mask != null && ++networkTicks % 10 == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!mask.needsReset(player)) continue;
                mask.quit(player.getUniqueId());
                for (var model : live.values()) {
                    if (model.hostId() == null) continue;
                    model.visible(player, false);
                    model.visible(player, viewers.loaded(player));
                }
            }
        }
        if (capacityChanged) {
            capacityChanged = false;
            for (var instance : List.copyOf(waiting)) wake(instance);
        }
        for (var model : List.copyOf(live.values())) {
            try { model.tick(); }
            catch (RuntimeException error) {
                getLogger().warning("Closing " + model.id() + ": " + error);
                model.close();
            }
        }
    }

    @Override public void onDisable() {
        blueprints.stop();
        if (http != null) http.close();
        clear();
        viewers.clear();
        if (mask != null) { mask.close(); mask = null; }
        catalog = null;
    }

    private void clear() { List.copyOf(live.values()).forEach(DisplayInstance::close); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void death(org.bukkit.event.entity.EntityDeathEvent event) {
        var model = byHost.get(event.getEntity().getUniqueId());
        if (model == null) return;
        String clip = getConfig().getString("death-animations." + model.model,
            getConfig().getString("death-animation", "death"));
        if (clip.isBlank() || !model.beginDeath(event.getEntity(), clip) || !model.finish(clip, 200)) model.close();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void removed(EntityRemoveEvent event) {
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD || !(event.getEntity() instanceof LivingEntity)) return;
        var model = byHost.get(event.getEntity().getUniqueId());
        // Active instances are already checked in tick. Suspended instances have no tick.
        if (model != null && model.suspended()) model.close();
    }

    void show(DisplayInstance model) { viewers.show(model); }

    void detach(DisplayInstance model) {
        if (model.hostId() != null) byHost.remove(model.hostId(), model);
    }

    void forget(DisplayInstance model) {
        if (!live.remove(model.id(), model)) return;
        detach(model);
        waiting.remove(model);
        release(model.reserved());
    }

    void release(int count) {
        reserved -= count;
        if (count > 0) capacityChanged = true;
    }

    private boolean fits(int count) {
        return count <= getConfig().getInt("max-displays", 1024) - reserved;
    }

    private void wake(DisplayInstance model) {
        waiting.remove(model);
        if (!model.valid() || !model.suspended() || !model.loaded()) return;
        if (!fits(model.cost())) {
            waiting.add(model);
            return;
        }
        try {
            if (model.resume()) viewers.show(model);
        } catch (RuntimeException failure) {
            model.close();
            getLogger().warning("Cannot restore " + model.id() + ": " + failure);
        }
    }

    void reserve(int count) {
        reserved += count;
    }

    void restore(LivingEntity host, UUID owner) {
        var pdc = host.getPersistentDataContainer();
        String tag = pdc.get(ownerKey, PersistentDataType.STRING);
        if (tag == null || (owner != null && !owner.toString().equals(tag))) return;
        DisplayInstance active = byHost.get(host.getUniqueId());
        if (owner == null && active != null && active.id().toString().equals(tag) && !active.suspended()) return;
        if (!host.hasPotionEffect(PotionEffectType.INVISIBILITY)) host.setInvisible(false);
        pdc.remove(ownerKey);
    }

    @EventHandler public void unloading(EntitiesUnloadEvent e) {
        for (var instance : List.copyOf(live.values())) if (instance.in(e.getChunk())) instance.suspend();
    }

    @EventHandler public void loaded(EntitiesLoadEvent e) {
        for (Entity entity : e.getEntities()) if (entity instanceof LivingEntity host) restore(host, null);
        if (live.isEmpty()) return;
        for (var instance : live.values()) {
            if (instance.size() != 0 || !instance.in(e.getChunk())) continue;
            Bukkit.getScheduler().runTask(this, () -> wake(instance));
        }
    }

    void refreshViewers() {
        for (var instance : live.values()) viewers.show(instance);
    }

    void resetClient(Player player) {
        for (var instance : live.values()) instance.resetClient(player);
    }

    void depart(Player player) {
        if (mask != null) mask.quit(player.getUniqueId());
        for (var instance : live.values()) instance.visible(player, false);
    }

    private void load(CommandSender sender) {
        if (loading) { sender.sendMessage("Model reload already running"); return; }
        loading = true;

        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try {
                var result = blueprints.load();
                Catalog next = result.catalog();
                getServer().getScheduler().runTask(this, () -> {
                    loading = false;
                    reloadConfig();
                    String url;
                    try { url = PackViewers.resolve(getConfig().getString("pack-url",""), next.sha1()); }
                    catch (IllegalArgumentException bad) {
                        sender.sendMessage("TickstageModel invalid pack-url: " + bad.getMessage());
                        return;
                    }
                    boolean samePack = catalog != null && catalog.sha1().equals(next.sha1());
                    long budget = 0;
                    for (var instance : live.values()) {
                        var rig = next.models().get(instance.model);
                        if (rig == null || instance.suspended()) continue;
                        if (!instance.finishing()) budget += rig.parts().length;
                        else if (samePack) budget += instance.reserved();
                    }
                    if (budget > getConfig().getInt("max-displays", 1024)) {
                        sender.sendMessage("Reload exceeds display budget, keeping current instances");
                        return;
                    }
                    if (http != null) {
                        http.publish(next.sha1(), result.zip());
                        if (url.isBlank()) url = "http://127.0.0.1:" + http.port() + "/" + next.sha1() + ".zip";
                    }
                    viewers.reset(next.sha1(), url, getConfig().getBoolean("assume-pack-loaded"));
                    viewerBudget.target = getConfig().getInt("viewer-update-budget", 256);
                    distanceLod = getConfig().getBoolean("distance-lod", true);
                    catalog = next;
                    for (var instance : List.copyOf(live.values())) {
                        if (samePack && instance.finishing() && next.models().containsKey(instance.model)) continue;
                        try { instance.rebind(next.models().get(instance.model)); }
                        catch (RuntimeException error) {
                            instance.close();
                            getLogger().warning("Rebind failed for " + instance.id() + ": " + error);
                        }
                    }
                    reserved = live.values().stream().mapToInt(DisplayInstance::reserved).sum();
                    capacityChanged = true;
                    refreshViewers();
                    sender.sendMessage("TickstageModel loaded " + models() + " sha1=" + next.sha1());
                });
            } catch (IOException | RuntimeException e) {
                if (isEnabled()) getServer().getScheduler().runTask(this, () -> {
                    loading = false;
                    sender.sendMessage("TickstageModel load failed: " + e);
                });
            }
        });
    }

    @Override public Set<String> models() {
        return catalog == null ? Set.of() : Set.copyOf(catalog.models().keySet());
    }

    @Override public CombatAnimation combat(UUID host, String clip) {
        if (!isEnabled() || !Bukkit.isPrimaryThread() || clip == null) return null;
        var instance = byHost.get(host);
        return instance == null ? null : instance.combat(clip);
    }

    @Override public Location locator(UUID host, String name) {
        if (!isEnabled() || !Bukkit.isPrimaryThread() || name == null) return null;
        var instance = byHost.get(host);
        return instance == null ? null : instance.attachment(name);
    }

    @Override public Instance spawn(String model, Location at) { return create(model, at, null); }

    @Override public Instance attach(String model, LivingEntity host) {
        if (host instanceof Player || !host.isValid() || host.isDead()) throw new IllegalArgumentException("Invalid host");
        if (byHost.containsKey(host.getUniqueId()))
            throw new IllegalArgumentException("Host already modeled");
        return create(model, host.getLocation(), host);
    }

    private DisplayInstance create(String model, Location at, LivingEntity host) {
        if (!isEnabled() || !Bukkit.isPrimaryThread()) throw new IllegalStateException("Requires active main thread");
        var rig = catalog == null ? null : catalog.models().get(model);
        if (rig == null) throw new IllegalArgumentException("Unknown model: " + model);
        at.checkFinite();
        if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4))
            throw new IllegalArgumentException("Chunk not loaded");
        if (live.size() >= getConfig().getInt("max-instances", 4096))
            throw new IllegalStateException("Instance budget exceeded");
        if (!fits(rig.parts().length)) throw new IllegalStateException("Display budget exceeded");
        var instance = new DisplayInstance(this, model, rig, at, host);
        live.put(instance.id(), instance);
        if (host != null) byHost.put(host.getUniqueId(), instance);
        reserve(instance.reserved());
        try { viewers.show(instance); }
        catch (RuntimeException e) { instance.close(); throw e; }
        return instance;
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void interact(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Interaction entity)) return;
        var model = owner(entity);
        if (model != null && model.use(entity, event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void attack(io.papermc.paper.event.player.PrePlayerAttackEntityEvent event) {
        if (!(event.getAttacked() instanceof Interaction entity)) return;
        var model = owner(entity);
        if (model != null) model.attack(event, entity);
    }

    private DisplayInstance owner(Interaction entity) {
        String owner = entity.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (owner == null) return null;
        try { return live.get(UUID.fromString(owner)); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private DisplayInstance instance(String id) {
        var model = live.get(UUID.fromString(id));
        if (model == null) throw new IllegalArgumentException("Unknown instance");
        return model;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (args.length == 1 && args[0].equals("list")) {
                sender.sendMessage("Models=" + models() + " instances=" + live.keySet() + " displays=" + live.values().stream().mapToInt(DisplayInstance::size).sum() + " reserved=" + reserved + " waiting=" + waiting.size());
            } else if (args.length == 2 && args[0].equals("detail")) {
                sender.sendMessage(instance(args[1]).renderStatus());
            } else if (args.length == 1 && args[0].equals("reload")) {
                load(sender);
            } else if (args.length == 2 && args[0].equals("spawn") && sender instanceof Player p) {
                sender.sendMessage("Instance " + spawn(args[1], p.getLocation()).id());
            } else if (args.length == 6 && args[0].equals("spawn")) {
                World w = Bukkit.getWorld(args[2]);
                if (w == null) throw new IllegalArgumentException("Unknown world");
                Location at = new Location(w, Double.parseDouble(args[3]), Double.parseDouble(args[4]), Double.parseDouble(args[5]));
                sender.sendMessage("Instance " + spawn(args[1], at).id());
            } else if (args.length == 3 && args[0].equals("attach")) {
                if (!(Bukkit.getEntity(UUID.fromString(args[2])) instanceof LivingEntity host))
                    throw new IllegalArgumentException("Expected loaded living entity");
                sender.sendMessage("Instance " + attach(args[1], host).id());
            } else if (args.length >= 2 && args[0].equals("interact")) {
                var model = instance(args[1]);
                if (args.length == 3 && args[2].equals("off")) model.configure(null);
                else if (args.length == 5) model.configure(new Instance.ClickBox(
                    Float.parseFloat(args[2]), Float.parseFloat(args[3]), args[4]));
                else if (args.length != 2) return false;
                sender.sendMessage(model.interactionStatus());
            } else if ((args.length == 3 || args.length == 5) && args[0].equals("head")) {
                boolean off = args[2].equals("off");
                if (off && args.length != 3) return false;
                float yaw = args.length == 5 ? Float.parseFloat(args[3]) : 75;
                float pitch = args.length == 5 ? Float.parseFloat(args[4]) : 45;
                sender.sendMessage(instance(args[1]).trackHead(off ? null : args[2], yaw, pitch)
                    ? "Head tracking " + args[2] : "Expected attached model, unique bone and valid limits");
            } else if (args.length == 4 && args[0].equals("finish")) {
                sender.sendMessage(instance(args[1]).finish(args[2], Integer.parseInt(args[3]))
                    ? "Finishing " + args[2] : "Invalid outro or instance unavailable");
            } else if (args.length == 2 && args[0].equals("remove")) {
                instance(args[1]).close();
                sender.sendMessage("Instance removed");
            } else if (args.length >= 3 && args.length <= 7 && args[0].equals("play")) {
                Mode mode = args.length >= 4 ? Mode.valueOf(args[3].toUpperCase(Locale.ROOT)) : Mode.ONCE;
                int layer = args.length >= 5 ? Integer.parseInt(args[4]) : 1;
                int fade = args.length >= 6 ? Integer.parseInt(args[5]) : 0;
                String root = args.length == 7 ? args[6] : null;
                sender.sendMessage(instance(args[1]).play(layer, args[2], mode, fade, root)
                    ? "Playing " + args[2] : "Invalid clip, layer, fade or bone");
            } else if (args.length >= 2 && args.length <= 4 && args[0].equals("stop")) {
                int layer = args.length >= 3 ? Integer.parseInt(args[2]) : 1;
                int fade = args.length == 4 ? Integer.parseInt(args[3]) : 0;
                if (layer < 0 || layer >= 8 || fade < 0) throw new IllegalArgumentException("Invalid layer or fade");
                instance(args[1]).stop(layer, fade);
                sender.sendMessage("Stopping layer " + layer);
            } else if (args.length == 3 && args[0].equals("locator")) {
                var m = instance(args[1]).locator(args[2]);
                sender.sendMessage(m == null ? "Unknown locator" : "Locator " + m.m30() + " " + m.m31() + " " + m.m32());
            } else return false;
        } catch (IllegalArgumentException | IllegalStateException e) {
            sender.sendMessage("TickstageModel: " + e.getMessage());
        }
        return true;
    }
}
