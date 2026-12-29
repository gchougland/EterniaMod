package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.ColumnMask;
import com.hexvane.eterniamod.housing.relocation.HexRelocation;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator;
import com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotBuilding;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.localplayground.HexFixtures;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.placement.PropPlacementValidator;
import com.hexvane.eterniamod.placement.PropPlacementCommit;
import com.hexvane.eterniamod.placement.PropPackageCommit;
import com.hexvane.eterniamod.production.HexRoles;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.production.ProductionRuntime;
import com.hexvane.eterniamod.setup.InfrastructureRules;
import com.hexvane.eterniamod.setup.InfrastructureSetup;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hexvane.eterniamod.housing.NativeClaimCoordinator;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.joml.Vector3i;

/**
 * Native acceptance for hex plots (run by {@link NativeSmoke} in its own flat world): claims on the grid, a house and
 * decorative entities, packing that leaves the neighbour whose box overlaps untouched, the destination list, a same
 * shape restore three hexagons east, growing the plot (baseline extended), a second pack and restore, and the strand
 * check for a road over a claimed hexagon. Logs {@code ETERNIA_NATIVE_HEX_PASS}.
 */
final class NativeHexSmoke {
    private NativeHexSmoke() {}

    private static void measureGroundSave(EterniaModPlugin plugin, World world, PlotCells cells) throws Exception {
        var property = UUID.randomUUID();
        var plot = new HubPlotRecord(property,world.getName(),
            com.hexvane.eterniamod.hub.HubPlotFootprint.forCells(cells,1),MIRA);
        long[] readMillis = new long[1];
        NativeClaimCoordinator.loadGroundFor(world,cells.bounds()).join();
        var ground = PlotTerraformer.readWhenReady(world, () -> {
            long start = System.nanoTime();
            var result = NativeRelocationCoordinator.readBaseline(plugin,world,plot);
            readMillis[0] = (System.nanoTime()-start)/1_000_000;
            return result;
        });
        var saving = CompletableFuture.supplyAsync(() -> {
            long start = System.nanoTime();
            NativeRelocationCoordinator.saveBaseline(plugin,ground);
            return (System.nanoTime()-start)/1_000_000;
        }, task -> Thread.ofPlatform().daemon().name("claim-ground-test-writer").start(task));
        int callbacks = 0;
        long maxDispatchMillis = 0;
        while (!saving.isDone()) {
            long sent = System.nanoTime();
            long received = CompletableFuture.supplyAsync(System::nanoTime,world).get(3,java.util.concurrent.TimeUnit.SECONDS);
            maxDispatchMillis = Math.max(maxDispatchMillis,(received-sent)/1_000_000);
            if (!saving.isDone()) callbacks++;
            Thread.sleep(10);
        }
        long saveMillis = saving.join();
        if (callbacks == 0) throw new AssertionError("The world did not run a callback during the ground save");
        var saved = NativeRelocationCoordinator.resetBaseline(plugin,property);
        if (!cells.equals(saved.cells()) || !ground.bounds().equals(saved.bounds()) || saved.document().getArray("blocks").isEmpty())
            throw new AssertionError("Saved ground did not retain the claimed hexagons and their blocks");
        plugin.getLogger().atInfo().log("ETERNIA_CLAIM_GROUND_TIMING cells=%d worldReadMs=%d workerEncodeAndSaveMs=%d callbacks=%d maxDispatchMs=%d",
            cells.size(),readMillis[0],saveMillis,callbacks,maxDispatchMillis);
    }

    static final String WORLD = "eternia_smoke_hex";
    private static final UUID MIRA = UUID.fromString("ffffffff-ffff-4fff-8fff-fffffffffaa1");
    private static final UUID NOOR = UUID.fromString("ffffffff-ffff-4fff-8fff-fffffffffaa2");
    /** Mira's manor: a triangle on rows 1 and 2, beside the road on row 0. */
    private static final List<HexCoord> MANOR = List.of(new HexCoord(2, 1), new HexCoord(3, 1), new HexCoord(2, 2));
    /** Noor's cottage: west of the manor's south hexagon, inside the manor's box. */
    private static final HexCoord COTTAGE = new HexCoord(1, 2);

