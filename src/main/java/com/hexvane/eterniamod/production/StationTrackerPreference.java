package com.hexvane.eterniamod.production;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/** Saved with the player across reconnects and world transfers. */
public final class StationTrackerPreference implements Component<EntityStore> {
    enum Mode {
        ALWAYS("Always on"), FULL("On when full"), OFF("Off");

        final String label;
        Mode(String label) { this.label = label; }
        boolean shows(boolean full) { return this == ALWAYS || this == FULL && full; }
        Mode next() { return switch (this) { case ALWAYS -> FULL; case FULL -> OFF; case OFF -> ALWAYS; }; }
    }

    static final BuilderCodec<StationTrackerPreference> CODEC =
        BuilderCodec.builder(StationTrackerPreference.class, StationTrackerPreference::new)
            .append(new KeyedCodec<>("Mode", Codec.STRING),
                (p, value) -> p.mode = Mode.valueOf(value), p -> p.mode.name()).add().build();
    static ComponentType<EntityStore, StationTrackerPreference> type;
    private Mode mode = Mode.ALWAYS;

    static Mode current(Ref<EntityStore> ref, Store<EntityStore> store) {
        var saved = store.getComponent(ref, type);
        return saved == null ? Mode.ALWAYS : saved.mode;
    }

    static void cycle(Ref<EntityStore> ref, Store<EntityStore> store) {
        var changed = new StationTrackerPreference();
        changed.mode = current(ref, store).next();
        store.putComponent(ref, type, changed);
    }

    @Override public StationTrackerPreference clone() {
        var copy = new StationTrackerPreference();
        copy.mode = mode;
        return copy;
    }
}
