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
            var yard = station(housing,"lumberjack");
            yard.yaw = com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation.Ninety;
            visuals.refreshVisible(housing,0.25,List.of(yard));
            var upright = crownPosition(housing);
            yard.progress().cycleSeconds = 60;
            visuals.refreshVisible(housing,0.25,List.of(yard));
            var fallen = crownPosition(housing);
            if (upright.y - fallen.y < 2 || Math.abs(upright.x - fallen.x) < 2 || Math.abs(upright.z - fallen.z) > 0.01)
                throw new AssertionError("Tree crown did not fall along the rotated yard: " + upright + " to " + fallen);
            yard.progress().cycleSeconds = 0;
            visuals.refreshVisible(housing,0.25,List.of(yard));
            if (crownPosition(housing).distance(upright) > 0.01 || store.getEntityCount() != before + 3)
                throw new AssertionError("Tree did not reset cleanly for the next load");
            visuals.hide(housing,yard);
            if (store.getEntityCount() != before) throw new AssertionError("Tree parts remained after pickup");
            return null;
        });
        PropWork.world(other, () -> { visuals.hide(other,mine); return null; });
    }

    private static org.joml.Vector3d crownPosition(World world) {
        var block = com.hypixel.hytale.server.core.entity.entities.BlockEntity.getComponentType();
        var transform = com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType();
        var positions = new java.util.ArrayList<org.joml.Vector3d>();
        world.getEntityStore().getStore().forEachChunk(block,(chunk, commands) -> {
            for (int i = 0; i < chunk.size(); i++)
                if ("Plant_Leaves_Fir_Tip".equals(chunk.getComponent(i,block).getBlockTypeKey()))
                    positions.add(new org.joml.Vector3d(chunk.getComponent(i,transform).getPosition()));
        });
        if (positions.size() != 1) throw new AssertionError("Expected one animated fir crown, found " + positions.size());
        return positions.getFirst();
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