    /** Staff close claiming with the real command: a spot that was free is refused until they open it again. */
    private static void verifyClosedClaims(EterniaModPlugin plugin, World world, com.hexvane.eterniamod.hexplots.HexLattice lattice) {
        var commands = com.hypixel.hytale.server.core.command.system.CommandManager.get();
        java.util.function.Supplier<com.hexvane.eterniamod.hexplots.HexClaimRules.Reason> verdict = () -> PropWork.world(world, () ->
            com.hexvane.eterniamod.housing.HexClaimCheck.validate(plugin, world, UUID.randomUUID(), List.of(new HexCoord(5, 1)), HousingRules.Scope.PUBLIC, false).reason());
        var open = verdict.get();
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, "e admin claims " + WORLD + " off").join();
        var closed = verdict.get();
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, "e admin claims " + WORLD + " on").join();
        var again = verdict.get();
        plugin.getLogger().atInfo().log("ETERNIA_CLAIMS_CLOSED open=%s closed=%s again=%s", open, closed, again);
        if (open != com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.ALLOWED || closed != com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.CLAIMS_CLOSED || again != open)
            throw new AssertionError("Closing claims did not hold");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_CLAIMS_CLOSED_PASS");
    }

    static void run(EterniaModPlugin plugin) throws Exception {
        World world = com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld(WORLD).join();
        var lattice = HexFixtures.lattice();
        var row0 = new PlotRect(-32, lattice.minZ(new HexCoord(0, 0)) + lattice.tipDepth() + 8, 320, 4);
        // A small plaza on hexagon 0:2 gives the cottage its road frontage.
        var plaza = new PlotRect(lattice.minX(new HexCoord(0, 2)) + 8, lattice.minZ(new HexCoord(0, 2)) + 14, 4, 4);
        var plan = HexFixtures.hex(new HousingInfrastructure.WorldPlan("housing", List.of(), List.of(), new HousingInfrastructure.Point(0.5, 1, 0.5), true)
            .withAreas(Map.of("hex-row-road", new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD, row0),
                "hex-plaza", new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.PORTAL, plaza))));
        plugin.getInfrastructure().saveWorld(plugin.getInfrastructure().snapshot().revision(), WORLD, plan);
        com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().join();
        if ("hex-claim-route".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var actor = UUID.randomUUID();
            var operation = UUID.randomUUID();
            var services = plugin.getServices();
            var result = new CompletableFuture<String>();
            // Simulate a rectangle confirmation left open while an administrator switched the grid.
            services.store().transaction(tx -> {
                world.execute(() -> {
                    try {
                        plugin.getClaims().claim(world,actor,new PlotRect(12,8,24,24),0,HousingRules.Scope.PUBLIC,false,operation);
                        result.complete("Claim was accepted");
                    } catch (IllegalStateException refused) { result.complete(refused.getMessage()); }
                    catch (Throwable failure) { result.completeExceptionally(failure); }
                });
                if (!"Open Home to claim a plot.".equals(result.orTimeout(5,java.util.concurrent.TimeUnit.SECONDS).join()))
                    throw new AssertionError("The old preview did not direct the player to the Claim Map");
                return null;
            });
            if (services.housing().plotCount(Owner.player(actor))!=0 || services.journal().find(operation).isPresent())
                throw new AssertionError("The stale preview started a claim");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_HEX_CLAIM_ROUTE_PASS");
            return;
        }
        verifyClosedClaims(plugin, world, lattice);
        if ("claims-closed".equals(System.getenv("ETERNIA_NATIVE_CASE"))) return;
        var destination = PlotCells.of(lattice, MANOR).translate(new HexCoord(3, 0));
        var expanded = destination.with(destination.cells().get(1).neighbor(0));
        var footprint = new ArrayList<>(expanded.cells());
        footprint.addAll(expanded.translate(new HexCoord(-3, 0)).cells());
        footprint.add(COTTAGE);
        NativeClaimCoordinator.loadGroundFor(world, lattice.bounds(footprint)).join();
        if ("claim-ground-timing".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            for (int run = 0; run < 3; run++) {
                for (var cells : List.of(PlotCells.of(lattice,List.of(MANOR.getFirst())),PlotCells.of(lattice,MANOR))) {
                    measureGroundSave(plugin,world,cells);
                }
            }
            return;
        }
        if ("guild-station-limits".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            guildStationLimits(plugin, world);
            return;
        }
        if ("hex-swap".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            hexSwap(plugin, world);
            return;
        }
        if ("several-houses".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            NativeSeveralHousesSmoke.run(plugin, world, MIRA, NOOR, MANOR);
            return;
        }
        if ("crop-hex".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            cropOnNeighboringHex(plugin, world);
            return;
        }
        var done = new CompletableFuture<ReturnMove>();
        world.execute(() -> {
            try { done.complete(exercise(plugin, world)); } catch (Throwable failure) { done.completeExceptionally(failure); }
        });
        var move = done.join();
        if ("inactive-plot".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var services = plugin.getServices();
            var now = java.time.Instant.now();
            ageFixtureRecord(services, "account", MIRA.toString(), "lastSeen", now.minus(java.time.Duration.ofDays(100)));
            try (var worker = new com.hexvane.eterniamod.housing.relocation.InactivePlotWorker(plugin)) {
                worker.review();
            }
            var notice = services.mail().inbox(MIRA).stream()
                .filter(m -> m.sender().equals(com.hexvane.eterniamod.domain.MailService.POSTMASTER)).findFirst().orElseThrow();
            if (services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.ACTIVE)
                throw new AssertionError("Overdue plot was packed before the owner had notice");
            ageFixtureRecord(services, "mail", notice.id(), "at", now.minus(java.time.Duration.ofDays(16)));
            try (var worker = new com.hexvane.eterniamod.housing.relocation.InactivePlotWorker(plugin)) {
                worker.review();
            }
            if (services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.PACKED
                    || !"PACKED".equals(services.provenance().find(move.shelf()).orElseThrow().state())
                    || services.housing().slots(Owner.player(NOOR)).stream().noneMatch(s -> s.state() == HousingService.State.ACTIVE))
                throw new AssertionError("Expected only the inactive plot and its furnishings to be packed");
            plugin.getLogger().atInfo().log("ETERNIA_INACTIVE_PLOT_PASS");
            return;
        }
        if ("automatic-pack".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var services = plugin.getServices();
            var relocation = plugin.getRelocation();
            UUID refused = UUID.randomUUID();
            var checks = new java.util.concurrent.atomic.AtomicInteger();
            try {
                relocation.packAutomatically(world, move.plot(), refused, () -> {
                    if (world.isInThread()) throw new AssertionError("Eligibility queried on the world thread");
                    if (checks.incrementAndGet() == 2) throw new IllegalStateException("Eligibility expired");
                    CompletableFuture.runAsync(() -> {}, world).orTimeout(3, java.util.concurrent.TimeUnit.SECONDS).join();
                });
                throw new AssertionError("The pack ignored revoked eligibility");
            } catch (IllegalStateException expected) {
                if (!expected.getMessage().contains("Eligibility expired")) throw expected;
            }
            if (checks.get() != 2 || services.journal().find(refused).isPresent()
                    || services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.ACTIVE)
                throw new AssertionError("The refused pack changed the plot");
            var saveFinished = new CompletableFuture<Void>();
            var packChecks = new java.util.concurrent.atomic.AtomicInteger();
            var sourceCells = PropWork.world(world, () -> HexFixtures.cells(plugin, world, move.plot()));
            relocation.packAutomatically(world, move.plot(), refused, () -> {
                if (world.isInThread()) throw new AssertionError("Packing moved onto the world thread");
                if (packChecks.incrementAndGet() == 2) world.execute(() -> {
                    var chunk = sourceCells.cells().stream().map(cell -> HexFixtures.centre(lattice, cell, 1))
                        .map(pos -> ChunkSectionBlockUtil.worldChunkIfInMemory(world, pos.x, pos.z))
                        .filter(c -> c != null && !c.isSaving()).findFirst().orElse(null);
                    if (chunk == null) {
                        saveFinished.completeExceptionally(new AssertionError("Expected a loaded idle fixture chunk"));
                        return;
                    }
                    chunk.setSaving(true);
                    CompletableFuture.delayedExecutor(1, java.util.concurrent.TimeUnit.SECONDS, world).execute(() -> {
                        chunk.setSaving(false);
                        saveFinished.complete(null);
                    });
                });
            });
            if (!saveFinished.isDone() || packChecks.get() != 2)
                throw new AssertionError("Packing skipped the pending save or repeated the reservation");
            saveFinished.join();
            if (services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.PACKED
                    || !"PACKED".equals(services.provenance().find(move.shelf()).orElseThrow().state()))
                throw new AssertionError("Automatic packing lost the plot or furnishings");
            plugin.getLogger().atInfo().log("ETERNIA_AUTOMATIC_PACK_PASS");
            return;
        }
        if ("restore-two-homes".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            restoreBesideOwnHome(plugin, world, move);
            return;
        }
        if ("stuck-plots".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            stuckPlots(plugin, world, lattice, move);
            return;
        }
        if ("pack-world".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var services = plugin.getServices();
            var owner = Owner.player(MIRA);
            long credits = services.ownership().available(owner, HousingService.MOVE_CREDIT);
            var commands = com.hypixel.hytale.server.core.command.system.CommandManager.get();
            var sender = com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE;
            String command = "e admin packplots " + WORLD;
            commands.handleCommand(sender, command + " preview").join();
            if (services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.ACTIVE)
                throw new AssertionError("Preview changed the plot");
            commands.handleCommand(sender, command + " confirm").join();
            var packed = services.housing().slot(move.plot()).orElseThrow();
            if (packed.state() != HousingService.State.PACKED || services.housing().home(Owner.player(NOOR)).orElseThrow().state() != HousingService.State.PACKED)
                throw new AssertionError("Offline plots were not packed");
            commands.handleCommand(sender, command + " confirm").join();
            if (!packed.equals(services.housing().slot(move.plot()).orElseThrow()) || credits + 1 != services.ownership().available(owner, HousingService.MOVE_CREDIT))
                throw new AssertionError("Repeat packing changed custody or credits");
            var target = com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld("eternia_pack_destination").join();
            plugin.getInfrastructure().saveWorld(plugin.getInfrastructure().snapshot().revision(), target.getName(), plan);
            NativeClaimCoordinator.loadGroundFor(target, lattice.bounds(footprint)).join();
            var relocation = plugin.getRelocation();
            var prepared = relocation.prepareRestore(packed.operationId(),target,move.cells(),0);
            relocation.commitPrepared(target,prepared,ready -> {
                var reserve = relocation.applyRestoreCells(target,MIRA,owner,packed.operationId(),move.cells(),0,HousingRules.Scope.PUBLIC,ready,null);
                return () -> { reserve.get().run(); return null; };
            });
            if (!services.housing().property(move.plot()).orElseThrow().location().worldId().equals(target.getName()))
                throw new AssertionError("Packed property did not restore in the destination world");
            var destinationSlot = services.housing().slot(move.plot()).orElseThrow();
            PropWork.world(target, () -> {
                var moved = EterniaWorldRegistries.getOrCreateHubPlotManager(target,plugin).getPlot(move.plot());
                if (moved == null || !moved.hasBuilding() || moved.getProps().stream().noneMatch(p -> move.shelf().equals(p.getInstanceId())))
                    throw new AssertionError("Destination lost house or decoration");
                return null;
            });
            var guild = services.guilds().create(MIRA, "Packing Crew", "packing-crew");
            for (String name : List.of("PackTesterOne", "PackTesterTwo")) {
                UUID member = UUID.randomUUID();
                plugin.getRuntime().welcome(member,name);
                services.guilds().acceptInvite(member,services.guilds().invite(MIRA,member));
            }
            var anchor = new HexCoord(2,1);
            var estate = com.hexvane.eterniamod.hexplots.HexPlotSettings.current().startShape(HexClaimRules.Kind.GUILD_ESTATE,false);
            var cells = estate.cells().stream().map(anchor::plus).toList();
            NativeClaimCoordinator.loadGroundFor(world,lattice.bounds(cells)).join();
            var guildPlot = PropWork.world(world, () -> HexFixtures.claim(plugin,world,MIRA,cells,HousingRules.Scope.GUILD_ROOT,0));
            commands.handleCommand(sender, command + " confirm").join();
            var guildSlot = services.housing().slot(guildPlot).orElseThrow();
            if (guildSlot.state()!=HousingService.State.PACKED || !guildSlot.owner().equals(Owner.guild(guild.id()))
                || !destinationSlot.equals(services.housing().slot(move.plot()).orElseThrow()))
                throw new AssertionError("Guild ownership or destination plot changed");
            // The guild gets a credit too, and with free moves on a player packs without spending one.
            if (services.ownership().available(Owner.guild(guild.id()), HousingService.MOVE_CREDIT) < 1) throw new AssertionError("The guild got no move credit");
            commands.handleCommand(sender, "e admin freemoves on").join();
            long spare = services.ownership().available(owner, HousingService.MOVE_CREDIT);
            relocation.packForPlayer(target, move.plot(), UUID.randomUUID(), relocation.readPackBaseline(move.plot()), MIRA);
            commands.handleCommand(sender, "e admin freemoves off").join();
            if (services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.PACKED
                || spare != services.ownership().available(owner, HousingService.MOVE_CREDIT) || plugin.getFreeMoves().on())
                throw new AssertionError("A free move spent a credit");
            plugin.getLogger().atInfo().log("ETERNIA_PACK_WORLD_PASS");
            return;
        }
        var packGround = plugin.getRelocation().readPackBaseline(move.plot());
        if ("pack-failure".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var failed = UUID.randomUUID();
            var owner = Owner.player(MIRA);
            var services = plugin.getServices();
            long credits = services.ownership().available(owner, HousingService.MOVE_CREDIT);
            NativePlacementTransactions.snapshots(plugin).files().write(failed+"-personal.json", new byte[]{0});
            try {
                plugin.getRelocation().packForPlayer(world,move.plot(),failed,packGround,MIRA);
                throw new IllegalStateException("Expected conflicting snapshot to stop packing");
            } catch (IllegalStateException failure) {
                if (!(failure.getCause() instanceof java.io.IOException)) throw failure;
            }
            if (services.housing().slot(move.plot()).orElseThrow().state() != HousingService.State.ACTIVE
                || services.ownership().available(owner,HousingService.MOVE_CREDIT) != credits
                || services.journal().find(failed).isPresent()) throw new IllegalStateException("A failed pack changed ownership or credit");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_PACK_FAILURE_PASS");
        }
        var packedOperation = plugin.getRelocation().packForPlayer(world,move.plot(),move.operation(),packGround,MIRA);
        boolean changeGround = "restore-changed-ground".equals(System.getenv("ETERNIA_NATIVE_CASE"));
        var marker = HexFixtures.centre(lattice, move.cells().cells().getLast(), 12);
        if ("restore-busy-ground".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var busy = plugin.getRelocation().prepareRestore(packedOperation, world, move.cells(), 0);
            var edits = new java.util.concurrent.atomic.AtomicInteger();
            try {
                plugin.getRelocation().commitPrepared(world, busy, ready -> {
                    if (!ChunkSectionBlockUtil.setBlock(world, marker.x, marker.y + edits.getAndIncrement(), marker.z,
                        BlockType.getAssetMap().getAsset("Rock_Stone_Brick"), 0)) throw new IllegalStateException("Could not change busy destination");
                    return plugin.getRelocation().applyRestoreCells(world, MIRA, Owner.player(MIRA), packedOperation, move.cells(), 0, HousingRules.Scope.PUBLIC, ready,null);
                });
                throw new IllegalStateException("Restore should have stopped while the ground kept changing");
            } catch (NativeRelocationCoordinator.GroundChanged expected) {
                var slot = plugin.getServices().housing().slot(move.plot()).orElseThrow();
                if (slot.state() != HousingService.State.PACKED || !packedOperation.equals(slot.operationId()))
                    throw new IllegalStateException("Stopping a busy restore lost custody", expected);
            }
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_RESTORE_BUSY_GROUND_PASS");
        }
        var prepared = plugin.getRelocation().prepareRestore(packedOperation, world, move.cells(), 0);
        // A second set down of the same packed home, started before the first finishes (the map closed and reopened).
        var twice = "restore-twice".equals(System.getenv("ETERNIA_NATIVE_CASE"))
            ? plugin.getRelocation().prepareRestore(packedOperation, world, move.cells(), 0) : null;
        if ("restore-changed-custody".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var services = plugin.getServices();
            var shelf = services.provenance().find(move.shelf()).orElseThrow();
            var snapshotFolder = NativePlacementTransactions.snapshots(plugin).files().resolve("probe").getParent();
            var beforeAttempt = operationFiles(snapshotFolder, packedOperation);
            var temporarilyPlaced = services.provenance().acknowledgeRestored(shelf.id(),shelf.revision(),move.plot());
            try {
                plugin.getRelocation().commitPrepared(world,prepared,ready -> plugin.getRelocation()
                    .applyRestoreCells(world,MIRA,Owner.player(MIRA),packedOperation,move.cells(),0,HousingRules.Scope.PUBLIC,ready,null));
                throw new AssertionError("A shelf that left packed custody was accepted");
            } catch (IllegalStateException expected) {
                if (!expected.getMessage().contains("Your packed items changed")
                    || services.housing().slot(move.plot()).orElseThrow().state()!=HousingService.State.PACKED
                    || services.journal().find(packedOperation).orElseThrow().state()!=com.hexvane.eterniamod.domain.JournalService.State.PACKED)
                    throw expected;
            }
            if (!beforeAttempt.equals(operationFiles(snapshotFolder, packedOperation)))
                throw new IllegalStateException("The refused restore left published destination snapshots behind");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_RESTORE_CHANGED_CUSTODY_PASS");
            services.provenance().acknowledgePacked(shelf.id(), temporarilyPlaced.revision(), shelf.snapshotRef());
            PropWork.world(world, () -> {
                if (!ChunkSectionBlockUtil.setBlock(world, marker.x, marker.y, marker.z,
                    BlockType.getAssetMap().getAsset("Rock_Stone_Brick"), 0))
                    throw new IllegalStateException("Could not change the destination before retry");
                return null;
            });
            prepared = plugin.getRelocation().prepareRestore(packedOperation, world, move.cells(), 0);
        }
        if ("restore-late-edit".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var brick = BlockType.getAssetMap().getAsset("Rock_Stone_Brick");
            try {
                plugin.getRelocation().commitPrepared(world,prepared,ready -> {
                    var reserve = plugin.getRelocation().applyRestoreCells(world,MIRA,Owner.player(MIRA),packedOperation,move.cells(),0,HousingRules.Scope.PUBLIC,ready,null);
                    return () -> {
                        PropWork.world(world, () -> {
                            if (!ChunkSectionBlockUtil.setBlock(world,marker.x,marker.y,marker.z,brick,0))
                                throw new AssertionError("Could not edit the restore site");
                            return null;
                        });
                        return reserve.get();
                    };
                });
                throw new AssertionError("Late terrain edit was overwritten");
            } catch (IllegalStateException expected) {
                var services = plugin.getServices();
                if (services.housing().slot(move.plot()).orElseThrow().state()!=HousingService.State.PACKED
                    || services.journal().find(packedOperation).orElseThrow().state()!=com.hexvane.eterniamod.domain.JournalService.State.PACKED
                    || !"PACKED".equals(services.provenance().find(move.shelf()).orElseThrow().state())
                    || !PropWork.world(world, () -> brick.equals(ChunkSectionBlockUtil.blockType(world,marker))
                        && EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(move.plot())==null))
                    throw expected;
            }
            // A set down cut off by a crash or an older version: its land blocks setup changes until it is ended, without a restart.
            var housing = plugin.getServices().housing();
            housing.reserveRestore(move.plot(),packedOperation,MIRA,HousingService.ClaimLocation.ofCells(world.getName(),move.cells(),HousingService.ClaimScope.PUBLIC,null,false));
            for (boolean marked : new boolean[]{false, true}) {
                if (marked) {
                    housing.reserveRestore(move.plot(),packedOperation,MIRA,HousingService.ClaimLocation.ofCells(world.getName(),move.cells(),HousingService.ClaimScope.PUBLIC,null,false));
                    NativePlacementTransactions.lock(plugin,packedOperation);
                }
                String refusal = PropWork.world(world, () -> {
                    try { com.hexvane.eterniamod.setup.InfrastructureSetup.claims(plugin,world); return ""; }
                    catch (RuntimeException blocked) { return blocked.getMessage(); }
                });
                if (!refusal.contains("/e admin packplots " + world.getName() + " confirm")) throw new AssertionError("Setup did not say what clears the stuck plot: " + refusal);
                if (plugin.getClaims().endStoppedSetDowns(world) != 1
                    || housing.slot(move.plot()).orElseThrow().state() != HousingService.State.PACKED
                    || plugin.getServices().journal().find(packedOperation).orElseThrow().state() != com.hexvane.eterniamod.domain.JournalService.State.PACKED)
                    throw new AssertionError("The stuck plot was not packed again");
                PropWork.world(world, () -> {
                    com.hexvane.eterniamod.setup.InfrastructureSetup.claims(plugin,world);
                    if (!brick.equals(ChunkSectionBlockUtil.blockType(world,marker))) throw new AssertionError("Something built on the land was removed");
                    return null;
                });
            }
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_RESTORE_LATE_EDIT_PASS");
            return;
        }
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        Runnable finish = plugin.getRelocation().commitPrepared(world, prepared, ready -> {
            int attempt = attempts.getAndIncrement();
            if (changeGround && attempt < 2 && !ChunkSectionBlockUtil.setBlock(world, marker.x, marker.y + attempt, marker.z,
                BlockType.getAssetMap().getAsset("Rock_Stone_Brick"), 0)) throw new IllegalStateException("Could not change destination ground");
            if (changeGround && attempt == 2) {
                var shelf = HexFixtures.centre(lattice, MANOR.get(2), 1);
                var section = ChunkSectionBlockUtil.sectionRefAt(world, shelf.x, shelf.y, shelf.z);
                world.getChunkStore().getStore().ensureAndGetComponent(section,
                    com.hypixel.hytale.server.core.universe.world.storage.ChunkStore.REGISTRY.getNonTickingComponentType());
            }
            var reserve = plugin.getRelocation().applyRestoreCells(world,MIRA,Owner.player(MIRA),packedOperation,move.cells(),0,HousingRules.Scope.PUBLIC,ready,null);
            if (!changeGround) return reserve;
            return () -> {
                // Model a second account holding storage while a world callback is due. It has its own thread: this one
                // may belong to the shared pool, and joining would then run the holder here and wait for itself.
                var holding = new CompletableFuture<Void>();
                var release = new CompletableFuture<Void>();
                var holder = CompletableFuture.runAsync(() -> plugin.getServices().store().transaction(tx -> {
                    holding.complete(null);
                    release.orTimeout(10,java.util.concurrent.TimeUnit.SECONDS).join();
                    return null;
                }), task -> Thread.ofPlatform().daemon().name("smoke-storage-holder").start(task));
                holding.orTimeout(10,java.util.concurrent.TimeUnit.SECONDS).join();
                var worker = Thread.currentThread();
                var heartbeat = CompletableFuture.runAsync(() -> {
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                    try {
                        while (java.util.Arrays.stream(worker.getStackTrace()).noneMatch(f ->
                            f.getClassName().endsWith(".BatchedStore") && f.getMethodName().equals("batch"))) {
                            if (System.nanoTime() > deadline) throw new AssertionError("Restore never waited on storage");
                            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
                        }
                        CompletableFuture.runAsync(() -> {
                            if (!world.isInThread()) throw new AssertionError("World heartbeat ran elsewhere");
                        },world).orTimeout(4,java.util.concurrent.TimeUnit.SECONDS).join();
                    } finally { release.complete(null); }
                }, task -> Thread.ofPlatform().daemon().name("smoke-heartbeat").start(task));
                try { return reserve.get(); }
                finally { release.complete(null); heartbeat.join(); holder.join(); }
            };
        });
        if ("restore-save-failure".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var files = NativePlacementTransactions.snapshots(plugin).files();
            java.nio.file.Files.createDirectory(files.resolve("baseline-"+move.plot()+".pointer.pending"));
            try {
                finish.run();
                throw new AssertionError("A failed baseline save reported a successful restore");
            } catch (IllegalStateException expected) {
                var services = plugin.getServices();
                if (!(expected.getCause() instanceof java.io.IOException)
                    || services.housing().slot(move.plot()).orElseThrow().state()!=HousingService.State.PACKED
                    || services.journal().find(packedOperation).orElseThrow().state()!=com.hexvane.eterniamod.domain.JournalService.State.PACKED
                    || !"PACKED".equals(services.provenance().find(move.shelf()).orElseThrow().state())
                    || PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(move.plot())!=null)) throw expected;
            }
            // The house went back into its packed copy: the ground is as it was, and the plot can be set down for real.
            java.nio.file.Files.delete(files.resolve("baseline-"+move.plot()+".pointer.pending"));
            var landing = prepared.bounds();
            var ground = PropWork.world(world, () -> NativePlacementTransactions.snapshots(plugin).capture(world, landing, com.hexvane.eterniamod.housing.relocation.ColumnMask.of(move.cells()), java.util.Set.of(), false, false)).getArray("blocks").toString();
            String original = prepared.captured().getArray("blocks").toString();
            if (!ground.equals(original)) throw new AssertionError("Part of the house was left in the world");
            var secondTry = plugin.getRelocation().prepareRestore(packedOperation, world, move.cells(), 0);
            plugin.getRelocation().commitPrepared(world, secondTry, ready -> plugin.getRelocation().applyRestoreCells(world,MIRA,
                Owner.player(MIRA),packedOperation,move.cells(),0,HousingRules.Scope.PUBLIC,ready,null)).run();
            if (plugin.getServices().housing().slot(move.plot()).orElseThrow().state()!=HousingService.State.ACTIVE) throw new AssertionError("The plot could not be placed again");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_RESTORE_SAVE_FAILURE_PASS");
            return;
        }
        finish.run();
        if (twice != null) {
            String second;
            try {
                plugin.getRelocation().commitPrepared(world, twice, ready -> plugin.getRelocation().applyRestoreCells(world,MIRA,
                    Owner.player(MIRA),packedOperation,move.cells(),0,HousingRules.Scope.PUBLIC,ready,null)).run();
                second = "accepted";
            } catch (RuntimeException failure) {
                var cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                second = cause.getClass().getSimpleName() + ": " + cause.getMessage();
            }
            if (second.equals("accepted")) throw new AssertionError("The same packed home was set down twice");
            plugin.getLogger().atInfo().log("ETERNIA_RESTORE_TWICE_PASS: the second attempt stopped (%s) and the first home stands", second);
        }
        NativeClaimCoordinator.loadGroundFor(world, move.cells().bounds()).join();
        PropWork.world(world, () -> { move.verify().run(); return null; });
        if (changeGround && attempts.get() < 3) throw new IllegalStateException("Both destination edits must trigger revalidation");
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var home = PropWork.world(world, () -> manager.getPlot(move.plot()));
        var pickup = NativePlacementTransactions.pickup(plugin, world, home, MIRA, move.shelf());
        // Pickup loads the shelf's chunks. The cabin is on another hex, and this fixture has no nearby players.
        NativeClaimCoordinator.loadGroundFor(world, move.cells().bounds()).join();
        PropWork.world(world, () -> {
            home.removeProp(move.shelf());
            manager.updatePlot(home);
            manager.saveIfDirty();
            var remaining = entityIds(world, home);
            if (!remaining.equals(move.houseEntities()))
                throw new IllegalStateException("Picking up the relocated shelf must leave the cabin furniture: expected "
                    + move.houseEntities() + ", found " + remaining);
            return null;
        });
        NativePlacementTransactions.complete(plugin, pickup);
        if ("restore-changed-custody".equals(System.getenv("ETERNIA_NATIVE_CASE")))
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_RESTORE_CUSTODY_RETRY_PASS");
        if (changeGround) {
            var baseline = NativeRelocationCoordinator.resetBaseline(plugin, move.plot());
            var origin = baseline.bounds().origin();
            long retained = baseline.document().getArray("blocks").stream().map(row -> row.asDocument()).filter(row ->
                row.getInt32("x").getValue() == marker.x - origin.x && (row.getInt32("y").getValue() == marker.y - origin.y || row.getInt32("y").getValue() == marker.y + 1 - origin.y)
                    && row.getInt32("z").getValue() == marker.z - origin.z && row.getString("name").getValue().equals("Rock_Stone_Brick")).count();
            if (retained != 2) throw new IllegalStateException("The durable baseline missed a change made after terrain preparation");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_RESTORE_CHANGED_GROUND_PASS");
        }
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_HEX_PASS: hex claims, masked baselines, pack beside an overlapping neighbour, destination list, same shape restore, grown baseline, second move, relocated shelf pickup, road strand check");
    }

    private static void cropOnNeighboringHex(EterniaModPlugin plugin, World world) {
        var services = plugin.getServices();
        var owner = Owner.player(MIRA);
        plugin.getRuntime().welcome(MIRA, "CropHexFixture");
        var house = MANOR.getFirst();
        var production = house.neighbor(0);
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var id = PropWork.world(world, () -> HexFixtures.claim(plugin, world, MIRA, List.of(house), HousingRules.Scope.PUBLIC, 0));
        var plot = addFreeProductionCell(plugin, world, manager, id, owner, production, HexClaimRules.Kind.PUBLIC);
        var farm = plugin.getPropCatalog().get("station_farmer");
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(farm.getPrefabPath());
        var sign = HexFixtures.centre(plot.getCells().lattice(), production, 2);
        var origin = farm.resolvePrefabAnchorWorld(sign, Rotation.None);
        var soil = new Vector3i(origin).add(-2, -1, -2);
        int before = PropWork.world(world, () -> {
            ChunkSectionBlockUtil.setBlockByKey(world, soil.x, soil.y, soil.z, "Soil_Grass", 0);
            if (!"Soil_Grass".equals(ChunkSectionBlockUtil.blockType(world, soil).getId()))
                throw new IllegalStateException("Could not prepare crop plot ground");
            var ground = new Vector3i(sign.x, sign.y - 2, sign.z);
            ChunkSectionBlockUtil.setBlockByKey(world,ground.x,ground.y,ground.z,"Soil_Grass",0);
            ChunkSectionBlockUtil.setBlockByKey(world,ground.x,ground.y + 1,ground.z,"Plant_Grass_Lush_Short",0);
            var aimed = com.hexvane.eterniamod.placement.BuildingPlacementAnchorUtil.pickAnchor(world,
                new com.hypixel.hytale.protocol.BlockPosition(ground.x,ground.y + 1,ground.z));
            if (!"Plant_Grass_Lush_Short".equals(ChunkSectionBlockUtil.blockType(world,ground.x,ground.y + 1,ground.z).getId())
                || !sign.equals(aimed)) throw new IllegalStateException("Crop kit moved above the grass blades");
            String refusal = PropPlacementValidator.geometry(world, plot, sign, Rotation.None, farm);
            if (refusal != null) throw new IllegalStateException("Neighboring production hex refused Crop Plot: " + refusal);
            return ChunkSectionBlockUtil.blockId(world, soil.x, soil.y, soil.z);
        });
        services.ownership().grant(new OwnershipService.GrantRequest("crop-hex", owner, "eternia:prop/station_farmer", OwnershipService.Kind.QUANTITY, 1, null));
        PropWork.world(world, () -> PropPlacementCommit.placeOnPlot(plugin, world, manager, plot, plot.snapshot(), MIRA,
            farm, origin, Rotation.None, buffer, owner, null, () -> {})).join();
        var placed = PropWork.world(world, () -> {
            if (!"Eternia_Station_Soil".equals(ChunkSectionBlockUtil.blockType(world, soil).getId()))
                throw new IllegalStateException("Crop soil did not replace the surface grass block");
            var refusal = PropPlacementValidator.geometry(world, plot, sign, Rotation.None, farm);
            if (!"stationAlready:1".equals(refusal)) throw new IllegalStateException("Expected the personal profession limit, got " + refusal);
            return plot.getProps().getFirst();
        });
        var mine = plugin.getPropCatalog().get("station_miner");
        var mineSign = PropWork.world(world, () -> {
            var houseSign = HexFixtures.centre(plot.getCells().lattice(), house, 2);
            var houseResult = PropPlacementValidator.geometry(world, plot, houseSign, Rotation.None, mine);
            if (!"stationNeedsProduction".equals(houseResult)) throw new IllegalStateException("House hex accepted a mine or returned the wrong reason: " + houseResult);
            for (int dx : new int[]{12, -12, 10, -10}) {
                var trial = new Vector3i(sign).add(dx,0,0);
                if (PropPlacementValidator.geometry(world, plot, trial, Rotation.None, mine) == null) return trial;
            }
            throw new IllegalStateException("No room found for the second profession on the production hex");
        });
        var mineOrigin = mine.resolvePrefabAnchorWorld(mineSign, Rotation.None);
        var mineBuffer = PrefabResolveUtil.resolvePrefabBuffer(com.hexvane.eterniamod.production.StationPlacement.prefab(mine,mineOrigin.y));
        services.ownership().grant(new OwnershipService.GrantRequest("mine-hex", owner, "eternia:prop/station_miner", OwnershipService.Kind.QUANTITY, 1, null));
        PropWork.world(world, () -> PropPlacementCommit.placeOnPlot(plugin, world, manager, plot, plot.snapshot(), MIRA,
            mine, mineOrigin, Rotation.None, mineBuffer, owner, null, () -> {})).join();
        PropWork.world(world, () -> {
            var full = PropPlacementValidator.geometry(world, plot, sign, Rotation.None, farm);
            if (!"hexGeneratorsFull:2".equals(full)) throw new IllegalStateException("Expected the two station hex limit, got " + full);
            return null;
        });
        PropWork.world(world, () -> PropPackageCommit.packOnPlot(plugin, world, manager, plot, plot.snapshot(), MIRA,
            placed, () -> {}, custody -> false)).join();
        if (PropWork.world(world, () -> ChunkSectionBlockUtil.blockId(world, soil.x, soil.y, soil.z)) != before)
            throw new IllegalStateException("Packing the Crop Plot did not restore the surface grass block");
        PropWork.world(world, () -> {
            String refusal = PropPlacementValidator.geometry(world, plot, sign, Rotation.None, farm);
            if (refusal != null || plot.getProps().size() != 1 || !mine.getId().equals(plot.getProps().getFirst().getPropId()))
                throw new IllegalStateException("Packing did not free exactly the crop station slot: " + refusal);
            return null;
        });
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_STATION_LIMITS_PASS");
        // Stations that are coming soon cannot be placed, so their checks wait until they open.
        if (com.hexvane.eterniamod.production.Professions.offered("fisher")) verifyFishingPonds(plugin, world, manager, plot, sign);
        if (com.hexvane.eterniamod.production.Professions.offered("lumberjack")) verifyLumberYard(plugin, world, manager, plot, sign);
        houseOnTheBorder(plugin, world, manager, plot, house);
    }

    /** A house stands flat against its plot's border and is refused one block further, then really gets built there. */
    private static void houseOnTheBorder(EterniaModPlugin plugin, World world, com.hexvane.eterniamod.hub.HubPlotManager manager, HubPlotRecord plot, HexCoord cell) {
        var cottage = plugin.getBuildingCatalog().get("garden_cottage");
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(cottage.getPrefabPath());
        var box = plot.getCells().lattice().bounds(cell);
        var sign = HexFixtures.centre(plot.getCells().lattice(), cell, 2);
        var centred = com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(cottage.resolvePrefabAnchorWorld(sign, Rotation.None), Rotation.None, buffer);
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("border-house", Owner.player(MIRA), "eternia:house/garden_cottage", OwnershipService.Kind.UNLOCK, 1, null));
        boolean west = !plot.getCells().contains(cell.neighbor(3));
        // A public road runs along the outside of that border.
        var infra = plugin.getInfrastructure();
        var plan = infra.world(world.getName()).orElseThrow();
        var areas = new java.util.TreeMap<>(plan.areas());
        areas.put("border-road", new com.hexvane.eterniamod.housing.HousingInfrastructure.Area(com.hexvane.eterniamod.housing.HousingInfrastructure.AreaKind.ROAD,
            new com.hexvane.eterniamod.housing.PlotRect(west ? box.x() - 2 : box.endX(), sign.z - 12, 2, 24)));
        try { infra.saveWorld(infra.snapshot().revision(), world.getName(), plan.withAreas(areas)); }
        catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
        var edge = new Vector3i(sign).add(west ? box.x() - centred.getMinX() : box.endX() - 1 - centred.getMaxX(), 0, 0);
        PropWork.world(world, () -> {
            String refusal = com.hexvane.eterniamod.placement.BuildingPlacementValidator.preview(world, manager, plot, MIRA, edge, Rotation.None, cottage, plugin);
            if (refusal != null) throw new IllegalStateException("A house on the border was refused: " + refusal);
            String over = com.hexvane.eterniamod.placement.BuildingPlacementValidator.preview(world, manager, plot, MIRA, new Vector3i(edge).add(west ? -1 : 1, 0, 0), Rotation.None, cottage, plugin);
            if (!"outsidePlot".equals(over)) throw new IllegalStateException("A house over the border was not refused: " + over);
            try { NativeGuildSmoke.placeHouse(plugin, world, plot, MIRA, "garden_cottage", cottage.resolvePrefabAnchorWorld(edge, Rotation.None)); }
            catch (Exception failure) { throw new IllegalStateException("Could not build a house on the border", failure); }
            int x = west ? box.x() : box.endX() - 1, blocks = 0;
            for (int z = box.z(); z < box.endZ(); z++) for (int y = edge.y - 2; y < edge.y + 14; y++) if (ChunkSectionBlockUtil.blockId(world, x, y, z) != 0) blocks++;
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_BORDER_HOUSE_PASS: house built on the border beside a road, %d blocks in the last column", blocks);
            return null;
        });
    }

    private static void verifyLumberYard(EterniaModPlugin plugin, World world,
            com.hexvane.eterniamod.hub.HubPlotManager manager, HubPlotRecord plot, Vector3i sign) {
        var yard = plugin.getPropCatalog().get("station_lumberjack");
        var owner = Owner.player(MIRA);
        var content = "eternia:prop/station_lumberjack";
        if (!plugin.getServices().starters().free().contains(content)) throw new AssertionError("Lumber Yard missing from starters");
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("yard-fixture",owner,content,OwnershipService.Kind.QUANTITY,1,null));
        var yaw = Rotation.Ninety;
        var origin = yard.resolvePrefabAnchorWorld(sign,yaw);
        var bounds = new NativeSnapshotStore.Bounds(origin.x-3,origin.y-1,origin.z-3,origin.x+4,origin.y+6,origin.z+4);
        var snapshots = NativePlacementTransactions.snapshots(plugin);
        var before = PlotTerraformer.readWhenReady(world, () -> snapshots.capture(world,bounds,Set.of(),false,false));
        var id = PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),MIRA,
            yard,origin,yaw,PrefabResolveUtil.resolvePrefabBuffer(yard.getPrefabPath()),owner,null,() -> {
                var refusal = PropPlacementValidator.geometry(world,plot,sign,yaw,yard);
                if (refusal != null) throw new AssertionError("Lumber Yard placement refused: " + refusal);
            }).join();
        PropWork.world(world, () -> ProductionRuntime.placed(plugin,world,plot,id,yard,null)).join();
        var runtime = ProductionRuntime.get();
        var station = runtime.stationsOf(plot.getPlotId()).stream().filter(s -> id.equals(s.id())).findFirst().orElseThrow();
        for (int tier = 2; tier <= 8; tier++) {
            synchronized (station) { station.progress().level = runtime.rules().milestones()[tier - 2]; }
            if (!PropWork.world(world, () -> runtime.showTier(world, station, MIRA)).join() || station.row.tierShown != tier)
                throw new AssertionError("Lumber Yard failed to reach tier " + tier);
        }
        var prop = PropWork.world(world, () -> {
            var trim = new Vector3i(-3, 5, -3);
            com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(yaw).rotate(trim);
            if (!"Rock_Gold_Brick".equals(ChunkSectionBlockUtil.blockType(world, trim.add(origin)).getId()))
                throw new AssertionError("Final Lumber Yard trim missing after rotated upgrade");
            var stump = ChunkSectionBlockUtil.blockType(world,origin);
            if (!"eternia_production.hint.chop".equals(stump.getInteractionHint())) throw new AssertionError("Missing chopping prompt");
            if (runtime.work(station) <= 0) throw new AssertionError("Chopping did not pay out");
            return plot.getProps().stream().filter(p -> id.equals(p.getInstanceId())).findFirst().orElseThrow();
        });
        PropPackageCommit.packOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),MIRA,prop,() -> {},custody -> false).join();
        var after = PlotTerraformer.readWhenReady(world, () -> snapshots.capture(world,bounds,Set.of(),false,false));
        if (!before.equals(after)) throw new AssertionError("Packing the Lumber Yard did not restore its ground");
        plugin.getLogger().atInfo().log("ETERNIA_LUMBER_PLACE_WORK_PACK_PASS");
    }

    private static void verifyFishingPonds(EterniaModPlugin plugin, World world,
            com.hexvane.eterniamod.hub.HubPlotManager manager, HubPlotRecord plot, Vector3i cropSign) {
        var pond = plugin.getPropCatalog().get("station_fisher");
        var snapshots = NativePlacementTransactions.snapshots(plugin);
        var owner = Owner.player(MIRA);
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("pond-fixture", owner,
            "eternia:prop/station_fisher", OwnershipService.Kind.QUANTITY, 2, null));
        for (int height : List.of(1, 2)) {
            var yaw = Rotation.Ninety;
            var sign = new Vector3i(cropSign);
            sign.y = height + com.hexvane.eterniamod.EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR;
            var origin = pond.resolvePrefabAnchorWorld(sign, yaw);
            var path = com.hexvane.eterniamod.production.StationPlacement.prefab(pond, origin.y);
            if (path.contains("_Shallow") != (height == 1)) throw new AssertionError("Unexpected pond for " + origin);
            var buffer = PrefabResolveUtil.resolvePrefabBuffer(path);
            var bounds = new NativeSnapshotStore.Bounds(origin.x-4,0,origin.z-4,origin.x+5,height+5,origin.z+5);
            var before = PlotTerraformer.readWhenReady(world, () -> snapshots.capture(world,bounds,Set.of(),false,false));
            var placed = PropPlacementCommit.placeOnPlot(plugin, world, manager, plot, PropWork.world(world, plot::snapshot),
                MIRA, pond, origin, yaw, buffer, owner, null, () -> {
                    var refusal = PropPlacementValidator.geometry(world,plot,sign,yaw,pond);
                    if (refusal != null) throw new AssertionError("Fishing Pond placement refused: " + refusal);
                }).join();
            var runtime = ProductionRuntime.get();
            PropWork.world(world, () -> ProductionRuntime.placed(plugin,world,plot,placed,pond,null)).join();
            var station = runtime.stationsOf(plot.getPlotId()).stream().filter(s -> placed.equals(s.id())).findFirst().orElseThrow();
            for (int tier = 2; tier <= 8; tier++) {
                synchronized (station) { station.progress().level = runtime.rules().milestones()[tier - 2]; }
                if (!PropWork.world(world, () -> runtime.showTier(world,station,MIRA)).join() || station.row.tierShown != tier)
                    throw new AssertionError("Fishing Pond failed to reach tier " + tier + " at height " + height);
            }
            var prop = PlotTerraformer.readWhenReady(world, () -> {
                var trayOffset = new Vector3i(1, height == 1 ? 1 : 0, 0);
                com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(yaw).rotate(trayOffset);
                var tray = ChunkSectionBlockUtil.blockType(world, trayOffset.add(origin));
                if (!"eternia_production.hint.fish".equals(tray.getInteractionHint())
                    || !tray.getInteractions().containsKey(com.hypixel.hytale.protocol.InteractionType.Use))
                    throw new AssertionError("Fishing bait tray lost its prompt or Use action: " + tray.getId());
                var ground = snapshots.capture(world,bounds,Set.of(),false,false);
                var fluids = ground.getArray("fluids");
                if (fluids.size() != 16 || fluids.stream().anyMatch(cell ->
                    !"Water_Source".equals(cell.asDocument().getString("name").getValue())))
                    throw new AssertionError("Expected 16 pond water sources: " + fluids);
                return plot.getProps().stream().filter(p -> placed.equals(p.getInstanceId())).findFirst().orElseThrow();
            });
            PropPackageCommit.packOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),
                MIRA,prop,() -> {},custody -> false).join();
            var restored = PlotTerraformer.readWhenReady(world, () -> snapshots.capture(world,bounds,Set.of(),false,false));
            if (!before.equals(restored)) throw new AssertionError("Packing did not restore the terrain and fluids for " + path);
        }
        plugin.getLogger().atInfo().log("ETERNIA_FISHING_POND_PLACE_PACK_PASS");
    }

    private static HubPlotRecord addFreeProductionCell(EterniaModPlugin plugin, World world, com.hexvane.eterniamod.hub.HubPlotManager manager,
            UUID id, Owner owner, HexCoord production, HexClaimRules.Kind kind) {
        var services = plugin.getServices();
        var operation = UUID.randomUUID();
        var context = PropWork.world(world, () -> HexLand.context(plugin, world).orElseThrow());
        var roles = PropWork.world(world, () -> HexRoles.of(plugin, manager.getPlot(id)).withAddedCell(production, PlotRoles.Role.PRODUCTION).text());
        services.ownership().grant(new OwnershipService.GrantRequest("smoke-hex:" + operation, owner, com.hexvane.eterniamod.domain.RankRewards.PRODUCTION_HEX,
            OwnershipService.Kind.QUANTITY, 1, null));
        var out = services.housing().placeHex(new HousingService.HexChange(owner, id, production, services.housing().slot(id).orElseThrow().revision(),
            operation, MIRA, true, roles), kind, context);
        if (!out.ok()) throw new IllegalStateException(out.result().message());
        ProductionRuntime.get().saveExpansionRoles(id, roles).join();
        var plot = PropWork.world(world, () -> {
            var record = manager.getPlot(id);
            record.setFootprint(record.getFootprint().withCells(out.cells()));
            // Whole plot relocation is tested separately. This fixture exercises station placement and pickup.
            manager.updatePlot(record);
            manager.saveIfDirty();
            return record;
        });
        services.housing().completeExpansion(id, operation);
        return plot;
    }

    private static void guildStationLimits(EterniaModPlugin plugin, World world) {
        var services = plugin.getServices();
        plugin.getRuntime().welcome(MIRA, "EstateLeader");
        var guild = services.guilds().create(MIRA, "Station Keepers", "station-keepers");
        for (var name : List.of("EstateSmith", "EstateFarmer")) {
            var member = UUID.randomUUID();
            plugin.getRuntime().welcome(member, name);
            services.guilds().acceptInvite(member, services.guilds().invite(MIRA, member));
        }
        var owner = Owner.guild(guild.id());
        var anchor = new HexCoord(2,1);
        var shape = com.hexvane.eterniamod.hexplots.HexPlotSettings.current().startShape(HexClaimRules.Kind.GUILD_ESTATE, false);
        var cells = shape.cells().stream().map(anchor::plus).toList();
        var first = new HexCoord(4,1);
        var second = first.neighbor(0);
        var all = new ArrayList<>(cells);
        all.add(first);
        all.add(second);
        NativeClaimCoordinator.loadGroundFor(world, HexFixtures.lattice().bounds(all)).join();
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var id = PropWork.world(world, () -> HexFixtures.claim(plugin, world, MIRA, cells, HousingRules.Scope.GUILD_ROOT, 0));
        addFreeProductionCell(plugin, world, manager, id, owner, first, HexClaimRules.Kind.GUILD_ESTATE);
        var plot = addFreeProductionCell(plugin, world, manager, id, owner, second, HexClaimRules.Kind.GUILD_ESTATE);
        var farm = plugin.getPropCatalog().get("station_farmer");
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(farm.getPrefabPath());
        services.ownership().grant(new OwnershipService.GrantRequest("guild-farms",owner,"eternia:prop/station_farmer", OwnershipService.Kind.QUANTITY,2,null));
        var instances = new ArrayList<UUID>();
        for (var cell : List.of(first,second)) {
            var sign = HexFixtures.centre(plot.getCells().lattice(),cell,2);
            instances.add(PropWork.world(world, () -> {
                String refusal = PropPlacementValidator.validate(world,plot,MIRA,sign,Rotation.None,farm);
                if (refusal != null) throw new IllegalStateException("Guild farm placement refused: " + refusal);
                return PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,plot.snapshot(),MIRA,farm,
                    farm.resolvePrefabAnchorWorld(sign,Rotation.None),Rotation.None,buffer,owner,null,() -> {});
            }).join());
        }
        var sign = HexFixtures.centre(plot.getCells().lattice(),first,2);
        PropWork.world(world, () -> {
            String refusal = PropPlacementValidator.validate(world,plot,MIRA,sign,Rotation.None,farm);
            if (!"stationAlready:2".equals(refusal)) throw new IllegalStateException("Expected guild profession limit across hexagons, got " + refusal);
            var placed = plot.getProps().stream().filter(prop -> instances.getFirst().equals(prop.getInstanceId())).findFirst().orElseThrow();
            return PropPackageCommit.packOnPlot(plugin,world,manager,plot,plot.snapshot(),MIRA,placed,() -> {}, custody -> false);
        }).join();
        PropWork.world(world, () -> {
            if (PropPlacementValidator.validate(world,plot,MIRA,sign,Rotation.None,farm) != null || plot.getProps().size() != 1
                || !instances.getLast().equals(plot.getProps().getFirst().getInstanceId()))
                throw new IllegalStateException("Packing did not free the guild profession slot or changed the other station");
            return null;
        });
        for (var instance : instances) if (!services.provenance().find(instance).orElseThrow().owner().equals(owner))
            throw new IllegalStateException("Guild station lost guild ownership");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_GUILD_STATION_LIMITS_PASS");
    }

    /**
     * A guild home swaps a house hexagon with the production hexagon that holds a farm: the farm is packed back to the
     * guild, the two kinds trade places in memory and in storage, a farm may stand on the new production hexagon and
     * not on the new house one, and someone outside the guild is refused.
     */
    private static void hexSwap(EterniaModPlugin plugin, World world) {
        var services = plugin.getServices();
        plugin.getRuntime().welcome(MIRA, "SwapLeader");
        var guild = services.guilds().create(MIRA, "Hex Swappers", "hex-swappers");
        for (var name : List.of("SwapSmith", "SwapFarmer")) {
            var member = UUID.randomUUID();
            plugin.getRuntime().welcome(member, name);
            services.guilds().acceptInvite(member, services.guilds().invite(MIRA, member));
        }
        var owner = Owner.guild(guild.id());
        var anchor = new HexCoord(2,1);
        var shape = com.hexvane.eterniamod.hexplots.HexPlotSettings.current().startShape(HexClaimRules.Kind.GUILD_ESTATE, false);
        var cells = shape.cells().stream().map(anchor::plus).toList();
        var first = new HexCoord(4,1);
        var second = first.neighbor(0);
        var all = new ArrayList<>(cells);
        all.add(first);
        all.add(second);
        NativeClaimCoordinator.loadGroundFor(world, HexFixtures.lattice().bounds(all)).join();
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var id = PropWork.world(world, () -> HexFixtures.claim(plugin, world, MIRA, cells, HousingRules.Scope.GUILD_ROOT, 0));
        addFreeProductionCell(plugin, world, manager, id, owner, first, HexClaimRules.Kind.GUILD_ESTATE);
        var plot = addFreeProductionCell(plugin, world, manager, id, owner, second, HexClaimRules.Kind.GUILD_ESTATE);
        var farm = plugin.getPropCatalog().get("station_farmer");
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(farm.getPrefabPath());
        services.ownership().grant(new OwnershipService.GrantRequest("swap-farms",owner,"eternia:prop/station_farmer", OwnershipService.Kind.QUANTITY,2,null));
        var lattice = plot.getCells().lattice();
        var farmSign = HexFixtures.centre(lattice,first,2);
        UUID farmId = PropWork.world(world, () -> {
            String refusal = PropPlacementValidator.validate(world,plot,MIRA,farmSign,Rotation.None,farm);
            if (refusal != null) throw new IllegalStateException("Farm placement refused: " + refusal);
            return PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,plot.snapshot(),MIRA,farm,
                farm.resolvePrefabAnchorWorld(farmSign,Rotation.None),Rotation.None,buffer,owner,null,() -> {});
        }).join();
        services.ownership().grant(new OwnershipService.GrantRequest("swap-house-hex", owner, com.hexvane.eterniamod.domain.RankRewards.HOUSE_HEX, OwnershipService.Kind.QUANTITY, 1, null));
        var before = services.hexes().count(owner);
        var claims = plugin.getClaims();
        if (claims.changeHex(world, UUID.randomUUID(), id, first, false).orTimeout(30, java.util.concurrent.TimeUnit.SECONDS).join().ok())
            throw new IllegalStateException("A stranger changed a guild home's hexagon");
        var swapped = claims.changeHex(world, MIRA, id, first, false).orTimeout(30, java.util.concurrent.TimeUnit.SECONDS).join();
        if (!swapped.ok()) throw new IllegalStateException("The farm's hexagon did not change: " + swapped.playerMessage());
        HexCoord house = PropWork.world(world, () -> {
            var roles = HexRoles.of(plugin, plot);
            for (var cell : plot.getCells().cells()) if (!cell.equals(first) && roles.of(cell) == PlotRoles.Role.HOUSE && roles.canChange(cell, HexRoles.maxHouse(plot)) == null) return cell;
            throw new IllegalStateException("No house hexagon may become production");
        });
        var back = claims.changeHex(world, MIRA, id, house, false).orTimeout(30, java.util.concurrent.TimeUnit.SECONDS).join();
        if (!back.ok()) throw new IllegalStateException("The house hexagon did not change: " + back.playerMessage());
        if (!services.hexes().count(owner).equals(before)) throw new IllegalStateException("Two opposite swaps changed the counts: " + services.hexes().count(owner));
        int cellsBefore = plot.getCells().size();
        var up = claims.changeHex(world, MIRA, id, second, true).orTimeout(30, java.util.concurrent.TimeUnit.SECONDS).join();
        if (!up.ok()) throw new IllegalStateException("The hexagon was not picked up: " + up.playerMessage());
        if (services.hexes().count(owner).production() != before.production() + 1 || PropWork.world(world, () -> plot.getCells().contains(second) || plot.getCells().size() != cellsBefore - 1)
                || services.journal().hasHousingLockNow(owner))
            throw new IllegalStateException("The picked up hexagon was not given back cleanly");
        var farmRecord = services.provenance().find(farmId).orElseThrow();
        if ("PLACED".equals(farmRecord.state()) || !farmRecord.owner().equals(owner))
            throw new IllegalStateException("The farm was not packed back to the guild: " + farmRecord.state());
        PropWork.world(world, () -> {
            var roles = com.hexvane.eterniamod.production.HexRoles.of(plugin, plot);
            if (roles.of(first) != com.hexvane.eterniamod.production.PlotRoles.Role.HOUSE || roles.of(house) != com.hexvane.eterniamod.production.PlotRoles.Role.PRODUCTION)
                throw new IllegalStateException("The kinds did not swap");
            if (plot.getProps().stream().anyMatch(p -> farmId.equals(p.getInstanceId()))) throw new IllegalStateException("The farm still stands");
            String onHouse = PropPlacementValidator.validate(world,plot,MIRA,farmSign,Rotation.None,farm);
            if (!"stationNeedsProduction".equals(onHouse)) throw new IllegalStateException("A farm may stand on the new house hexagon: " + onHouse);
            String onProduction = PropPlacementValidator.validate(world,plot,MIRA,HexFixtures.centre(lattice,house,2),Rotation.None,farm);
            if (onProduction != null && !onProduction.startsWith("hex")) throw new IllegalStateException("The new production hexagon refused a farm: " + onProduction);
            var preview = com.hexvane.eterniamod.production.HexRoles.packedPreview(id, plot.getCells(), plot.getCells(), true);
            if (!preview.equals(roles.all())) throw new IllegalStateException("The packed preview does not match the plot's kinds");
            if (!com.hexvane.eterniamod.production.HexRoles.packedPreview(UUID.randomUUID(), plot.getCells(), plot.getCells(), true).isEmpty()
                    || com.hexvane.eterniamod.production.ProductionRuntime.get().existingPlot(UUID.randomUUID()) != null)
                throw new IllegalStateException("The preview made a record for an unknown plot");
            return null;
        });
        // What a restart would load.
        var stored = new com.hexvane.eterniamod.production.ProductionStore(services.store()).plots().stream()
            .filter(row -> id.equals(row.id)).findFirst().orElseThrow();
        var reloaded = com.hexvane.eterniamod.production.PlotRoles.resolve(plot.getCells(), stored.plot.roles, Set.of(), Map.of(),
            com.hexvane.eterniamod.production.HexRoles.maxProduction(plot));
        if (reloaded.of(first) != com.hexvane.eterniamod.production.PlotRoles.Role.HOUSE || reloaded.of(house) != com.hexvane.eterniamod.production.PlotRoles.Role.PRODUCTION)
            throw new IllegalStateException("The swapped kinds were not saved: " + stored.plot.roles);
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_HEX_SWAP_PASS");
    }

    private static Set<String> operationFiles(java.nio.file.Path folder, UUID operation) throws java.io.IOException {
        try (var paths = java.nio.file.Files.list(folder)) {
            return paths.map(path -> path.getFileName().toString()).filter(name -> name.startsWith(operation.toString()))
                .collect(java.util.stream.Collectors.toSet());
        }
    }

    /** Plots left partway by a crash, each cleared by the staff command alone, with nothing lost and no restart. */
    private static void stuckPlots(EterniaModPlugin plugin, World world, com.hexvane.eterniamod.hexplots.HexLattice lattice, ReturnMove move) throws Exception {
        var services = plugin.getServices();
        var housing = services.housing();
        var relocation = plugin.getRelocation();
        var commands = com.hypixel.hytale.server.core.command.system.CommandManager.get();
        String command = "e admin packplots " + WORLD + " confirm";
        var home = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(move.plot()).snapshot());
        var house = new Vector3i(home.getBuilding().getAnchorX(), home.getBuilding().getAnchorY(), home.getBuilding().getAnchorZ());
        int blocks = PropWork.world(world, () -> houseBlocks(world, house));

        // 0. Held land stays in memory with nobody near it, while land that was only loaded goes away.
        var held = new com.hexvane.eterniamod.housing.PlotRect(6400, 6400, 64, 64);
        var loose = new com.hexvane.eterniamod.housing.PlotRect(9600, 9600, 32, 32);
        var lease = com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator.holdPlotChunks(world, held,
            new com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.Bounds(6400, 64, 6400, 6464, 192, 6464));
        try {
            CompletableFuture.supplyAsync(() -> com.hexvane.eterniamod.housing.NativeClaimCoordinator.loadSections(world, loose, 64, 192), world)
                .thenCompose(loaded -> loaded).join();
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
            while (PropWork.world(world, () -> ChunkSectionBlockUtil.sectionRefAt(world, 9610, 100, 9610) != null)) {
                if (System.nanoTime() > until) throw new AssertionError("Loose land never unloaded, so this proves nothing");
                Thread.sleep(250);
            }
            Thread.sleep(2000);
            PropWork.world(world, () -> {
                for (int x = 6400; x < 6464; x += 32) for (int z = 6400; z < 6464; z += 32) for (int y = 64; y < 192; y += 32)
                    if (ChunkSectionBlockUtil.sectionRefAt(world, x, y, z) == null) throw new AssertionError("Held land unloaded at " + x + ", " + y + ", " + z);
                return null;
            });
        } finally { lease.release(); }
        plugin.getLogger().atInfo().log("ETERNIA_HELD_LAND_PASS");

        // 1. A pack that stopped before anything was saved.
        housing.beginRelocation(move.plot(), UUID.randomUUID(), true);
        blocked(plugin, world);
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, command).join();
        packed(plugin, world, move.plot());
        var saved = services.journal().find(housing.slot(move.plot()).orElseThrow().operationId()).orElseThrow();

        // 2. Being placed, cut off after its land was reserved.
        housing.reserveRestore(move.plot(), saved.id(), MIRA, HousingService.ClaimLocation.ofCells(WORLD, home.getCells(), HousingService.ClaimScope.PUBLIC, null, false));
        blocked(plugin, world);
        // Staff may already have turned housing off by editing the setup file and reloading it.
        var infrastructure = plugin.getInfrastructure();
        var before = infrastructure.world(WORLD).orElseThrow();
        infrastructure.saveWorld(infrastructure.snapshot().revision(), WORLD, before.withRole("hub", true));
        var file = plugin.getDataDirectory().resolve("housing-infrastructure.json");
        var json = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonObject();
        json.getAsJsonObject("worlds").getAsJsonObject(WORLD).addProperty("housingEnabled", false);
        java.nio.file.Files.writeString(file, json.toString());
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, "e admin reload-infrastructure").join();
        if (infrastructure.isHousing(WORLD) || !infrastructure.world(WORLD).orElseThrow().role().equals("hub")
            || housing.slot(move.plot()).orElseThrow().state() != HousingService.State.RESTORING) throw new AssertionError("The reload did not make the world a plain Hub");
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, command).join();
        packed(plugin, world, move.plot());
        infrastructure.saveWorld(infrastructure.snapshot().revision(), WORLD, before);

        // 3. A pack cut off while it was clearing the land: part of the house is already gone.
        var ready = relocation.prepareRestore(saved.id(), world, home.getCells(), 0);
        relocation.commitPrepared(world, ready, now -> {
            var reserve = relocation.applyRestoreCells(world,MIRA,Owner.player(MIRA),saved.id(),home.getCells(),0,HousingRules.Scope.PUBLIC,now,null);
            return () -> { reserve.get().run(); return null; };
        });
        if (PropWork.world(world, () -> houseBlocks(world, house)) != blocks) throw new AssertionError("The home was not placed whole after being stuck twice");
        UUID half = UUID.randomUUID();
        housing.beginRelocation(move.plot(), half, true);
        services.journal().attachVerifiedSnapshot(half, services.journal().find(half).orElseThrow().revision(), saved.snapshotRef(), saved.snapshotHash());
        NativePlacementTransactions.lock(plugin, half);
        PropWork.world(world, () -> {
            for (int x = -4; x <= 0; x++) for (int z = -4; z <= 4; z++) for (int y = 1; y <= 8; y++)
                ChunkSectionBlockUtil.setBlock(world, house.x + x, house.y + y, house.z + z, BlockType.EMPTY, 0);
            if (houseBlocks(world, house) >= blocks) throw new AssertionError("The test did not break the house");
            return null;
        });
        blocked(plugin, world);
        if (!plugin.getClaims().settle(world, housing.property(move.plot()).orElseThrow()) || PropWork.world(world, () -> houseBlocks(world, house)) != blocks)
            throw new AssertionError("The half packed home did not come back whole");

        // 4. A paid claim whose plot never reached the world.
        services.guilds().create(MIRA, "Stuck Crew", "stuck-crew");
        for (String name : List.of("StuckTesterOne", "StuckTesterTwo")) {
            UUID member = UUID.randomUUID();
            plugin.getRuntime().welcome(member,name);
            services.guilds().acceptInvite(member,services.guilds().invite(MIRA,member));
        }
        var anchor = new HexCoord(2,1);
        var cells = com.hexvane.eterniamod.hexplots.HexPlotSettings.current().startShape(HexClaimRules.Kind.GUILD_ESTATE,false).cells().stream().map(anchor::plus).toList();
        NativeClaimCoordinator.loadGroundFor(world,lattice.bounds(cells)).join();
        var probe = new HubPlotRecord(UUID.randomUUID(), WORLD, com.hexvane.eterniamod.hub.HubPlotFootprint.forCells(PlotCells.of(lattice, cells), 0), null);
        var estate = com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> {
            NativeRelocationCoordinator.readBaseline(plugin, world, probe);   // waits for a save of this land to finish
            return HexFixtures.claim(plugin,world,MIRA,cells,HousingRules.Scope.GUILD_ROOT,0);
        });
        String operation = housing.slot(estate).orElseThrow().operationId().toString();
        services.store().transaction(tx -> {
            for (var row : List.of(tx.find("housing_slot", estate.toString()).orElseThrow(), tx.find("operation", operation).orElseThrow())) {
                var data = new java.util.HashMap<>(row.fields());
                data.put("state", row.namespace().equals("operation") ? "PREPARED" : "CLAIMING");
                tx.save(row.namespace(), row.key(), row.revision(), data);
            }
            return null;
        });
        PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).removePlot(estate));
        blocked(plugin, world);
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, command).join();
        packed(plugin, world, estate);
        packed(plugin, world, move.plot());
        if (!services.journal().unfinished().stream().allMatch(op -> op.state() == com.hexvane.eterniamod.domain.JournalService.State.PACKED))
            throw new AssertionError("Unfinished work was left behind: " + services.journal().unfinished());
        PropWork.world(world, () -> com.hexvane.eterniamod.setup.InfrastructureSetup.claims(plugin, world));
        plugin.getLogger().atInfo().log("ETERNIA_STUCK_PLOTS_PASS");
    }
    private static void blocked(EterniaModPlugin plugin, World world) {
        String refusal = PropWork.world(world, () -> {
            try { com.hexvane.eterniamod.setup.InfrastructureSetup.claims(plugin, world); return ""; }
            catch (RuntimeException reason) { return reason.getMessage(); }
        });
        if (!refusal.contains("/e admin packplots " + WORLD + " confirm")) throw new AssertionError("Setup did not say what clears the plot: " + refusal);
        plugin.getLogger().atInfo().log("Setup says: %s", refusal);
    }
    private static void packed(EterniaModPlugin plugin, World world, UUID plot) {
        var slot = plugin.getServices().housing().slot(plot).orElseThrow();
        if (slot.state() != HousingService.State.PACKED || PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(plot) != null))
            throw new AssertionError("The command did not clear the stuck plot: " + slot);
    }

    private record ReturnMove(UUID operation, PlotCells cells, UUID plot, UUID shelf, Set<UUID> houseEntities, Runnable verify) {}

    private static void ageFixtureRecord(com.hexvane.eterniamod.domain.EterniaServices services,
            String table, String key, String field, java.time.Instant value) {
        services.store().transaction(tx -> {
            var row = tx.find(table, key).orElseThrow();
            var fields = new java.util.HashMap<>(row.fields());
            fields.put(field, value.toString());
            return tx.save(table, key, row.revision(), fields);
        });
    }

    private static ReturnMove exercise(EterniaModPlugin plugin, World world) throws Exception {
        world.getWorldConfig().setSpawningNPC(false);
        world.getWorldConfig().setBlockTicking(false);
        var services = plugin.getServices();
        plugin.getRuntime().welcome(MIRA, "HexSmokeMira");
        plugin.getRuntime().welcome(NOOR, "HexSmokeNoor");
        Owner mira = Owner.player(MIRA);
        services.ownership().grant(new OwnershipService.GrantRequest("hex-smoke-moves", mira, HousingService.MOVE_CREDIT, OwnershipService.Kind.QUANTITY, 2, null));
        services.ownership().grant(new OwnershipService.GrantRequest("hex-smoke-shelf", mira, "eternia:prop/potion_shelf", OwnershipService.Kind.QUANTITY, 1, null));
        services.economy().credit(mira, 1_000_000, "hex-smoke-coins");
        services.premium().creditLocalExample(MIRA, 10000, "local-playground:hex-smoke-expansions");

        UUID cottage = HexFixtures.claim(plugin, world, NOOR, List.of(COTTAGE), HousingRules.Scope.PUBLIC, 0);
        UUID manor = HexFixtures.claim(plugin, world, MIRA, List.of(MANOR.getFirst()), HousingRules.Scope.PUBLIC, 0);
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plot = manager.getPlot(manor);
        for (var cell : MANOR.subList(1, MANOR.size())) grow(plugin, world, mira, plot, cell);
        var lattice = plot.getCells().lattice();
        var box = plot.getCells().bounds();
        if (!box.overlaps(manager.getPlot(cottage).getCells().bounds())) throw new IllegalStateException("Fixture needs neighbours whose boxes overlap");

        // A marker in the cottage, inside the manor's box: packing and restoring the manor must never touch it.
        int markX = lattice.minX(COTTAGE) + 28, markZ = lattice.minZ(COTTAGE) + 18;
        if (!box.contains(markX, markZ) || manager.plotAtColumn(markX, markZ) == null || !manager.plotAtColumn(markX, markZ).getPlotId().equals(cottage))
            throw new IllegalStateException("Marker column is not in the cottage inside the manor box");
        var marker = BlockType.getAssetMap().getAsset("Rock_Stone_Brick");
        if (!ChunkSectionBlockUtil.setBlock(world, markX, 1, markZ, marker, 0)) throw new IllegalStateException("Could not set the cottage marker");
        int markerId = ChunkSectionBlockUtil.blockId(world, markX, 1, markZ);

        // House on the manor's north west hexagon, a potion shelf (three decorative entities) on its south hexagon.
        var house = HexFixtures.centre(lattice, MANOR.getFirst(), 1);
        var placed = NativePlacementTransactions.place(plugin, world, plot, MIRA, "log_cabin", house, Rotation.None, PrefabResolveUtil.resolvePrefabBuffer("EterniaMod/Houses/House_Log_Cabin.prefab.json"), true);
        plot.setBuilding(new HubPlotBuilding("log_cabin", house.x, house.y, house.z, Rotation.None, List.of()));
        manager.updatePlot(plot);
        manager.saveIfDirty();
        services.housing().updateBuildingPresent(manor,true);
        NativePlacementTransactions.complete(plugin, placed.operation());
        var houseEntities = entityIds(world, plot);
        var shelfAt = HexFixtures.centre(lattice, MANOR.get(2), 1);
        var shelf = NativePlacementTransactions.place(plugin, world, plot, MIRA, "potion_shelf", shelfAt, Rotation.None, PrefabResolveUtil.resolvePrefabBuffer(plugin.getPropCatalog().get("potion_shelf").getPrefabPath()), false);
        plot.addProp(new HubPlotProp(shelf.instanceId(), "potion_shelf", shelfAt.x, shelfAt.y, shelfAt.z, Rotation.None));
        manager.updatePlot(plot);
        manager.saveIfDirty();
        NativePlacementTransactions.complete(plugin, shelf.operation());
        Set<UUID> decorations = entityIds(world, plot);
        if (houseBlocks(world, house) == 0) throw new IllegalStateException("Fixture house has no blocks");
        if (!decorations.containsAll(houseEntities) || decorations.size() != houseEntities.size() + 3)
            throw new IllegalStateException("Placing the potion shelf must keep the cabin furniture and add three entities");

        // Strand check: a road over the manor's hexagon is refused with the plot named.
        var claims = InfrastructureSetup.claims(plugin, world);
        var current = plugin.getInfrastructure().world(WORLD).orElseThrow();
        var areas = new java.util.TreeMap<>(current.areas());
        areas.put("hex-bad-road", new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD, new PlotRect(house.x + 8, house.z, 3, 3)));
        boolean refused = false;
        try { InfrastructureRules.validateHex(current, current.withAreas(areas), claims.hex()); } catch (IllegalArgumentException expected) { refused = expected.getMessage().contains("HexSmokeMira"); }
        if (!refused) throw new IllegalStateException("A road over a claimed hexagon was not refused with the plot's owner named");

        // Pack: the manor's cells return to their baseline; the cottage corner inside the manor's box is untouched.
        UUID move = UUID.randomUUID();
        plugin.getRelocation().pack(world, services.housing().home(mira).orElseThrow().propertyId(), move, false);
        if (services.housing().home(mira).orElseThrow().state() != HousingService.State.PACKED || manager.getPlot(manor) != null) throw new IllegalStateException("Hex pack did not take custody");
        if (ChunkSectionBlockUtil.blockId(world, markX, 1, markZ) != markerId || manager.getPlot(cottage) == null) throw new IllegalStateException("Packing the manor changed the neighbour's hexagon");
        if (houseBlocks(world, house) != 0) throw new IllegalStateException("Packing left the house standing");
        if (!NativeSnapshotStore.entities(world, NativeRelocationCoordinator.bounds(manager.getPlot(cottage))).isEmpty()) throw new IllegalStateException("Decorations leaked into the neighbour");

        // Destinations: the same shape, same turn only.
        var packedCells = PlotCells.of(lattice, MANOR);
        var destination = packedCells.translate(new HexCoord(3, 0));
        var options = plugin.getRelocation().restoreDestinations(world, mira, MIRA, HousingRules.Scope.PUBLIC, (int) lattice.centerX(destination.cells().getFirst()), (int) lattice.centerZ(destination.cells().getFirst()), 2, 40);
        if (!options.contains(destination) || options.stream().anyMatch(o -> !HexClaimRules.sameShape(o.cells(), MANOR))) throw new IllegalStateException("Destination list missed the free spot or listed another shape");
        var turned = List.of(new HexCoord(6, 1), new HexCoord(5, 2), new HexCoord(6, 2));
        if (plugin.getRelocation().restoreCheck(world, mira, MIRA, HousingRules.Scope.PUBLIC, turned).reason() == HexClaimRules.Reason.RESTORE_SHAPE) throw new IllegalStateException("Equal sized layout refused for its shape");
        if (!plugin.getRelocation().restoreCheck(world, mira, MIRA, HousingRules.Scope.PUBLIC, destination.cells()).valid()) throw new IllegalStateException("A valid destination was refused");

        // Restore three hexagons east: everything moves by exactly the lattice offset.
        var shift = HexRelocation.move(packedCells, destination);
        plugin.getRelocation().restoreCells(world, MIRA, mira, move, destination, 0, HousingRules.Scope.PUBLIC);
        var restored = manager.getPlot(manor);
        if (restored == null || !destination.equals(restored.getCells())) throw new IllegalStateException("Restore did not land on the chosen hexagons");
        var building = restored.getBuilding();
        if (building == null || building.getAnchorX() != house.x + shift.dx() || building.getAnchorZ() != house.z + shift.dz() || building.getAnchorY() != house.y)
            throw new IllegalStateException("House did not move with its hexagons");
        if (houseBlocks(world, new Vector3i(building.getAnchorX(), building.getAnchorY(), building.getAnchorZ())) == 0 || houseBlocks(world, house) != 0) throw new IllegalStateException("Restored house is not where its hexagons went");
        if (!entityIds(world, restored).equals(decorations)) throw new IllegalStateException("Restore changed decoration identities");
        if (ChunkSectionBlockUtil.blockId(world, markX, 1, markZ) != markerId) throw new IllegalStateException("Restore changed the neighbour's hexagon");
        if (!HexLand.view(plugin, world).orElseThrow().plotAt(destination.cells().getFirst()).plotId().equals(manor)) throw new IllegalStateException("Claim map does not see the restored plot");

        // Grow by one hexagon: the domain commit, the extended baseline, then the projection.
        var added = destination.cells().get(1).neighbor(0);   // east of the north east hexagon
        grow(plugin, world, mira, restored, added);
        NativeRelocationCoordinator.extendBaseline(plugin, world, restored);   // idempotent

        // Second move: four hexagons back west, onto land the first pack freed.
        UUID second = UUID.randomUUID();
        var back = restored.getCells().translate(new HexCoord(-3, 0));
        if ("pack-failure".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var section = ChunkSectionBlockUtil.sectionRefAt(world,restored.getBuilding().getAnchorX(),
                restored.getBuilding().getAnchorY(),restored.getBuilding().getAnchorZ());
            var store = world.getChunkStore().getStore();
            store.ensureComponent(section,com.hypixel.hytale.server.core.universe.world.storage.ChunkStore.REGISTRY.getNonTickingComponentType());
        }
        return new ReturnMove(second, back, manor, shelf.instanceId(), houseEntities, () -> {
            var home = manager.getPlot(manor);
            if (home == null || !back.equals(home.getCells()) || home.getBuilding().getAnchorX() != house.x)
                throw new IllegalStateException("Second move of the grown plot did not return everything");
            var returned = entityIds(world, home);
            if (!returned.equals(decorations))
                throw new IllegalStateException("Restored decorations differ: expected " + decorations + ", found " + returned);
            if (ChunkSectionBlockUtil.blockId(world, markX, 1, markZ) != markerId) throw new IllegalStateException("Second move changed the neighbour's hexagon");
            if (services.housing().home(mira).orElseThrow().state() != HousingService.State.ACTIVE || !services.journal().unfinished().isEmpty())
                throw new IllegalStateException("Hex moves left unfinished work");
        });
    }

    static void grow(EterniaModPlugin plugin, World world, Owner owner, HubPlotRecord plot, HexCoord added) {
        var housing = plugin.getServices().housing();
        var slot = housing.slot(plot.getPlotId()).orElseThrow();
        var operation = UUID.randomUUID();
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("smoke-hex:" + operation, owner, com.hexvane.eterniamod.domain.RankRewards.HOUSE_HEX,
            OwnershipService.Kind.QUANTITY, 1, null));
        String roles = HexRoles.of(plugin, plot).withAddedCell(added, PlotRoles.Role.HOUSE).text();
        var out = housing.placeHex(new HousingService.HexChange(owner, plot.getPlotId(), added, slot.revision(), operation, owner.id(), false, roles),
            HexClaimRules.Kind.PUBLIC, HexLand.context(plugin, world).orElseThrow());
        if (!out.ok()) throw new IllegalStateException("Expansion refused: " + out.result().message());
        plot.setFootprint(plot.getFootprint().withCells(out.cells()));
        NativeRelocationCoordinator.extendBaseline(plugin, world, plot);
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        manager.updatePlot(plot);
        manager.saveIfDirty();
        housing.completeExpansion(plot.getPlotId(), operation);
    }

    private static Set<UUID> entityIds(World world, HubPlotRecord plot) {
        var ids = new HashSet<UUID>();
        var bounds = NativeRelocationCoordinator.bounds(plot);
        var mask = ColumnMask.of(plot.getCells());
        for (var ref : NativeSnapshotStore.entities(world, bounds, mask))
            ids.add(ref.getStore().getComponent(ref, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType()).getUuid());
        // With no player nearby the engine may already have parked the furniture in its saved section.
        var chunks = world.getChunkStore().getStore();
        for (int x = Math.floorDiv(bounds.minX(),32); x <= Math.floorDiv(bounds.maxX()-1,32); x++)
            for (int y = Math.floorDiv(bounds.minY(),32); y <= Math.floorDiv(bounds.maxY()-1,32); y++)
                for (int z = Math.floorDiv(bounds.minZ(),32); z <= Math.floorDiv(bounds.maxZ()-1,32); z++) {
                    var section = ChunkSectionBlockUtil.sectionRefAt(world,x*32,y*32,z*32);
                    if (section == null) continue;
                    var entities = chunks.getComponent(section,com.hypixel.hytale.server.core.universe.world.chunk.section.EntitySection.getComponentType());
                    if (entities == null) continue;
                    for (var holder : entities.getEntityHolders()) {
                        var transform = holder.getComponent(com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
                        if (transform == null) continue;
                        var p = transform.getPosition();
                        if (!bounds.contains(p.x,p.y,p.z) || !mask.contains((int)Math.floor(p.x),(int)Math.floor(p.z))) continue;
                        var id = holder.getComponent(com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType()).getUuid();
                        if (!ids.add(id)) throw new IllegalStateException("Duplicate restored entity " + id);
                    }
                }
        return ids;
    }

    /** Non air blocks in the house's 9 x 9 footprint above the ground. */
    private static int houseBlocks(World world, Vector3i anchor) {
        int count = 0;
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) for (int y = 1; y <= 8; y++)
            if (ChunkSectionBlockUtil.blockId(world, anchor.x + x, anchor.y + y - 1, anchor.z + z) != 0) count++;
        return count;
    }

    /**
     * Rapid's account: a second home of the same owner, a manor with two production hexagons, both packed by the
     * administrator command, the small home set down again, then the manor offered beside it. Every spot the map offers
     * must pass the claim's own check and set down.
     */
    private static void restoreBesideOwnHome(EterniaModPlugin plugin, World world, ReturnMove move) throws Exception {
        var services = plugin.getServices();
        var owner = Owner.player(MIRA);
        var lattice = HexFixtures.lattice();
        var manorCells = PropWork.world(world, () -> HexFixtures.cells(plugin, world, move.plot()));
        var runtime = com.hexvane.eterniamod.production.ProductionRuntime.get();
        var cells = manorCells.cells();
        var state = runtime.plot(move.plot());
        synchronized (state) { state.plot().roles = manorCells.text() + "|" + cells.get(0) + "|" + cells.get(1) + ";" + cells.get(2); }
        // The second home: one hexagon on the road, two hexagons east of the manor.
        var smallCell = PropWork.world(world, () -> {
            var view = com.hexvane.eterniamod.hexplots.HexLand.view(plugin, world).orElseThrow();
            for (int d = 2; d <= 4; d++)
                for (HexCoord c : HexCoord.disk(cells.getFirst(), d))
                    if (cells.stream().allMatch(m -> m.distance(c) >= 2) && view.isFrontage(c) && view.isFree(c)) return c;
            throw new AssertionError("No free road hexagon near the manor");
        });
        plugin.getLogger().atInfo().log("ETERNIA_TWO_HOMES manor %s, second home %s", manorCells.text(), smallCell);
        NativeClaimCoordinator.loadGroundFor(world, lattice.bounds(HexCoord.disk(smallCell, 4))).join();
        var small = PropWork.world(world, () -> HexFixtures.claim(plugin, world, MIRA, List.of(smallCell), HousingRules.Scope.PUBLIC, 0));
        var commands = com.hypixel.hytale.server.core.command.system.CommandManager.get();
        commands.handleCommand(com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, "e admin packplots " + WORLD + " confirm").join();
        var manorSlot = services.housing().slot(move.plot()).orElseThrow();
        var smallSlot = services.housing().slot(small).orElseThrow();
        if (manorSlot.state() != HousingService.State.PACKED || smallSlot.state() != HousingService.State.PACKED)
            throw new AssertionError("Both homes should be packed");
        var relocation = plugin.getRelocation();
        var smallCells = PlotCells.of(lattice, List.of(smallCell));
        var smallPrepared = relocation.prepareRestore(smallSlot.operationId(), world, smallCells, 0);
        relocation.commitPrepared(world, smallPrepared, ready -> {
            var reserve = relocation.applyRestoreCells(world, MIRA, owner, smallSlot.operationId(), smallCells, 0, HousingRules.Scope.PUBLIC, ready, null);
            return () -> { reserve.get().run(); return null; };
        });
        int x = (int) lattice.centerX(smallCell), z = (int) lattice.centerZ(smallCell);
        var offered = PropWork.world(world, () -> relocation.restoreDestinations(world, owner, MIRA, HousingRules.Scope.PUBLIC, x, z, 3, 40));
        if (offered.isEmpty()) throw new AssertionError("The map offered no spot for the manor");
        var refused = new ArrayList<String>();
        for (var spot : offered) {
            var verdict = PropWork.world(world, () -> com.hexvane.eterniamod.housing.HexClaimCheck.validate(plugin, world, MIRA, spot.cells(), HousingRules.Scope.PUBLIC, false));
            if (!verdict.valid()) refused.add(spot.text() + " -> " + verdict.reason() + ": " + verdict.message());
        }
        plugin.getLogger().atInfo().log("ETERNIA_TWO_HOMES offered=%d refusedByClaim=%d %s", offered.size(), refused.size(), refused);
        var beside = offered.stream().filter(spot -> spot.cells().stream().anyMatch(c -> c.neighbors().contains(smallCell))).findFirst().orElse(offered.getFirst());
        NativeClaimCoordinator.loadGroundFor(world, beside.bounds()).join();
        String outcome;
        try {
            var prepared = relocation.prepareRestore(manorSlot.operationId(), world, beside, 0);
            relocation.commitPrepared(world, prepared, ready -> {
                var reserve = relocation.applyRestoreCells(world, MIRA, owner, manorSlot.operationId(), beside, 0, HousingRules.Scope.PUBLIC, ready, null);
                return () -> { reserve.get().run(); return null; };
            });
            outcome = "set down";
        } catch (RuntimeException failure) {
            var cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            outcome = cause.getClass().getSimpleName() + ": " + cause.getMessage();
            plugin.getLogger().atWarning().withCause(failure).log("ETERNIA_TWO_HOMES manor failed");
        }
        plugin.getLogger().atInfo().log("ETERNIA_TWO_HOMES manor beside the small home at %s: %s", beside.text(), outcome);
        if (!refused.isEmpty() || !outcome.equals("set down")) throw new AssertionError("Manor could not be set down beside the second home");
        plugin.getLogger().atInfo().log("ETERNIA_TWO_HOMES_PASS");
    }
}
