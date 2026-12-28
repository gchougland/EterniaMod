package com.hexvane.eterniamod.boundary;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/** How plainly a player sees plot borders. Saved with the player across reconnects and world transfers. */
public final class BorderVisibility implements Component<EntityStore> {
    /** {@code reach} is how far borders are seen, {@code height} how far above or below them the viewer may be. */
    public enum Mode {
        OFF("Off", 0, 0, 0), LOW("Low", BoundaryGeometry.FAR_DISTANCE, 3, BoundaryGeometry.MAX_EMITTERS_PER_VIEWER), STRONG("Strong", 20, 12, 72);

        public final String label;
        final double reach, height;
        final int budget;

        Mode(String label, double reach, double height, int budget) { this.label = label; this.reach = reach; this.height = height; this.budget = budget; }

        /** The mode with this name in any case, or null. */
        public static Mode parse(String text) {
            for (Mode mode : values()) if (mode.name().equalsIgnoreCase(text)) return mode;
            return null;
        }
    }

    static final BuilderCodec<BorderVisibility> CODEC = BuilderCodec.builder(BorderVisibility.class, BorderVisibility::new)
        .append(new KeyedCodec<>("Mode", Codec.STRING), (v, name) -> { Mode saved = Mode.parse(name); v.mode = saved == null ? Mode.LOW : saved; }, v -> v.mode.name()).add().build();
    static ComponentType<EntityStore, BorderVisibility> type;
    private Mode mode = Mode.LOW;

    /** World thread. */
    public static Mode of(Ref<EntityStore> ref, Store<EntityStore> store) {
        var saved = store.getComponent(ref, type);
        return saved == null ? Mode.LOW : saved.mode;
    }

    /** World thread, outside a tick. */
    public static void set(Ref<EntityStore> ref, Store<EntityStore> store, Mode mode) {
        var changed = new BorderVisibility();
        changed.mode = mode;
        store.putComponent(ref, type, changed);
    }

    @Override public BorderVisibility clone() {
        var copy = new BorderVisibility();
        copy.mode = mode;
        return copy;
    }
}
