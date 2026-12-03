package com.hexvane.eterniamod;

import com.hexvane.eterniamod.bootstrap.BuildingPlacementBootstrap;
import com.hexvane.eterniamod.bootstrap.PropPlacementBootstrap;
import com.hexvane.eterniamod.building.BuildingCatalog;
import com.hexvane.eterniamod.prop.PropCatalog;
import com.hexvane.eterniamod.command.EterniaModCommand;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hypixel.hytale.server.core.event.events.ShutdownEvent;
import com.hypixel.hytale.assetstore.AssetPack;
import com.hypixel.hytale.common.plugin.PluginIdentifier;
import com.hypixel.hytale.event.EventPriority;
import com.hypixel.hytale.protocol.packets.setup.RequestCommonAssetsRebuild;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.asset.AssetModule;
import com.hypixel.hytale.server.core.asset.AssetPackRegisterEvent;
import com.hypixel.hytale.server.core.asset.common.CommonAsset;
import com.hypixel.hytale.server.core.asset.common.CommonAssetModule;
import com.hypixel.hytale.server.core.asset.common.CommonAssetRegistry;
import com.hypixel.hytale.server.core.asset.common.events.SendCommonAssetsEvent;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import com.hypixel.hytale.server.core.universe.Universe;
import java.nio.file.Path;
import java.util.List;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

public final class EterniaModPlugin extends JavaPlugin {
    private static volatile EterniaModPlugin instance;
    private final WorkerPools workerPools = new WorkerPools();

    public WorkerPools workerPools() { return workerPools; }

    private void drainWorldWorkers() {
        if (worldStallMonitor != null) worldStallMonitor.close();
        workerPools.drain(WorkerPools.Phase.WORLD, message -> getLogger().atWarning().log("%s", message));
    }
    private BuildingCatalog buildingCatalog;
    private PropCatalog propCatalog;
    private com.hexvane.eterniamod.housing.HousingInfrastructure infrastructure;
    private com.hexvane.eterniamod.runtime.JoinSpawns joinSpawns;
    private com.hexvane.eterniamod.boundary.BoundaryFogSystem boundaryFog;
    private com.hexvane.eterniamod.runtime.EterniaRuntime runtime;
    private com.hexvane.eterniamod.housing.NativeClaimCoordinator claims;
    private com.hexvane.eterniamod.runtime.NativeTravelService travel;
    private com.hexvane.eterniamod.runtime.PlayerLifecycle lifecycle;
    private com.hexvane.eterniamod.runtime.NativeMenuActions menuActions;
    private com.hexvane.eterniamod.socialui.SocialUiBootstrap.Registration socialUi;
    private com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator relocation;
    private com.hexvane.eterniamod.housing.relocation.GuildDepartureWorker departures;
    private com.hexvane.eterniamod.housing.relocation.OwedPlotWorker owedPlots;
    private com.hexvane.eterniamod.inventory.NativeItemEscrow itemEscrow;
    private com.hexvane.eterniamod.collections.CollectionRuntime collectionRuntime;
    private com.hexvane.eterniamod.runtime.GameplayAdapters gameplayAdapters;
    private com.hexvane.eterniamod.housing.VoluntaryPlotMover plotMover;
    private com.hexvane.eterniamod.customization.CustomizationService customization;
    private com.hexvane.eterniamod.discovery.DiscoveryBootstrap discoveries;
    private com.hexvane.eterniamod.loot.LootChests lootChests;
    private AutoCloseable managedHubServices;
    private com.hexvane.eterniamod.memories.PersonalMemories memories;
    private com.hexvane.eterniamod.stats.StatsRuntime stats;

