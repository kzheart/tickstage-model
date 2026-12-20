package dev.tickstage.model.wire;

import java.lang.reflect.*;
import java.util.*;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Bind Mojang's data accessors once. No hard-coded metadata indices or world entities. */
final class Displays12111 implements DisplayProtocol {
    private static final String GAME = "net.minecraft.network.protocol.game.Clientbound";
    private static final String ENTITY = "net.minecraft.world.entity.";
    private static final String SYNC = "net.minecraft.network.syncher.";
    private final Constructor<?> add, data, teleport, rotate, relative, position, vector, destroy, bundle, transform;
    private final Method nextId, handle, send, copy, create;
    private final Field connection, network, channel;
    private final Object itemType, zero, item, brightness, delay, duration, movement;
    private final Object[] components = new Object[4];
    private final Method[] getters = new Method[4];

    Displays12111() throws ReflectiveOperationException {
        Class<?> type = Class.forName(ENTITY + "EntityType");
        Class<?> vec = Class.forName("net.minecraft.world.phys.Vec3");
        Class<?> pos = Class.forName(ENTITY + "PositionMoveRotation");
        nextId = Class.forName(ENTITY + "Entity").getMethod("nextEntityId");
        handle = Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer").getMethod("getHandle");
        connection = Class.forName("net.minecraft.server.level.ServerPlayer").getField("connection");
        network = connection.getType().getField("connection");
        channel = network.getType().getField("channel");
        send = connection.getType().getMethod("send", Class.forName("net.minecraft.network.protocol.Packet"));
        copy = Class.forName("org.bukkit.craftbukkit.inventory.CraftItemStack").getMethod("asNMSCopy", ItemStack.class);
        itemType = type.getField("ITEM_DISPLAY").get(null);
        zero = vec.getField("ZERO").get(null);
        vector = vec.getConstructor(double.class, double.class, double.class);
        position = pos.getConstructor(vec, vec, float.class, float.class);
        add = Class.forName(GAME + "AddEntityPacket").getConstructor(int.class, UUID.class, double.class,
            double.class, double.class, float.class, float.class, type, int.class, vec, double.class);
        data = Class.forName(GAME + "SetEntityDataPacket").getConstructor(int.class, List.class);
        teleport = Class.forName(GAME + "EntityPositionSyncPacket").getConstructor(int.class, pos, boolean.class);
        rotate = Class.forName(GAME + "MoveEntityPacket$Rot").getConstructor(int.class, byte.class, byte.class, boolean.class);
        relative = Class.forName(GAME + "MoveEntityPacket$PosRot").getConstructor(int.class,
            short.class, short.class, short.class, byte.class, byte.class, boolean.class);
        destroy = Class.forName(GAME + "RemoveEntitiesPacket").getConstructor(int[].class);
        bundle = Class.forName(GAME + "BundlePacket").getConstructor(Iterable.class);
        create = Class.forName(SYNC + "SynchedEntityData$DataValue").getMethod("create",
            Class.forName(SYNC + "EntityDataAccessor"), Object.class);
        Class<?> display = Class.forName(ENTITY + "Display");
        item = accessor(Class.forName(ENTITY + "Display$ItemDisplay"), "ITEM_STACK");
        brightness = accessor(display, "BRIGHTNESS_OVERRIDE");
        delay = accessor(display, "TRANSFORMATION_INTERPOLATION_START_DELTA_TICKS");
        duration = accessor(display, "TRANSFORMATION_INTERPOLATION_DURATION");
        movement = accessor(display, "POS_ROT_INTERPOLATION_DURATION");
        Class<?> tr = Class.forName("com.mojang.math.Transformation");
        transform = tr.getConstructor(Matrix4fc.class);
        String[] names = {"Translation", "LeftRotation", "Scale", "RightRotation"};
        for (int i = 0; i < names.length; i++) {
            components[i] = accessor(display, names[i].replace("Rotation", "_Rotation").toUpperCase(Locale.ROOT));
            getters[i] = tr.getMethod("get" + names[i]);
        }
    }

    private static Object accessor(Class<?> owner, String key) throws ReflectiveOperationException {
        Field f = owner.getDeclaredField("DATA_" + key + "_ID");
        f.setAccessible(true);
        return f.get(null);
    }

    @Override public int allocate() {
        try { return (int) nextId.invoke(null); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @Override public Object spawn(int id, UUID uuid, Location at) {
        try { return add.newInstance(id, uuid, at.getX(), at.getY(), at.getZ(), 0f, at.getYaw(), itemType, 0, zero, 0d); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @Override public Object transform(int id, Matrix4f pose, int ticks, ItemStack initialItem, boolean bright) {
        try {
            var values = new ArrayList<>(9);
            if (initialItem != null) {
                values.add(create.invoke(null, item, copy.invoke(null, initialItem)));
                values.add(create.invoke(null, movement, 1));
                if (bright) values.add(create.invoke(null, brightness, (15 << 4) | (15 << 20)));
            }
            values.add(create.invoke(null, duration, ticks));
            values.add(create.invoke(null, delay, 0));
            Object tr = transform.newInstance(new Matrix4f(pose));
            for (int i = 0; i < components.length; i++)
                values.add(create.invoke(null, components[i], getters[i].invoke(tr)));
            return data.newInstance(id, values);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @Override public boolean writable(Player player) {
        try {
            var listener = connection.get(handle.invoke(player));
            return ((io.netty.channel.Channel) channel.get(network.get(listener))).isWritable();
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Let normal delivery report a connection failure and restore visibility.
            return true;
        }
    }

    @Override public Object smoothing(int id, int ticks) {
        try { return data.newInstance(id, List.of(create.invoke(null, movement, ticks))); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    // Match VecDeltaCodec: round the endpoints independently, including at negative coordinates.
    static long delta(double from, double to) {
        return Math.round(to * 4096) - Math.round(from * 4096);
    }

    static boolean fits(long d) { return d >= Short.MIN_VALUE && d <= Short.MAX_VALUE; }

    @Override public boolean requiresTeleport(Origin previous, Location at) {
        return !fits(delta(previous.x(), at.getX())) || !fits(delta(previous.y(), at.getY()))
            || !fits(delta(previous.z(), at.getZ()));
    }

    @Override public Object move(int id, Origin previous, Location at) {
        try {
            long x = delta(previous.x(), at.getX()), y = delta(previous.y(), at.getY()), z = delta(previous.z(), at.getZ());
            byte yaw = (byte) Math.floor(at.getYaw() * 256.0 / 360.0);
            if ((x | y | z) == 0) return rotate.newInstance(id, yaw, (byte) 0, false);
            if (fits(x) && fits(y) && fits(z))
                return relative.newInstance(id, (short)x, (short)y, (short)z, yaw, (byte)0, false);
            Object v = vector.newInstance(at.getX(), at.getY(), at.getZ());
            // Position sync resets the client delta base for the next relative move.
            return teleport.newInstance(id, position.newInstance(v, zero, at.getYaw(), 0f), false);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @Override public Object remove(int[] ids) {
        try { return destroy.newInstance((Object) ids.clone()); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @Override public Object bundle(List<Object> packets) {
        try { return bundle.newInstance(List.copyOf(packets)); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @Override public void send(Player player, Object packet) {
        try { send.invoke(connection.get(handle.invoke(player)), packet); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
