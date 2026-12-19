package dev.tickstage.model;

import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.joml.Matrix4f;

final class DisplayInstance implements ModelApi.Instance {
    private final ModelPlugin plugin;
    private final UUID id = UUID.randomUUID();
    private final UUID hostId;
    private LivingEntity host;
    private boolean suspended;
    private Pose pose;
    private Catalog.Rig rig;
    final String model;
    private boolean masked;
    private final List<ItemDisplay> parts = new ArrayList<>();
    private final Set<UUID> viewers = new HashSet<>();
    private Matrix4f[] sent;
    private final Matrix4f scratch = new Matrix4f();
    private Location root;
    private long age;
    private boolean closed;
    private ClickBox click;
    private Interaction target;
    private long clicks;

    @Override public void configure(ClickBox box) {
        if (closed) throw new IllegalStateException("Instance is closed");
        if (hostId != null) throw new IllegalArgumentException("Only standalone models support interaction");
        if (box != null && !rig.clips().containsKey(box.clip()))
            throw new IllegalArgumentException("Unknown animation");
        if (box == null) {
            removeTarget();
        } else if (!suspended) {
            if (target == null || !target.isValid()) spawnTarget(box);
            else {
                target.setInteractionWidth(box.width());
                target.setInteractionHeight(box.height());
            }
        }
        click = box;
    }

    private void spawnTarget(ClickBox box) {
        Interaction entity = root.getWorld().spawn(root, Interaction.class, e -> {
            e.setPersistent(false);
            e.setVisibleByDefault(false);
            e.setResponsive(true);
            e.setInteractionWidth(box.width());
            e.setInteractionHeight(box.height());
            e.getPersistentDataContainer().set(plugin.ownerKey, PersistentDataType.STRING, id.toString());
        });
        if (!entity.isValid()) throw new IllegalStateException("Interaction spawn cancelled");
        target = entity;
        for (var viewer : viewers) {
            Player player = Bukkit.getPlayer(viewer);
            if (player != null) player.showEntity(plugin, target);
        }
    }

    private void removeTarget() {
        if (target != null) target.remove();
        target = null;
    }

    boolean use(Interaction entity, Player player) {
        ClickBox binding = click;
        if (binding == null || !canUse(entity, player)) return false;
        var event = new ModelInteractEvent(player, this, model, binding.clip());
        // A synchronous listener can close the instance or replace its binding.
        if (event.callEvent() && click == binding && canUse(entity, player)
                && play(1, binding.clip(), ModelApi.Mode.ONCE)) clicks++;
        return true;
    }

    private boolean canUse(Interaction entity, Player player) {
        return !closed && !suspended && entity == target && entity.isValid()
            && player.getWorld() == entity.getWorld() && viewers.contains(player.getUniqueId())
            && player.canSee(entity) && player.getGameMode() != GameMode.SPECTATOR;
    }

    String interactionStatus() {
        return "interaction=" + (click == null ? "off" : click.clip()) + " active="
            + (target != null && target.isValid()) + " clicks=" + clicks;
    }

    DisplayInstance(ModelPlugin plugin, String model, Catalog.Rig rig, Location at, LivingEntity host) {
        this.plugin = plugin;
        this.host = host;
        this.hostId = host == null ? null : host.getUniqueId();
        this.model = model;
        this.rig = rig;
        root = at.clone();
        root.setPitch(0);
        pose = new Pose(rig);
        pose.play(0, "idle", true, 0);
        pose.sample(0);
        sent = new Matrix4f[rig.parts().length];
        spawnParts();
    }

