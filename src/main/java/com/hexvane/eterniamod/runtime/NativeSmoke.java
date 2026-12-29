package com.hexvane.eterniamod.runtime;

import com.google.gson.Gson;
import com.hexvane.eterniamod.placement.PropCarry;
import com.hexvane.eterniamod.placement.PropPlacementCommit;
import com.hexvane.eterniamod.placement.BuildingPlacementAnchorUtil;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.placement.BuildingPlacementValidator;
import com.hexvane.eterniamod.placement.PropPlacementValidator;
import com.hexvane.eterniamod.placement.PlotFootprintUtil;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.*;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.builtin.adventure.farming.config.stages.BlockStateFarmingStageData;
import com.hypixel.hytale.server.core.event.events.BootEvent;
import com.hypixel.hytale.server.core.universe.world.World;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.joml.Vector3d;
import org.joml.Vector3i;

/** Opt-in native acceptance fixture, only in an empty local authority. Never registered by production. */
public final class NativeSmoke {
    private NativeSmoke() {}
    public static void register(EterniaModPlugin plugin) {
        if (!"1".equals(System.getenv("ETERNIA_NATIVE_SMOKE"))) return;
        com.hexvane.eterniamod.inventory.NativeInventorySmoke.register(plugin);
        boolean recoveryCopy="recover-hub-copy".equals(System.getenv("ETERNIA_NATIVE_CASE"))
            && Files.isRegularFile(Path.of("verified-missing.txt"))
            && Path.of("").toAbsolutePath().getParent().getFileName().toString().equals("native-smoke");
        boolean resumeReset = "alpha-reset".equals(System.getenv("ETERNIA_NATIVE_CASE"))
            && Files.isRegularFile(plugin.getDataDirectory().resolve("alpha-reset-fixture.txt"));
        boolean resumeStation = "station-restart".equals(System.getenv("ETERNIA_NATIVE_CASE"))
            && Files.isRegularFile(plugin.getDataDirectory().resolve("station-restart.txt"));
        if (!plugin.getRuntimeConfig().local() || plugin.getRuntimeConfig().postgres() || !resumeReset && !resumeStation && !recoveryCopy &&
                (!plugin.getInfrastructure().worlds().isEmpty() || !plugin.getServices().housing().allSlots().isEmpty()))
            throw new IllegalStateException("Native smoke requires a fresh isolated local file store without PostgreSQL");
        plugin.getEventRegistry().register(BootEvent.class, event -> {
            CompletableFuture.runAsync(() -> {
                if (recoveryCopy) {
                    try { com.hexvane.eterniamod.setup.ManagedHubServices.recoverNpcCopy(plugin,Path.of("verified-missing.txt")); }
                    catch(Exception failure){throw new CompletionException(failure);}
                } else if (resumeStation) com.hexvane.eterniamod.production.NativeStationRestartSmoke.verify(plugin);
                else if (resumeReset) verifyResetAfterRestart(plugin);
                else run(plugin);
            }).orTimeout(360, TimeUnit.SECONDS).whenComplete((unused, failure) -> {
                if (failure == null) { plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_PASS"); HytaleServer.get().shutdownServer(); }
                else { plugin.getLogger().atSevere().withCause(failure).log("ETERNIA_NATIVE_SMOKE_FAIL"); HytaleServer.get().shutdownServer(ShutdownReason.CRASH.withMessage(Message.raw("Eternia native smoke failed"))); }
            });
        });
    }
    private static void checkPlayerCommands() {
        var commands = com.hypixel.hytale.server.core.command.system.CommandManager.get().getCommandRegistration();
        String basic = "hytale:Adventurer";
        var permissions = com.hypixel.hytale.server.core.permissions.PermissionsModule.get();
        UUID newcomer = UUID.randomUUID();
        if (!permissions.getGroupsForUser(newcomer).equals(Set.of(basic)))
            throw new AssertionError("Unexpected local default groups for a new player");
        for (var entry : com.hexvane.eterniamod.socialui.CommandCatalog.ENTRIES) {
            var command = Objects.requireNonNull(commands.get(entry.path().getFirst()), entry.typed());
            var grants = command.getPermissionGroupsRecursive().getOrDefault(basic, Set.of());
            for (int i = 0; i < entry.path().size(); i++) {
                if (i > 0) command = Objects.requireNonNull(command.getSubCommand(entry.path().get(i)), entry.typed());
                if (command.getPermission() != null && (!grants.contains(command.getPermission())
                    || !permissions.hasPermission(newcomer, command.getPermission())))
                    throw new AssertionError("Missing Adventurer permission for " + entry.typed() + " at " + command.getPermission());
            }
        }
        var root = commands.get("eternia");
        var grants = root.getPermissionGroupsRecursive();
        var probe = root.getSubCommand("chat").getSubCommand("probe");
        var diagnostics = new ArrayList<>(probe.getSubCommands().values());
        diagnostics.add(probe);
        for (var diagnostic : diagnostics) {
            String permission = Objects.requireNonNull(diagnostic.getPermission());
            if (permissions.hasPermission(newcomer, permission) || grants.get(basic).contains(permission)
                || !grants.get("hytale:WorldEditor").contains(permission))
                throw new AssertionError("Unexpected diagnostic permission assignment: " + permission);
        }
    }

    /** Generates a square, then proves its columns were saved: once unloaded they come back from disk with generation off. */
    /** How often a new housing lands world puts a river at its centre, over many seeds. */
    private static void landsCenter(EterniaModPlugin plugin) throws Exception {
        var world = com.hexvane.eterniamod.housing.HousingLandsWorld.create("smoke_lands_center").orTimeout(120, java.util.concurrent.TimeUnit.SECONDS).join();
        var generator = (com.hypixel.hytale.builtin.worldgen.chunk.ChunkGenerator) world.getChunkStore().getGenerator();
        int seeds = 200, riverAtCentre = 0, riverNear = 0, riverAnywhere = 0, samples = 0;
        var biomes = new java.util.TreeMap<String,Integer>();
        for (int seed = 1; seed <= seeds; seed++) {
            String centre = generator.getZoneBiomeResultAt(seed, 0, 0).getBiome().getName();
            biomes.merge(centre, 1, Integer::sum);
            if (centre.contains("River")) riverAtCentre++;
            boolean near = false;
            for (int dx = -24; dx <= 24; dx += 8) for (int dz = -24; dz <= 24; dz += 8)
                if (generator.getZoneBiomeResultAt(seed, dx, dz).getBiome().getName().contains("River")) near = true;
            if (near) riverNear++;
            // Base rate: a point far from the centre, different per seed.
            int fx = 3137 + seed * 97, fz = -2711 + seed * 61;
            samples++;
            if (generator.getZoneBiomeResultAt(seed, fx, fz).getBiome().getName().contains("River")) riverAnywhere++;
        }
        plugin.getLogger().atInfo().log("Lands centre: river at 0,0 for %d of %d seeds; river within 24 blocks for %d; river at a far point for %d of %d; centre biomes %s",
            riverAtCentre, seeds, riverNear, riverAnywhere, samples, biomes);
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_LANDS_CENTER_DONE");
    }

    /**
     * A housing world deleted and made again under its old name: its roads, plots, town, portals and saved homes come
     * back. Builds that state in two worlds, takes the setup entry out by hand as an admin did, proves the server still
     * starts, forgets one world and checks every store is empty for it while the other world keeps everything.
     */
    private static void forgetWorld(EterniaModPlugin plugin) throws Exception {
        String goneName = "smoke_forget", keptName = "smoke_forget_keep";
        var gone = com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld(goneName).join();
        var kept = com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld(keptName).join();
        var permissions = com.hypixel.hytale.server.core.permissions.PermissionsModule.get();
        UUID actor = UUID.randomUUID();
        permissions.addUserPermission(actor, Set.of(com.hypixel.hytale.server.core.permissions.HytalePermissions.BUILDER_TOOLS_EDITOR.getId()));
        var services = plugin.getServices();
        var town = plugin.getDataDirectory().resolve("town");
        for (var world : List.of(gone, kept)) {
            String name = world.getName();
            var loads = new ArrayList<CompletableFuture<?>>();
            for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
                loads.add(world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunk(x, z), com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING));
                for (int sy = 0; sy < NativeSnapshotStore.MAX_Y / ChunkUtil.SIZE; sy++)
                    loads.add(world.getChunkStore().getChunkSectionReferenceAsync(x, sy, z, com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING));
            }
            CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();
            plugin.getInfrastructure().saveWorld(plugin.getInfrastructure().snapshot().revision(), name,
                new HousingInfrastructure.WorldPlan("housing", List.of(), List.of(), new HousingInfrastructure.Point(6, 1, 6)));
            // A real road through review and confirm, so its saved ground is checked again at start.
            CompletableFuture.supplyAsync(() -> {
                try { return com.hexvane.eterniamod.pathtool.SplineRoadTool.nativeSmokeRoad(plugin, world, actor, List.of(new double[]{4.5, 1, 4.5}, new double[]{4.5, 1, 20.5})); }
                catch (Exception failure) { throw new CompletionException(failure); }
            }, world).orTimeout(60, TimeUnit.SECONDS).join();
            var owner = UUID.randomUUID(); var property = UUID.randomUUID();
            services.housing().beginClaim(Owner.player(owner), property, UUID.randomUUID(), null,
                new HousingService.ClaimLocation(name, 40, 40, 24, 24, HousingService.ClaimScope.PUBLIC, null, false));
            services.provenance().recordVerifiedPlacement(UUID.randomUUID(), Owner.player(owner), owner, property, "eternia:prop/smoke", "smoke", Map.of(), "smoke-forget-" + UUID.randomUUID());
            services.portals().place(owner, "Smoke", name, 10, 2, 10);
            CompletableFuture.runAsync(() -> {
                var plots = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
                plots.addPlot(new HubPlotRecord(property, name, new HubPlotFootprint(40, 0, 40, 64, 10, 64), owner));
                plots.saveIfDirty();
            }, world).orTimeout(60, TimeUnit.SECONDS).join();
            // A placed town and one portal town road plan, each with a backup folder.
            String manifestId = UUID.randomUUID().toString(), networkId = UUID.randomUUID().toString();
            Files.createDirectories(town.resolve("backups").resolve(manifestId));
            Files.writeString(town.resolve("backups").resolve(manifestId).resolve("tile.json"), "{}");
            Files.createDirectories(town.resolve("backups").resolve("roads-" + networkId));
            Files.writeString(town.resolve(name + "-manifest.json"), "{\"id\":\"" + manifestId + "\",\"world\":\"" + name + "\",\"state\":\"placed\"}");
            Files.writeString(town.resolve("roads-" + name + ".json"), "{\"networks\":[{\"id\":\"" + networkId + "\",\"world\":\"" + name
                + "\",\"mode\":\"PORTAL\",\"state\":\"built\",\"name\":\"Smoke town\",\"plazaArea\":\"plaza\",\"anchor\":[0,40,0]}]}");
            plugin.getWorldBorders().set(name, new com.hexvane.eterniamod.worldborder.WorldBorders.Border(0, 0, 500));
        }
        plugin.getJoinSpawns().set(JoinSpawns.Kind.FIRST_JOIN, new JoinSpawns.Spot(goneName, 4.5, 2, 4.5, 0));
        var keptBefore = com.hexvane.eterniamod.setup.WorldForget.survey(plugin, keptName);
        var goneBefore = com.hexvane.eterniamod.setup.WorldForget.survey(plugin, goneName);
        for (var survey : List.of(keptBefore, goneBefore)) {
            if (survey.refusal() != null || survey.roads() != 1 || !survey.setup() || survey.plots() != 1 || survey.records().homes() != 1
                    || survey.records().portals() != 1 || !survey.town().town() || survey.town().networks() != 1 || survey.town().portalTowns() != 1 || !survey.border())
                throw new AssertionError("Forget fixture is incomplete: " + survey);
        }
        if (goneBefore.records().placed() != 1 || goneBefore.joinSpots() != 1) throw new AssertionError("Forget fixture is incomplete: " + goneBefore);
        if (com.hexvane.eterniamod.setup.WorldForget.survey(plugin, com.hypixel.hytale.server.core.universe.Universe.get().getDefaultWorld().getName()).refusal() == null)
            throw new AssertionError("The main world could be forgotten");

