package com.hexvane.eterniamod.housing;

import com.hypixel.hytale.builtin.worldgen.HytaleAssetsWorldGenProvider;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.provider.IndexedStorageChunkStorageProvider;
import java.util.concurrent.CompletableFuture;

/** Creates a world on the housing lands generator: rolling plains for hexagons, with mountains and seas. */
public final class HousingLandsWorld {
    private HousingLandsWorld() {}

    public static CompletableFuture<World> create(String name) {
        var universe = Universe.get();
        if (universe.getWorld(name) != null || universe.isWorldLoadable(name))
            throw new IllegalArgumentException("A world called " + name + " already exists.");
        var path = universe.validateWorldPath(name);
        return universe.getWorldConfigProvider().load(path, name).thenCompose(config -> {
            config.setWorldGenProvider(new HytaleAssetsWorldGenProvider(HousingBiomes.LANDS_CONFIG));
            // The classic height band: housing snapshots refuse unbounded columns.
            config.setChunkStorageProvider(new IndexedStorageChunkStorageProvider());
            config.markChanged();
            return universe.makeWorld(name, path, config);
        });
    }
}
