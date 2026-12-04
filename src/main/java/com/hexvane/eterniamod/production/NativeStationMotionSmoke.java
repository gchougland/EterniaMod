package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.placement.PropWork;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.List;
import java.util.UUID;

/** Invoked only by the isolated local server test. */
public final class NativeStationMotionSmoke {
    private NativeStationMotionSmoke() {}

    public static void verify(World housing, World other) {
        var visuals = ProductionRuntime.get().visuals;
        var farm = station(housing,"farmer");
        var mine = station(other,"miner");
        PropWork.world(other, () -> {
            visuals.refreshVisible(other,0.25,List.of(mine));
            if (!visuals.playersNear(mine)) throw new AssertionError("Mine did not enter its world's animation list");
            return null;
        });
        PropWork.world(housing, () -> {
            var store = housing.getEntityStore().getStore();
            int before = store.getEntityCount();
            visuals.refreshVisible(housing,0.25,List.of(farm));
            int animated = store.getEntityCount();
            if (animated<=before || !visuals.playersNear(farm)) throw new AssertionError("Crop station has no visible parts");
            visuals.motion(housing);
            if (store.getEntityCount()!=animated) throw new AssertionError("Motion duplicated station parts");
            visuals.refreshVisible(housing,0.25,List.of());
            if (store.getEntityCount()!=before || visuals.hasVisible(housing) || !visuals.playersNear(mine))
                throw new AssertionError("Leaving one station affected the wrong world's visuals");
            visuals.refreshVisible(housing,0.25,List.of(farm));
            visuals.hide(housing,farm);
            visuals.motion(housing);
            if (store.getEntityCount()!=before || visuals.hasVisible(housing))
                throw new AssertionError("Packed station continued to animate");
            return null;
        });
        PropWork.world(other, () -> { visuals.hide(other,mine); return null; });
    }

    private static ProductionRuntime.Station station(World world, String profession) {
        var row = new ProductionStore.StationRow();
        row.id=UUID.randomUUID();
        row.placed=true;
        row.world=world.getName();
        row.progress.profession=profession;
        var station=new ProductionRuntime.Station(row);
        station.located=true;
        station.y=8;
        return station;
    }
}
