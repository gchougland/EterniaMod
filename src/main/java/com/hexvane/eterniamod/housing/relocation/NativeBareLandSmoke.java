package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer;
import com.hexvane.eterniamod.housing.NativeClaimCoordinator;
import com.hypixel.hytale.builtin.worldgen.HytaleAssetsWorldGenProvider;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.storage.provider.IndexedStorageChunkStorageProvider;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Untouched land from the game's own generator must read the same a few seconds apart, or its plot can never be packed. */
public final class NativeBareLandSmoke {
    private NativeBareLandSmoke() {}

    public static void run(EterniaModPlugin plugin) throws Exception {
        String name = "eternia_smoke_bare";
        var universe = Universe.get();
        var path = universe.validateWorldPath(name);
        var world = universe.getWorldConfigProvider().load(path, name).thenCompose(config -> {
            config.setWorldGenProvider(new HytaleAssetsWorldGenProvider("Default"));
            config.setChunkStorageProvider(new IndexedStorageChunkStorageProvider());
            config.markChanged();
            return universe.makeWorld(name, path, config);
        }).join();
        var store = plugin.getRelocation().snapshots();
        int differing = 0, turned = 0;
        for (int spot = 0; spot < 6; spot++) {
            var box = new PlotRect(spot * 400 + 10, spot * 230 + 10, 64, 64);
            CompletableFuture.supplyAsync(() -> NativeClaimCoordinator.loadGroundFor(world, box), world).thenCompose(f -> f).join();
            var bounds = new NativeSnapshotStore.Bounds(box.x(), 80, box.z(), box.endX(), 192, box.endZ());
            NativeSnapshotStore.GroundCapture before = null;
            for (int pass = 0; pass < 3; pass++) {
                var read = PlotTerraformer.readWhenReady(world, () -> store.readPackedProperty(world, bounds, ColumnMask.ALL, Set.of()));
                if (before != null && !read.sameProperty(before)) {
                    differing++;
                    plugin.getLogger().atInfo().log("ETERNIA_BARE_LAND spot %d pass %d: %s", spot, pass, read.changes(before));
                }
                if (before != null && !read.changes(before).startsWith("{}")) turned++;
                before = read;
                Thread.sleep(3000);
            }
        }
        plugin.getLogger().atInfo().log("ETERNIA_BARE_LAND differing=%d of 12, turned=%d", differing, turned);
        if (differing != 0) throw new AssertionError("Untouched land reads as changed");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_BARE_LAND_PASS");
    }
}
