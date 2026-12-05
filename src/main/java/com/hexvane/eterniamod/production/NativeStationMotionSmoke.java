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
            checkWateringCycle(housing, visuals);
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

    private static void checkWateringCycle(World world, StationVisuals visuals) {
        for (var yaw : com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation.values()) {
            var farm = station(world, "farmer");
            farm.yaw = yaw;
            farm.running = true;
            visuals.refreshVisible(world, 0.25, List.of(farm));
            var can = onlyBlock(world, "Tool_Watering_Can");
            var start = new org.joml.Vector3d(can.getPosition());
            var facing = com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(yaw);
            if (Math.abs(Math.sin(can.getRotation().yaw()) + facing.getX(0, 1)) > 0.01
                || Math.abs(Math.cos(can.getRotation().yaw()) + facing.getZ(0, 1)) > 0.01)
                throw new AssertionError("Watering can faces the wrong way on the rotated bed: " + yaw);
            // The first motion step caps elapsed time at half a second, independent of fixture setup time.
            long frame = System.nanoTime() + 1_000_000_000L;
            for (int i = 2; i <= 16; i++) {
                visuals.motion(world, frame + i * 250_000_000L);
                if (i == 4 || i == 12) {
                    double side = i == 4 ? 0.65 : -0.65;
                    if (Math.abs(can.getPosition().x - start.x - facing.getX(1, 0) * side) > 0.02
                        || Math.abs(can.getPosition().z - start.z - facing.getZ(1, 0) * side) > 0.02)
                        throw new AssertionError("Watering can did not sweep across the rotated bed: " + yaw);
                }
                if (i == 8 && (Math.abs(start.y - can.getPosition().y - 0.7) > 0.02
                    || Math.abs(can.getRotation().pitch() + Math.toRadians(50)) > 0.02))
                    throw new AssertionError("Watering can did not lower and tip at the bottom of the pour: " + yaw);
            }
            if (onlyBlock(world, "Tool_Watering_Can") != can || can.getPosition().distance(start) > 0.03
                || Math.abs(can.getRotation().pitch()) > 0.02)
                throw new AssertionError("Watering can did not return upright after the pour: " + yaw);
            for (int i = 17; i <= 24; i++) visuals.motion(world, frame + i * 250_000_000L);
            farm.running = false;
            visuals.refreshVisible(world, 0.25, List.of(farm));
            farm.running = true;
            visuals.refreshVisible(world, 0.25, List.of(farm));
            if (Math.abs(can.getRotation().pitch()) > 0.02 || can.getPosition().distance(start) > 0.03)
                throw new AssertionError("Restarting a crop station jumped directly into its previous pour");
            visuals.hide(world, farm);
        }
    }

    private static org.joml.Vector3d crownPosition(World world) {
        return new org.joml.Vector3d(onlyBlock(world, "Plant_Leaves_Fir_Tip").getPosition());
    }

    private static com.hypixel.hytale.server.core.modules.entity.component.TransformComponent onlyBlock(World world, String id) {
        var block = com.hypixel.hytale.server.core.entity.entities.BlockEntity.getComponentType();
        var transform = com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType();
        var parts = new java.util.ArrayList<com.hypixel.hytale.server.core.modules.entity.component.TransformComponent>();
        world.getEntityStore().getStore().forEachChunk(block,(chunk, commands) -> {
            for (int i = 0; i < chunk.size(); i++)
                if (id.equals(chunk.getComponent(i,block).getBlockTypeKey()))
                    parts.add(chunk.getComponent(i,transform));
        });
        if (parts.size() != 1) throw new AssertionError("Expected one " + id + ", found " + parts.size());
        return parts.getFirst();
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