    public com.hexvane.eterniamod.memories.PersonalMemories getMemories() { return memories; }
    public com.hexvane.eterniamod.housing.HousingInfrastructure getInfrastructure() { return infrastructure; }
    private com.hexvane.eterniamod.customization.MailboxFlags mailboxFlags;
    private com.hexvane.eterniamod.perf.WorldStallMonitor worldStallMonitor;
    private com.hexvane.eterniamod.runtime.TelemetrySampler telemetrySampler;
    public com.hexvane.eterniamod.domain.EterniaServices getServices() { return runtime.services(); }
    public com.hexvane.eterniamod.runtime.RuntimeConfig getRuntimeConfig() { return runtime.config(); }
    public com.hexvane.eterniamod.runtime.EterniaRuntime getRuntime() { return runtime; }
    public com.hexvane.eterniamod.housing.NativeClaimCoordinator getClaims() { return claims; }
    private com.hexvane.eterniamod.worldborder.WorldBorders worldBorders;
    /** Each world's border, set with {@code /e admin border}. */
    public com.hexvane.eterniamod.worldborder.WorldBorders getWorldBorders() { return worldBorders; }
    public com.hexvane.eterniamod.runtime.NativeTravelService getTravel() { return travel; }
    public com.hexvane.eterniamod.runtime.JoinSpawns getJoinSpawns() { return joinSpawns; }
    public com.hexvane.eterniamod.runtime.NativeMenuActions getMenuActions() { return menuActions; }
    public com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator getRelocation() { return relocation; }
    public com.hexvane.eterniamod.inventory.NativeItemEscrow getItemEscrow() { return itemEscrow; }
    public com.hexvane.eterniamod.collections.CollectionRuntime getCollectionRuntime() { return collectionRuntime; }
    public com.hexvane.eterniamod.housing.VoluntaryPlotMover getPlotMover() { return plotMover; }

    public EterniaModPlugin(@Nonnull JavaPluginInit init) {
        super(init);
    }

    @Nullable
    public static EterniaModPlugin get() {
        return instance;
    }

    @Nonnull
    public BuildingCatalog getBuildingCatalog() {
        return buildingCatalog;
    }

    @Nonnull
    public PropCatalog getPropCatalog() {
        return propCatalog;
    }

    private com.hexvane.eterniamod.party.PartyRuntime partyRuntime;

