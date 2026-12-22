package com.hexvane.eterniamod.town;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hypixel.hytale.server.core.permissions.HytalePermissions;
import com.hypixel.hytale.server.core.permissions.PermissionsModule;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** Portal platforms in an adventure world made the way an administrator makes one, on the game's own terrain. */
public final class NativePlatformSmoke {
    private NativePlatformSmoke() {}

    public static void run(EterniaModPlugin plugin) throws Exception {
        if (!"1".equals(System.getenv("ETERNIA_NATIVE_SMOKE")) || !plugin.getRuntimeConfig().local() || plugin.getRuntimeConfig().postgres())
            throw new IllegalStateException("Platform test requires the isolated native fixture");
        World world = Universe.get().addWorld("smoke_platforms").orTimeout(120, TimeUnit.SECONDS).join();
        plugin.getLogger().atInfo().log("Platform smoke: terrain %s, unbounded height %s", world.getWorldConfig().getWorldGenProvider().getClass().getSimpleName(), world.getChunkStore().supportsCubicSections());
        var infra = plugin.getInfrastructure();
        UUID actor = UUID.randomUUID();
        PermissionsModule.get().addUserPermission(actor, Set.of(HytalePermissions.BUILDER_TOOLS_EDITOR.getId()));
        refused(plugin, world, actor, 0, 0, "Center", "adventure role");
        infra.saveWorld(infra.snapshot().revision(), world.getName(), new HousingInfrastructure.WorldPlan("adventure", List.of(), List.of(), null));

        var names = List.of("Center", "North Gate");
        var plans = new ArrayList<TownRoadNetwork.PlatformPlan>();
        for (int i = 0; i < 24 && plans.size() < names.size(); i++) {
            int x = i % 6 * 400, z = i / 6 * 400;
            TownRoadNetwork.PlatformPlan plan;
            try { plan = TownRoadNetwork.previewPlatform(plugin, world, actor, x, z, names.get(plans.size()), null).orTimeout(90, TimeUnit.SECONDS).join(); }
            catch (CompletionException e) { plugin.getLogger().atInfo().log("Platform smoke: %d, %d will not do: %s", x, z, TownBuilder.cause(e)); continue; }
            plugin.getLogger().atInfo().log("Platform smoke: %s at %d, %d: %s", plan.name(), x, z, plan.summary());
            // The second one goes on rough land, where the ground is cut or built up a long way.
            if (!plans.isEmpty() && i < 23 && !plan.summary().contains("steep banks") && !plan.summary().contains("drops up to")) continue;
            if (plan.arrival() != plans.isEmpty()) throw new AssertionError("Only the first platform should become the arrival");
            TownRoadNetwork.buildPlatform(plugin, world, plan, null);
            idle();
            var built = TownRoadNetwork.ledger(plugin, world.getName()).networks.stream().filter(n -> plan.name().equals(n.name)).findFirst().orElse(null);
            if (built == null || !"built".equals(built.state) || built.portal == null || built.plazaArea == null) throw new AssertionError(plan.name() + " was not finished: " + (built == null ? "no record" : built.state));
            plans.add(plan);
        }
        if (plans.size() < names.size()) throw new AssertionError("No room for two platforms");
        var towns = TownRoadNetwork.portalTownsIn(world.getName());
        if (!towns.stream().map(TownRoadNetwork.PortalTown::name).toList().equals(names)) throw new AssertionError("The portals do not list both platforms: " + towns);
        var worldPlan = infra.world(world.getName()).orElseThrow();
        var arrival = worldPlan.arrival();
        if (arrival == null || !plans.getFirst().plaza().contains((int) arrival.x(), (int) arrival.z()) || worldPlan.portals().size() != 2) throw new AssertionError("The first platform is not the arrival: " + arrival);
        for (var town : towns) {
            TownBuilder.loadArea(world, town.centerX() - 40, town.centerZ() - 40, town.centerX() + 40, town.centerZ() + 40);
            boolean stand = TownBuilder.supply(world, () -> {
                for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = -3; dy <= 3; dy++)
                    if (plugin.getTravel().standable(world, (int) Math.floor(town.x()) + dx, (int) town.y() + dy, (int) Math.floor(town.z()) + dz)) return true;
                return false;
            });
            if (!stand) throw new AssertionError("Nobody can arrive at " + town.name());
            if (!infra.protectedColumn(world.getName(), town.centerX() + 30, town.centerZ() + 30)) throw new AssertionError(town.name() + " is not protected");
            boolean dry = TownBuilder.supply(world, () -> {
                for (int x = town.plaza().x(); x < town.plaza().endX(); x++) for (int z = town.plaza().z(); z < town.plaza().endZ(); z++)
                    for (int y = (int) town.y() - 1; y < town.y() + 6; y++) if (TownRoadNetwork.hasFluid(world, x, y, z)) return false;
                return true;
            });
            plugin.getLogger().atInfo().log("Platform smoke: %s is %s", town.name(), dry ? "dry" : "holding water (its own fountain or a flood)");
        }
        refused(plugin, world, actor, 5000, 5000, "center", "already has a platform");
        var first = plans.getFirst().anchor();
        refused(plugin, world, actor, first[0] + 50, first[2], "Too Close", "another plaza");
        // Taking one away leaves the other listed and frees its land.
        var second = plans.getLast();
        // Its portal was caught mid removal while the land saved, and another was left half placed.
        var secondPortal = TownRoadNetwork.ledger(plugin, world.getName()).networks.stream().filter(n -> second.name().equals(n.name)).findFirst().orElseThrow().portal;
        TownBuilder.loadArea(world, second.anchor()[0] - 40, second.anchor()[2] - 40, second.anchor()[0] + 40, second.anchor()[2] + 40);
        TownBuilder.on(world, () -> com.hexvane.eterniamod.setup.ManagedHubServices.smokeInterrupt(plugin, world, actor, UUID.fromString(secondPortal), 5)).join();
        TownRoadNetwork.undo(plugin, world, actor, second.anchor()[0], second.anchor()[2], null);
        idle();
        portals(plugin, world, second, 0);
        portals(plugin, world, plans.getFirst(), 9);
        // A portal left behind by a platform that is already gone goes when undo runs there, and the other platform stays.
        TownBuilder.on(world, () -> com.hexvane.eterniamod.setup.ManagedHubServices.smokeStray(world, second.anchor()[0], second.anchor()[1] + 2, second.anchor()[2])).join();
        portals(plugin, world, second, 1);
        TownRoadNetwork.undo(plugin, world, actor, second.anchor()[0], second.anchor()[2], null);
        idle();
        portals(plugin, world, second, 0);
        portals(plugin, world, plans.getFirst(), 9);
        plugin.getLogger().atInfo().log("ETERNIA_PLATFORM_PORTAL_GONE_PASS");
        if (!TownRoadNetwork.portalTownsIn(world.getName()).stream().map(TownRoadNetwork.PortalTown::name).toList().equals(List.of("Center"))) throw new AssertionError("The second platform is still listed");
        if (infra.protectedColumn(world.getName(), second.anchor()[0], second.anchor()[2])) throw new AssertionError("The second platform's land is still protected");
        var again = TownRoadNetwork.previewPlatform(plugin, world, actor, second.anchor()[0], second.anchor()[2], "North Gate", null).orTimeout(90, TimeUnit.SECONDS).join();
        if (again.anchor()[1] != second.anchor()[1]) throw new AssertionError("The land did not come back: " + again.anchor()[1] + " instead of " + second.anchor()[1]);
        // Taking the first one away leaves no arrival behind; built again over an arrival someone set there, it moves that one.
        TownRoadNetwork.undo(plugin, world, actor, first[0], first[2], null);
        idle();
        if (infra.world(world.getName()).orElseThrow().arrival() != null) throw new AssertionError("The arrival was left where the platform stood");
        var old = new HousingInfrastructure.Point(first[0] + .5, first[1], first[2] + .5);
        infra.saveWorld(infra.snapshot().revision(), world.getName(), infra.world(world.getName()).orElseThrow().withArrival(old));
        var moved = TownRoadNetwork.previewPlatform(plugin, world, actor, first[0], first[2], "Center", null).orTimeout(90, TimeUnit.SECONDS).join();
        if (!moved.arrival() || !moved.summary().contains("moved onto it")) throw new AssertionError("The administrator is not told the arrival moves: " + moved.summary());
        TownRoadNetwork.buildPlatform(plugin, world, moved, null);
        idle();
        var there = infra.world(world.getName()).orElseThrow().arrival();
        if (TownRoadNetwork.portalTownsIn(world.getName()).size() != 1 || there == null || there.equals(old)) throw new AssertionError("The arrival was not moved onto the platform: " + there);
        TownRoadNetwork.undo(plugin, world, actor, first[0], first[2], null);
        idle();
        if (!old.equals(infra.world(world.getName()).orElseThrow().arrival())) throw new AssertionError("The old arrival did not come back");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_PLATFORMS_PASS");
    }

    private static void refused(EterniaModPlugin plugin, World world, UUID actor, int x, int z, String name, String why) {
        try { TownRoadNetwork.previewPlatform(plugin, world, actor, x, z, name, null).orTimeout(90, TimeUnit.SECONDS).join(); }
        catch (CompletionException e) { if (TownBuilder.cause(e).contains(why)) return; throw new AssertionError("Wrong refusal: " + TownBuilder.cause(e), e); }
        throw new AssertionError("A platform was allowed although: " + why);
    }

    /** The platform's square holds exactly this many portal blocks, and only finished platforms have a saved portal. */
    private static void portals(EterniaModPlugin plugin, World world, TownRoadNetwork.PlatformPlan plan, int expected) throws Exception {
        var a = plan.anchor();
        int[] found = {0};
        TownBuilder.onLoaded(world, a[0] - 32, a[2] - 32, a[0] + 32, a[2] + 32, () -> {
            found[0] = 0;
            for (int x = a[0] - 32; x <= a[0] + 32; x++) for (int z = a[2] - 32; z <= a[2] + 32; z++) for (int y = a[1] - 8; y < a[1] + 40; y++) {
                var type = com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world, x, y, z);
                if (type != null && "Eternia_World_Portal".equals(type.getId())) found[0]++;
            }
        });
        int saved = com.hexvane.eterniamod.setup.ManagedHubServices.portalsIn(plugin, world.getName(), plan.plaza()).size();
        if (found[0] != expected || saved != (expected == 9 ? 1 : 0)) throw new AssertionError(plan.name() + " has " + found[0] + " portal blocks and " + saved + " saved portals, not " + expected + " blocks");
    }

    private static void idle() throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        while (TownRoadNetwork.busyNow()) {
            if (System.nanoTime() > end) throw new AssertionError("The platform never finished");
            Thread.sleep(100);
        }
    }
}
