package dev.tickstage.model.wire;

import io.netty.channel.Channel;
import java.lang.reflect.*;
import java.lang.invoke.*;
import java.util.*;
import java.util.function.IntPredicate;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Mojang-mapped Paper 1.21.11. Resolve the complete binding once, before installing any handlers. */
final class Paper12111 implements HostProtocol {
    private static final String GAME = "net.minecraft.network.protocol.game.Clientbound";
    private static final String DATA = "net.minecraft.network.syncher.";
    private final Method handle, flag, fields, value, slots, slot, pair;
    private final Id spawnId, metaId, gearId, index;

    private record Id(Class<?> type, MethodHandle getter) {
        Id(Class<?> type, String method) throws ReflectiveOperationException {
            this(type, MethodHandles.publicLookup().findVirtual(type, method, MethodType.methodType(int.class))
                .asType(MethodType.methodType(int.class, Object.class)));
        }
        int read(Object packet) throws ReflectiveOperationException {
            try { return (int) getter.invokeExact(packet); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Throwable e) { throw new ReflectiveOperationException(e); }
        }
    }
    private final Field listener, connection, channel;
    private final Constructor<?> data, metadata, equipment;
    private final Object byteType, empty;

    Paper12111() throws ReflectiveOperationException {
        Class<?> entity = Class.forName("net.minecraft.world.entity.Entity");
        handle = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity").getMethod("getHandle");
        flag = entity.getMethod("getSharedFlag", int.class);
        listener = Class.forName("net.minecraft.server.level.ServerPlayer").getField("connection");
        connection = listener.getType().getField("connection");
        channel = connection.getType().getField("channel");
        spawnId = new Id(Class.forName(GAME + "AddEntityPacket"), "getId");
        Class<?> entry = Class.forName(DATA + "SynchedEntityData$DataValue");
        index = new Id(entry, "id");
        value = entry.getMethod("value");
        data = entry.getConstructor(int.class, Class.forName(DATA + "EntityDataSerializer"), Object.class);
        byteType = Class.forName(DATA + "EntityDataSerializers").getField("BYTE").get(null);
        Class<?> meta = Class.forName(GAME + "SetEntityDataPacket");
        metadata = meta.getConstructor(int.class, List.class);
        metaId = new Id(meta, "id");
        fields = meta.getMethod("packedItems");
        Class<?> gear = Class.forName(GAME + "SetEquipmentPacket");
        equipment = gear.getConstructor(int.class, List.class);
        gearId = new Id(gear, "getEntity");
        slots = gear.getMethod("getSlots");
        Class<?> tuple = Class.forName("com.mojang.datafixers.util.Pair");
        slot = tuple.getMethod("getFirst");
        pair = tuple.getMethod("of", Object.class, Object.class);
        empty = Class.forName("net.minecraft.world.item.ItemStack").getField("EMPTY").get(null);
    }

    @Override public String encoder() { return "encoder"; }

    @Override public Channel channel(Player player) throws ReflectiveOperationException {
        return (Channel) channel.get(connection.get(listener.get(handle.invoke(player))));
    }

    private Object flags(int id, int bits) throws ReflectiveOperationException {
        return metadata.newInstance(id, List.of(data.newInstance(0, byteType, (byte)bits)));
    }

    @Override public Object snapshot(LivingEntity host, boolean hidden) throws ReflectiveOperationException {
        Object entity = handle.invoke(host);
        int bits = hidden ? 0x20 : 0;
        for (int i = 0; i < 8; i++) if ((boolean)flag.invoke(entity, i)) bits |= 1 << i;
        return flags(host.getEntityId(), bits);
    }

    @Override public Object afterSpawn(Object packet, IntPredicate hidden) throws ReflectiveOperationException {
        if (!spawnId.type().isInstance(packet)) return null;
        int id = spawnId.read(packet);
        // A spawn with entirely default flags has no following metadata entry for index 0.
        return hidden.test(id) ? flags(id, 0x20) : null;
    }

    @Override public Object mask(Object packet, IntPredicate hidden) throws ReflectiveOperationException {
        if (metadata.getDeclaringClass().isInstance(packet)) {
            int id = metaId.read(packet);
            if (!hidden.test(id)) return packet;
            List<?> list = (List<?>) fields.invoke(packet);
            for (int i = 0; i < list.size(); i++) {
                Object field = list.get(i);
                if ((int)index.read(field) != 0 || !(value.invoke(field) instanceof Byte bits)) continue;
                if ((bits & 0x20) != 0) return packet;
                List<Object> copy = new ArrayList<>(list);
                copy.set(i, data.newInstance(0, byteType, (byte)(bits | 0x20)));
                return metadata.newInstance(id, copy);
            }
        } else if (equipment.getDeclaringClass().isInstance(packet)) {
            int id = gearId.read(packet);
            if (!hidden.test(id)) return packet;
            var copy = new ArrayList<>();
            for (Object item : (List<?>) slots.invoke(packet)) copy.add(pair.invoke(null, slot.invoke(item), empty));
            return equipment.newInstance(id, copy);
        }
        return packet;
    }
}