    @Override
    protected void setup() {
        instance = this;
        getEventRegistry().register(ShutdownEvent.UNBIND_LISTENERS, ShutdownEvent.class, event -> drainWorldWorkers());
        Path dataDirectory = getDataDirectory();
        var serverEnvironment = com.hexvane.eterniamod.runtime.ServerSettings.load(dataDirectory, System.getenv());
        getLogger().atInfo().log("Eternia settings: %s; database connection from %s",
            dataDirectory.resolve(com.hexvane.eterniamod.runtime.ServerSettings.FILE_NAME).toAbsolutePath(),
            com.hexvane.eterniamod.runtime.ServerSettings.source("ETERNIA_DATABASE_URL", System.getenv(), serverEnvironment));
        runtime = new com.hexvane.eterniamod.runtime.EterniaRuntime(dataDirectory,
            com.hexvane.eterniamod.runtime.RuntimeConfig.from(serverEnvironment));
        var playtest = com.hexvane.eterniamod.runtime.PlaytestSettings.from(serverEnvironment);
        runtime.setPlaytest(playtest);
        com.hexvane.eterniamod.ranks.RankPermissions.install();
        getLogger().atInfo().log("Eternia %s", playtest);
        // World borders: any world, one square each, kept beside the other settings.
        worldBorders = new com.hexvane.eterniamod.worldborder.WorldBorders(dataDirectory.resolve("world-borders.json"));
        try { worldBorders.load(); getLogger().atInfo().log("World borders: %s", worldBorders.all().keySet()); }
        catch (java.io.IOException | RuntimeException failure) { getLogger().atSevere().withCause(failure).log("world-borders.json could not be read; no world has a border until it is fixed"); }
        getEntityStoreRegistry().registerSystem(new com.hexvane.eterniamod.worldborder.WorldBorderSystem(worldBorders));
        com.hexvane.eterniamod.seasonsales.SeasonSaleSync.sync(getServices(), dataDirectory, warning -> getLogger().atWarning().log("%s", warning));
        com.hexvane.eterniamod.hexplots.HexPlotSettings.install(EterniaModPlugin.class.getClassLoader());
        com.hexvane.eterniamod.hexplots.PlotRules.install(EterniaModPlugin.class.getClassLoader());
        // Once: plots saved one per owner are stored per plot, and existing guilds' leaders and officers may spend guild Crowns.
        try {
            int moved = getServices().housing().migrateToPlotKeys();
            int roles = getServices().guilds().grantCrownSpending() + getServices().guilds().grantWildLand()
                + getServices().guilds().grantProductionBoosting() + getServices().guilds().grantProductionCollecting()
                + getServices().guilds().grantProductionPlacement();
            // Larger plot sizes are gone: every plot grows hexagon by hexagon, so these two upgrades would do nothing.
            for (String retired : java.util.List.of("eternia:store/personal_32", "eternia:store/guild_plot"))
                if (getServices().premium().items().stream().anyMatch(i -> i.id().equals(retired))) getServices().premium().setListed(retired, false);
            if (moved > 0 || roles > 0) getLogger().atInfo().log("Plots stored per plot: %d moved; guild roles given Crown spending: %d", moved, roles);
        } catch (RuntimeException failure) {
            getLogger().atSevere().withCause(failure).log("Plot and guild role update did not finish; it runs again at the next start");
        }
        com.hexvane.eterniamod.hexplots.terraform.TerraformSettings.install(EterniaModPlugin.class.getClassLoader(), dataDirectory);
        infrastructure = new com.hexvane.eterniamod.housing.HousingInfrastructure(dataDirectory.resolve("housing-infrastructure.json"));
        try { infrastructure.load(); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        claims = new com.hexvane.eterniamod.housing.NativeClaimCoordinator(this);
        installClaimMapHooks();
        joinSpawns = new com.hexvane.eterniamod.runtime.JoinSpawns(dataDirectory.resolve("join-spots.json"));
        try { joinSpawns.load(); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        travel = new com.hexvane.eterniamod.runtime.NativeTravelService(this);
        relocation = new com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator(this);
        getEntityStoreRegistry().registerSystem(new com.hexvane.eterniamod.portals.ForgottenTempleGate());
        plotMover = new com.hexvane.eterniamod.housing.VoluntaryPlotMover(this);
        com.hexvane.eterniamod.inventory.InventoryReceipts.register(getEntityStoreRegistry());
        com.hexvane.eterniamod.inventory.WorldInventories.register(getEntityStoreRegistry());
        com.hexvane.eterniamod.inventory.WorldInventories.install(this);
        itemEscrow = new com.hexvane.eterniamod.inventory.NativeItemEscrow(this);
        buildingCatalog = BuildingCatalog.load(getClass().getClassLoader(), dataDirectory.resolve("Buildings"));
        propCatalog = PropCatalog.load(getClass().getClassLoader(), dataDirectory.resolve("Props"));
        registerModCommonAssetDelivery();
        getCommandRegistry().registerCommand(new EterniaModCommand());
        getCommandRegistry().registerCommand(new com.hexvane.eterniamod.command.WhisperCommand());
        BuildingPlacementBootstrap.register(this);
        PropPlacementBootstrap.register(this);
        com.hexvane.eterniamod.tutorial.TutorialRuntime.register(this);
        boundaryFog = com.hexvane.eterniamod.boundary.BoundaryBootstrap.register(this,
            (world,x,z) -> infrastructure.protectedColumn(world.getName(),x,z));
        com.hexvane.eterniamod.housing.HousingProtection.register(this);
        // Land in adventure worlds: plain block claims on hexagons, bought with Coins.
        com.hexvane.eterniamod.wildland.WildLand.start(this, dataDirectory);
        lifecycle = new com.hexvane.eterniamod.runtime.PlayerLifecycle(this);
        menuActions = new com.hexvane.eterniamod.runtime.NativeMenuActions(this);
        socialUi = com.hexvane.eterniamod.socialui.SocialUiBootstrap.register(this,getServices(),menuActions);
        collectionRuntime = com.hexvane.eterniamod.collections.CollectionBootstrap.register(this,getServices());
        com.hexvane.eterniamod.chat.ChatBootstrap.register(this);
        com.hexvane.eterniamod.socialui.FriendNotices.register(this);
        partyRuntime = com.hexvane.eterniamod.party.PartyRuntime.register(this);
        com.hexvane.eterniamod.nameplate.NameplateRuntime.register(this);
        com.hexvane.eterniamod.production.ProductionBootstrap.register(this);
        gameplayAdapters = new com.hexvane.eterniamod.runtime.GameplayAdapters(this,serverEnvironment);
        customization = com.hexvane.eterniamod.customization.CustomizationBootstrap.register(this);
        try { com.hexvane.eterniamod.guildroads.GuildRoads.startup(this); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        try { com.hexvane.eterniamod.setup.paving.RoadPaving.startup(this); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        try { com.hexvane.eterniamod.pathtool.SplineRoadTool.startup(this); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        try { managedHubServices = com.hexvane.eterniamod.setup.ManagedHubServices.register(this); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        try { discoveries = new com.hexvane.eterniamod.discovery.DiscoveryBootstrap(this,getServices(),infrastructure,dataDirectory.resolve("discoveries.json")); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        getCodecRegistry(com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction.CODEC)
            .register("EterniaTrashCan", com.hexvane.eterniamod.interaction.TrashCanInteraction.class,
                com.hexvane.eterniamod.interaction.TrashCanInteraction.CODEC);
        lootChests = com.hexvane.eterniamod.loot.LootChests.register(this);
        stats = com.hexvane.eterniamod.stats.StatsRuntime.register(this);
        getEntityStoreRegistry().registerSystem(new com.hexvane.eterniamod.runtime.GuildWaygateEntrySystem(this));
        getEntityStoreRegistry().registerSystem(new com.hexvane.eterniamod.setup.DisabledWorldEvents());
        memories = com.hexvane.eterniamod.memories.MemoryBootstrap.register(this);
        com.hexvane.eterniamod.portals.PortalBootstrap.register(this);
        com.hexvane.eterniamod.moderation.ModerationBootstrap.register(this);
        com.hexvane.eterniamod.runtime.NativeSmoke.register(this);
        departures = new com.hexvane.eterniamod.housing.relocation.GuildDepartureWorker(this,
            error -> getLogger().atWarning().withCause(error).log("Guild property return needs recovery"));
        departures.start();
        owedPlots = new com.hexvane.eterniamod.housing.relocation.OwedPlotWorker(this,
            error -> getLogger().atWarning().withCause(error).log("Packing an owed guild plot failed; trying again shortly"));
        owedPlots.start();
        mailboxFlags = new com.hexvane.eterniamod.customization.MailboxFlags(this);
        mailboxFlags.start();
        telemetrySampler = new com.hexvane.eterniamod.runtime.TelemetrySampler(this);
        telemetrySampler.start();
        worldStallMonitor = new com.hexvane.eterniamod.perf.WorldStallMonitor(this);
        worldStallMonitor.start();
        try { runtime.startBridge(gameplayAdapters.webhookHandler(),gameplayAdapters.tebexPackages()); } catch (java.io.IOException e) { runtime.close(); throw new java.io.UncheckedIOException(e); }
        com.hexvane.eterniamod.runtime.PlayerResetMaintenance.register(this);
        getLogger().atInfo().log("EterniaMod v%s loaded.", getManifest().getVersion().toString());
    }

    @Override
    protected void shutdown() {
        drainWorldWorkers();
        com.hexvane.eterniamod.nameplate.NameplateRuntime.shutdown();
        com.hexvane.eterniamod.hexplots.HexLand.clearCaches();
        com.hexvane.eterniamod.hexplots.HexLandEvents.clearListeners();
        com.hexvane.eterniamod.moderation.ModerationBootstrap.shutdown();
        if (boundaryFog != null) boundaryFog.close();
        com.hexvane.eterniamod.chat.ChatBootstrap.close();
        if (partyRuntime != null) partyRuntime.close();
        com.hexvane.eterniamod.portals.PortalBootstrap.close();
        com.hexvane.eterniamod.production.ProductionBootstrap.close();
        if (socialUi != null) socialUi.close();
        if (departures != null) departures.close();
        if (owedPlots != null) owedPlots.close();
        if (mailboxFlags != null) mailboxFlags.close();
        if (telemetrySampler != null) telemetrySampler.close();
        if (plotMover != null) plotMover.close();
        com.hexvane.eterniamod.guildroads.GuildRoads.close();
        com.hexvane.eterniamod.setup.paving.RoadPaving.close();
        com.hexvane.eterniamod.pathtool.SplineRoadTool.close();
        if (managedHubServices != null) try { managedHubServices.close(); }
        catch (Exception e) { getLogger().atWarning().withCause(e).log("Managed Hub services could not close cleanly"); }
        if (customization != null) customization.close();
        if (discoveries != null) discoveries.close();
        if (collectionRuntime != null) collectionRuntime.close();
        if (gameplayAdapters != null) gameplayAdapters.close();
        if (stats != null) stats.close();
        if (lifecycle != null) lifecycle.close();
        if (lootChests != null) lootChests.close();
        workerPools.drain(WorkerPools.Phase.STORAGE, message -> getLogger().atWarning().log("%s", message));
        if (runtime != null) runtime.close();
        instance = null;
    }

    @Override
    protected void start() {
        com.hexvane.eterniamod.memories.MemoryBootstrap.start(this);
        com.hexvane.eterniamod.portals.PortalBootstrap.start();
        // After every built-in plugin's setup, so this /hub replaces the Creative Hub one instead of being replaced by it.
        getCommandRegistry().registerCommand(new com.hexvane.eterniamod.command.EterniaHubCommand());
        getCommandRegistry().registerCommand(new com.hexvane.eterniamod.command.EterniaHomeCommand());
        getCommandRegistry().registerCommand(new com.hexvane.eterniamod.command.EterniaMountCommand());
        for (var command : com.hexvane.eterniamod.command.TeleportRequestCommands.all()) getCommandRegistry().registerCommand(command);
        // Hytale snapshots group grants from the currently registered commands.
        com.hexvane.eterniamod.ranks.RankPermissions.refresh();
        if (!getManifest().includesAssetPack()) {
            return;
        }
        String packId = new PluginIdentifier(getManifest()).toString();
        AssetPack pack = AssetModule.get().getAssetPack(packId);
        if (pack == null) {
            getLogger().atWarning().log("Asset pack %s not found in AssetModule", packId);
            return;
        }
        HytaleServer.get()
            .getEventBus()
            .<Void, AssetPackRegisterEvent>dispatchFor(AssetPackRegisterEvent.class)
            .dispatch(new AssetPackRegisterEvent(pack));
        CommonAssetModule commonAssets = CommonAssetModule.get();
        if (commonAssets != null) {
            commonAssets.loadCommonAssets(pack, System.nanoTime());
            if (Universe.get().getPlayerCount() > 0) {
                Universe.get().broadcastPacketNoCache(new RequestCommonAssetsRebuild());
            }
        }
        var catalogErrors=com.hexvane.eterniamod.catalog.CatalogAssetValidator.validateResolvedPrefabs(buildingCatalog,propCatalog);
        if(!catalogErrors.isEmpty())throw new IllegalStateException("Invalid Eternia catalog assets: "+String.join("; ",catalogErrors));
        com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().whenComplete((unused,failure)->{
            if(failure!=null)getLogger().atSevere().withCause(failure).log("Housing world policy could not be applied to an already loaded world");
        });
    }

    /**
     * Ensures joining clients receive this mod's {@code Common/} blobs (UI layout, icons). Without this, the client
     * may never acknowledge the custom page and server-side UI events (birds-eye toggle, nudge buttons) are ignored.
     */
    /** Connects the Claim Map to the plots engine (commits), relocation (packed homes) and the in world border focus. */
    private void installClaimMapHooks() {
        com.hexvane.eterniamod.claimmap.HexClaimCommits.install(com.hexvane.eterniamod.claimmap.HexClaimCommits.adapt(
            getClaims()::claimCells, getClaims()::expandPlot,
            r -> new com.hexvane.eterniamod.claimmap.HexClaimCommits.Result(r.ok(), r.message(), r.plotId(), r.reason())));
        com.hexvane.eterniamod.claimmap.ClaimMapRestore.install(new com.hexvane.eterniamod.claimmap.ClaimMapRestore() {
            public com.hexvane.eterniamod.hexplots.HexClaimRules.Result check(com.hypixel.hytale.server.core.universe.world.World w, com.hexvane.eterniamod.domain.Owner o, java.util.UUID a, com.hexvane.eterniamod.housing.HousingRules.Scope s, java.util.Collection<com.hexvane.eterniamod.hexplots.HexCoord> c) { return getRelocation().restoreCheck(w, o, a, s, c); }
            public java.util.List<com.hexvane.eterniamod.hexplots.PlotCells> destinations(com.hypixel.hytale.server.core.universe.world.World w, com.hexvane.eterniamod.domain.Owner o, java.util.UUID a, com.hexvane.eterniamod.housing.HousingRules.Scope s, int x, int z, int r, int n) { return getRelocation().restoreDestinations(w, o, a, s, x, z, r, n); }
        });
        com.hexvane.eterniamod.claimmap.ClaimMapFocus.install(new com.hexvane.eterniamod.claimmap.ClaimMapFocus() {
            public void show(java.util.UUID p, String w, java.util.Set<com.hexvane.eterniamod.hexplots.HexCoord> c, long ms) { com.hexvane.eterniamod.boundary.HexBorderFocus.show(p, w, c, ms); }
            public void clear(java.util.UUID p) { com.hexvane.eterniamod.boundary.HexBorderFocus.clear(p); }
        });
    }

    private void registerModCommonAssetDelivery() {
        if (!getManifest().includesAssetPack()) {
            return;
        }
        getEventRegistry()
            .registerAsyncGlobal(
                EventPriority.LAST,
                SendCommonAssetsEvent.class,
                future -> future.thenApply(this::pushModCommonAssetsToJoiningClient)
            );
    }

    @Nonnull
    private SendCommonAssetsEvent pushModCommonAssetsToJoiningClient(@Nonnull SendCommonAssetsEvent event) {
        CommonAssetModule module = CommonAssetModule.get();
        if (module == null) {
            return event;
        }
        String packId = new PluginIdentifier(getManifest()).toString();
        List<CommonAsset> packAssets = CommonAssetRegistry.getCommonAssetsStartingWith(packId, "");
        if (packAssets.isEmpty()) {
            getLogger()
                .atWarning()
                .log(
                    "No common assets registered for pack %s — BuildingPlacementPage UI may not work. Rebuild and restart the server.",
                    packId
                );
            return event;
        }
        module.sendAssetsToPlayer(event.getPacketHandler(), packAssets, true);
        com.hexvane.eterniamod.placement.BuildingPlacementDebugLog.commonAssetsPushed(packAssets.size(), packId);
        return event;
    }
}
