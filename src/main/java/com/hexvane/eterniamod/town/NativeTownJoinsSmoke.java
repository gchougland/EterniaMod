package com.hexvane.eterniamod.town;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotShape;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hexvane.eterniamod.housing.HousingLandsWorld;
import com.hypixel.hytale.server.core.permissions.HytalePermissions;
import com.hypixel.hytale.server.core.permissions.PermissionsModule;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** Whole portal towns on real housing land: every planned road joins the ones before it, none is refused by them. */
public final class NativeTownJoinsSmoke {
    private NativeTownJoinsSmoke() {}

    public static void run(EterniaModPlugin plugin) throws Exception {
        if (!"1".equals(System.getenv("ETERNIA_NATIVE_SMOKE")) || !plugin.getRuntimeConfig().local() || plugin.getRuntimeConfig().postgres())
            throw new IllegalStateException("Town joins test requires the isolated native fixture");
        World world = HousingLandsWorld.create("smoke_town_joins").orTimeout(120, TimeUnit.SECONDS).join();
        plugin.getInfrastructure().saveWorld(plugin.getInfrastructure().snapshot().revision(), world.getName(),
            new HousingInfrastructure.WorldPlan("housing", List.of(), List.of(), new HousingInfrastructure.Point(6, 120, 6), true, Map.of(), "",
                PlotShape.HEX, HexLattice.DEFAULT));
        UUID actor = UUID.randomUUID();
        PermissionsModule.get().addUserPermission(actor, Set.of(HytalePermissions.BUILDER_TOOLS_EDITOR.getId()));
        int towns = 0, roads = 0;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        for (int i = 0; i < 12 && towns < 3 && System.nanoTime() < end; i++) {
            try {
                var preview = TownRoadNetwork.preview(plugin, world, actor, TownRoadNetwork.Mode.PORTAL, i % 4 * 1200, i / 4 * 1200, 10, 2, null).orTimeout(120, TimeUnit.SECONDS).join();
                if (preview.roads().size() < 6) continue;
                TownRoadNetwork.build(plugin, world, preview, true, 0, null);
                while (TownRoadNetwork.busyNow()) Thread.sleep(100);
                var built = TownRoadNetwork.ledger(plugin, world.getName()).networks.getLast();
                // Nobody stands here to keep the land loaded, so a platform can fail before its first road; that town says nothing about joins.
                if ("stopped".equals(built.state)) { plugin.getLogger().atWarning().log("Town joins smoke: spot %d stopped before its roads", i); continue; }
                towns++;
                roads += built.roads.size();
                plugin.getLogger().atInfo().log("Town joins smoke: town %d planned %d roads, built %d, skipped %s, state %s", towns, preview.roads().size(), built.roads.size(), built.failed, built.state);
                trenches(world, i % 4 * 1200, i / 4 * 1200, towns);
                if (!built.failed.isEmpty()) throw new AssertionError("Roads were refused in town " + towns + ": " + built.failed);
            } catch (CompletionException e) { plugin.getLogger().atInfo().log("Town joins smoke: spot %d will not do: %s", i, TownBuilder.cause(e)); }
        }
        if (roads == 0) throw new AssertionError("No town could be built");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_TOWN_JOINS_PASS");
    }

    /** Housing land is never dry this low, so such a column was dug out by reading land that was not loaded. */
    private static void trenches(World world, int cx, int cz, int town) {
        int[] low = {0, 0, 0};
        for (int bx = cx - 384; bx < cx + 384; bx += 64) for (int bz = cz - 384; bz < cz + 384; bz += 64) {
            int fx = bx, fz = bz;
            TownBuilder.loadArea(world, bx, bz, bx + 63, bz + 63);
            TownBuilder.on(world, () -> {
                for (int x = fx; x < fx + 64; x += 4) for (int z = fz; z < fz + 64; z += 4) {
                    int y = TownRoadNetwork.surface(world, x, z);
                    if (y != TownTerrainPlanner.UNKNOWN && y < 90 && !TownRoadNetwork.hasFluid(world, x, y + 1, z) && low[0]++ == 0) { low[1] = x; low[2] = z; }
                }
            }).join();
        }
        if (low[0] > 0) throw new AssertionError("Town " + town + " dug a trench: " + low[0] + " sampled columns, first at " + low[1] + ", " + low[2]);
    }
}