        // The admin's state: the world's entry taken out of the setup file by hand. Start up must still succeed.
        var infrastructureFile = plugin.getDataDirectory().resolve("housing-infrastructure.json");
        var json = new Gson().fromJson(Files.readString(infrastructureFile), com.google.gson.JsonObject.class);
        json.getAsJsonObject("worlds").remove(goneName);
        Files.writeString(infrastructureFile, new Gson().toJson(json));
        plugin.getInfrastructure().load();
        com.hexvane.eterniamod.pathtool.SplineRoadTool.verifyStartup(plugin);

        var result = com.hexvane.eterniamod.setup.WorldForget.forget(plugin, goneName, actor);
        plugin.getLogger().atInfo().log("Forget smoke: %s", result.message());
        var goneAfter = com.hexvane.eterniamod.setup.WorldForget.survey(plugin, goneName);
        if (goneAfter.any() || goneAfter.refusal() != null) throw new AssertionError("Records of the forgotten world remain: " + goneAfter);
        if (goneAfter.records().placed() != 0 || !com.hexvane.eterniamod.town.TownRoadNetwork.portalTownsIn(goneName).isEmpty())
            throw new AssertionError("Forgotten world still has furnishings or portal towns");
        if (!services.portals().inWorld(goneName).isEmpty()) throw new AssertionError("Forgotten world still has portals");
        var plotsNow = CompletableFuture.supplyAsync(() -> EterniaWorldRegistries.getOrCreateHubPlotManager(gone, plugin).listPlots().size(), gone).join();
        if (plotsNow != 0 || Files.exists(HubPlotManager.saveFolder(plugin.getDataDirectory(), goneName).resolve("hub_plots.json.bak")))
            throw new AssertionError("Forgotten world still has plots");
        try (var left = Files.list(town.resolve("backups"))) { if (left.count() != 2) throw new AssertionError("Town backups of the wrong world were removed or kept"); }
        var keptAfter = com.hexvane.eterniamod.setup.WorldForget.survey(plugin, keptName);
        if (!keptAfter.equals(keptBefore)) throw new AssertionError("The other world changed: " + keptBefore + " became " + keptAfter);
        if (com.hexvane.eterniamod.setup.WorldForget.forget(plugin, goneName, actor).removed().any()) throw new AssertionError("A second forget found records");

        // A restart reads every store again from the same folder.
        com.hexvane.eterniamod.pathtool.SplineRoadTool.verifyStartup(plugin);
        com.hexvane.eterniamod.setup.paving.RoadPaving.verifyStartup(plugin);
        com.hexvane.eterniamod.guildroads.GuildRoads.verifyStartup(plugin);
        com.hexvane.eterniamod.setup.ManagedHubServices.verifyStartup(plugin);
        var infrastructure = new HousingInfrastructure(infrastructureFile);
        infrastructure.load();
        if (infrastructure.world(goneName).isPresent() || infrastructure.world(keptName).isEmpty()) throw new AssertionError("World setup did not reload as saved");
        var borders = new com.hexvane.eterniamod.worldborder.WorldBorders(plugin.getDataDirectory().resolve("world-borders.json"));
        borders.load();
        if (borders.get(goneName).isPresent() || borders.get(keptName).isEmpty()) throw new AssertionError("World borders did not reload as saved");
        var joins = new JoinSpawns(plugin.getDataDirectory().resolve("join-spots.json"));
        joins.load();
        if (joins.get(JoinSpawns.Kind.FIRST_JOIN).isPresent()) throw new AssertionError("The join spot in the forgotten world came back");

