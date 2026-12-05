package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.placement.PropWork;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Boots twice against the same isolated file store in the station-restart smoke case. */
public final class NativeStationRestartSmoke {
    private NativeStationRestartSmoke() {}

    public static void prepare(EterniaModPlugin plugin, ProductionRuntime runtime, ProductionRuntime.Station station, UUID actor) throws IOException {
        runtime.save(station);
        Files.write(plugin.getDataDirectory().resolve("station-restart.txt"),
            List.of(station.id().toString(), actor.toString(), station.row.plot.toString(), station.row.world));
    }

    public static void verify(EterniaModPlugin plugin) {
        try {
            var fixture = Files.readAllLines(plugin.getDataDirectory().resolve("station-restart.txt"));
            var instance = UUID.fromString(fixture.get(0));
            var owner = Owner.player(UUID.fromString(fixture.get(1)));
            var plot = UUID.fromString(fixture.get(2));
            var world = Universe.get().getWorld(fixture.get(3));
            var runtime = ProductionRuntime.get();
            var station = runtime.stationsOf(plot).stream().filter(s -> instance.equals(s.id())).findFirst().orElseThrow();
            if (station.located || station.row.tierShown != 2 || station.progress().level != 25)
                throw new AssertionError("Expected a reloaded level 25 Crop Plot awaiting its first housing refresh");
            world.getChunkStore().getChunkSectionReferenceAsync(0,0,0,GetChunkFlags.SET_TICKING).join();
            PropWork.world(world, () -> { runtime.visuals.refresh(world, 0.25); return null; });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (station.busy && System.nanoTime() < deadline) Thread.sleep(50);
            boolean rebuilt = PropWork.world(world, () -> station.located && !station.busy && station.row.tierShown == 3
                && station.progress().level == 25 && station.row.placed && owner.key().equals(station.row.owner));
            var custody = plugin.getServices().provenance().find(instance).orElseThrow();
            if (!rebuilt || !owner.equals(custody.owner()) || !plot.equals(custody.propertyId()) || !"PLACED".equals(custody.state()))
                throw new AssertionError("The first housing refresh did not rebuild the original Crop Plot with its saved owner and progress");
            plugin.getLogger().atInfo().log("ETERNIA_FIRST_HOUSING_STATION_REBUILD_PASS");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }
}
