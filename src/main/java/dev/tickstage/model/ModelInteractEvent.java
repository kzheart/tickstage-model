package dev.tickstage.model;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

/** Synchronous main-hand use of a visible standalone model, before its default clip starts. */
public final class ModelInteractEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ModelApi.Instance instance;
    private final String model;
    private final String clip;
    private boolean cancelled;

    ModelInteractEvent(Player player, ModelApi.Instance instance, String model, String clip) {
        super(player);
        this.instance = instance;
        this.model = model;
        this.clip = clip;
    }

    public ModelApi.Instance getInstance() { return instance; }
    public String getModel() { return model; }
    public String getClip() { return clip; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
