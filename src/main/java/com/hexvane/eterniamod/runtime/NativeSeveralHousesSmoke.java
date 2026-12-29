package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModConstants;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.localplayground.HexFixtures;
import com.hexvane.eterniamod.placement.*;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.joml.Vector3i;

/** Several houses on one plot: built side by side, packed one at a time, moved together, and finished after a crash. */
final class NativeSeveralHousesSmoke {
    private NativeSeveralHousesSmoke() {}

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static void pass(EterniaModPlugin plugin, String what) { plugin.getLogger().atInfo().log("ETERNIA_SEVERAL_HOUSES %s", what); }

    static void run(EterniaModPlugin plugin, World world, UUID mira, UUID noor, List<HexCoord> hexes) throws Exception {
        var services = plugin.getServices();
        var owner = Owner.player(mira);
        // Nobody stands on this land in the check. A builder would keep it loaded.
        world.getWorldConfig().setCanUnloadChunks(false);
        plugin.getRuntime().welcome(mira, "SeveralHouses");
        plugin.getRuntime().welcome(noor, "SecondBuilder");
        services.ownership().grant(new OwnershipService.GrantRequest("several-room", owner, "eternia:plot/personal_32", OwnershipService.Kind.CAPABILITY, 1, null));
        services.ownership().grant(new OwnershipService.GrantRequest("several-cottage", owner, "eternia:house/garden_cottage", OwnershipService.Kind.UNLOCK, 1, null));
        var area = HexFixtures.lattice().bounds(hexes);
        var id = settled(plugin, world, area, () -> HexFixtures.claim(plugin, world, mira, List.of(hexes.getFirst()), HousingRules.Scope.PUBLIC, 0));
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        services.economy().credit(owner, 1_000_000, "several-coins");
        services.premium().creditLocalExample(mira, 10000, "local-playground:several-expansions");
        services.ownership().grant(new OwnershipService.GrantRequest("several-moves", owner, HousingService.MOVE_CREDIT, OwnershipService.Kind.QUANTITY, 2, null));
        for (var cell : hexes.subList(1, hexes.size())) settled(plugin, world, area, () -> {
            NativeHexSmoke.grow(plugin, world, owner, manager.getPlot(id), cell);
            return true;
        });
        var plot = PropWork.world(world, () -> manager.getPlot(id));

        // A house saved by an older version, then two more: the same style again and another one.
        var first = build(plugin, world, manager, plot, mira, "log_cabin");
        PropWork.world(world, () -> {
            var old = plot.getBuilding();
            plot.setBuilding(new HubPlotBuilding(old.getBuildingId(), old.getAnchorX(), old.getAnchorY(), old.getAnchorZ(), old.resolveRotationYaw(), List.of()));
            manager.updatePlot(plot);
            return null;
        });
        PropWork.world(world, () -> {
            var spot = first.sign();
            check("houseInWay".equals(BuildingPlacementValidator.preview(world, manager, plot, mira, new Vector3i(spot).add(4, 0, 0), Rotation.None, plugin.getBuildingCatalog().get("log_cabin"), plugin)), "A house was allowed on top of another");
            return null;
        });
        var second = build(plugin, world, manager, plot, mira, "log_cabin");
        var third = build(plugin, world, manager, plot, mira, "garden_cottage");
        check(plot.getBuildings().size() == 3 && !first.id().equals(second.id()), "Three houses should stand on the plot");
        pass(plugin, "BUILT " + plot.getBuildings().stream().map(h -> h.getBuildingId() + " " + h.getAnchorX() + "," + h.getAnchorZ()).toList());

        // Each cabin gets its porch, and the first one a lantern inside.
        services.ownership().grant(new OwnershipService.GrantRequest("several-porch", owner, "eternia:prop/log_cabin_porch", OwnershipService.Kind.QUANTITY, 1, null));
        var porchOne = porch(plugin, world, manager, plot, mira, first.origin());
        var porchTwo = porch(plugin, world, manager, plot, mira, second.origin());
        var way = NativePlacementTransactions.inTheWay(plugin, plot, second.id()).stream().map(ProvenanceService.Instance::id).toList();
        check(way.contains(porchTwo) && !way.contains(porchOne), "Packing a cabin must take its own porch only: " + way);

        // Storage stalls while the second cabin is packed: the world keeps answering.
        var firstImage = image(plugin, world, first.id());
        var thirdImage = image(plugin, world, third.id());
        same(plugin, world, first.id(), firstImage);
        same(plugin, world, third.id(), thirdImage);
        long slowest = whileStorageWaits(plugin, world, plot.getCells().bounds(), () -> pack(plugin, world, manager, plot, mira, second.id()));
        check(slowest < 1500, "The world waited for storage: " + slowest + " ms");
        check(plot.getBuildings().size() == 2 && plot.getBuilding().getInstanceId() == null && plot.getBuildings().stream().noneMatch(h -> second.id().equals(h.getInstanceId())), "Only the second house should be gone");
        check(plot.getProps().stream().anyMatch(p -> porchOne.equals(p.getInstanceId())) && plot.getProps().stream().noneMatch(p -> porchTwo.equals(p.getInstanceId())), "The other porch must stay");
        same(plugin, world, first.id(), firstImage);
        same(plugin, world, third.id(), thirdImage);
        check(services.housing().property(id).orElseThrow().location().buildingPresent(), "The plot still has houses");
        pass(plugin, "PACKED_ONE worldWaitMs=" + slowest);

        // What the world itself asks while aiming, packing and placing never waits for storage, nor takes long with no room left.
        for (int i = 0; i < 6; i++) build(plugin, world, manager, plot, mira, "garden_cottage", false);
        pass(plugin, "FULL houses " + plot.getBuildings().size());
        whileStorageWaits(plugin, world, plot.getCells().bounds(), () -> PropWork.world(world, () -> {
            var def = plugin.getBuildingCatalog().get("log_cabin");
            var porchDef = plugin.getPropCatalog().get("log_cabin_porch");
            var here = first.sign();
            timed(plugin, "preview", 150, () -> BuildingPlacementValidator.preview(world, manager, plot, mira, here, Rotation.None, def, plugin));
            timed(plugin, "houseAt", 150, () -> PlotHouses.at(plugin, plot, here.x, here.z));
            timed(plugin, "porch", 150, () -> PropPlacementValidator.geometry(world, plot, here, Rotation.None, porchDef));
            timed(plugin, "roles", 150, () -> com.hexvane.eterniamod.production.HexRoles.of(plugin, plot));
            timed(plugin, "searchWithoutRoom", 250, () -> BuildingPlacementValidator.findValidPosition(world, plot, mira, new BuildingPlacementSession(world, id, here, 0, "log_cabin"), def, plugin));
            return CompletableFuture.completedFuture(null);
        }));
        for (var extra : plot.getBuildings()) if (extra.getInstanceId() != null && !extra.getInstanceId().equals(third.id()))
            pack(plugin, world, manager, plot, mira, extra.getInstanceId()).get(60, TimeUnit.SECONDS);
        check(plot.getBuildings().size() == 2, "Only the first two houses should be left");

        // The whole plot moves with everything on it.
        var cells = PropWork.world(world, plot::getCells);
        NativeClaimCoordinator.loadGroundFor(world, cells.bounds()).join();
        var relocation = plugin.getRelocation();
        var beforeMove = plot.getBuildings();
        relocation.packForPlayer(world, id, UUID.randomUUID(), relocation.readPackBaseline(id), mira);
        var slot = services.housing().slot(id).orElseThrow();
        check(slot.state() == HousingService.State.PACKED, "The plot should be packed");
        var destination = cells.translate(new HexCoord(3, 0));
        NativeClaimCoordinator.loadGroundFor(world, destination.bounds()).join();
        var ready = relocation.prepareRestore(slot.operationId(), world, destination, 0);
        relocation.commitPrepared(world, ready, prepared -> {
            var reserve = relocation.applyRestoreCells(world, mira, owner, slot.operationId(), destination, 0, HousingRules.Scope.PUBLIC, prepared, null);
            return () -> { reserve.get().run(); return null; };
        });
        var moved = PropWork.world(world, () -> manager.getPlot(id));
        check(moved.getBuildings().size() == 2, "Both houses must come back: " + moved.getBuildings().size());
        int dx = destination.bounds().x() - cells.bounds().x(), dz = destination.bounds().z() - cells.bounds().z();
        for (int i = 0; i < 2; i++) {
            var was = beforeMove.get(i);
            var now = moved.getBuildings().get(i);
            check(now.standsAs(was.movedBy(dx, 0, dz)) && (i == 0 ? first.id() : third.id()).equals(Objects.requireNonNullElse(now.getInstanceId(), first.id())), "House " + i + " came back in the wrong place");
        }
        check(moved.getProps().size() == 1, "The porch must come back");
        same(plugin, world, first.id(), image(plugin, world, first.id()));
        same(plugin, world, third.id(), image(plugin, world, third.id()));
        check(NativePlacementTransactions.house(plugin, moved, moved.getBuildings().get(0)).equals(first.id()), "The old house lost its own record");
        pass(plugin, "MOVED old house id " + moved.getBuildings().get(0).getInstanceId());

        // What is on disk is what a restart reads.
        PropWork.world(world, manager::saveAsync).join();
        var restarted = reread(plugin, world, id);
        check(restarted.getBuildings().size() == 2 && restarted.getBuildings().get(0).standsAs(moved.getBuildings().get(0))
            && third.id().equals(restarted.getBuildings().get(1).getInstanceId()), "A restart lost a house");
        pass(plugin, "SAVED");

        // The server stopped after another house was built but before the plot wrote it down.
        var cabin = plugin.getBuildingCatalog().get("log_cabin");
        var sign = spot(plugin, world, moved, mira, "log_cabin");
        var stopped = NativePlacementTransactions.place(plugin, world, PropWork.world(world, moved::snapshot), mira, "log_cabin",
            cabin.resolvePrefabAnchorWorld(sign, Rotation.None), Rotation.None, PrefabResolveUtil.resolvePrefabBuffer(cabin.getPrefabPath()), true);
        NativePlacementTransactions.lock(plugin, stopped.operation());
        check(PlotRepair.fix(plugin, owner, List.of(id), mira).get(60, TimeUnit.SECONDS), "The stopped house did not finish by itself");
        check(moved.getBuildings().size() == 3 && moved.building(stopped.instanceId()) == moved.getBuildings().get(2), "The stopped house is missing");
        check(second.id().equals(stopped.instanceId()), "The packed cabin should be used again");
        // And after a house was packed but still listed.
        var packing = NativePlacementTransactions.pickup(plugin, world, PropWork.world(world, moved::snapshot), mira, stopped.instanceId());
        NativePlacementTransactions.lock(plugin, packing);
        check(PlotRepair.fix(plugin, owner, List.of(id), mira).get(60, TimeUnit.SECONDS), "The stopped pack did not finish by itself");
        check(moved.getBuildings().size() == 2 && moved.building(stopped.instanceId()) == null, "The packed house is still listed");
        same(plugin, world, first.id(), image(plugin, world, first.id()));
        same(plugin, world, third.id(), image(plugin, world, third.id()));
        // The same for the old house, written the way older versions wrote it, with another house beside it.
        PropWork.world(world, () -> {
            var newer = moved.building(third.id());
            var old = moved.getBuildings().getFirst();
            check(old != newer && moved.removeBuilding(old) && moved.removeBuilding(newer), "The two houses should be listed");
            moved.setBuilding(new HubPlotBuilding(old.getBuildingId(), old.getAnchorX(), old.getAnchorY(), old.getAnchorZ(), old.resolveRotationYaw(), List.of()));
            moved.putBuilding(newer);
            manager.updatePlot(moved);
            check(moved.getBuildings().size() == 2 && moved.getBuilding().getInstanceId() == null, "The old house should come first without an id");
            return null;
        });
        for (var addition : NativePlacementTransactions.inTheWay(plugin, moved, first.id())) {
            var step = NativePlacementTransactions.pickup(plugin, world, PropWork.world(world, moved::snapshot), mira, addition.id());
            NativePlacementTransactions.lock(plugin, step);
            check(PlotRepair.fix(plugin, owner, List.of(id), mira).get(60, TimeUnit.SECONDS), "The stopped porch pack did not finish by itself");
        }
        NativePlacementTransactions.lock(plugin, NativePlacementTransactions.pickup(plugin, world, PropWork.world(world, moved::snapshot), mira, first.id()));
        check(PlotRepair.fix(plugin, owner, List.of(id), mira).get(60, TimeUnit.SECONDS), "The stopped pack of the old house did not finish by itself");
        pass(plugin, "OLD_HOUSE_PACKED left " + moved.getBuildings().stream().map(h -> h.getBuildingId() + " " + h.getInstanceId()).toList() + " props " + moved.getProps().stream().map(p -> p.getPropId()).toList()
            + " records " + services.provenance().instances(id).stream().map(i -> i.contentId() + " " + i.state()).toList());
        check(moved.getBuildings().size() == 1 && third.id().equals(moved.getBuilding().getInstanceId()) && moved.getProps().isEmpty(), "Only the old house and its porch should be gone");
        same(plugin, world, third.id(), image(plugin, world, third.id()));
        pass(plugin, "RECOVERED");

        // One by one until the plot is empty.
        check(services.housing().property(id).orElseThrow().location().buildingPresent(), "One house is left");
        pack(plugin, world, manager, moved, mira, third.id()).get(60, TimeUnit.SECONDS);
        check(!moved.hasBuilding() && moved.getProps().isEmpty() && !services.housing().property(id).orElseThrow().location().buildingPresent(), "The plot should be empty");
        check(services.journal().unfinished().stream().noneMatch(op -> op.owner().equals(owner) && op.blocksHousing()), "Something was left unfinished");
        pass(plugin, "EMPTIED");
        twoBuilders(plugin, world, mira, noor);
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SEVERAL_HOUSES_PASS");
    }

