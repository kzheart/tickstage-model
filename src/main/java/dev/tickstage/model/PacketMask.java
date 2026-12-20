package dev.tickstage.model;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.entity.data.*;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;

final class PacketMask extends PacketListenerAbstract implements HostMask {
    // The network thread reads IDs only. Never call Bukkit from onPacketSend.
    private final Map<Integer, Set<UUID>> viewers = new ConcurrentHashMap<>();

    PacketMask() {
        super(PacketListenerPriority.HIGH);
        PacketEvents.getAPI().getEventManager().registerListener(this);
    }

    @Override public void set(Player player, LivingEntity host, boolean hidden) {
        int id = host.getEntityId();
        Set<UUID> audience = hidden ? viewers.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet()) : viewers.get(id);
        if (audience == null) return;
        boolean changed = hidden ? audience.add(player.getUniqueId()) : audience.remove(player.getUniqueId());
        if (audience.isEmpty()) viewers.remove(id);
        if (changed && host.isTrackedBy(player)) refresh(player, host);
    }

    @Override public void release(LivingEntity host, boolean restore) {
        var audience = viewers.remove(host.getEntityId());
        if (!restore || audience == null || !host.isValid()) return;
        for (UUID id : audience) {
            var player = Bukkit.getPlayer(id);
            if (player != null && host.isTrackedBy(player)) refresh(player, host);
        }
    }

    @Override public void close() {
        viewers.clear();
        PacketEvents.getAPI().getEventManager().unregisterListener(this);
    }

    private void refresh(Player player, LivingEntity host) {
        byte flags = 0;
        for (var data : SpigotConversionUtil.getEntityMetadata(host)) {
            if (data.getIndex() == 0 && data.getValue() instanceof Byte value) flags = value;
        }
        PacketEvents.getAPI().getPlayerManager().sendPacket(player, flagsPacket(host.getEntityId(), flags));
        var equipment = host.getEquipment();
        if (equipment == null) return;
        var slots = new EnumMap<EquipmentSlot, org.bukkit.inventory.ItemStack>(EquipmentSlot.class);
        for (var slot : EquipmentSlot.values()) {
            if (host.canUseEquipmentSlot(slot)) slots.put(slot, equipment.getItem(slot));
        }
        if (!slots.isEmpty()) player.sendEquipmentChange(host, slots);
    }

    private static WrapperPlayServerEntityMetadata flagsPacket(int id, byte flags) {
        return new WrapperPlayServerEntityMetadata(id, List.of(new EntityData<>(0, EntityDataTypes.BYTE, flags)));
    }

    private boolean masked(int id, UUID viewer) {
        var audience = viewers.get(id);
        return audience != null && viewer != null && audience.contains(viewer);
    }

    @Override public void onPacketSend(PacketSendEvent event) {
        if (viewers.isEmpty() || event.isCancelled()) return;
        var type = event.getPacketType();
        UUID viewer = event.getUser().getUUID();
        if (type == PacketType.Play.Server.ENTITY_METADATA) {
            var meta = new WrapperPlayServerEntityMetadata(event);
            if (!masked(meta.getEntityId(), viewer)) return;
            var fields = new ArrayList<>(meta.getEntityMetadata());
            for (int i = 0; i < fields.size(); i++) {
                var field = fields.get(i);
                if (field.getIndex() != 0 || !(field.getValue() instanceof Byte flags)) continue;
                fields.set(i, new EntityData<>(0, EntityDataTypes.BYTE, (byte)(flags | 0x20)));
                meta.setEntityMetadata(fields);
                event.markForReEncode(true);
                break;
            }
        } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            var equipment = new WrapperPlayServerEntityEquipment(event);
            if (!masked(equipment.getEntityId(), viewer)) return;
            equipment.setEquipment(equipment.getEquipment().stream()
                .map(entry -> new Equipment(entry.getSlot(), ItemStack.EMPTY)).toList());
            event.markForReEncode(true);
        } else if (type == PacketType.Play.Server.SPAWN_ENTITY) {
            int id = new WrapperPlayServerSpawnEntity(event).getEntityId();
            if (!masked(id, viewer)) return;
            var user = event.getUser();
            event.getTasksAfterSend().add(() -> {
                if (masked(id, viewer)) user.sendPacket(flagsPacket(id, (byte)0x20));
            });
        }
    }
}
