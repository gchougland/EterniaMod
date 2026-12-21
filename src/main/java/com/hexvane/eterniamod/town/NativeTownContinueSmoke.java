package com.hexvane.eterniamod.town;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotShape;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hexvane.eterniamod.housing.HousingLandsWorld;
import com.hypixel.hytale.server.core.permissions.HytalePermissions;
import com.hypixel.hytale.server.core.permissions.PermissionsModule;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** A portal town on real housing land whose roads stopped early: carrying on builds the rest of its plan. */
public final class NativeTownContinueSmoke {
    private NativeTownContinueSmoke() {}

    public static void run(EterniaModPlugin plugin) throws Exception {
        if (!"1".equals(System.getenv("ETERNIA_NATIVE_SMOKE")) || !plugin.getRuntimeConfig().local() || plugin.getRuntimeConfig().postgres())
            throw new IllegalStateException("Town continue test requires the isolated native fixture");
        World world = HousingLandsWorld.create("smoke_town_continue").orTimeout(120, TimeUnit.SECONDS).join();
        plugin.getInfrastructure().saveWorld(plugin.getInfrastructure().snapshot().revision(), world.getName(),
            new HousingInfrastructure.WorldPlan("housing", List.of(), List.of(), new HousingInfrastructure.Point(6, 120, 6), true, Map.of(), "",
                PlotShape.HEX, HexLattice.DEFAULT));
        UUID actor = UUID.randomUUID();
        PermissionsModule.get().addUserPermission(actor, Set.of(HytalePermissions.BUILDER_TOOLS_EDITOR.getId()));
        TownRoadNetwork.Preview preview = null;
        for (int i = 0; i < 12 && preview == null; i++) {
            try {
                var tried = TownRoadNetwork.preview(plugin, world, actor, TownRoadNetwork.Mode.PORTAL, i % 4 * 900, i / 4 * 900, 8, 2, null).orTimeout(300, TimeUnit.SECONDS).join();
                if (tried.roads().size() >= 8) preview = tried;
            } catch (CompletionException e) { plugin.getLogger().atInfo().log("Town continue smoke: spot %d will not do: %s", i, TownBuilder.cause(e)); }
        }
        if (preview == null) throw new AssertionError("No room for the test town");
        plugin.getLogger().atInfo().log("Town continue smoke: planned %d roads", preview.roads().size());
        // Growing to a few more free hexagons than the bare platform has stops partway, as a town stopped by an error does.
        TownRoadNetwork.build(plugin, world, preview, false, 24, null);
        idle();
        var ledger = TownRoadNetwork.ledger(plugin, world.getName());
        var stopped = ledger.networks.getFirst();
        int before = stopped.roads.size();
        if (stopped.plazaArea == null || before == 0 || before >= preview.roads().size()) throw new AssertionError("Fixture town is not half finished: " + stopped.state + ", " + before + " roads");
        // Every planned road marked as failed and the server restarted halfway: the worst state a town is left in.
        var failed = new ArrayList<String>();
        for (var road : preview.roads()) {
            var cells = road.chain().cells();
            for (int c = 1; c < cells.size(); c++) failed.add(TownRoadNetwork.key(cells.get(c - 1), null, cells.get(c)));
        }
        stopped.failed = failed;
        stopped.state = "building";
        TownRoadNetwork.save(plugin, world.getName(), ledger);
        TownRoadNetwork.continueRoads(plugin, world, actor, preview.anchor()[0], preview.anchor()[2], null);
        idle();
        var done = TownRoadNetwork.ledger(plugin, world.getName()).networks.getFirst();
        plugin.getLogger().atInfo().log("Town continue smoke: %d roads before, %d after, %d steps skipped, state %s", before, done.roads.size(), done.failed.size(), done.state);
        if (!"built".equals(done.state) || done.roads.size() <= before) throw new AssertionError("Carrying on did not finish the roads: " + done.state);
        long reached = preview.roads().stream().flatMap(r -> r.chain().cells().stream()).distinct().map(HexCoord::toString).filter(done.built::contains).count();
        plugin.getLogger().atInfo().log("Town continue smoke: %d of the preview's hexagons have their road", reached);
        // Nothing is left to do, so carrying on again changes nothing.
        TownRoadNetwork.continueRoads(plugin, world, actor, preview.anchor()[0], preview.anchor()[2], null);
        idle();
        var again = TownRoadNetwork.ledger(plugin, world.getName()).networks.getFirst();
        if (done.failed.isEmpty() && again.roads.size() != done.roads.size()) throw new AssertionError("A finished town gained roads");
        // Someone without a plot who picks this world in a portal arrives on the town's platform.
        var arrival = plugin.getTravel().housingLanding(UUID.randomUUID(), world).orTimeout(60, TimeUnit.SECONDS).join();
        if (arrival == null || arrival.world() != world || !preview.plaza().contains((int) Math.floor(arrival.point().x), (int) Math.floor(arrival.point().z)))
            throw new AssertionError("A player without a plot did not arrive at the first town: " + arrival);
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_TOWN_CONTINUE_PASS");
    }

    private static void idle() throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(8);
        while (TownRoadNetwork.busyNow()) {
            if (System.nanoTime() > end) throw new AssertionError("Town roads never finished");
            Thread.sleep(200);
        }
    }
}