    /** Two guild members build on the same ground at once while storage is slow. One house stands, the other is refused. */
    private static void twoBuilders(EterniaModPlugin plugin, World world, UUID mira, UUID noor) throws Exception {
        var services = plugin.getServices();
        var guild = services.guilds().create(mira, "Two Builders", "two-builders");
        for (var member : List.of(noor, UUID.randomUUID(), UUID.randomUUID())) {
            plugin.getRuntime().welcome(member, "Builder" + member.toString().substring(32));
            services.guilds().acceptInvite(member, services.guilds().invite(mira, member));
        }
        services.guilds().assignRole(mira, noor, "architect");
        for (String style : List.of("guild_lodge", "starter_guild_hall"))
            services.ownership().grant(new OwnershipService.GrantRequest("several-" + style, Owner.guild(guild.id()), "eternia:house/" + style, OwnershipService.Kind.UNLOCK, 1, null));
        var estate = HexPlotSettings.current().startShape(HexClaimRules.Kind.GUILD_ESTATE, false).cells().stream().map(new HexCoord(2, 1)::plus).toList();
        NativeClaimCoordinator.loadGroundFor(world, HexFixtures.lattice().bounds(estate)).join();
        var id = settled(plugin, world, HexFixtures.lattice().bounds(estate), () -> HexFixtures.claim(plugin, world, mira, estate, HousingRules.Scope.GUILD_ROOT, 0));
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var plot = PropWork.world(world, () -> manager.getPlot(id));
        var lodge = plugin.getBuildingCatalog().get("guild_lodge");
        var hall = plugin.getBuildingCatalog().get("starter_guild_hall");
        var sign = spot(plugin, world, plot, mira, "guild_lodge");
        pass(plugin, "ESTATE hexes " + estate.size() + " " + plot.getCells().bounds());
        var results = new ArrayList<CompletableFuture<Boolean>>();
        long slowest = whileStorageWaits(plugin, world, plot.getCells().bounds(), () -> {
            results.add(PropWork.world(world, () -> start(plugin, world, manager, plot, mira, lodge.getId(), sign)));
            results.add(PropWork.world(world, () -> start(plugin, world, manager, plot, noor, hall.getId(), sign)));
            return CompletableFuture.allOf(results.stream().map(r -> r.exceptionally(e -> false)).toArray(CompletableFuture[]::new));
        });
        for (var result : results) if (result.isCompletedExceptionally()) pass(plugin, "BUILDER " + result.exceptionNow());
        long built = results.stream().filter(r -> !r.isCompletedExceptionally()).count();
        check(built == 1 && plot.getBuildings().size() == 1, "Exactly one of two houses on the same ground may stand, got " + built);
        check(slowest < 1500, "The world waited for storage: " + slowest + " ms");
        // The one who was refused tries again on the same ground, then beside it.
        var other = results.get(0).isCompletedExceptionally() ? lodge : hall;
        var actor = other == hall ? noor : mira;
        try {
            PropWork.world(world, () -> start(plugin, world, manager, plot, actor, other.getId(), sign)).get(60, TimeUnit.SECONDS);
            throw new AssertionError("A house was built on top of another");
        } catch (java.util.concurrent.ExecutionException refused) { pass(plugin, "REFUSED " + refused.getCause().getMessage()); }
        check(plot.getBuildings().size() == 1 && !HousingAccess.locked(plugin, plot), "The refusal left something behind");
        build(plugin, world, manager, plot, actor, lodge.getId());
        check(plot.getBuildings().size() == 2, "The second guild house should stand beside the first");
        pass(plugin, "TWO_BUILDERS worldWaitMs=" + slowest);
    }

