package dev.tickstage.model;

import dev.tickstage.model.wire.HostProtocol;
import io.netty.channel.*;
import io.netty.util.collection.IntObjectHashMap;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.IntPredicate;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;

/** Main-thread lifecycle, with an isolated outbound handler per connection. */
final class HostMask {
    private final HostProtocol protocol;
    private final Logger log;
    private final Map<UUID, Projection> sessions = new HashMap<>();

    HostMask(HostProtocol protocol, Logger log) {
        this.protocol = protocol;
        this.log = log;
    }

    boolean needsReset(Player player) {
        var current = sessions.get(player.getUniqueId());
        if (current == null) return false;
        try {
            Channel active = protocol.channel(player);
            // Disconnect and configuration can precede Bukkit's quit event.
            return active.isActive() && active.pipeline().context(protocol.encoder()) != null
                && !current.matches(active);
        } catch (ReflectiveOperationException | RuntimeException e) { return true; }
    }

    Projection connect(UUID id, Channel channel) {
        quit(id);
        var handler = new Projection(channel);
        if (!channel.isActive() || channel.pipeline().context(protocol.encoder()) == null)
            throw new IllegalStateException("Game encoder unavailable");
        channel.eventLoop().execute(handler::install);
        sessions.put(id, handler);
        return handler;
    }

    boolean set(Player player, LivingEntity host, boolean hidden) {
        Projection session = sessions.get(player.getUniqueId());
        int id = host.getEntityId();
        try {
            if (session == null) {
                if (!hidden) return true;
                session = connect(player.getUniqueId(), protocol.channel(player));
            }
            if (hidden && !session.matches(protocol.channel(player))) return false;
            boolean changed = session.change(id, hidden);
            if (session.failed && hidden) return false;
            if (changed && host.isValid() && host.isTrackedBy(player)) {
                Object snapshot = protocol.snapshot(host, hidden);
                var slots = new EnumMap<EquipmentSlot, org.bukkit.inventory.ItemStack>(EquipmentSlot.class);
                var gear = host.getEquipment();
                if (gear != null) {
                    for (var slot : EquipmentSlot.values())
                        if (host.canUseEquipmentSlot(slot)) slots.put(slot, gear.getItem(slot));
                }
                if (!slots.isEmpty()) player.sendEquipmentChange(host, slots);
                session.channel.writeAndFlush(snapshot).addListener(session.checkWrite);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (session != null) session.change(id, false);
            log.warning("Host projection unavailable for " + player.getUniqueId() + ": " + e);
            return false;
        }
    }

    void release(LivingEntity host, boolean restore) {
        for (var entry : sessions.entrySet()) {
            var session = entry.getValue();
            if (!session.hidden.contains(host.getEntityId())) continue;
            var player = Bukkit.getPlayer(entry.getKey());
            if (restore && player != null) set(player, host, false);
            else session.change(host.getEntityId(), false);
        }
    }

    void quit(UUID player) {
        var session = sessions.remove(player);
        if (session == null) return;
        session.enqueue(() -> {
            var pipeline = session.channel.pipeline();
            if (pipeline.context(session) != null) pipeline.remove(session);
        });
    }

    void close() { List.copyOf(sessions.keySet()).forEach(this::quit); }

    final class Projection extends ChannelOutboundHandlerAdapter {
        private final Channel channel;
        // Main thread owns membership. Only the event loop touches the primitive lookup.
        private final Set<Integer> hidden = new HashSet<>();
        private final IntObjectHashMap<Boolean> ids = new IntObjectHashMap<>();
        private final IntPredicate masked = ids::containsKey;
        private volatile boolean installing = true;
        private volatile boolean failed;
        private final ChannelFutureListener checkWrite = f -> {
            if (!f.isSuccess()) fail(f.cause());
        };

        Projection(Channel channel) { this.channel = channel; }

        void install() {
            try { channel.pipeline().addAfter(protocol.encoder(), "tickstage_model", this); }
            catch (RuntimeException e) { fail(e); }
            finally { installing = false; }
        }

        boolean matches(Channel active) {
            if (failed || channel != active || !channel.isActive()) return false;
            if (installing) return !failed;
            var names = channel.pipeline().names();
            int encoder = names.indexOf(protocol.encoder());
            return encoder >= 0 && names.indexOf("tickstage_model") == encoder + 1
                && channel.pipeline().context(this) != null;
        }

        boolean change(int id, boolean hide) {
            if (!(hide ? hidden.add(id) : hidden.remove(id))) return false;
            return enqueue(() -> {
                if (hide) ids.put(id, Boolean.TRUE);
                else ids.remove(id);
            });
        }

        private boolean enqueue(Runnable task) {
            try {
                channel.eventLoop().execute(task);
                return true;
            } catch (RejectedExecutionException e) {
                fail(e);
                return false;
            }
        }

        private void fail(Throwable cause) {
            if (!failed) log.warning("Resetting host projection: " + cause);
            failed = true;
        }

        @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (failed || ids.isEmpty()) { ctx.write(msg, promise); return; }
            Object outgoing, extra;
            try {
                outgoing = protocol.mask(msg, masked);
                extra = protocol.afterSpawn(msg, masked);
            } catch (ReflectiveOperationException | RuntimeException e) {
                fail(e);
                ctx.write(msg, promise);
                return;
            }
            if (outgoing != msg) promise = promise.unvoid().addListener(checkWrite);
            ctx.write(outgoing, promise);
            if (extra != null) ctx.write(extra).addListener(checkWrite);
        }
    }
}