        // A world whose setup entry is still there: the entry goes last, with everything else.
        var keptResult = com.hexvane.eterniamod.setup.WorldForget.forget(plugin, keptName, actor);
        plugin.getLogger().atInfo().log("Forget smoke: %s", keptResult.message());
        if (!keptResult.removed().setup() || keptResult.removed().roads() != 1) throw new AssertionError("The setup entry or road was not forgotten: " + keptResult);
        var keptGone = com.hexvane.eterniamod.setup.WorldForget.survey(plugin, keptName);
        if (keptGone.any() || plugin.getInfrastructure().world(keptName).isPresent()) throw new AssertionError("Records of the second world remain: " + keptGone);
        com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().orTimeout(60, TimeUnit.SECONDS).join();
        com.hexvane.eterniamod.pathtool.SplineRoadTool.verifyStartup(plugin);
        com.hexvane.eterniamod.setup.paving.RoadPaving.verifyStartup(plugin);
        com.hexvane.eterniamod.guildroads.GuildRoads.verifyStartup(plugin);
        com.hexvane.eterniamod.setup.ManagedHubServices.verifyStartup(plugin);
        var reloaded = new HousingInfrastructure(infrastructureFile);
        reloaded.load();
        if (!reloaded.worlds().isEmpty()) throw new AssertionError("World setup still lists " + reloaded.worlds().keySet());
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_FORGET_WORLD_PASS");
    }

    private static void pregen(EterniaModPlugin plugin) throws Exception {
        var world = com.hypixel.hytale.server.core.universe.Universe.get().getDefaultWorld();
        int radius = Integer.parseInt(System.getenv().getOrDefault("ETERNIA_PREGEN_RADIUS", "1024"));
        var area = new ChunkPregen.Area(world.getName(), 300, 300, Math.ceilDiv(radius, 32));
        long started = System.nanoTime();
        ChunkPregen.start(plugin, area, Integer.parseInt(System.getenv().getOrDefault("ETERNIA_PREGEN_PARALLEL", "8")));
        while (ChunkPregen.status().running()) {
            if (System.nanoTime() - started > java.util.concurrent.TimeUnit.MINUTES.toNanos(25)) throw new AssertionError("Pregen did not finish in time");
            Thread.sleep(1000);
        }
        var s = ChunkPregen.status();
        double seconds = (System.nanoTime() - started) / 1e9;
        if (s.done() != area.total() || s.failed() != 0) throw new AssertionError("Pregen finished " + s.done() + " of " + area.total() + " with " + s.failed() + " failed");
        var runtime = Runtime.getRuntime();
        plugin.getLogger().atInfo().log("Pregen smoke: %d columns in %.1f s (%.1f a second), heap now %d MB of %d MB", area.total(), seconds, area.total() / seconds,
            (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.maxMemory() >> 20);
        // Columns far from anyone unload on their own once saved. Wait for a sample, then ask for it back without generation.
        long[][] sample = {area.at(area.total() - 1), area.at(area.total() / 2), area.at(1)};
        for (long[] c : sample) {
            long index = com.hypixel.hytale.math.util.ChunkUtil.indexChunk((int) c[0], (int) c[1]);
            long waitStart = System.nanoTime();
            while (true) {
                var loaded = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    var ref = world.getChunkStore().getChunkReference(index); return ref != null && ref.isValid(); }, world).join();
                if (!loaded) break;
                if (System.nanoTime() - waitStart > java.util.concurrent.TimeUnit.MINUTES.toNanos(10)) throw new AssertionError("Column " + c[0] + "," + c[1] + " never unloaded");
                Thread.sleep(2000);
            }
            var back = java.util.concurrent.CompletableFuture.supplyAsync(() -> world.getChunkStore().getChunkReferenceAsync(index,
                com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.NO_GENERATE), world).thenCompose(f -> f)
                .orTimeout(60, java.util.concurrent.TimeUnit.SECONDS).exceptionally(e -> null).join();
            if (back == null || !back.isValid()) throw new AssertionError("Column " + c[0] + "," + c[1] + " was not saved");
        }
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_PREGEN_PASS");
    }

    private static void run(EterniaModPlugin plugin) {
        long started=System.nanoTime();
        try {
            com.hexvane.eterniamod.ui.NativeUiSmoke.validate();
            if ("player-commands".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                checkPlayerCommands();
                plugin.getLogger().atInfo().log("ETERNIA_PLAYER_COMMANDS_PASS");
                return;
            }
            NativeRetainedPropSmoke.run(plugin);
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_UI_PASS: Citadel native UI commands, pagination and full action-label widths validated");
            for(String suffix:List.of("","_Soft","_Faint")){
                String id="Eternia_Plot_Border_Motes"+suffix;
                if(com.hypixel.hytale.server.core.asset.type.particle.config.ParticleSystem.getAssetMap().getAsset(id)==null||com.hypixel.hytale.server.core.asset.type.particle.config.ParticleSpawner.getAssetMap().getAsset(id+"_Spawner")==null)throw new IllegalStateException("Mote boundary assets failed native loading: "+id);
            }
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_BORDER_ASSETS_PASS: all mote systems and spawners loaded");
            if ("lumber-yard".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var yard = PrefabResolveUtil.resolvePrefabBuffer("EterniaMod/Stations/Station_Lumber_T1.prefab.json");
                var stump = BlockType.getAssetMap().getAsset("Eternia_Station_ChoppingBlock");
                if (yard == null || stump == null || !"eternia_production.hint.chop".equals(stump.getInteractionHint())
                    || !stump.getInteractions().containsKey(com.hypixel.hytale.protocol.InteractionType.Use))
                    throw new AssertionError("Lumber Yard or chopping block Use prompt failed to load");
                plugin.getLogger().atInfo().log("ETERNIA_LUMBER_YARD_ASSETS_PASS");
                return;
            }
            if ("trash-can".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var world=com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld("eternia_trash_smoke").join();
                var grid=world.getChunkStore();
                grid.getChunkSectionReferenceAsync(0,0,0,com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING).join();
                PropWork.world(world,()->{
                    var id=com.hexvane.eterniamod.interaction.TrashCanInteraction.BLOCK;
                    var block=BlockType.getAssetMap().getAsset(id);
                    var recipe=com.hypixel.hytale.server.core.asset.type.item.config.CraftingRecipe.getAssetMap().getAsset(id+"_Recipe_Generated_0");
                    if(recipe==null || !recipe.getBenchRequirement()[0].id.equals("Workbench") || !recipe.getPrimaryOutput().getItemId().equals(id))
                        throw new AssertionError("Missing workbench recipe for the trash can");
                    var pos=new Vector3i(4,5,4);
                    if(!ChunkSectionBlockUtil.setBlock(world,pos.x,pos.y,pos.z,block,0)) throw new AssertionError("Could not place trash can");
                    var current=block;
                    for(String state : List.of("OpenWindow","CloseWindow","OpenWindow")) {
                        var expected=block.getBlockForState(state);
                        if(expected==null || !expected.getCustomModelAnimation().endsWith(state.equals("OpenWindow")?"Open.blockyanim":"Close.blockyanim")
                            || state.equals("OpenWindow") && expected.getInteractionSoundEventIndex()<=0) throw new AssertionError("Missing trash can animation or sound");
                        com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations.setBlockInteractionState(
                            grid,grid.getChunkSectionReferenceAtBlock(pos.x,pos.y,pos.z),pos.x,pos.y,pos.z,current,state,false);
                        current=ChunkSectionBlockUtil.blockType(world,pos.x,pos.y,pos.z);
                        if(current!=expected || !id.equals(current.getDefaultStateKey())) throw new AssertionError("Trash can cannot be opened repeatedly");
                    }
                    var first=com.hexvane.eterniamod.interaction.TrashCanInteraction.newWindow(pos,0,block);
                    var second=com.hexvane.eterniamod.interaction.TrashCanInteraction.newWindow(pos,0,block);
                    var store=world.getEntityStore().getStore();
                    var holder=com.hypixel.hytale.server.core.universe.world.storage.EntityStore.REGISTRY.newHolder();
                    var ref=store.addEntity(holder,com.hypixel.hytale.component.AddReason.SPAWN);
                    try {
                        var stack=new com.hypixel.hytale.server.core.inventory.ItemStack("Ingredient_Stick",4);
                        first.getItemContainer().addItemStack(stack);
                        second.getItemContainer().addItemStack(stack);
                        first.onClose0(ref,store);
                        if(!first.getItemContainer().isEmpty() || second.getItemContainer().getItemStack((short)0).getQuantity()!=4)
                            throw new AssertionError("Closing one trash can tray must clear only that viewer's items");
                        if(!com.hexvane.eterniamod.interaction.TrashCanInteraction.newWindow(pos,0,block).getItemContainer().isEmpty())
                            throw new AssertionError("Trash can reopened with old items");
                    } finally {store.removeEntity(ref,com.hypixel.hytale.component.RemoveReason.REMOVE);}
                    return null;
                });
                plugin.getLogger().atInfo().log("ETERNIA_TRASH_CAN_PASS");
                return;
            }
            if ("temple-gate".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var flags = com.hypixel.hytale.builtin.gameflags.GameFlagsResource.get();
                var hub = com.hypixel.hytale.server.core.universe.Universe.get().getDefaultWorld();
                var temple = com.hypixel.hytale.builtin.instances.InstancesPlugin.get()
                    .spawnInstance("Forgotten_Temple_Goblins",hub,new com.hypixel.hytale.math.vector.Transform()).join();
                var chunks = temple.getChunkStore();
                int x=4975,y=163,z=5036;
                chunks.getChunkReferenceAsync(com.hypixel.hytale.math.util.ChunkUtil.indexChunkFromBlock(x,z),
                    com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING).join();
                chunks.getChunkSectionReferenceAsync(x>>5,y>>5,z>>5,
                    com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING).join();
                java.util.function.Supplier<String> block = () -> com.hexvane.eterniamod.placement.PropWork.world(temple, () -> {
                    if (com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockSectionAt(temple,x,y,z) == null)
                        throw new AssertionError("Gate chunk unloaded during test");
                    return com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(temple,x,y,z).getId();
                });
                if (flags.getLevel("goblin_lab_power") != 0) throw new AssertionError("Expected unrepaired generator");
                Thread.sleep(2500);
                if (!"Spawn_Temple_Goblin_Fence".equals(block.get())) throw new AssertionError("Expected intact gate, found " + block.get());
                flags.raise("goblin_lab_power",1);
                for (int i=0; i<40 && !"Empty".equals(block.get()); i++) Thread.sleep(250);
                if (!"Empty".equals(block.get())) throw new AssertionError("Powered gate still held " + block.get());
                boolean inactive = com.hexvane.eterniamod.placement.PropWork.world(temple, () -> {
                    var manager = temple.getEntityStore().getStore().getResource(
                        com.hypixel.hytale.builtin.triggervolumes.TriggerVolumesPlugin.get().getManagerResourceType());
                    var gate = manager.getVolume("50b2f1ad-bc5f-408a-9f38-12c5caee08b3");
                    return "false".equals(gate.getRawTags().get("Active"));
                });
                if (!inactive) throw new AssertionError("Gate still emits electric sound after opening");
                plugin.getLogger().atInfo().log("ETERNIA_TEMPLE_GATE_PASS");
                return;
            }
            if ("portal-limit".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.portals.NativePortalLimitSmoke.run(plugin);
                return;
            }
            if ("goblin-temples".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.goblins.NativeGoblinTempleSmoke.run(plugin);
                return;
            }
            if ("housing-beds".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var roots = com.hypixel.hytale.server.core.modules.interaction.interaction.config.RootInteraction.getAssetMap();
                var configs = com.hypixel.hytale.server.core.asset.type.gameplay.GameplayConfig.getAssetMap();
                var bed = Objects.requireNonNull(roots.getAsset("Block_Bed"));
                var door = Objects.requireNonNull(roots.getAsset("Door"));
                for (String id : List.of("Default", "Eternia_Housing", "Eternia_Housing_Build")) {
                    var rules = configs.getAsset(id).getWorldConfig();
                    if (rules.isRootInteractionAllowed(bed) != id.equals("Default") || !rules.isRootInteractionAllowed(door))
                        throw new IllegalStateException("Unexpected bed or door interaction policy in " + id);
                    var events = configs.getAsset(id).getPluginConfig().get(com.hypixel.hytale.builtin.adventure.worldevents.WorldEventsConfig.class);
                    int count = events == null ? 0 : events.events().length + events.globalEvents().length;
                    if ((count == 0) == id.equals("Default"))
                        throw new IllegalStateException("Goblin breaches must stay out of housing worlds: " + id + " lists " + count + " world events");
                }
                plugin.getLogger().atInfo().log("ETERNIA_HOUSING_BEDS_PASS");
                return;
            }
            if ("interaction-warnings".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var ids = new TreeSet<String>();
                var missing = java.util.regex.Pattern.compile("\\[Hytale\\] Missing interaction (\\S+)");
                try (var lines = Files.lines(Path.of(System.getenv("ETERNIA_INTERACTION_LOG")))) {
                    lines.takeWhile(line -> !line.contains("Hytale Server Booted"))
                        .map(missing::matcher).filter(java.util.regex.Matcher::find)
                        .forEach(match -> ids.add(match.group(1)));
                }
                if (ids.isEmpty()) throw new IllegalStateException("No missing interaction IDs in the supplied log");
                var assets = com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction.getAssetMap();
                var unresolved = new TreeSet<String>();
                for (String id : ids) {
                    var interaction = assets.getAsset(id);
                    if (interaction == null || interaction instanceof com.hypixel.hytale.server.core.modules.interaction.interaction.config.none.simple.SendMessageInteraction)
                        unresolved.add(id);
                }
                if (!unresolved.isEmpty()) throw new IllegalStateException("Unresolved interactions after boot: " + unresolved);
                plugin.getLogger().atInfo().log("ETERNIA_INTERACTIONS_PASS: all %d reported interactions resolved after boot", ids.size());
                return;
            }
            if ("playground-crops".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var missing = new TreeSet<String>();
                int checked = 0;
                for (var block : BlockType.getAssetMap().getAssetMap().values()) {
                    var farming = block.getFarming();
                    if (farming == null || farming.getStages() == null) continue;
                    boolean usesDefault = farming.getStages().values().stream().flatMap(Arrays::stream)
                        .anyMatch(stage -> stage instanceof BlockStateFarmingStageData state && "default".equals(state.getState()));
                    if (usesDefault) {
                        checked++;
                        if (block.getBlockForState("default") == null) missing.add(block.getId());
                    }
                }
                plugin.getLogger().atInfo().log("Crop default state audit checked %d block types. Missing on %s", checked, missing);
                com.hexvane.eterniamod.localplayground.LocalPlayground.nativeSmoke(plugin);
                return;
            }
            if ("boss-prize".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var services=plugin.getServices();
                var winner=UUID.randomUUID();
                services.welcomePlayer(winner,"ContestWinner");
                var tally=new com.hexvane.eterniamod.stats.StatsTally();
                tally.boss(new com.hexvane.eterniamod.stats.StatsTally.BossKill(winner,"arena","gobliterator","hard",java.time.Instant.now()));
                services.stats().apply(tally.drain());
                var commands=com.hypixel.hytale.server.core.command.system.CommandManager.get();
                var sender=com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE;
                for(String mode:List.of("preview","award","award")){
                    commands.handleCommand(sender,"e admin bossprize "+mode+" gobliterator hard 100").join();
                    long balance=services.premium().balance(winner).available();
                    if(balance!=(mode.equals("preview")?0:100))throw new AssertionError("Unexpected Crown balance after "+mode+": "+balance);
                }
                plugin.getLogger().atInfo().log("ETERNIA_BOSS_PRIZE_PASS");
                return;
            }
            if ("pregen".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { pregen(plugin); return; }
            if ("forget-world".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { forgetWorld(plugin); return; }
            if ("town-continue".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { com.hexvane.eterniamod.town.NativeTownContinueSmoke.run(plugin); return; }
            if ("season-activities".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { com.hexvane.eterniamod.activities.NativeSeasonActivitySmoke.run(plugin); return; }
            if ("lands-center".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { landsCenter(plugin); return; }
            com.hexvane.eterniamod.loot.NativeLootChestSmoke.run(plugin);
            if ("loot-chests".equals(System.getenv("ETERNIA_NATIVE_CASE"))) return;
            if ("pack-world".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "guild-station-limits".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "hex-swap".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "crop-hex".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "several-houses".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "restore-changed-ground".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "pack-failure".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "stuck-plots".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "automatic-pack".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "inactive-plot".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "hex-claim-route".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "claims-closed".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "claim-ground-timing".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "restore-late-edit".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "restore-save-failure".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "restore-changed-custody".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "restore-busy-ground".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "restore-twice".equals(System.getenv("ETERNIA_NATIVE_CASE"))
                || "restore-two-homes".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                NativeHexSmoke.run(plugin);
                return;
            }
            if ("town-joins".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { com.hexvane.eterniamod.town.NativeTownJoinsSmoke.run(plugin); return; }
            if ("bare-land".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { com.hexvane.eterniamod.housing.relocation.NativeBareLandSmoke.run(plugin); return; }
            if ("platforms".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { com.hexvane.eterniamod.town.NativePlatformSmoke.run(plugin); return; }
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_LOOT_CHEST_PASS: marked chests stay empty, plain and stocked chests stay shared, stored copies are separate per player and never roll twice");
            World world=com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld("eternia_smoke").join();
            if ("join-landing".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                verifyJoinLanding(plugin, world);
                return;
            }
            if ("station-motion".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.production.NativeStationMotionSmoke.verify(world,com.hypixel.hytale.server.core.universe.Universe.get().getDefaultWorld());
                plugin.getLogger().atInfo().log("ETERNIA_STATION_MOTION_PASS");
                return;
            }
            com.hexvane.eterniamod.collections.NativeMountSmoke.run(world);
            plugin.getLogger().atInfo().log("ETERNIA_MOUNT_PARKED_PASS: ridden mounts survive land falling asleep and waking");
            if ("mount-parked".equals(System.getenv("ETERNIA_NATIVE_CASE"))) return;
            com.hexvane.eterniamod.inventory.NativeInventorySmoke.toolsSurviveWorldChanges(world);
            com.hexvane.eterniamod.inventory.NativeInventorySmoke.healthWaitsForArmor();
            plugin.getLogger().atInfo().log("ETERNIA_WORLD_TOOLS_PASS: worn hotbar tools survive repeated world changes and saves");
            if ("world-tools".equals(System.getenv("ETERNIA_NATIVE_CASE"))) return;
            if ("wardrobe".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                CompletableFuture.runAsync(() -> com.hexvane.eterniamod.collections.WardrobeSmoke.check(world), world).join();
                plugin.getLogger().atInfo().log("ETERNIA_WARDROBE_PASS");
                return;
            }
            if ("random-portal".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                verifyRandomPortal(plugin, world);
                return;
            }
            if ("survival-pickup".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                CompletableFuture.runAsync(() -> com.hexvane.eterniamod.inventory.NativeInventorySmoke.survivalPickup(world), world).join();
                return;
            }
            if ("nameplate-anchor".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                CompletableFuture.runAsync(() -> com.hexvane.eterniamod.nameplate.NameplateRuntime.nativeAnchorSmoke(world), world).join();
                plugin.getLogger().atInfo().log("ETERNIA_NAMEPLATE_ANCHOR_PASS");
                return;
            }
            com.hexvane.eterniamod.inventory.NativeInventorySmoke.run(world);
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_INVENTORY_SAVE_PASS: live components retained without cloning; inventory and custody proof saved together and reloaded");
            String previousGameplay=world.getWorldConfig().getGameplayConfig();var previousTickers=Set.copyOf(world.getWorldConfig().getDisabledFluidTickers());
            var config = new HousingInfrastructure.FileData(1, Map.of(world.getName(), new HousingInfrastructure.WorldPlan("housing",
                List.of(new PlotRect(0,0,6,96),new PlotRect(96,0,6,128)), List.of(new PlotRect(5,8,2,2),new PlotRect(5,40,2,2),new PlotRect(98,48,2,2)), new HousingInfrastructure.Point(6,1,6))));
            Files.writeString(plugin.getDataDirectory().resolve("housing-infrastructure.json"),new Gson().toJson(config)); plugin.getInfrastructure().load();
            com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().join();
            var loads=new ArrayList<CompletableFuture<?>>();
            for(int x=-1;x<=8;x++)for(int z=-1;z<=5;z++)loads.add(world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunk(x,z),com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING));
            CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();
            // Since 0.7.0 a section starts idle whatever its column does; this fixture has no player to wake them.
            loads.clear();for(int x=-1;x<=8;x++)for(int z=-1;z<=5;z++)for(int sy=0;sy<NativeSnapshotStore.MAX_Y/ChunkUtil.SIZE;sy++)loads.add(world.getChunkStore().getChunkSectionReferenceAsync(x,sy,z,com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING));
            CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();

            if ("guild-road-pack".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "guild-road-removal".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.guildroads.NativeGuildRoadSmoke.packOnWorker(plugin,world);
                return;
            }
            com.hexvane.eterniamod.setup.NativeHubSpawnsSmoke.globalRoute(plugin,world);
            if ("managed-npc-loss".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "hub-services".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                CompletableFuture.runAsync(()->{
                    try { com.hexvane.eterniamod.setup.ManagedHubServices.nativeSmoke(plugin,world); }
                    catch(Exception failure){throw new java.util.concurrent.CompletionException(failure);}
                },world).join();
                return;
            }
            if ("terrain-brush".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                var bucket=new com.hypixel.hytale.server.core.modules.interaction.components.CarriedBlock(
                    com.hexvane.eterniamod.customization.GroundBrush.TOOL,null,null);
                var bucketItem=com.hypixel.hytale.server.core.asset.type.item.config.Item.getAssetMap().getAsset(bucket.getCarriedItemId());
                if(bucketItem==null || !bucketItem.getId().equals(com.hexvane.eterniamod.customization.GroundBrush.TOOL)
                    || !bucketItem.getCarryInteractions().keySet().equals(Set.of(com.hypixel.hytale.protocol.InteractionType.Ability1,com.hypixel.hytale.protocol.InteractionType.SwapFrom))) throw new AssertionError("Ground painting pail has active item actions");
                var actor=UUID.randomUUID();
                var plot=com.hexvane.eterniamod.placement.PropWork.world(world,()->{
                    plugin.getRuntime().welcome(actor,"TerrainTester");
                    var id=plugin.getClaims().claim(world,actor,new PlotRect(8,8,24,24),0,HousingRules.Scope.PUBLIC,false,UUID.randomUUID());
                    var soil=com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap().getAsset("Soil_Dirt");
                    for(int x=19;x<=21;x++) for(int z=19;z<=21;z++) for(int y=7;y<=8;y++)
                        com.hexvane.eterniamod.world.ChunkSectionBlockUtil.setBlock(world,x,y,z,soil,0);
                    return id;
                });
                var service=com.hexvane.eterniamod.customization.CustomizationBootstrap.service();
                var first=service.terrain(world,plot,actor,20,8,20,1,true);
                var stale=service.terrain(world,plot,actor,20,8,20,1,true);
                service.confirm(world,first);
                try {
                    service.confirm(world,stale);
                    throw new AssertionError("A stale terrain brush was applied");
                } catch(RuntimeException expected) {
                    Throwable cause=expected;
                    while(cause instanceof java.util.concurrent.CompletionException) cause=cause.getCause();
                    if(!cause.getMessage().contains("changed")) throw expected;
                }
                service.confirm(world,service.terrain(world,plot,actor,20,9,20,1,false));
                service.confirm(world,service.terrain(world,plot,actor,20,8,20,3,true));
                service.confirm(world,service.terrain(world,plot,actor,20,9,20,3,false));
                try {
                    service.terrain(world,plot,actor,8,8,8,3,true);
                    throw new AssertionError("Brush crossed plot border");
                } catch(java.util.concurrent.CompletionException expected) {
                    if(!(expected.getCause() instanceof IllegalStateException cause) || !cause.getMessage().contains("inside your plot")) throw expected;
                }
                var material=service.catalog().paths().stream().filter(path->path.id().equals("cobblestone")).findFirst().orElseThrow();
                service.confirm(world,service.brush(world,plot,actor,19,8,19,3,1,true,material));
                service.confirm(world,service.brush(world,plot,actor,20,8,19,1,2,true,material));
                com.hexvane.eterniamod.placement.PropWork.world(world,()->{
                    for(int x=19;x<=21;x++) for(int z=19;z<=21;z++){
                        String expected=z==19 || x==20 && z==20 ? material.blockId() : "Soil_Dirt";
                        if(!expected.equals(com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,x,8,z).getId()))
                            throw new AssertionError("Unexpected painted ground at "+x+","+z);
                    }
                    return null;
                });
                var stalePaint=service.brush(world,plot,actor,20,8,20,1,1,true,material);
                com.hexvane.eterniamod.placement.PropWork.world(world,()->{
                    var land=com.hexvane.eterniamod.hub.EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(plot);
                    land.addProp(new com.hexvane.eterniamod.hub.HubPlotProp(UUID.randomUUID(),"village_chair",20,9,20,null));
                    return null;
                });
                try {
                    service.confirm(world,stalePaint);
                    throw new AssertionError("Painted through a decoration placed after the brush stroke");
                } catch(IllegalStateException expected) {
                    if(!expected.getMessage().contains("away from your house")) throw expected;
                }
                var grass=service.catalog().paths().stream().filter(path->path.id().equals("grass")).findFirst().orElseThrow();
                var grassCell=new org.joml.Vector3i(19,8,19);
                var dirtCell = new Vector3i(21,8,21);
                PropWork.world(world, () -> {
                    var fern = BlockType.getAssetMap().getAsset("Plant_Fern");
                    ChunkSectionBlockUtil.setBlock(world,21,9,21,fern,0);
                    return null;
                });
                if(service.paintGround(world,plot,actor,grass,List.of(dirtCell),()->true)!=1)
                    throw new AssertionError("Grass paint did not reach exposed dirt beneath a fern");
                PropWork.world(world, () -> {
                    if (!"Soil_Grass".equals(ChunkSectionBlockUtil.blockType(world,21,8,21).getId())
                            || !"Plant_Fern".equals(ChunkSectionBlockUtil.blockType(world,21,9,21).getId()))
                        throw new AssertionError("Grass paint must preserve the growing fern");
                    return null;
                });
                var protectedCell=new org.joml.Vector3i(20,8,20);
                var outside=new org.joml.Vector3i(7,8,7);
                var stroke=java.util.List.of(grassCell,protectedCell,outside);
                if(service.paintGround(world,plot,actor,grass,stroke,()->true)!=1
                    || service.paintGround(world,plot,actor,grass,stroke,()->true)!=0)
                    throw new AssertionError("Expected exactly one unprotected ground block to change");
                com.hexvane.eterniamod.placement.PropWork.world(world,()->{
                    var blades=com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap().getAsset("Plant_Grass_Lush_Short");
                    if(blades==null || !com.hexvane.eterniamod.world.ChunkSectionBlockUtil.setBlock(world,19,9,19,blades,0))
                        throw new AssertionError("Could not plant grass for the mower");
                    return null;
                });
                if(service.paintGround(world,plot,actor,null,stroke,()->true)!=1)
                    throw new AssertionError("Expected mower to cut the grass blades");
                com.hexvane.eterniamod.placement.PropWork.world(world,()->{
                    if(!grass.blockId().equals(com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,19,8,19).getId())
                        || com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,19,9,19)!=com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.EMPTY)
                        throw new AssertionError("Mowing must preserve grass soil");
                    return null;
                });
                for(boolean raise : List.of(true,false)) {
                    if(service.editGround(world,plot,actor,null,raise,stroke,()->true)!=1)
                        throw new AssertionError("Terrain brush must edit only the exposed, owned column");
                    PropWork.world(world,()->{
                        int top=raise?9:8;
                        if(!grass.blockId().equals(ChunkSectionBlockUtil.blockType(world,19,top,19).getId())
                            || ChunkSectionBlockUtil.blockType(world,19,top+1,19)!=BlockType.EMPTY)
                            throw new AssertionError("Unexpected terrain brush surface height");
                        return null;
                    });
                }
                var lowerCell=new Vector3i(21,8,20);
                var oneStroke=List.of(grassCell,lowerCell,protectedCell,outside);
                service.paintGround(world,plot,actor,grass,List.of(lowerCell),()->true);
                if(service.editGround(world,plot,actor,null,true,List.of(grassCell),()->true)!=1
                    || service.editGround(world,plot,actor,null,false,List.of(lowerCell),()->true)!=1
                    || service.paintGround(world,plot,actor,material,oneStroke,()->true)!=2)
                    throw new AssertionError("One stroke must paint raised and lowered grass while respecting protected columns");
                PropWork.world(world,()->{
                    if(!material.blockId().equals(ChunkSectionBlockUtil.blockType(world,19,9,19).getId())
                        || !material.blockId().equals(ChunkSectionBlockUtil.blockType(world,21,7,20).getId()))
                        throw new AssertionError("Material was not applied to both exposed heights");
                    var ring=BlockType.getAssetMap().getAsset(com.hexvane.eterniamod.customization.GroundBrush.TOOL).getBlockForState("Cursor");
                    if(ring==null || !ring.getCustomModel().endsWith("Ring.blockymodel")) throw new AssertionError("Missing brush cursor");
                    return null;
                });
                plugin.getLogger().atInfo().log("ETERNIA_TERRAIN_BRUSH_PASS");
                return;
            }
            if ("crop-quests".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.activities.NativeCropQuestSmoke.run(plugin,world);
                return;
            }
            if ("plushie-props".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { NativePlushiePropsSmoke.run(plugin,world); return; }
            if ("furniture-catalog".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { NativeFurnitureSmoke.catalog(); return; }
            if ("starter-furniture".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "yard-trees".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                NativeFurnitureSmoke.run(plugin,world);
                return;
            }
            if ("house-recovery-worker".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                NativeHouseRecoverySmoke.worker(plugin,world);
                return;
            }
            if ("log-cabin-preview".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.placement.NativeCabinPreviewSmoke.run(plugin,world);
                return;
            }
            if ("log-cabin-porch".equals(System.getenv("ETERNIA_NATIVE_CASE"))) { NativePorchSmoke.run(plugin,world); return; }
            if ("town-houses".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.town.NativeTownHousesSmoke.run(plugin,world);
                return;
            }
            if ("town-gate-staff".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                com.hexvane.eterniamod.town.NativeGateStaffSmoke.run(plugin,world);
                return;
            }
            if ("rapid-houses".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "house-grass".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "starter-guild-hall".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "house-ground".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "rectangle-restore".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                NativeHouseGroundSmoke.run(plugin, world);
                return;
            }
            if ("prop-roundtrip".equals(System.getenv("ETERNIA_NATIVE_CASE")) || "station-restart".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                propRoundTrip(plugin, world);
                return;
            }
            if ("mailbox-flags".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                mailboxFlags(plugin,world);
                return;
            }
            if ("alpha-reset".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                exerciseAlphaReset(plugin, world);
                return;
            }
            var result=new CompletableFuture<Void>();
            world.execute(()-> {try {
                com.hexvane.eterniamod.setup.NativeHubSpawnsSmoke.run(plugin,world);
                com.hexvane.eterniamod.boundary.NativeBoundarySmoke.validate(world);
                com.hexvane.eterniamod.customization.HubBuildMode.nativeSmoke(plugin,world);
                plugin.getLogger().atInfo().log("ETERNIA_NATIVE_BOUNDARY_SIDES_PASS: all four sides and protected public paving support the visual border");
                long personalStarted=System.nanoTime();exercise(plugin,world);
                plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: personal custody complete; durationMs="+TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-personalStarted));
                com.hexvane.eterniamod.setup.paving.RoadPaving.nativeSmoke(plugin,world);
                com.hexvane.eterniamod.pathtool.SplineRoadTool.nativeSmoke(plugin,world);
                com.hexvane.eterniamod.setup.ManagedHubServices.nativeSmoke(plugin,world);
                NativeGuildSmoke.exercise(plugin,world);result.complete(null);
            } catch(Throwable failure) { result.completeExceptionally(failure); }});
            result.join();
            NativeHexSmoke.run(plugin);
            Files.writeString(plugin.getDataDirectory().resolve("housing-infrastructure.json"),new Gson().toJson(new HousingInfrastructure.FileData(1,Map.of())));plugin.getInfrastructure().load();
            com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().join();
            if(!previousGameplay.equals(world.getWorldConfig().getGameplayConfig())||!previousTickers.equals(world.getWorldConfig().getDisabledFluidTickers()))throw new IllegalStateException("Removing the housing role did not restore prior native world policy");
            com.hexvane.eterniamod.localplayground.LocalPlayground.nativeSmoke(plugin);
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: policy restoration complete; totalDurationMs="+TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            // Check the rig last so an independent artwork mismatch does not prevent housing checks.
            // A mismatch still fails the complete smoke.
            NativeProwlSmoke.validate(plugin);
        } catch(Exception failure) { throw new CompletionException(failure); }
    }
    private static void verifyJoinLanding(EterniaModPlugin plugin, World world) throws java.io.IOException {
        var services = plugin.getServices();
        UUID first = UUID.randomUUID(), returning = UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(first, "FirstArrival");
        services.accounts().recordAuthenticatedLogin(returning, "ReturningArrival");
        services.accounts().markIntroduced(returning);
        var firstSpot = new JoinSpawns.Spot(world.getName(), 8.5, 1, 8.5, 0);
        var returningSpot = new JoinSpawns.Spot(world.getName(), 20.5, 1, 20.5, 0);
        plugin.getJoinSpawns().set(JoinSpawns.Kind.FIRST_JOIN, firstSpot);
        plugin.getJoinSpawns().set(JoinSpawns.Kind.NEWCOMER, returningSpot);
        TravelLanding.load(world, new org.joml.Vector3d(16, 1, 16), 10).join();
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var writer = CompletableFuture.runAsync(() -> services.store().transaction(tx -> {
            entered.complete(null);
            release.orTimeout(15, java.util.concurrent.TimeUnit.SECONDS).join();
            return null;
        }), Thread.ofPlatform().daemon().name("join-landing-test-writer")::start);
        try {
            entered.orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();
            var firstLanding = plugin.getTravel().joinLanding(first);
            var returningLanding = plugin.getTravel().joinLanding(returning);
            CompletableFuture.allOf(firstLanding, returningLanding).orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();
            if (firstLanding.join() == null || returningLanding.join() == null ||
                firstLanding.join().world() != world || returningLanding.join().world() != world ||
                !firstLanding.join().point().equals(new org.joml.Vector3d(firstSpot.x(), firstSpot.y(), firstSpot.z())) ||
                !returningLanding.join().point().equals(new org.joml.Vector3d(returningSpot.x(), returningSpot.y(), returningSpot.z())))
                throw new AssertionError("Plotless players did not reach their configured join spots");
        } finally {
            release.complete(null);
            writer.join();
        }
        plugin.getLogger().atInfo().log("ETERNIA_JOIN_LANDING_PASS");
    }

    private static void verifyRandomPortal(EterniaModPlugin plugin, World first) throws java.io.IOException {
        var second = com.hexvane.eterniamod.localplayground.LocalPlayground.createFlatWorld("second_survival").join();
        var infra = plugin.getInfrastructure();
        var survival = new HousingInfrastructure.WorldPlan("adventure", List.of(), List.of(), null);
        infra.saveWorld(infra.snapshot().revision(), second.getName(), survival);
        for (String role : List.of("hub", "housing", "adventure")) {
            infra.saveWorld(infra.snapshot().revision(), first.getName(), survival.withRole(role, role.equals("housing")));
            var cards = new ArrayList<com.hexvane.eterniamod.ui.IllustratedMenuPage.Card>();
            WorldDestinationsMenu.addRandomSpot(plugin, first.getName(), null, (r,s) -> {}, cards);
            var expected = role.equals("adventure") ? List.of("Random spot in " + WorldDisplayNames.name(first.getName())) : List.of();
            if (!cards.stream().map(card -> card.title()).toList().equals(expected))
                throw new IllegalStateException("Wrong random destinations for " + role);
        }
    }

    private static void mailboxFlags(EterniaModPlugin plugin, World world) throws Exception {
        UUID owner = UUID.randomUUID(), sender = UUID.randomUUID();
        plugin.getRuntime().welcome(owner,"MailboxOwner");
        plugin.getRuntime().welcome(sender,"MailboxSender");
        var property = plugin.getClaims().submitRectangle(world,owner,new PlotRect(8,8,24,24),0,HousingRules.Scope.PUBLIC,false,UUID.randomUUID()).join();
        var homeLanding = plugin.getTravel().housingLanding(owner, world).join();
        if (homeLanding == null || homeLanding.world() != world || !new PlotRect(7,7,26,26).contains((int)Math.floor(homeLanding.point().x), (int)Math.floor(homeLanding.point().z)))
            throw new AssertionError("The housing world did not take an owner to their plot: " + homeLanding);
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin));
        var plot = PropWork.world(world, () -> manager.getPlot(property));
        var mailbox = plugin.getPropCatalog().get("qa_mailbox");
        var prefab = PrefabResolveUtil.resolvePrefabBuffer(mailbox.getPrefabPath());
        var instance = PropWork.world(world, () -> PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,plot.snapshot(),owner,mailbox,
            new Vector3i(20,2,20),Rotation.None,prefab,Owner.player(owner),null,() -> {})).join();
        var mail = plugin.getServices().mail();
        var letter = mail.send(sender,owner,"Mail flag test","A letter for your mailbox.",List.of(),"mailbox-flag-fixture");
        for (int phase = 0; phase < 3; phase++) {
            boolean raised = phase != 1;
            if (!raised) mail.markRead(owner,letter.id());
            int x = phase == 2 ? 22 : 20;
            if (phase == 2) {
                PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPackageCommit.packOnPlot(plugin,world,manager,plot,
                    plot.snapshot(),owner,plot.getProps().getFirst(),() -> {},custody -> false)).join();
                var moved = PropWork.world(world, () -> PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,plot.snapshot(),owner,mailbox,
                    new Vector3i(x,2,20),Rotation.None,prefab,Owner.player(owner),instance,() -> {})).join();
                if (!instance.equals(moved)) throw new AssertionError("Moving the mailbox changed its identity");
                mail.send(sender,owner,"Moved mailbox","A letter at the new address.",List.of(),"mailbox-move-fixture");
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (true) {
                world.getChunkStore().getChunkSectionReferenceAsync(0,0,0,com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags.SET_TICKING).join();
                if (PropWork.world(world, () -> {
                    var block = ChunkSectionBlockUtil.blockType(world,x,2,20);
                    return block != null && (raised ? "Mail".equals(block.getStateForBlock(block)) : "Eternia_QA_Mailbox".equals(block.getId()))
                        && block.getInteractions().containsKey(com.hypixel.hytale.protocol.InteractionType.Use);
                })) break;
                if (System.nanoTime() >= deadline) throw new AssertionError("Mailbox flag did not reach raised=" + raised);
                Thread.sleep(150);
            }
        }
        plugin.getLogger().atInfo().log("ETERNIA_MAILBOX_FLAG_PASS");
    }

    private static void propRoundTrip(EterniaModPlugin plugin, World world) {
        // Nobody stands in this world, so without this its ground unloads part way through the check.
        PropWork.world(world, () -> { world.getWorldConfig().setCanUnloadChunks(false); return null; });
        CompletableFuture.runAsync(() -> verifyGrassPlacementSurface(world), world).join();
        var actor = UUID.randomUUID();
        var owner = Owner.player(actor);
        var services = plugin.getServices();
        plugin.getRuntime().welcome(actor, "PropFixture");
        var property = PropWork.world(world, () -> plugin.getClaims().claim(world, actor, new PlotRect(8,8,24,24), 0, HousingRules.Scope.PUBLIC, false, UUID.randomUUID()));
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var plot = PropWork.world(world, () -> manager.getPlot(property));
        CompletableFuture.runAsync(() -> com.hexvane.eterniamod.customization.HubBuildMode.nativeClaimBreakSmoke(plugin, world, 20, 20), world).join();
        var id = "potion_shelf";
        services.ownership().grant(new OwnershipService.GrantRequest("fixture-shelf", owner, "eternia:prop/" + id, OwnershipService.Kind.QUANTITY, 1, null));
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(plugin.getPropCatalog().get(id).getPrefabPath());
        var source = PropWork.world(world, () -> {
            var def = plugin.getPropCatalog().get(id);
            ChunkSectionBlockUtil.setBlockByKey(world,20,1,20,"Soil_Grass",0);
            var bare = BuildingPlacementAnchorUtil.pickAnchor(world,new com.hypixel.hytale.protocol.BlockPosition(20,1,20));
            ChunkSectionBlockUtil.setBlockByKey(world,20,2,20,"Plant_Grass_Lush_Short",0);
            var aimed = BuildingPlacementAnchorUtil.pickAnchor(world,new com.hypixel.hytale.protocol.BlockPosition(20,2,20));
            if (!bare.equals(aimed) || !"Plant_Grass_Lush_Short".equals(ChunkSectionBlockUtil.blockType(world,20,2,20).getId()))
                throw new IllegalStateException("Shelf kit moved above the grass blades");
            var refusal = PropPlacementValidator.geometry(world,plot,aimed,Rotation.None,def);
            if (refusal != null) throw new IllegalStateException("Grass blocked the shelf preview: " + refusal);
            return def.resolvePrefabAnchorWorld(aimed,Rotation.None);
        });
        UUID original = null;
        try {
            for (int i = 0; i < 3; i++) {
                long start = System.nanoTime();
                UUID packedInstance = original;
                boolean savingDuringCheck = i == 0;
                var checks = new java.util.concurrent.atomic.AtomicInteger();
                var instance = underStorageContention(plugin,world,actor,property, () ->
                    com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,
                        plot.snapshot(),actor,plugin.getPropCatalog().get(id),source,Rotation.None,
                        buffer,owner,packedInstance,() -> {
                            world.getEntityStore().getStore().assertThread();
                            if (savingDuringCheck && checks.getAndIncrement() == 0) {
                                var chunk = com.hexvane.eterniamod.world.ChunkSectionBlockUtil.worldChunkIfInMemory(world,20,20);
                                if (!chunk.isSaving()) {
                                    chunk.setSaving(true);
                                    CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS, world).execute(() -> chunk.setSaving(false));
                                }
                            }
                        }));
                if (savingDuringCheck && checks.get() < 2) throw new IllegalStateException("Placement did not recheck after a chunk save");
                if (!PropWork.world(world, () -> "Furniture_Crude_Shelf".equals(ChunkSectionBlockUtil.blockType(world,20,2,20).getId())))
                    throw new IllegalStateException("Shelf did not replace the blade directly above the soil");
                long placed = System.nanoTime();
                if (original != null && !original.equals(instance)) throw new IllegalStateException("Repeated placement minted another shelf");
                original = instance;
                underStorageContention(plugin,world,actor,property, () ->
                    com.hexvane.eterniamod.placement.PropPackageCommit.packOnPlot(plugin,world,manager,plot,
                        plot.snapshot(),actor,plot.getProps().getFirst(),() -> world.getEntityStore().getStore().assertThread(),custody -> false));
                if (!PropWork.world(world, () -> "Plant_Grass_Lush_Short".equals(ChunkSectionBlockUtil.blockType(world,20,2,20).getId())
                    && "Soil_Grass".equals(ChunkSectionBlockUtil.blockType(world,20,1,20).getId())))
                    throw new IllegalStateException("Packing the shelf did not restore the grass blade and its soil");
                long packed = System.nanoTime();
                var items = services.provenance().instances(property);
                if (!PropWork.world(world, () -> plot.getProps().isEmpty()) || !services.journal().unfinished().isEmpty() || items.size() != 1 || !items.getFirst().owner().equals(owner) || !items.getFirst().state().equals("PACKED"))
                    throw new IllegalStateException("Packing did not return the original shelf");
                plugin.getLogger().atInfo().log("ETERNIA_PROP_ROUNDTRIP placeMs=%d pickupMs=%d", (placed-start)/1_000_000, (packed-placed)/1_000_000);
            }
            verifyFilledChestMove(plugin, world, plot, manager, actor);
            var farm = plugin.getPropCatalog().get("station_farmer");
            var farmBuffer = PrefabResolveUtil.resolvePrefabBuffer(farm.getPrefabPath());
            services.ownership().grant(new OwnershipService.GrantRequest("fixture-farm", owner, "eternia:prop/station_farmer", OwnershipService.Kind.QUANTITY, 1, null));
            UUID previous = null;
            for (int i = 0; i < 2; i++) {
                UUID packedId = previous;
                UUID instance = underStorageContention(plugin,world,actor,property, () ->
                    com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,plot.snapshot(),actor,
                        farm,new Vector3i(20,2,20),Rotation.None,farmBuffer,owner,packedId,() -> {}));
                if (previous != null && !previous.equals(instance)) throw new IllegalStateException("Station identity changed on replacement");
                previous = instance;
                var runtime = com.hexvane.eterniamod.production.ProductionRuntime.get();
                PropWork.world(world, () -> com.hexvane.eterniamod.production.ProductionRuntime.placed(plugin,world,plot,instance,farm,null)).join();
                var station = runtime.stationsOf(property).stream().filter(s -> instance.equals(s.id())).findFirst().orElseThrow();
                if (i == 0) {
                    var remote = com.hypixel.hytale.server.core.universe.Universe.get().getDefaultWorld();
                    if (remote == null || remote == world) throw new IllegalStateException("A separate Journal world is required");
                    synchronized (station) { station.progress().level = runtime.rules().milestones()[0]; }
                    if (!CompletableFuture.supplyAsync(() -> runtime.showTier(remote, station, actor), remote)
                        .thenCompose(result -> result).get(20, TimeUnit.SECONDS) || station.row.tierShown != 2
                        || !services.provenance().find(instance).orElseThrow().state().equals("PLACED"))
                        throw new IllegalStateException("Remote milestone did not rebuild the original Crop Plot in its own world");
                    plugin.getLogger().atInfo().log("ETERNIA_NATIVE_REMOTE_STATION_TIER_PASS");
                    synchronized (station) { station.progress().level = 25; }
                    if ("station-restart".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
                        com.hexvane.eterniamod.production.NativeStationRestartSmoke.prepare(plugin, runtime, station, actor);
                        return;
                    }
                    if (!underStorageContention(plugin,world,actor,property, () -> runtime.showTier(world,station,actor))
                            || station.row.tierShown != 3 || !services.provenance().find(instance).orElseThrow().state().equals("PLACED"))
                        throw new IllegalStateException("Level 25 Crop Plot lost its building or its identity");
                } else {
                    // Reproduce an old interrupted upgrade: custody is packed, but its plot entry survived.
                    var snapshot = PropWork.world(world,plot::snapshot);
                    var op = NativePlacementTransactions.pickup(plugin,world,snapshot,actor,instance);
                    NativePlacementTransactions.complete(plugin,op);
                }
                underStorageContention(plugin,world,actor,property, () ->
                    com.hexvane.eterniamod.placement.PropPackageCommit.packOnPlot(plugin,world,manager,plot,
                        plot.snapshot(),actor,plot.getProps().getFirst(),() -> {},custody -> false));
                if (station.row.placed || runtime.stationsOf(property).contains(station)
                    || !services.provenance().find(instance).orElseThrow().state().equals("PACKED"))
                    throw new IllegalStateException("Packed station still active");
            }
            var shelves = new HashSet<UUID>();
            for (var position : List.of(source, new Vector3i(source).add(6,0,0))) {
                shelves.add(PropWork.world(world, () -> PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,
                    plot.snapshot(),actor,plugin.getPropCatalog().get(id),position,Rotation.None,buffer,owner,null,()->{})).join());
            }
            if (shelves.size()!=2 || !shelves.contains(original) || shelves.stream().anyMatch(shelf -> {
                var item = services.provenance().find(shelf).orElseThrow();
                return !item.state().equals("PLACED") || !item.sourceReference().equals("unlock:eternia:prop/potion_shelf");
            })) throw new IllegalStateException("One shelf unlock must furnish two places without copying a packed instance");
            plugin.getLogger().atInfo().log("ETERNIA_REUSABLE_SHELF_PASS");
        } catch (Exception error) { throw new CompletionException(error); }
    }

    private static void verifyFilledChestMove(EterniaModPlugin plugin, World world, HubPlotRecord plot,
            HubPlotManager manager, UUID actor) throws java.io.IOException {
        var path = plugin.getDataDirectory().resolve("smoke_chest.prefab.json");
        Files.writeString(path, """
            {"version":8,"anchorX":0,"anchorY":0,"anchorZ":0,"blocks":[{"x":0,"y":0,"z":0,"name":"Furniture_Goblin_Chest_Small"}],"entities":[],"fluids":[]}
            """);
        var buffer = com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferUtil.getCached(path);
        var def = com.hexvane.eterniamod.prop.PropDefinition.create("smoke_chest", "Test chest", path.getFileName().toString());
        plugin.getPropCatalog().register(def);
        var owner = Owner.player(actor);
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("fixture-chest", owner,
            "eternia:prop/smoke_chest", OwnershipService.Kind.QUANTITY, 1, null));
        var source = new Vector3i(16, 2, 16);
        var target = new Vector3i(24, 2, 24);
        var instance = PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(
            plugin, world, manager, plot, plot.snapshot(), actor, def, source, Rotation.None, buffer, owner, null, () -> {})).join();
        PropWork.world(world, () -> chestInventory(world, source).addItemStackToSlot((short) 2,
            new com.hypixel.hytale.server.core.inventory.ItemStack("Ingredient_Bar_Gold", 7)));
        var plotSnapshot = PropWork.world(world, plot::snapshot);
        try {
            NativePlacementTransactions.pickup(plugin, world, plotSnapshot, actor, instance, () ->
                chestInventory(world, source).addItemStackToSlot((short) 2,
                    new com.hypixel.hytale.server.core.inventory.ItemStack("Ingredient_Bar_Gold", 1)));
            throw new IllegalStateException("Packing ignored a chest edit after capture");
        } catch (RuntimeException failure) {
            Throwable cause = failure;
            while (cause.getCause() != null) cause = cause.getCause();
            if (!"The decoration changed while packing.".equals(cause.getMessage())) throw failure;
        }
        if (!plugin.getServices().provenance().find(instance).orElseThrow().state().equals("PLACED")
                || !plugin.getServices().journal().unfinished().isEmpty())
            throw new IllegalStateException("Rejected chest pickup changed custody or left a recovery lock");
        PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPackageCommit.packOnPlot(plugin, world, manager,
            plot, plot.snapshot(), actor, plot.getProps().getFirst(), () -> {}, custody -> false)).join();
        if (PropWork.world(world, () -> com.hypixel.hytale.server.core.modules.block.BlockModule.getBlockEntity(world, source.x, source.y, source.z) != null))
            throw new IllegalStateException("Packed chest still exists at the original spot");
        try {
            PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(plugin, world,
                manager, plot, plot.snapshot(), actor, def, target, Rotation.Ninety, buffer, owner, instance, () -> {})).join();
            throw new IllegalStateException("Rotation discarded the contents of a filled chest");
        } catch (CompletionException expected) {
            if (!(expected.getCause() instanceof IllegalStateException cause) || !cause.getMessage().contains("still holds items")) throw expected;
        }
        var moved = PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(
            plugin, world, manager, plot, plot.snapshot(), actor, def, target, Rotation.None, buffer, owner, instance, () -> {})).join();
        boolean intact = PropWork.world(world, () -> {
            var inventory = chestInventory(world, target);
            var stack = inventory.getItemStack((short) 2);
            if (stack == null || !"Ingredient_Bar_Gold".equals(stack.getItemId()) || stack.getQuantity() != 8) return false;
            inventory.removeItemStackFromSlot((short) 2);
            return inventory.isEmpty();
        });
        if (!instance.equals(moved) || !intact) throw new IllegalStateException("Moved chest lost its identity or contents");
        PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPackageCommit.packOnPlot(plugin, world, manager,
            plot, plot.snapshot(), actor, plot.getProps().getFirst(), () -> {}, custody -> false)).join();
        var turned = PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(
            plugin, world, manager, plot, plot.snapshot(), actor, def, source, Rotation.Ninety, buffer, owner, instance, () -> {})).join();
        if (!instance.equals(turned) || !PropWork.world(world, () -> chestInventory(world, source).isEmpty()))
            throw new IllegalStateException("An emptied chest did not rotate safely");
        PropWork.world(world, () -> com.hexvane.eterniamod.placement.PropPackageCommit.packOnPlot(plugin, world, manager,
            plot, plot.snapshot(), actor, plot.getProps().getFirst(), () -> {}, custody -> false)).join();
        plugin.getLogger().atInfo().log("ETERNIA_FILLED_CHEST_MOVE_PASS");
    }

    private static com.hypixel.hytale.server.core.inventory.container.ItemContainer chestInventory(World world, Vector3i pos) {
        var ref = com.hypixel.hytale.server.core.modules.block.BlockModule.getBlockEntity(world, pos.x, pos.y, pos.z);
        return world.getChunkStore().getStore().getComponent(ref,
            com.hypixel.hytale.server.core.modules.block.components.ItemContainerBlock.getComponentType()).getItemContainer();
    }

    private static void verifyGrassPlacementSurface(World world) {
        var ground = new Vector3i(22, 12, 22);
        var above = new Vector3d(22.5, 15.5, 22.5);
        var down = new Vector3d(0, -1, 0);
        if (!ChunkSectionBlockUtil.setBlockByKey(world, 22, 12, 22, "Soil_Grass", 0)
                || !ground.equals(PropCarry.placementSurface(world, above, down)))
            throw new IllegalStateException("Placement did not target bare grass soil");
        var soilAnchor = BuildingPlacementAnchorUtil.pickAnchor(world, new com.hypixel.hytale.protocol.BlockPosition(22, 12, 22));
        var wall = new Vector3i(23, 13, 22);
        if (!ChunkSectionBlockUtil.setBlockByKey(world, wall.x, wall.y, wall.z, "Rock_Stone", 0))
            throw new IllegalStateException("Could not prepare the wall behind grass blades");
        var grassTypes = BlockType.getAssetMap().getAssetMap().values().stream()
            .filter(block -> block.getId().startsWith("Plant_Grass_")).toList();
        if (grassTypes.isEmpty()) throw new IllegalStateException("No native grass blade types loaded");
        var side = new Vector3d(20.5, 13.5, 22.5);
        var east = new Vector3d(1, 0, 0);
        var bladeCell = new com.hypixel.hytale.protocol.BlockPosition(22, 13, 22);
        for (var grass : grassTypes) {
            if (!ChunkSectionBlockUtil.setBlock(world, 22, 13, 22, grass, 0)
                    || !ground.equals(PropCarry.placementSurface(world, above, down))
                    || !soilAnchor.equals(BuildingPlacementAnchorUtil.pickAnchor(world, bladeCell))
                    || !wall.equals(PropCarry.placementSurface(world, side, east)))
                throw new IllegalStateException("Placement targeted grass instead of its soil or the wall: " + grass.getId());
        }
        EterniaModPlugin.get().getLogger().atInfo().log("Verified placement targets for %d grass blade types", grassTypes.size());
    }

    private static <T> T underStorageContention(EterniaModPlugin plugin, World world, UUID actor,
            UUID property, java.util.function.Supplier<CompletableFuture<T>> action) throws Exception {
        var held = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();

        var holder = CompletableFuture.runAsync(() -> plugin.getServices().batch(() -> {
            held.complete(null);
            release.orTimeout(10,TimeUnit.SECONDS).join();
            return null;
        }), Thread.ofVirtual()::start);
        try {
            held.get(5,TimeUnit.SECONDS);
            var pending = CompletableFuture.supplyAsync(action,world).get(2,TimeUnit.SECONDS);
            if (!PropWork.pending(actor)) throw new IllegalStateException("Player action was not admitted");
            if (!PropWork.submit(actor,property,() -> true).isCompletedExceptionally())
                throw new IllegalStateException("Duplicate click was admitted");
            long longestHeartbeat = 0;
            for (int i=0;i<3;i++) {
                Thread.sleep(75);
                long sent = System.nanoTime();
                CompletableFuture.runAsync(() -> {
                    var chunks = world.getChunkStore().getStore();
                    chunks.assertThread();
                    var section = com.hexvane.eterniamod.world.ChunkSectionBlockUtil.sectionRefAt(world,20,2,20);
                    chunks.getComponent(section,com.hypixel.hytale.server.core.universe.world.chunk.section.ChunkSection.getComponentType()).resetActiveTimer();
                    chunks.tryRemoveComponent(section,com.hypixel.hytale.server.core.universe.world.storage.ChunkStore.REGISTRY.getNonTickingComponentType());
                },world).get(1,TimeUnit.SECONDS);
                longestHeartbeat = Math.max(longestHeartbeat,System.nanoTime()-sent);
                if (pending.isDone()) throw new IllegalStateException("Decoration completed while the store was held");
            }
            plugin.getLogger().atInfo().log("ETERNIA_PROP_WORLD_RESPONSIVE callbacks=3 maxDispatchMs=%d",TimeUnit.NANOSECONDS.toMillis(longestHeartbeat));
            release.complete(null);
            return pending.get(15,TimeUnit.SECONDS);
        } finally { release.complete(null); holder.join(); }
    }
    private static void exerciseAlphaReset(EterniaModPlugin plugin, World world) throws Exception {
        var services = plugin.getServices();
        UUID target = UUID.randomUUID(), neighbor = UUID.randomUUID();
        plugin.getRuntime().welcome(target, "ResetTester");
        plugin.getRuntime().welcome(neighbor, "ResetNeighbor");
        services.accounts().markIntroduced(target);
        services.accounts().markIntroduced(neighbor);
        var storage = com.hypixel.hytale.server.core.universe.Universe.get().getPlayerStorage();
        for (UUID fixture : List.of(target, neighbor)) {
            var holder = com.hypixel.hytale.server.core.universe.world.storage.EntityStore.REGISTRY.newHolder();
            var inventory = new com.hypixel.hytale.server.core.inventory.InventoryComponent.Storage((short) 8);
            inventory.getInventory().addItemStack(new com.hypixel.hytale.server.core.inventory.ItemStack("Soil_Grass", 3));
            holder.addComponent(com.hypixel.hytale.server.core.inventory.InventoryComponent.Storage.getComponentType(), inventory);
            storage.save(fixture, holder, true).join();
        }
        var plot = CompletableFuture.supplyAsync(() -> plugin.getClaims().claim(world, target,
            new PlotRect(8, 8, 24, 24), 0, HousingRules.Scope.PUBLIC, false, UUID.randomUUID()), world).join();
        String pass = SeasonService.BETA_PASS, content = "eternia:prop/potion_shelf";
        var owner = Owner.player(target);
        services.seasons().register(new SeasonService.Definition(pass, "Local beta fixture",
            java.util.stream.LongStream.rangeClosed(1,25).boxed().toList(),
            List.of(new SeasonService.Reward(SeasonService.Track.FREE,1,0,content,OwnershipService.Kind.QUANTITY,1)), List.of()));
        services.seasons().select(target, pass);
        services.seasons().recordActivity(new SeasonService.Activity(UUID.randomUUID(), target, SeasonService.ActivityKind.MINE,
            "ore", 1, 2, "mine:reset-fixture", true));
        services.seasons().claimReward(target, pass, SeasonService.Track.FREE, 1, 0);
        var def = plugin.getPropCatalog().get("potion_shelf");
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
        var instances = new ArrayList<UUID>();
        for (int x : List.of(16, 23)) {
            var instance = PropWork.world(world, () -> {
                var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
                var record = manager.getPlot(plot);
                return com.hexvane.eterniamod.placement.PropPlacementCommit.placeOnPlot(plugin, world, manager, record,
                    record.snapshot(), target, def, new Vector3i(x,2,20), Rotation.None, buffer, owner, null, () -> {});
            }).join();
            if (instances.contains(instance) || services.ownership().available(owner, content) != 1 ||
                !services.provenance().find(instance).orElseThrow().state().equals("PLACED"))
                throw new IllegalStateException("Each beta decoration copy must retain the same season unlock");
            instances.add(instance);
        }
        services.playtest().recordAlphaTester(target, "ResetTester");
        com.hypixel.hytale.server.core.command.system.CommandManager.get().handleCommand(
            com.hypixel.hytale.server.core.console.ConsoleSender.INSTANCE, "eternia admin resetplayer resettester confirm").join();
        if (!PlayerReset.pending(services).contains(target)) throw new IllegalStateException("Username command did not schedule the reset");
        var fixture = new ArrayList<>(List.of(target.toString(), neighbor.toString(), plot.toString(), world.getName()));
        instances.forEach(instance -> fixture.add(instance.toString()));
        Files.write(plugin.getDataDirectory().resolve("alpha-reset-fixture.txt"), fixture);
        plugin.getLogger().atInfo().log("ETERNIA_ALPHA_RESET_QUEUED: restart this isolated fixture to verify");
    }

    private static void verifyResetAfterRestart(EterniaModPlugin plugin) {
        try {
            var ids = Files.readAllLines(plugin.getDataDirectory().resolve("alpha-reset-fixture.txt"));
            var target = UUID.fromString(ids.get(0));
            var neighbor = UUID.fromString(ids.get(1));
            var plot = UUID.fromString(ids.get(2));
            var universe = com.hypixel.hytale.server.core.universe.Universe.get();
            var world = universe.getWorld(ids.get(3));
            var storage = universe.getPlayerStorage();
            var services = plugin.getServices();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            while (PlayerReset.pending(services).contains(target) && System.nanoTime() < deadline) Thread.sleep(100);
            if (PlayerReset.pending(services).contains(target)) throw new IllegalStateException("Scheduled reset was not completed after restart");
            if (storage.getPlayers().contains(target) || !storage.getPlayers().contains(neighbor))
                throw new IllegalStateException("The player's native inventory was not reset in isolation");
            if (services.accounts().find(target).isPresent() || services.housing().slot(plot).isPresent()
                    || !services.accounts().find(neighbor).orElseThrow().introduced() || !services.playtest().isAlphaTester(target))
                throw new IllegalStateException("Reset did not isolate the target's account and plot");
            if (CompletableFuture.supplyAsync(() -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(plot) != null, world).join())
                throw new IllegalStateException("The native plot still exists");
            plugin.getRuntime().welcome(target, "ResetTester");
            if (ids.subList(4,ids.size()).stream().map(UUID::fromString).anyMatch(id -> services.provenance().find(id).isPresent())
                    || services.ownership().available(Owner.player(target), "eternia:prop/potion_shelf") != 1
                    || !services.seasons().isClaimed(target, SeasonService.BETA_PASS, SeasonService.Track.FREE, 1, 0))
                throw new IllegalStateException("Reset lost or duplicated the placed beta reward");
            if (services.accounts().find(target).orElseThrow().introduced() || !PlayerReset.pending(services).isEmpty())
                throw new IllegalStateException("Reset did not return the player to onboarding");
            plugin.getLogger().atInfo().log("ETERNIA_ALPHA_RESET_PASS: native personal plot cleared, neighbor retained, normal welcome restored");
        } catch (Exception failure) { throw new CompletionException(failure); }
    }
    private static void exercise(EterniaModPlugin plugin,World world) throws Exception {
        world.getWorldConfig().setSpawningNPC(false); world.getWorldConfig().setBlockTicking(false);
        if(world.getGameplayConfig().getWorldConfig().isBlockPlacementAllowed()||world.getGameplayConfig().getWorldConfig().isBlockGatheringAllowed()||!world.getWorldConfig().getDisabledFluidTickers().contains("Fluid"))throw new IllegalStateException("Housing world policy did not block native placement/gathering and fluid simulation");
        UUID actor=UUID.fromString("ffffffff-ffff-4fff-8fff-fffffffffff1"); Owner owner=Owner.player(actor);
        plugin.getRuntime().welcome(actor,"NativeSmokeFixture");
        UUID property=plugin.getClaims().claim(world,actor,new PlotRect(8,8,24,24),0,HousingRules.Scope.PUBLIC,false,UUID.randomUUID());
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: claim committed");
        var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin); var plot=manager.getPlot(property);
        var previousGround=plot.getTerrainLevel();
        plot.setTerrainLevel(122);
        try { NativeHouseRecoverySmoke.exercise(plugin,world,plot,actor); }
        finally { plot.setTerrainLevel(previousGround); manager.updatePlot(plot); manager.saveIfDirty(); }
        NativePropRecoverySmoke.exercise(plugin,world,plot,actor);
        var prefab=PrefabResolveUtil.resolvePrefabBuffer("EterniaMod/Houses/House_Log_Cabin.prefab.json");
        // The garden cottage fits a 24 block legacy plot.
        var definition=plugin.getBuildingCatalog().get("garden_cottage");
        var preview=new com.hexvane.eterniamod.placement.BuildingPlacementSession(world,property,new Vector3i(9,3,9),0,"garden_cottage");
        if(!com.hexvane.eterniamod.placement.BuildingPlacementValidator.findValidPosition(world,plot,actor,preview,definition,plugin)||com.hexvane.eterniamod.placement.BuildingPlacementValidator.validate(world,manager,plot,actor,preview.getAnchor(),preview.getPrefabYaw(),definition,plugin)!=null)throw new IllegalStateException("A free plot must offer a valid house preview with the catalog anchor offset");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_HOUSE_PREVIEW_PASS: native player-facing validator accepts the automatically selected position");
        var cottage = PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());
        var elevated = plot.snapshot();
        var sign = new Vector3i(preview.getAnchor());
        var footprint = PlotFootprintUtil.computeFootprint(definition.resolvePrefabAnchorWorld(sign,preview.getPrefabYaw()),preview.getPrefabYaw(),cottage);
        for (Integer ground : Arrays.asList(null, 8)) {
            elevated.setTerrainLevel(ground);
            int base = ground == null ? plot.getFootprint().resolveVisualCenterY() : ground;
            var atLimit = new Vector3i(sign).add(0,base+49-footprint.getMaxY(),0);
            var above = new Vector3i(atLimit).add(0,1,0);
            if (BuildingPlacementValidator.preview(world,manager,elevated,actor,atLimit,preview.getPrefabYaw(),definition,plugin)!=null
                || BuildingPlacementValidator.validate(world,manager,elevated,actor,atLimit,preview.getPrefabYaw(),definition,plugin)!=null
                || !"buildingTooHigh".equals(BuildingPlacementValidator.preview(world,manager,elevated,actor,above,preview.getPrefabYaw(),definition,plugin))
                || !"buildingTooHigh".equals(BuildingPlacementValidator.validate(world,manager,elevated,actor,above,preview.getPrefabYaw(),definition,plugin)))
                throw new IllegalStateException("House height boundary failed for ground " + ground);
        }
        for (var prop : plugin.getPropCatalog().asMap().values()) {
            if (!prop.getCategory().equals("addition") && !prop.getId().equals("station_farmer")) continue;
            var high = new Vector3i(sign.x,elevated.buildingCeilingY()+15,sign.z);
            if (!"buildingTooHigh".equals(PropPlacementValidator.preview(world,elevated,actor,high,Rotation.None,prop))
                || !"buildingTooHigh".equals(PropPlacementValidator.validate(world,elevated,actor,high,Rotation.None,prop)))
                throw new IllegalStateException("Height limit missing for " + prop.getId());
        }
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_BUILDING_HEIGHT_PASS");
        if(prefab==null)throw new IllegalStateException("House prefab did not resolve");
        var placed=NativePlacementTransactions.place(plugin,world,plot,actor,"log_cabin",new Vector3i(20,1,20),Rotation.None,prefab,true);
        plot.setBuilding(new HubPlotBuilding("log_cabin",20,1,20,Rotation.None,List.of()));manager.updatePlot(plot);manager.saveIfDirty();
        plugin.getServices().housing().updateBuildingPresent(property,true);NativePlacementTransactions.complete(plugin,placed.operation());
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: house committed");
        var customization=com.hexvane.eterniamod.customization.CustomizationBootstrap.service();
        var palette=customization.palette(world,property,actor,customization.catalog().palettes().stream().filter(p->p.id().equals("cut_stone")).findFirst().orElseThrow());
        customization.confirm(world,palette);
        var customized=plugin.getServices().provenance().find(placed.instanceId()).orElseThrow();
        if(!"cut_stone".equals(customized.nativeData().get("palette"))||!customized.owner().equals(owner)||!customized.sourceReference().equals("unlock:eternia:house/log_cabin"))throw new IllegalStateException("Palette did not retain original house custody and source");
        var path=customization.path(world,property,actor,customization.catalog().paths().getFirst(),10,1,20);
        customization.confirm(world,path);
        boolean duplicateRejected=false;try{customization.confirm(world,path);}catch(IllegalStateException expected){duplicateRejected=true;}
        if(!duplicateRejected)throw new IllegalStateException("Reusing a path preview created a second path");
        customization.confirm(world,customization.removePath(world,property,actor));
        for(int width:new int[]{2,3}){
            var wider=customization.path(world,property,actor,customization.catalog().paths().getFirst(),10,1,20,width);customization.confirm(world,wider);
            var paved=plugin.getServices().provenance().instances(property).stream().filter(i->i.state().equals("PLACED")&&"PATH".equals(i.nativeData().get("kind"))).findFirst().orElseThrow();
            if(!Integer.toString(width).equals(paved.nativeData().get("width")))throw new IllegalStateException("Paving lost selected width");
            customization.confirm(world,customization.removePath(world,property,actor));
        }
        customization.confirm(world,customization.path(world,property,actor,customization.catalog().paths().getFirst(),10,1,20));
        if(plugin.getServices().provenance().instances(property).stream().filter(i->"PATH".equals(i.nativeData().get("kind"))).count()!=1)throw new IllegalStateException("Path removal and replacement duplicated provenance");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: palette and path confirmed, removed and reused under native placement restriction");
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("native-smoke-prop",owner,"eternia:prop/potion_shelf",OwnershipService.Kind.QUANTITY,1,null));
        var houseEntities = entityIds(world,plot);
        var prop=plugin.getPropCatalog().get("potion_shelf");
        var shelf=NativePlacementTransactions.place(plugin,world,plot,actor,"potion_shelf",new Vector3i(20,2,20),Rotation.None,PrefabResolveUtil.resolvePrefabBuffer(prop.getPrefabPath()),false);
        plot.addProp(new HubPlotProp(shelf.instanceId(),"potion_shelf",20,2,20,Rotation.None));manager.updatePlot(plot);manager.saveIfDirty();NativePlacementTransactions.complete(plugin,shelf.operation());
        Set<UUID> decorationIds=entityIds(world,plot);
        if(!decorationIds.containsAll(houseEntities) || decorationIds.size()!=houseEntities.size()+3)
            throw new IllegalStateException("Placing the potion shelf must add three entities and preserve the house furniture");
        UUID pickup=NativePlacementTransactions.pickup(plugin,world,plot,shelf.instanceId());plot.removeProp(shelf.instanceId());manager.updatePlot(plot);manager.saveIfDirty();NativePlacementTransactions.complete(plugin,pickup);
        if(!entityIds(world,plot).equals(houseEntities))throw new IllegalStateException("Packaged shelf left native entities behind");
        var replaced=NativePlacementTransactions.place(plugin,world,plot,actor,"potion_shelf",new Vector3i(20,2,20),Rotation.None,PrefabResolveUtil.resolvePrefabBuffer(prop.getPrefabPath()),false);
        plot.addProp(new HubPlotProp(replaced.instanceId(),"potion_shelf",20,2,20,Rotation.None));manager.updatePlot(plot);manager.saveIfDirty();NativePlacementTransactions.complete(plugin,replaced.operation());
        if(!entityIds(world,plot).equals(decorationIds))throw new IllegalStateException("Replaced shelf lost stable native entity identities");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: decorative entity pickup and replacement committed");
        UUID operation=UUID.randomUUID();plugin.getRelocation().pack(world,plugin.getServices().housing().home(owner).orElseThrow().propertyId(),operation,false);
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SMOKE_STAGE: whole property packed");
        if(plugin.getServices().housing().home(owner).orElseThrow().state()!=HousingService.State.PACKED || manager.getPlot(property)!=null)throw new IllegalStateException("Pack did not retain exclusive custody");
        plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("native-smoke-size",owner,"eternia:plot/personal_32",OwnershipService.Kind.CAPABILITY,1,null));
        var services=plugin.getServices();
        UUID neighborId=UUID.randomUUID(),neighborOperation=UUID.randomUUID();
        services.housing().beginClaim(Owner.player(UUID.randomUUID()),neighborId,neighborOperation,null,
            new HousingService.ClaimLocation(world.getName(),8,72,1,1,HousingService.ClaimScope.PUBLIC,null,false));
        var neighborJournal=services.journal().find(neighborOperation).orElseThrow();
        services.journal().advance(neighborOperation,neighborJournal.revision(),JournalService.State.WORLD_APPLIED);
        services.housing().activate(neighborId,neighborOperation);
        try {
            plugin.getRelocation().restore(world,actor,owner,operation,new PlotRect(8,41,32,32),2,HousingRules.Scope.PUBLIC,true);
            throw new AssertionError("A durable neighbor reservation was overwritten");
        } catch(IllegalStateException conflict) {
            if(!(conflict.getCause() instanceof DomainException reason) || reason.code()!=DomainException.Code.CONFLICT
                || services.housing().slot(property).orElseThrow().state()!=HousingService.State.PACKED
                || services.journal().find(operation).orElseThrow().state()!=JournalService.State.PACKED)throw conflict;
        }
        var snapshotDir=NativePlacementTransactions.snapshots(plugin).files().resolve("probe").getParent();
        try(var snapshots=Files.list(snapshotDir)){
            if(snapshots.map(file->file.getFileName().toString()).anyMatch(name->name.startsWith(operation.toString())
                && name.contains("-destination")))throw new AssertionError("Refused restore retained its terrain images");
        }
        plugin.getRelocation().restore(world,actor,owner,operation,new PlotRect(8,40,32,32),2,HousingRules.Scope.PUBLIC,true);
        var restored=manager.getPlot(property);
        if(restored==null || !restored.hasBuilding() || restored.getBuilding().getAnchorX()!=24 || restored.getBuilding().getAnchorY()!=3 || restored.getBuilding().getAnchorZ()!=56)throw new IllegalStateException("Restore did not translate the native house correctly");
        if(NativeSnapshotStore.entities(world,NativeRelocationCoordinator.bounds(restored)).size()!=decorationIds.size())throw new IllegalStateException("Restoration duplicated or lost decorative entities");
        if(!entityIds(world,restored).equals(decorationIds))throw new IllegalStateException("Whole-plot restore changed native entity identities");
        var restoredPath=plugin.getServices().provenance().instances(property).stream().filter(i->i.state().equals("PLACED")&&"PATH".equals(i.nativeData().get("kind"))).findFirst().orElseThrow();
        var pathBounds=NativePlacementTransactions.snapshots(plugin).load(new SnapshotFiles.Saved(restoredPath.nativeData().get("after"),restoredPath.nativeData().get("afterHash"))).bounds();
        if(pathBounds.minY()!=2||pathBounds.minX()!=12||pathBounds.minZ()!=56)throw new IllegalStateException("Sparse path did not relocate with house elevation and size change");
        if(plugin.getServices().housing().home(owner).orElseThrow().state()!=HousingService.State.ACTIVE || plugin.getServices().ownership().available(owner,HousingService.MOVE_CREDIT)!=0)throw new IllegalStateException("Restore did not commit its slot and single move credit");
        if(!plugin.getServices().journal().unfinished().isEmpty())throw new IllegalStateException("Native smoke left unfinished mutations");
    }
    private static Set<UUID> entityIds(World world,HubPlotRecord plot){
        var ids=new HashSet<UUID>();
        for(var ref:NativeSnapshotStore.entities(world,NativeRelocationCoordinator.bounds(plot)))ids.add(ref.getStore().getComponent(ref,com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType()).getUuid());
        return ids;
    }
}