    /** Runs a fixture step on the world thread once none of its chunks are being saved. */
    private static <T> T settled(EterniaModPlugin plugin, World world, PlotRect area, java.util.function.Supplier<T> step) {
        var whole = new NativeSnapshotStore.Bounds(area.x(), 0, area.z(), area.endX(), 2, area.endZ());
        NativeClaimCoordinator.loadGroundFor(world, area).join();
        return com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> {
            NativePlacementTransactions.snapshots(plugin).capture(world, whole, Set.of(), false, false);
            return step.get();
        });
    }

    private record Built(UUID id, Vector3i sign, Vector3i origin) {}

    private static Vector3i spot(EterniaModPlugin plugin, World world, HubPlotRecord plot, UUID actor, String style) {
        var def = plugin.getBuildingCatalog().get(style);
        // Nobody stands here, so the ground may unload between steps.
        return settled(plugin, world, plot.getCells().bounds(), () -> {
            var session = new BuildingPlacementSession(world, plot.getPlotId(), HexFixtures.centre(plot.getCells().lattice(), plot.getCells().cells().getFirst(), 2), 0, style);
            long began = System.nanoTime();
            boolean found = BuildingPlacementValidator.findValidPosition(world, plot, actor, session, def, plugin);
            check(found, "No room was found for " + style + ": " + BuildingPlacementValidator.preview(world, EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin), plot, actor, session.getAnchor(), Rotation.None, def, plugin));
            pass(plugin, "SPOT " + style + " beside " + plot.getBuildings().size() + " in ms " + (System.nanoTime() - began) / 1_000_000);
            return session.getAnchor();
        });
    }

    private static CompletableFuture<Boolean> start(EterniaModPlugin plugin, World world, HubPlotManager manager, HubPlotRecord plot, UUID actor, String style, Vector3i sign) {
        var def = plugin.getBuildingCatalog().get(style);
        return BuildingPlacementCommit.placeOnPlot(plugin, world, manager, plot, plot.snapshot(), actor, style, def.resolvePrefabAnchorWorld(sign, Rotation.None),
            Rotation.None, PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath()), () -> {
                String refusal = BuildingPlacementValidator.preview(world, manager, plot, actor, sign, Rotation.None, def, plugin);
                // The builder's own unfinished step locks the plot, which the preview reports as someone else's plot.
                if (refusal != null && !refusal.equals("notYourPlot")) throw new IllegalStateException(refusal);
            });
    }

    private static void timed(EterniaModPlugin plugin, String what, long limit, java.util.function.Supplier<Object> ask) {
        long began = System.nanoTime();
        var answer = ask.get();
        long ms = (System.nanoTime() - began) / 1_000_000;
        pass(plugin, "WHILE_STORAGE_WAITS " + what + " ms " + ms + " " + (answer instanceof String || answer instanceof Boolean ? answer : ""));
        check(ms < limit, what + " took " + ms + " ms on the world");
    }

    /** As {@link #build}, or nothing when the plot is full. */
    private static void build(EterniaModPlugin plugin, World world, HubPlotManager manager, HubPlotRecord plot, UUID actor, String style, boolean must) throws Exception {
        var session = new BuildingPlacementSession(world, plot.getPlotId(), HexFixtures.centre(plot.getCells().lattice(), plot.getCells().cells().getFirst(), 2), 0, style);
        boolean room = PropWork.world(world, () -> BuildingPlacementValidator.findValidPosition(world, plot, actor, session, plugin.getBuildingCatalog().get(style), plugin));
        if (room || must) build(plugin, world, manager, plot, actor, style);
    }

    private static Built build(EterniaModPlugin plugin, World world, HubPlotManager manager, HubPlotRecord plot, UUID actor, String style) throws Exception {
        var sign = spot(plugin, world, plot, actor, style);
        PropWork.world(world, () -> start(plugin, world, manager, plot, actor, style, sign)).get(60, TimeUnit.SECONDS);
        var house = PropWork.world(world, () -> plot.getBuildings().getLast());
        check(house.getInstanceId() != null, "A new house keeps its own record");
        return new Built(house.getInstanceId(), sign, house.anchor());
    }

    private static UUID porch(EterniaModPlugin plugin, World world, HubPlotManager manager, HubPlotRecord plot, UUID actor, Vector3i cabin) throws Exception {
        var porch = plugin.getPropCatalog().get("log_cabin_porch");
        var deck = new Vector3i(cabin).add(6, 0, 0);
        var sign = new Vector3i(deck).add(0, EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR, 0);
        return PropWork.world(world, () -> PropPlacementCommit.placeOnPlot(plugin, world, manager, plot, plot.snapshot(), actor, porch, deck, Rotation.None,
            PrefabResolveUtil.resolvePrefabBuffer(porch.getPrefabPath()), Owner.player(actor), null, () -> {
                String refusal = PropPlacementValidator.geometry(world, plot, sign, Rotation.None, porch);
                if (refusal != null) throw new IllegalStateException("Porch refused: " + refusal);
            })).get(60, TimeUnit.SECONDS);
    }

    private static CompletableFuture<Integer> pack(EterniaModPlugin plugin, World world, HubPlotManager manager, HubPlotRecord plot, UUID actor, UUID house) {
        return PropWork.world(world, () -> BuildingPickupCommit.packOnPlot(plugin, world, manager, plot, plot.snapshot(), actor, house, plot.building(house), () -> {}));
    }

    /** Keeps {@code land} loaded, as the player standing there would, and holds the one storage lock for two seconds while {@code work} runs, and returns the longest the world took to answer. */
    private static long whileStorageWaits(EterniaModPlugin plugin, World world, PlotRect land, java.util.concurrent.Callable<CompletableFuture<?>> work) throws Exception {
        var held = new CountDownLatch(1);
        var holder = Thread.ofPlatform().daemon().name("several-houses-slow-storage").start(() -> plugin.getServices().store().transaction(tx -> {
            held.countDown();
            try { Thread.sleep(2000); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            return null;
        }));
        held.await();
        var running = work.call();
        var loading = NativeClaimCoordinator.loadGroundFor(world, land);
        long slowest = 0, until = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!running.isDone() && System.nanoTime() < until) {
            if (loading.isDone()) loading = NativeClaimCoordinator.loadGroundFor(world, land);
            long sent = System.nanoTime();
            CompletableFuture.runAsync(() -> {}, world).get(30, TimeUnit.SECONDS);
            slowest = Math.max(slowest, (System.nanoTime() - sent) / 1_000_000);
            Thread.sleep(10);
        }
        holder.join();
        running.get(1, TimeUnit.SECONDS);
        return slowest;
    }

    private static NativeSnapshotStore.Snapshot image(EterniaModPlugin plugin, World world, UUID house) throws Exception {
        var data = plugin.getServices().provenance().find(house).orElseThrow().nativeData();
        return NativePlacementTransactions.snapshots(plugin).load(new SnapshotFiles.Saved(data.get("after"), data.get("afterHash")));
    }

    /** Every block the house put down is still there. */
    private static void same(EterniaModPlugin plugin, World world, UUID house, NativeSnapshotStore.Snapshot after) throws Exception {
        var data = plugin.getServices().provenance().find(house).orElseThrow().nativeData();
        var before = NativePlacementTransactions.snapshots(plugin).load(new SnapshotFiles.Saved(data.get("before"), data.get("beforeHash")));
        var b = after.bounds();
        NativeClaimCoordinator.loadSections(world, new PlotRect(b.minX(), b.minZ(), b.maxX() - b.minX(), b.maxZ() - b.minZ()), b.minY(), b.maxY()).join();
        int wrong = PropWork.world(world, () -> {
            for (int x : new int[] {b.minX(), b.maxX() - 1}) for (int z : new int[] {b.minZ(), b.maxZ() - 1})
                check(com.hexvane.eterniamod.world.ChunkSectionBlockUtil.sectionRefAt(world, x, b.minY(), z) != null, "The land under the house is not loaded");
            int count = 0;
            var sample = new ArrayList<String>();
            var ground = new HashMap<String, String>();
            for (var value : before.document().getArray("blocks")) { var c = value.asDocument(); ground.put(c.getInt32("x").getValue() + "," + c.getInt32("y").getValue() + "," + c.getInt32("z").getValue(), c.getString("name").getValue()); }
            for (var value : after.document().getArray("blocks")) {
                var c = value.asDocument();
                int x = c.getInt32("x").getValue(), y = c.getInt32("y").getValue(), z = c.getInt32("z").getValue();
                String name = c.getString("name").getValue();
                if (name.equals("Empty") || name.equals(ground.get(x + "," + y + "," + z))) continue;
                var block = com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world, after.bounds().minX() + x, after.bounds().minY() + y, after.bounds().minZ() + z);
                if (block == null || !name.equals(block.getId())) { count++; if (sample.size() < 6) sample.add(x + "," + y + "," + z + " " + name + " is " + (block == null ? null : block.getId())); }
            }
            if (count > 0) pass(plugin, "DIFFERENT " + after.bounds() + " " + sample);
            return count;
        });
        check(wrong == 0, "House " + house + " lost " + wrong + " blocks");
    }

    /** The plot as a restarted server would read it. */
    private static HubPlotRecord reread(EterniaModPlugin plugin, World world, UUID plot) {
        var fresh = new HubPlotManager(world, plugin.getDataDirectory());
        fresh.loadFromDisk();
        return Objects.requireNonNull(fresh.getPlot(plot), "The plot is not on disk");
    }
}