    private void spawnParts() {
        try {
            for (int i = 0; i < sent.length; i++) {
                Catalog.Part part = rig.parts()[i];
                Matrix4f matrix = sent[i] = pose.part(i, new Matrix4f());
                ItemStack stack = new ItemStack(Material.PAPER);
                stack.editMeta(meta -> meta.setItemModel(Objects.requireNonNull(NamespacedKey.fromString(part.item()))));
                ItemDisplay display = root.getWorld().spawn(root, ItemDisplay.class, d -> {
                    d.setPersistent(false);
                    d.setVisibleByDefault(false);
                    d.setItemStack(stack);
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setInterpolationDuration(1);
                    d.setTeleportDuration(1);
                    d.setTransformationMatrix(matrix);
                    if (part.bright()) d.setBrightness(new Display.Brightness(15, 15));
                });
                parts.add(display);
                if (!display.isValid()) throw new IllegalStateException("Display spawn cancelled");
            }
            if (click != null) spawnTarget(click);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    UUID hostId() { return hostId; }
    int cost() { return sent.length; }
    int reserved() { return suspended ? 0 : cost(); }
    boolean suspended() { return suspended; }
    boolean loaded() { return root.isChunkLoaded() || hostId != null && Bukkit.getEntity(hostId) != null; }

    boolean in(Chunk chunk) {
        return root.getWorld() == chunk.getWorld() && (root.getBlockX() >> 4) == chunk.getX()
            && (root.getBlockZ() >> 4) == chunk.getZ();
    }

    void suspend() {
        if (closed || suspended) return;
        plugin.release(cost());
        suspended = true;
        discardParts();
        host = null;
    }

    boolean resume() {
        if (closed || !suspended || !root.getWorld().isChunkLoaded(root.getBlockX() >> 4, root.getBlockZ() >> 4))
            return false;
        if (hostId != null) {
            if (!(Bukkit.getEntity(hostId) instanceof LivingEntity entity) || !entity.isValid()
                    || entity.isDead() || entity.getWorld() != root.getWorld()) {
                close();
                return false;
            }
            host = entity;
            root = host.getLocation();
            root.setPitch(0);
            plugin.restore(host,id);
        }
        plugin.reserve(cost());
        suspended = false;
        spawnParts();
        return true;
    }
    int size() { return parts.size(); }
    @Override public UUID id() { return id; }
    @Override public boolean valid() { return !closed; }

    void visible(Player p, boolean ready) {
        if (suspended && ready) return;
        UUID viewer = p.getUniqueId();
        if (ready && !closed && viewers.add(viewer)) {
            for (var d : parts) p.showEntity(plugin, d);
            if (target != null) p.showEntity(plugin, target);
        } else if (!ready && viewers.remove(viewer)) {
            for (var d : parts) p.hideEntity(plugin, d);
            if (target != null) p.hideEntity(plugin, target);
        }
    }

    void maskHost(boolean ready) {
        if (host == null) return;
        if (ready && !closed && !host.isInvisible()) {
            host.getPersistentDataContainer().set(plugin.ownerKey, PersistentDataType.STRING, id.toString());
            host.setInvisible(true);
            masked = true;
        } else if (!ready && masked) {
            plugin.restore(host, id);
            masked = false;
        }
    }

    void rebind(Catalog.Rig next) {
        if (next == null) { close(); return; }
        boolean rebuild = next.parts().length != sent.length;
        for (int i = 0; !rebuild && i < sent.length; i++) {
            var old = rig.parts()[i];
            var replacement = next.parts()[i];
            rebuild = !old.item().equals(replacement.item()) || old.bright() != replacement.bright();
        }
        if (rebuild) {
            discardParts();
            sent = new Matrix4f[next.parts().length];
        }
        if (click != null && !next.clips().containsKey(click.clip())) configure(null);
        rig = next;
        pose = pose.rebind(next, age);
        if (rebuild && !suspended) spawnParts();
    }

    void tick() {
        if (closed || suspended) return;
        if (hostId == null && !root.isChunkLoaded()) { suspend(); return; }
        // Respect external removal without destroying the model or respawning every tick.
        if (target != null && !target.isValid()) configure(null);
        if (host != null && (!host.isValid() || host.isDead() || host.getWorld() != root.getWorld())) {
            close();
            return;
        }
        Location next = host == null ? root : host.getLocation();
        next.setPitch(0);
        boolean move = next.distanceSquared(root) > 1e-8 || Math.abs(next.getYaw() - root.getYaw()) > .01;
        pose.sample(++age);
        for (int i = 0; i < parts.size(); i++) {
            ItemDisplay d = parts.get(i);
            if (!d.isValid() || (move && !d.teleport(next))) {
                close();
                return;
            }
            pose.part(i, scratch);
            if (!sent[i].equals(scratch, 1e-5f)) {
                d.setInterpolationDelay(0);
                d.setTransformationMatrix(scratch);
                sent[i].set(scratch);
            }
        }
        if (move) root = next;
    }

    @Override public boolean play(int layer, String animation, ModelApi.Mode mode) {
        return !closed && pose.play(layer, animation, mode, age + 1);
    }

    @Override public boolean play(int layer, String animation, ModelApi.Mode mode, int fadeTicks, String rootBone) {
        return !closed && pose.play(layer, animation, mode, fadeTicks > 0 ? age : age + 1, fadeTicks, rootBone);
    }

    @Override public void stop(int layer, int fadeTicks) {
        if (!closed) pose.stop(layer, age, fadeTicks);
    }

    @Override public void stop(int layer) { if (!closed) pose.stop(layer); }

    @Override public Matrix4f locator(String name) {
        Matrix4f local = closed || suspended ? null : pose.locator(name);
        if (local == null) return null;
        return new Matrix4f().translation((float)root.getX(), (float)root.getY(), (float)root.getZ())
            .rotateY((float)-Math.toRadians(root.getYaw())).mul(local);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        plugin.forget(this);
        discardParts();
    }

    private void discardParts() {
        maskHost(false);
        for (var viewer : List.copyOf(viewers)) {
            var player = Bukkit.getPlayer(viewer);
            if (player != null) visible(player, false);
        }
        removeTarget();
        for (var d : parts) d.remove();
        parts.clear();
        viewers.clear();
    }
}
