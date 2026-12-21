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
    private UUID hostId;
    private LivingEntity host;
    private boolean suspended;
    private Pose pose;
    private long cues, attachments;
    private static final int COMBAT_LAYER = 2;
    private ModelApi.CombatAnimation combat;
    private Catalog.Rig rig;
    final String model;
    private boolean masked;
    private final List<ItemDisplay> parts = new ArrayList<>();
    private final Set<UUID> viewers = new HashSet<>();
    private VirtualRig virtual;
    private Matrix4f[] sent;
    private final Matrix4f scratch = new Matrix4f();
    private Location root;
    private float turnLimit = 180;
    private long age;
    private int interval = 1;
    private final RenderCadence cadence = new RenderCadence();
    private long nextDistanceCheck;
    private long renderedFrames;

    String renderStatus() {
        return "model=" + model + " age=" + age + " interval=" + interval + " frames=" + renderedFrames
            + " melee=" + (melee != null && target != null) + " attacks=" + attacks + " cues=" + cues + " attachments=" + attachments + " scale=" + pose.scale() + " tracking=" + pose.tracking() + " displays=" + size() + " suspended=" + suspended
            + (virtual == null ? " backend=world" : " backend=virtual shown=" + virtual.audience() + virtual.stats());
    }

    private int renderInterval(Location at) {
        if (!plugin.distanceLod || finishing()) return 1;
        if (age < nextDistanceCheck) return interval;
        nextDistanceCheck = age + 5;
        double nearest = Double.POSITIVE_INFINITY;
        for (UUID viewer : viewers) {
            Player p = Bukkit.getPlayer(viewer);
            if (p == null || p.getWorld() != at.getWorld()) continue;
            double x = p.getX() - at.getX(), y = p.getY() - at.getY(), z = p.getZ() - at.getZ();
            nearest = Math.min(nearest, x*x + y*y + z*z);
            if (nearest < 32 * 32) break;
        }
        return RenderCadence.interval(nearest, interval);
    }
    private boolean closed;
    private long outroEnd;
    private boolean deathOutro;
    private ClickBox click;
    private MeleeBox melee;
    private long attacks;
    private boolean forwarding;
    private Interaction target;
    private long clicks;

    @Override public void configure(ClickBox box) {
        if (closed || outroEnd > 0) throw new IllegalStateException("Instance is closed or finishing");
        if (hostId != null) throw new IllegalArgumentException("Only standalone models support interaction");
        if (box != null && !rig.clips().containsKey(box.clip()))
            throw new IllegalArgumentException("Unknown animation");
        if (box == null) {
            removeTarget();
        } else if (!suspended) {
            if (target == null || !target.isValid()) spawnTarget(box.width(), box.height());
            else {
                target.setInteractionWidth(box.width());
                target.setInteractionHeight(box.height());
            }
        }
        click = box;
    }

    private void spawnTarget(float width, float height) {
        Interaction entity = root.getWorld().spawn(root, Interaction.class, e -> {
            e.setPersistent(false);
            e.setVisibleByDefault(false);
            e.setResponsive(true);
            e.setInteractionWidth(width);
            e.setInteractionHeight(height);
            e.getPersistentDataContainer().set(plugin.ownerKey, PersistentDataType.STRING, id.toString());
        });
        if (!entity.isValid()) throw new IllegalStateException("Interaction spawn cancelled");
        target = entity;
        for (var viewer : viewers) {
            Player player = Bukkit.getPlayer(viewer);
            if (player != null) player.showEntity(plugin, target);
        }
    }

    private void updateMelee(Location at) {
        if (melee == null || host == null || suspended) return;
        var size = melee.scaled(pose.scale());
        if (target == null) spawnTarget(size.width(), size.height());
        else {
            if (target.getInteractionWidth() != size.width()) target.setInteractionWidth(size.width());
            if (target.getInteractionHeight() != size.height()) target.setInteractionHeight(size.height());
            if (at.distanceSquared(root) > 1e-8 && !target.teleport(at)) {
                removeTarget();
                melee = null;
            }
        }
    }

    void attack(io.papermc.paper.event.player.PrePlayerAttackEntityEvent event, Interaction entity) {
        Player player = event.getPlayer();
        if (melee == null || entity != target) return;
        event.setCancelled(true);
        if (forwarding || !canUse(entity, player) || !(host instanceof Mob mob)
                || (virtual != null && !virtual.shown(player.getUniqueId()))
                || !MeleeBox.reachable(player, mob, entity)) return;
        forwarding = true;
        try {
            attacks++;
            player.attack(mob);
        } finally {
            forwarding = false;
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
        if (host instanceof Mob) melee = MeleeBox.read(plugin.getConfig(), model);
        this.rig = rig;
        root = at.clone();
        root.setPitch(0);
        pose = new Pose(rig);
        pose.play(0, "idle", true, 0);
        pose.sample(0);
        sent = new Matrix4f[rig.parts().length];
        spawnParts();
    }

    @Override public boolean turnLimit(float degreesPerTick) {
        if (closed || hostId == null || !(degreesPerTick > 0 && degreesPerTick <= 180)) return false;
        turnLimit = degreesPerTick;
        return true;
    }

    // Capture body and eye angles from the same host sample before placing any part.
    private Location samplePose() {
        Location at = host == null ? root : host.getLocation();
        float pitch = at.getPitch(), yaw = at.getYaw();
        if (host != null) {
            var attribute = host.getAttribute(org.bukkit.attribute.Attribute.SCALE);
            pose.scale(attribute == null ? 1 : (float) attribute.getValue());
            if (pose.tracking()) at.setYaw(host.getBodyYaw());
            // Pathfinding may clamp the head to the body in one tick. Keep displays and sockets on one root.
            if (turnLimit < 180) at.setYaw(RenderCadence.turn(root.getYaw(), at.getYaw(), turnLimit));
        }
        at.setPitch(0);
        pose.sample(age, yaw - at.getYaw(), pitch);
        return at;
    }

    private void spawnParts() {
        interval = 1;
        cadence.reset(age);
        nextDistanceCheck = 0;
        if (host != null) root = samplePose();
        try {
            if (plugin.displays != null) virtual = new VirtualRig(plugin.displays, sent.length, task -> {
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, task);
            });
            for (int i = 0; i < sent.length; i++) {
                Catalog.Part part = rig.parts()[i];
                Matrix4f matrix = sent[i] = pose.part(i, new Matrix4f());
                ItemStack stack = new ItemStack(Material.PAPER);
                stack.editMeta(meta -> meta.setItemModel(Objects.requireNonNull(NamespacedKey.fromString(part.item()))));
                if (virtual != null) {
                    virtual.part(i, stack, part.bright());
                    continue;
                }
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
            if (click != null) spawnTarget(click.width(), click.height());
            updateMelee(root);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    UUID hostId() { return hostId; }
    int cost() { return sent.length; }
    int reserved() { return suspended ? 0 : cost(); }
    boolean suspended() { return suspended; }
    boolean loaded() { return hostId == null ? root.isChunkLoaded() : Bukkit.getEntity(hostId) != null; }

    boolean in(Chunk chunk) {
        return root.getWorld() == chunk.getWorld() && (root.getBlockX() >> 4) == chunk.getX()
            && (root.getBlockZ() >> 4) == chunk.getZ();
    }

    void suspend() {
        if (closed || suspended) return;
        if (outroEnd > 0 || host != null && (host.isDead() || !host.isPersistent())) { close(); return; }
        plugin.release(cost());
        if (combat != null) combat.close();
        suspended = true;
        discardParts();
        host = null;
    }

    boolean resume() {
        if (closed || !suspended || !loaded())
            return false;
        if (hostId != null) {
            if (!(Bukkit.getEntity(hostId) instanceof LivingEntity entity) || !entity.isValid()
                    || entity.isDead() || entity.getWorld() != root.getWorld()) {
                close();
                return false;
            }
            host = entity;
            plugin.restore(host,id);
        }
        plugin.reserve(cost());
        suspended = false;
        spawnParts();
        return true;
    }
    int size() { return virtual == null ? parts.size() : sent.length; }
    @Override public UUID id() { return id; }
    @Override public boolean valid() { return !closed; }

    private boolean deferred;
    private void deferShow() {
        if (deferred) return;
        deferred = true;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            deferred = false;
            if (!closed && !suspended && !finishing()) plugin.show(this);
        }, 5);
    }

    void resetClient(Player p) {
        if (virtual != null) virtual.hide(p);
    }

    void visible(Player p, boolean ready) {
        if (ready && (suspended || deathOutro)) return;
        nextDistanceCheck = 0;
        UUID viewer = p.getUniqueId();
        if (ready && !closed && viewers.add(viewer)) {
            if (virtual != null && virtual.canWatch(p, host, root)) {
                if (!plugin.displays.writable(p)) {
                    viewers.remove(viewer);
                    deferShow();
                    return;
                }
                if (!virtual.sendFrame(viewer, p, root, sent)) {
                    viewers.remove(viewer);
                    return;
                }
            }
            if (host != null && plugin.mask != null && !plugin.mask.set(p, host, true)) {
                if (virtual != null) virtual.hide(p);
                viewers.remove(viewer);
                return;
            }
            for (var d : parts) p.showEntity(plugin, d);
            if (target != null) p.showEntity(plugin, target);
        } else if (!ready && viewers.remove(viewer)) {
            if (virtual != null) virtual.hide(p);
            for (var d : parts) p.hideEntity(plugin, d);
            if (target != null) p.hideEntity(plugin, target);
            if (host != null && plugin.mask != null) plugin.mask.set(p, host, false);
        }
    }

    // Called only after an uncancelled death. Never untrack a living combat target.
    boolean beginDeath(LivingEntity dying, String clip) {
        if (!rig.clips().containsKey(clip)) return false;
        if (closed || suspended || dying != host || viewers.isEmpty()) return false;
        // Capture the audience before untracking. Neither late joins nor pack changes
        // should put a detached model over a vanilla death already in progress.
        for (UUID viewer : List.copyOf(viewers)) {
            Player player = Bukkit.getPlayer(viewer);
            if (player == null) viewers.remove(viewer);
            else if (!dying.isTrackedBy(player) || (virtual != null && !virtual.shown(viewer))) visible(player, false);
        }
        if (viewers.isEmpty()) return false;
        deathOutro = true;
        if (plugin.mask == null) dying.setVisibleByDefault(false);
        else {
            for (UUID id : viewers) {
                Player player = Bukkit.getPlayer(id);
                if (player != null) player.hideEntity(plugin, dying);
            }
        }
        return !viewers.isEmpty();
    }

    boolean finishing() { return outroEnd > 0; }

    void maskHost(boolean ready) {
        if (host == null) return;
        // Shared invisibility is all-or-nothing, including synchronous send failures.
        if (ready && viewers.size() != Bukkit.getOnlinePlayers().size()) {
            for (Player p : Bukkit.getOnlinePlayers()) visible(p, false);
            ready = false;
        }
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
        if (next == null || outroEnd > 0) { close(); return; }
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
        combat = null;
        pose = pose.rebind(next, age);
        if (rebuild && !suspended) spawnParts();
        else if (host != null && pose.tracking()) samplePose();
    }

    @Override public boolean trackHead(String bone, float yawLimit, float pitchLimit) {
        return !closed && hostId != null && pose.trackHead(bone, yawLimit, pitchLimit);
    }

    @Override public boolean finish(String animation, int maxTicks) {
        if (host != null && host.isDead() && !deathOutro) return false;
        if (closed || suspended || outroEnd > 0 || animation == null || maxTicks < 1 || maxTicks > 6000)
            return false;
        var clip = rig.clips().get(animation);
        if (clip == null) return false;
        if (host != null) {
            Location at = samplePose();
            if (at.getWorld() != root.getWorld() || !at.isChunkLoaded()) return false;
            if (!root.equals(at)) {
                if (virtual != null) virtual.move();
                for (ItemDisplay part : parts) {
                    if (!part.teleport(at)) { close(); return false; }
                }
                root = at;
            }
        }
        if (host != null && plugin.mask != null) plugin.mask.release(host, !deathOutro);
        if (virtual != null && host != null) virtual.freezeAudience();
        maskHost(false);
        plugin.detach(this);
        hostId = null;
        host = null;
        removeTarget();
        click = null;
        melee = null;
        float finalScale = pose.scale();
        pose = new Pose(rig);
        pose.scale(finalScale);
        pose.play(0, animation, ModelApi.Mode.HOLD, age + 1);
        pose.sample(age + 1);
        // Include the last sampled frame and keep the instance alive until the following tick.
        outroEnd = age + Math.min(maxTicks, clip.delay() + clip.ticks() + 1);
        plugin.show(this);
        return true;
    }

    void tick() {
        if (closed || suspended) return;
        if (outroEnd > 0 && age >= outroEnd) { close(); return; }
        if (hostId == null && !root.isChunkLoaded()) { suspend(); return; }
        // Respect external removal without destroying the model or respawning every tick.
        if (target != null && !target.isValid()) {
            removeTarget();
            click = null;
            melee = null;
        }
        if (host != null && (!host.isValid() || host.isDead() || host.getWorld() != root.getWorld())) {
            close();
            return;
        }
        age++;
        Location next = samplePose();
        // Virtual viewers own the only send clock. Sample every tick to retain short clips.
        int step = virtual == null ? renderInterval(next) : 1;
        boolean viewerLod = plugin.distanceLod && !finishing() && !cadence.forced();
        int duration = cadence.sample(age, step, step != interval);
        interval = step;
        boolean render = duration > 0;
        if (render) renderedFrames++;
        boolean move = next.distanceSquared(root) > 1e-8 || Math.abs(next.getYaw() - root.getYaw()) > .01;
        if (virtual != null && move) virtual.move();
        for (int i = 0; i < sent.length; i++) {
            ItemDisplay d = virtual == null ? parts.get(i) : null;
            if (d != null && (!d.isValid() || (move && !d.teleport(next)))) {
                close();
                return;
            }
            if (!render) continue;
            pose.part(i, scratch);
            if (!sent[i].equals(scratch, 1e-5f)) {
                if (virtual != null) virtual.change(i);
                else {
                    if (d.getInterpolationDuration() != duration) d.setInterpolationDuration(duration);
                    d.setInterpolationDelay(0);
                    d.setTransformationMatrix(scratch);
                }
                sent[i].set(scratch);
            }
        }
        updateMelee(next);
        if (move) root = next;
        pose.cues(age, this::emit);
        if (virtual != null) {
            var failed = virtual.flush(viewers, host, root, sent, viewerLod, plugin.viewerBudget);
            for (Player player : failed) visible(player, false);
            if (!failed.isEmpty() && plugin.mask == null && host != null) {
                for (Player p : Bukkit.getOnlinePlayers()) visible(p, false);
                maskHost(false);
            }
        }
    }

    private void emit(Catalog.Cue cue) {
        Location at = cue.locator().isEmpty() ? root : worldPoint(cue.locator());
        if (at == null) return;
        cues++;
        for (UUID id : viewers) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || player.getWorld() != root.getWorld() || (virtual != null && !virtual.shown(id))) continue;
            if (cue.sound()) player.playSound(at, cue.effect(), .65f, 1.2f);
            else {
                Particle particle = switch (cue.effect()) {
                    case "minecraft:flash" -> Particle.FLASH;
                    case "minecraft:end_rod" -> Particle.END_ROD;
                    default -> Particle.ENCHANT;
                };
                if (particle == Particle.FLASH) player.spawnParticle(particle, at, 1, Color.fromRGB(0xffda87));
                else player.spawnParticle(particle, at, 8, .15, .15, .15, .03);
            }
        }
    }

    @Override public boolean play(int layer, String animation, ModelApi.Mode mode) {
        if (layer == COMBAT_LAYER && combat != null) return false;
        return !closed && outroEnd == 0 && cadence.started(pose.play(layer, animation, mode, age + 1));
    }

    @Override public boolean play(int layer, String animation, ModelApi.Mode mode, int fadeTicks, String rootBone) {
        if (layer == COMBAT_LAYER && combat != null) return false;
        return !closed && outroEnd == 0 && cadence.started(pose.play(layer, animation, mode, fadeTicks > 0 ? age : age + 1, fadeTicks, rootBone));
    }

    @Override public void stop(int layer, int fadeTicks) {
        if (layer == COMBAT_LAYER && combat != null) combat.close();
        else if (!closed && outroEnd == 0) pose.stop(layer, age, fadeTicks);
    }

    @Override public void stop(int layer) { stop(layer, 0); }

    ModelApi.CombatAnimation combat(String name) {
        Catalog.Clip clip = rig.clips().get(name);
        if (clip == null || clip.combat().isEmpty() || !liveHost()) return null;
        Pose bound = pose;
        return new ModelApi.CombatAnimation() {
            private boolean used;
            public int releaseTick() { return clip.delay() + clip.combat().get("release"); }
            public int hitTick() {
                Integer hit = clip.combat().get("hit");
                return hit == null ? -1 : clip.delay() + hit;
            }
            public int endTick() { return clip.delay() + clip.combat().get("end"); }
            public boolean start() {
                if (used || bound != pose || !liveHost() || combat != null) return false;
                used = true;
                // Model ticks before Skill. The admission tick is sample zero.
                if (!cadence.started(pose.play(COMBAT_LAYER, name, ModelApi.Mode.ONCE, age))) return false;
                combat = this;
                samplePose();
                return true;
            }
            public boolean active() { return combat == this && bound == pose && liveHost(); }
            public void close() {
                used = true;
                if (combat != this) return;
                combat = null;
                if (bound == pose) bound.stop(COMBAT_LAYER);
            }
        };
    }

    private boolean liveHost() {
        return !closed && !suspended && host != null && host.isValid() && !host.isDead()
                && host.getWorld() == root.getWorld() && !finishing();
    }

    Location attachment(String name) {
        if (!liveHost()) return null;
        Location at = worldPoint(name);
        if (at != null) attachments++;
        return at;
    }

    private Location worldPoint(String name) {
        Matrix4f m = pose.locator(name);
        if (m == null) return null;
        var offset = m.getTranslation(new org.joml.Vector3f()).rotateY((float)-Math.toRadians(root.getYaw()));
        return root.clone().add(offset.x, offset.y, offset.z);
    }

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
        if (host != null && plugin.mask != null) plugin.mask.release(host, !deathOutro);
        maskHost(false);
        for (var viewer : List.copyOf(viewers)) {
            var player = Bukkit.getPlayer(viewer);
            if (player != null) visible(player, false);
        }
        removeTarget();
        for (var d : parts) d.remove();
        parts.clear();
        virtual = null;
        viewers.clear();
    }
}
