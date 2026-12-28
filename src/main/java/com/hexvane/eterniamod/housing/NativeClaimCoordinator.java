package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer;
import com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator;
import com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.housing.relocation.SnapshotFiles;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hub.*;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.production.ProductionRuntime;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Called on the owning world thread. Domain transactions additionally serialize reservations across worlds. */
public final class NativeClaimCoordinator {
    private final EterniaModPlugin plugin;
    private final com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer terraformer;
    public NativeClaimCoordinator(EterniaModPlugin plugin){this.plugin=plugin;terraformer=new com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer(plugin);}
    public com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer terraformer(){return terraformer;}
    public HousingRules.Result validate(World world,UUID actor,PlotRect rect,HousingRules.Scope scope,boolean paid) {
        if(hexWorld(world))return asRectResult(HexClaimCheck.validate(plugin,world,actor,cellsForRect(world,rect,scope,paid).cells(),scope,paid));
        return validate(world,rect,ClaimEligibility.load(plugin.getServices(),actor,scope,paid));
    }
    /** Preview overload uses account data loaded off the world thread. Commit always loads fresh data. */
    HousingRules.Result validate(World world,PlotRect rect,ClaimEligibility eligibility) {
        UUID actor=eligibility.actor();var scope=eligibility.scope();boolean paid=eligibility.paid();UUID guild=eligibility.guild();
        if(hexWorld(world))return asRectResult(HexClaimCheck.validate(plugin,world,cellsForRect(world,rect,scope,paid).cells(),eligibility));
        var infra=plugin.getInfrastructure().world(world.getName()).orElse(null);
        if(infra==null||!infra.supportsHousing())return new HousingRules.Result(false,"world","Use your plot deed in a world with housing enabled.");
        if(plugin.getClaimClosures().isClosed(world.getName()))return new HousingRules.Result(false,"claimsClosed",HexClaimRules.Reason.CLAIMS_CLOSED.message());
        if(!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())return new HousingRules.Result(false,"splineRoad","An interrupted public road needs recovery before new claims can depend on this world's roads. Ask a builder to use the Road Designer's recovery action.");
        if(com.hexvane.eterniamod.setup.paving.RoadPaving.protectedRects(world.getName()).stream().anyMatch(rect::overlaps))return new HousingRules.Result(false,"paving","This ground has an unfinished public-road edit. Ask a builder to recover it before claiming here.");
        if(com.hexvane.eterniamod.guildroads.GuildRoads.roadRects(world.getName()).stream().anyMatch(road->road.overlaps(rect)))return new HousingRules.Result(false,"guildRoad","Ask a guild architect to remove the intersecting community road segment before claiming here. It can be rebuilt after the claim.");
        var denied=eligibility.check(rect,world.getName());if(denied!=null)return denied;
        var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
        // Legacy owned plots also occupy a player's slot until migrated; no duplicate free claims.
        if(scope!=HousingRules.Scope.GUILD_ROOT&&!manager.listPlotsForOwner(actor).isEmpty())return new HousingRules.Result(false,"legacy","Your existing house must be migrated before claiming another plot.");
        int members=eligibility.members();
        var anchors=manager.listPlots().stream().map(p->new HousingRules.Anchor(p.getPlotId(),NativeHousingChecks.rect(p.getFootprint()),
            p.getGuildOwnerUuid()!=null?HousingRules.Scope.GUILD_ROOT:p.getAttachedGuildUuid()!=null?HousingRules.Scope.GUILD_MEMBER:HousingRules.Scope.PUBLIC,
            p.getGuildOwnerUuid()!=null?p.getGuildOwnerUuid():p.getAttachedGuildUuid(),p.hasBuilding())).toList();
        return HousingRules.claim(new HousingRules.Candidate(rect,scope,scope==HousingRules.Scope.PUBLIC?null:guild,paid,members),anchors,infra.roads(),infra.portals(),com.hexvane.eterniamod.pathtool.SplineRoadTool.roadNetwork(world.getName(),infra),plugin.getRuntimeConfig().local());
    }
    public synchronized UUID claim(World world,UUID actor,PlotRect rect,int groundY,HousingRules.Scope scope,boolean paid,UUID operation) {
        if(hexWorld(world)) throw new IllegalStateException("Open Home to claim a plot.");
        var eligibility=ClaimEligibility.load(plugin.getServices(),actor,scope,paid);var result=validate(world,rect,eligibility);
        if(!result.valid())throw new IllegalStateException(result.message());
        var services=plugin.getServices();UUID guild=eligibility.guild();
        Owner owner=eligibility.owner();
        var existing=eligibility.slot();
        if(existing!=null&&existing.state()==HousingService.State.PACKED){plugin.getRelocation().restore(world,actor,owner,existing.operationId(),rect,groundY,scope,paid);return existing.propertyId();}
        UUID property=UUID.randomUUID();UUID attachment=scope==HousingRules.Scope.GUILD_MEMBER?guild:null;
        var location=new HousingService.ClaimLocation(world.getName(),rect.x(),rect.z(),rect.width(),rect.depth(),guild==null?HousingService.ClaimScope.PUBLIC:HousingService.ClaimScope.GUILD,guild,false);
        var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
        var projection=new HubPlotRecord(property,world.getName(),HubPlotFootprint.forCreate(rect.x(),rect.endX()-1,rect.z(),rect.endZ()-1,groundY),scope==HousingRules.Scope.GUILD_ROOT?null:actor);
        projection.setGuildOwnerUuid(scope==HousingRules.Scope.GUILD_ROOT?guild:null);projection.setAttachedGuildUuid(attachment);
        com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator.captureBaseline(plugin,world,projection);
        services.housing().beginClaim(owner,property,operation,attachment,location);
        manager.addPlot(projection);manager.saveIfDirty();
        services.batch(()->{var journal=services.journal().find(operation).orElseThrow();
            services.journal().advance(operation,journal.revision(),JournalService.State.WORLD_APPLIED);
            services.housing().activate(property,operation);return null;});
        if(scope==HousingRules.Scope.GUILD_ROOT)plugin.getRuntime().welcomeGuild(guild);
        return property;
    }
    private static final WorkerPools.Key<ExecutorService> RECT_CLAIMS = new WorkerPools.Key<>("RectangleClaims",
        () -> new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(32),Thread.ofPlatform().daemon().name("eternia-rectangle-claims").factory()));

    /** Serializes rectangle submissions without making the world wait for account storage or the plot file. */
    public CompletableFuture<UUID> submitRectangle(World world, UUID actor, PlotRect rect, int groundY,
            HousingRules.Scope scope, boolean paid, UUID operation) {
        if (hexWorld(world)) return CompletableFuture.failedFuture(new IllegalStateException("Open Home to claim a plot."));
        try {
            return CompletableFuture.supplyAsync(() -> {
                var services = plugin.getServices();
                var account = ClaimEligibility.load(services,actor,scope,paid);
                if (account.slot() != null) {
                    plugin.getRelocation().restore(world,actor,account.owner(),account.slot().operationId(),rect,groundY,scope,paid,
                        () -> requireRectangle(world,rect,account));
                    return account.slot().propertyId();
                }
                var property = UUID.randomUUID();
                var owner = account.owner();
                var attachment = scope==HousingRules.Scope.GUILD_MEMBER ? account.guild() : null;
                var plot = new HubPlotRecord(property,world.getName(),HubPlotFootprint.forCreate(
                    rect.x(),rect.endX()-1,rect.z(),rect.endZ()-1,groundY),scope==HousingRules.Scope.GUILD_ROOT ? null : actor);
                plot.setGuildOwnerUuid(scope==HousingRules.Scope.GUILD_ROOT ? account.guild() : null);
                plot.setAttachedGuildUuid(attachment);
                PropWork.world(world,()->{requireRectangle(world,rect,account);return null;});
                var lease=NativeRelocationCoordinator.holdPlotChunks(world,rect,NativeRelocationCoordinator.bounds(plot));
                try {
                    var ground = PlotTerraformer.readWhenReady(world, () -> {
                        requireRectangle(world,rect,account);
                        return NativeRelocationCoordinator.readBaseline(plugin,world,plot);
                    });
                    NativeRelocationCoordinator.saveBaseline(plugin,ground);
                    var location = new HousingService.ClaimLocation(world.getName(),rect.x(),rect.z(),rect.width(),rect.depth(),
                        account.guild()==null ? HousingService.ClaimScope.PUBLIC : HousingService.ClaimScope.GUILD,account.guild(),false);
                    services.batch(() -> {
                        if (!account.equals(ClaimEligibility.load(services,actor,scope,paid)))
                            throw new IllegalStateException("Your plot access changed. Review the claim again.");
                        services.housing().beginClaim(owner,property,operation,attachment,location);
                        return null;
                    });
                    var publishing = new java.util.concurrent.atomic.AtomicBoolean();
                    try {
                        PlotTerraformer.readWhenReady(world, () -> {
                            requireRectangle(world,rect,account);
                            if (!NativeRelocationCoordinator.sameBaseline(plugin,world,ground))
                                throw new IllegalStateException("The ground changed. Review the claim again.");
                            var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                            publishing.set(true);
                            manager.addPlot(plot);
                            return manager.saveAsync();
                        }).join();
                    } catch (RuntimeException failed) {
                        // No world mutation was attempted. A save failure after addPlot must remain recoverable.
                        if (!publishing.get()) services.housing().cancelUnpublishedRectangle(property,operation);
                        throw failed;
                    }
                    finishClaimJournal(property,operation);
                    if(scope==HousingRules.Scope.GUILD_ROOT)plugin.getRuntime().welcomeGuild(account.guild());
                    return property;
                } finally {lease.release();}
            }, RECT_CLAIMS.get());
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            return CompletableFuture.failedFuture(new IllegalStateException("Plot claims are busy. Try again in a moment."));
        }
    }

    private void requireRectangle(World world, PlotRect rect, ClaimEligibility account) {
        if (hexWorld(world)) throw new IllegalStateException("Open Home to claim a plot.");
        var result=validate(world,rect,account);
        if (!result.valid()) throw new IllegalStateException(result.message());
    }

    /** Storage work for world start recovery. One thread, so recoveries of several starting worlds queue instead of
     * crowding the shared database lock; never a world thread. */
    private static final WorkerPools.Key<ExecutorService> RECOVERY =
        new WorkerPools.Key<>("NativeClaimCoordinator", () -> java.util.concurrent.Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-claim-recovery").factory()));

    private record DurableClaims(List<HousingService.Property> properties,List<HousingService.PendingExpansion> expansions) {}
    private record RecoveredExpansion(HousingService.PendingExpansion pending, CompletableFuture<Void> saved) {}
    private record ClaimFixes(Set<UUID> guilds,List<UUID[]> claims,List<RecoveredExpansion> expansions) {}

    /**
     * A crash after saving the native claim projection is safe to acknowledge on world load, and paid hexagons whose
     * world change was lost are applied then. Storage is read and written on the recovery worker; only the comparison
     * with the world's own plot list runs on the world thread, so a slow database never freezes the world. Any thread.
     */
    public CompletableFuture<Void> recoverClaims(World world) {
        var services=plugin.getServices();String name=world.getName();
        return CompletableFuture.supplyAsync(()->services.batch(()->new DurableClaims(services.housing().properties(),services.housing().pendingExpansions(name))),RECOVERY.get())
            .thenApplyAsync(durable->inspectClaims(world,durable),world)
            .thenAcceptAsync(this::saveClaimFixes,RECOVERY.get())
            .thenRunAsync(()->endStoppedSetDowns(world),RECOVERY.get())
            .thenRunAsync(()->finishReleases(world),RECOVERY.get());
    }

    /**
     * Storage worker. Settles one plot that stopped partway through a claim, a pack or being set down: a set down goes
     * back to packed, a pack goes back to standing, and a claim is finished. Work still running is left alone.
     * False when nothing was settled.
     */
    public boolean settle(World world,HousingService.Property property) throws java.io.IOException {
        var slot=property.slot();var location=property.location();
        if(location==null||!world.getName().equals(location.worldId()))return false;
        return switch(slot.state()) {
            case RESTORING -> plugin.getRelocation().returnToPacked(world,slot.propertyId());
            case MOVING -> plugin.getRelocation().endStoppedPack(world,slot.propertyId());
            case CLAIMING -> {
                boolean standing=onWorld(world,()->EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(slot.propertyId())!=null).join();
                if(!standing) {
                    if(!location.isHex())yield false;
                    int ground=plugin.getRelocation().claimedGround(slot.propertyId());
                    var out=new HousingService.HexOutcome(null,slot,location.cells(),0,world.getName());
                    onWorld(world,()->saveClaimProjection(world,slot.owner().id(),out,ground,null)).thenCompose(saved->saved).join();
                }
                finishClaimJournal(slot.propertyId(),slot.operationId());
                yield true;
            }
            default -> false;
        };
    }

    /** Storage worker. Plots that stopped partway through being set down in this world go back to packed. Returns how many. */
    public int endStoppedSetDowns(World world) {
        int ended=0;
        for(var property:plugin.getServices().housing().properties()) {
            if(property.slot().state()!=HousingService.State.RESTORING||property.location()==null||!world.getName().equals(property.location().worldId()))continue;
            try{if(plugin.getRelocation().returnToPacked(world,property.slot().propertyId()))ended++;}
            catch(Exception failure){plugin.getLogger().atWarning().withCause(failure).log("Plot %s could not be put back to packed yet",property.slot().propertyId());}
        }
        return ended;
    }

    /** World thread. Compares the durable records with the world's plot list and shows paid hexagons; no storage. */
    private ClaimFixes inspectClaims(World world,DurableClaims durable) {
        if(!world.isAlive())return new ClaimFixes(Set.of(),List.of(),List.of());
        var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
        var guilds=new HashSet<UUID>();var claims=new ArrayList<UUID[]>();
        for(var entry:durable.properties()) {
            var slot=entry.slot();var location=entry.location();
            if(slot.owner().kind()==Owner.Kind.GUILD&&location!=null&&location.worldId().equals(world.getName()))guilds.add(slot.owner().id());
            if(slot.state()!=HousingService.State.CLAIMING)continue;
            if(location==null||!location.worldId().equals(world.getName()))continue;
            var plot=manager.getPlot(slot.propertyId());
            if(plot==null)continue; // Missing projection is retained for explicit recovery; never silently release a slot.
            if(!NativeHousingChecks.rect(plot.getFootprint()).equals(new PlotRect(location.minX(),location.minZ(),location.width(),location.depth())))throw new IllegalStateException("Claim projection does not match durable reservation: "+slot.propertyId());
            if(!HousingAccess.owner(plot).equals(slot.owner())||!Objects.equals(plot.getAttachedGuildUuid(),slot.attachedGuild()))throw new IllegalStateException("Claim projection ownership does not match reservation");
            claims.add(new UUID[]{slot.propertyId(),slot.operationId()});
        }
        var shown=new ArrayList<RecoveredExpansion>();
        for(var pending:durable.expansions()) {
            try{
                var plot=manager.getPlot(pending.propertyId());
                if(plot==null||pending.location()==null||!pending.location().isHex())continue;
                shown.add(new RecoveredExpansion(pending,recoverExpansion(world,pending)));
            }catch(RuntimeException failure){plugin.getLogger().atWarning().withCause(failure).log("Paid hexagon %s for plot %s is still waiting",pending.cell(),pending.propertyId());}
        }
        return new ClaimFixes(Set.copyOf(guilds),List.copyOf(claims),List.copyOf(shown));
    }

    /** A restarting world may have no players and none of this hexagon's terrain loaded yet. */
    private CompletableFuture<Void> recoverExpansion(World world,HousingService.PendingExpansion pending) {
        var cells=pending.location().cells();
        return loadGround(world,cells.lattice().bounds(pending.cell())).thenComposeAsync(ready ->
            saveExpandedPlot(world,pending.propertyId(),pending.owner(),cells,pending.cell(),pending.roles(),null),world);
    }

    /** Recovery worker. Hexagons that were picked up when the server stopped get their ground back now. */
    private void finishReleases(World world) {
        for(var pending:plugin.getServices().housing().pendingReleases(world.getName())) {
            try{finishRelease(world,pending);}
            catch(Exception failure){plugin.getLogger().atWarning().withCause(failure).log("Picked up hexagon %s of plot %s is still waiting",pending.cell(),pending.propertyId());}
        }
    }

    /** Storage worker. The world's part of a picked up hexagon: its ground, the smaller plot, then the acknowledgement. */
    private void finishRelease(World world,HousingService.PendingRelease pending) throws java.io.IOException {
        var cells=pending.location().cells();
        NativeRelocationCoordinator.restoreReleased(plugin,world,pending.propertyId(),cells,pending.cell());
        onWorld(world,()->{
            var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);var plot=manager.getPlot(pending.propertyId());
            if(plot==null||!pending.owner().equals(HousingAccess.owner(plot)))throw new IllegalStateException("The plot is awaiting recovery");
            if(!cells.equals(plot.getCells())){plot.setFootprint(plot.getFootprint().withCells(cells));manager.updatePlot(plot);}
            return CompletableFuture.allOf(saveRoles(pending.propertyId(),pending.roles()),manager.saveAsync());
        }).thenCompose(saved->saved).join();
        plugin.getServices().housing().completeRelease(pending.propertyId(),pending.operationId());
    }

    /** Storage worker. Finishes a hexagon change of this plot that stopped partway. */
    public void settleHexChange(World world,UUID plotId) throws java.io.IOException {
        var housing=plugin.getServices().housing();
        var placed=housing.pendingExpansion(world.getName(),plotId).orElse(null);
        if(placed!=null) {
            onWorld(world,()->recoverExpansion(world,placed)).thenCompose(saved->saved).join();
            housing.completeExpansion(plotId,placed.operationId());
        }
        var released=housing.pendingRelease(world.getName(),plotId).orElse(null);
        if(released!=null)finishRelease(world,released);
    }

    /** Recovery worker. Saves what the world check found; each fix is idempotent and on its own, so one failure does
     * not hold up the rest. */
    private void saveClaimFixes(ClaimFixes fixes) {
        var services=plugin.getServices();
        for(UUID guild:fixes.guilds()){try{plugin.getRuntime().welcomeGuild(guild);}catch(RuntimeException failure){plugin.getLogger().atWarning().withCause(failure).log("Guild %s welcome is still waiting",guild);}}
        for(UUID[] claim:fixes.claims()){try{finishClaimJournal(claim[0],claim[1]);}catch(RuntimeException failure){plugin.getLogger().atWarning().withCause(failure).log("Claim %s is still waiting",claim[0]);}}
        for (var recovered : fixes.expansions()) {
            var pending = recovered.pending();
            try {
                recovered.saved().join();
                services.housing().completeExpansion(pending.propertyId(), pending.operationId());
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Paid hexagon %s for plot %s is still waiting",pending.cell(),pending.propertyId());
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Hex plots (worlds where plan.hexPlots()). The claim map and My Plots call claimCells / expandPlot; the rectangle
    // entry points above route here in hex worlds so smokes, the playground and old callers keep working.
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Claims {@code cells} for {@code player}: loads the ground, validates again with fresh account data, captures the
     * terrain baseline, reserves durably ({@link HexClaimCheck#reserve}), adds the plot to the world, finishes the
     * journal and tells the player. Completes on the world thread; never completes exceptionally (failures come back
     * as a result with a friendly message). Safe to call from any thread.
     */
    public CompletableFuture<HexCommitResult> claimCells(PlayerRef player,World world,PlotCells cells,HexClaimRules.Kind kind) {
        return claimCells(player,world,cells,kind,null);
    }
    public CompletableFuture<HexCommitResult> claimCells(PlayerRef player,World world,PlotCells cells,HexClaimRules.Kind kind,UUID packedOperation) {
        return claimCells(player,world,cells,kind,packedOperation,Long.MAX_VALUE);
    }
    public CompletableFuture<HexCommitResult> claimCells(PlayerRef player,World world,PlotCells cells,HexClaimRules.Kind kind,long maxCrowns) {
        return claimCells(player,world,cells,kind,null,maxCrowns);
    }
    private CompletableFuture<HexCommitResult> claimCells(PlayerRef player,World world,PlotCells cells,HexClaimRules.Kind kind,UUID packedOperation,long maxCrowns) {
        Objects.requireNonNull(player);Objects.requireNonNull(world);Objects.requireNonNull(cells);Objects.requireNonNull(kind);
        UUID actor=player.getUuid();
        // One claim or set down per player, and per packed home, at a time. A second click from a reopened map would
        // otherwise race the first and report a failure while the first one sets the home down.
        if(!claimsInFlight.tryStart(actor,packedOperation))
            return CompletableFuture.completedFuture(HexCommitResult.failed(HexPlotText.plots("claim.stillWorking",
                "Your land is still being set up. It will be ready in a moment."),null));
        try {
            return claimCellsOnce(player,world,cells,kind,packedOperation,maxCrowns)
                .whenComplete((done,failure)->claimsInFlight.finish(actor,packedOperation));
        } catch (RuntimeException | Error failure) {
            // A claim that never started must not leave the player marked as busy until a restart.
            claimsInFlight.finish(actor,packedOperation);
            throw failure;
        }
    }

    private final ClaimsInFlight claimsInFlight=new ClaimsInFlight();

    private CompletableFuture<HexCommitResult> claimCellsOnce(PlayerRef player,World world,PlotCells cells,HexClaimRules.Kind kind,UUID packedOperation,long maxCrowns) {
        UUID operation=UUID.randomUUID();UUID actor=player.getUuid();
        // The land is shaped before the claim commits, so the terrain baseline the claim saves is the shaped ground.
        // A claim that does not go through puts the land back as it was before the shaping.
        var request=new com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.Request(world.getName(),cells.lattice(),cells.asSet(),()->claimGroup(actor,kind),null);
        return com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(plugin.getServices(),
            ()->ClaimEligibility.load(plugin.getServices(),actor,scope(kind),paidFor(kind,cells.size()),packedOperation))
            .thenCompose(account->onWorld(world,()->loadGround(world,cells.bounds())).thenCompose(f->f)
            .thenCompose(v -> {
                if (maxCrowns!=Long.MAX_VALUE && account.slot()!=null) return CompletableFuture.completedFuture(refusedExpansion(HexClaimRules.Reason.CHANGED));
                if (packedOperation == null && account.slot() == null) {
                    return terraformer.shapeThen(world, request,
                        () -> HexClaimCheck.validate(plugin, world, cells.cells(), account).valid(),
                        outcome -> prepareNewClaim(world, player, cells, account, operation, outcome,maxCrowns),
                        Supplier::get, result -> result, NativeClaimCoordinator::keepsShapedLand);
                }
                record Check(HexClaimRules.Result verdict, int groundY) {}
                return terraformer.shapeOnWorker(world, request, com.hexvane.eterniamod.hexplots.terraform.TerraformSettings.current(),
                    () -> account.slot() != null && HexClaimCheck.validate(plugin, world, cells.cells(), account).valid(), outcome -> {
                        var check = PlotTerraformer.readWhenReady(world, () -> new Check(account.slot() == null
                            ? HexClaimRules.Result.of(HexClaimRules.Reason.CHANGED)
                            : HexClaimCheck.validate(plugin, world, cells.cells(), account), groundY(world, player, cells)));
                        if (!check.verdict().valid()) return HexCommitResult.refused(check.verdict());
                        NativeRelocationCoordinator.PreparedRestore images;
                        var current = ClaimEligibility.load(plugin.getServices(),actor,scope(kind),account.paid(),account.slot().operationId());
                        if (!account.equals(current)) return refusedExpansion(HexClaimRules.Reason.CHANGED);
                        try {
                            images = plugin.getRelocation().prepareRestore(account.slot().operationId(), world, cells, check.groundY());
                        } catch (RuntimeException failure) {
                            plugin.getLogger().atWarning().withCause(failure).log("Could not prepare packed plot %s", account.slot().propertyId());
                            var cause = failure instanceof CompletionException ? failure.getCause() : failure;
                            if (cause instanceof IllegalStateException && cause.getMessage() != null)
                                return HexCommitResult.failed(HexPlotText.plots("claim.restoreFailed",
                                    "Your home could not be set down here: {reason}", "reason", PlayerReasons.plain(cause.getMessage())), null);
                            return HexCommitResult.failed(HexPlotText.plots("claim.packedReadFailed",
                                "Your packed plot could not be loaded. It is still packed."), null);
                        }
                        try {
                            return plugin.getRelocation().commitPrepared(world, images, ready -> {
                                var verdict = HexClaimCheck.validate(plugin,world,cells.cells(),current);
                                if (!verdict.valid()) return () -> HexCommitResult.refused(verdict);
                                var packed = current.slot();
                                var reserve = plugin.getRelocation().applyRestoreCells(world,actor,current.owner(),packed.operationId(),
                                    cells,groundY(world,player,cells),current.scope(),ready,outcome.shaped() ? outcome.level() : null);
                                return () -> {
                                    reserve.get().run();
                                    return restored(packed.propertyId(),verdict);
                                };
                            });
                        } catch (NativeRelocationCoordinator.GroundChanged busy) {
                            return HexCommitResult.failed(HexPlotText.plots("claim.restoreFailed",
                                "Your home could not be set down here: {reason}", "reason", busy.getMessage()), account.slot().propertyId().toString());
                        } catch (RuntimeException failure) {
                            plugin.getLogger().atWarning().withCause(failure).log("Packed claim did not finish");
                            var reason = failure instanceof CompletionException ? failure.getCause() : failure;
                            if (reason instanceof IllegalStateException && reason.getMessage()!=null)
                                return HexCommitResult.failed(HexPlotText.plots("claim.restoreFailed",
                                    "Your home could not be set down here: {reason}","reason",PlayerReasons.plain(reason.getMessage())),account.slot().propertyId().toString());
                            return unfinishedClaim(account.slot().propertyId());
                        }
                    }, NativeClaimCoordinator::keepsShapedLand);
            }))
            .thenApplyAsync(done -> { tell(player, done); return done; }, world)
            .exceptionallyAsync(error->{
                plugin.getLogger().atWarning().withCause(error).log("Hex claim could not load its ground");
                var done=HexCommitResult.failed(HexPlotText.plots("claim.retry","The land here is still loading. Try again in a moment."),null);
                tell(player,done);return done;
            },world);
    }

    /**
     * Puts one hexagon the player has in hand on the plot {@code plot}: their own, or their guild's when their guild role
     * may resize it. Validates again at commit; completes on the world thread with a friendly message. Any thread.
     */
    public CompletableFuture<HexCommitResult> placeHex(PlayerRef player,World world,UUID plot,HexCoord cell,boolean production) {
        Objects.requireNonNull(player);Objects.requireNonNull(plot);Objects.requireNonNull(cell);
        var lattice=plugin.getInfrastructure().world(world.getName()).flatMap(HousingInfrastructure.WorldPlan::hexLattice).orElse(null);
        if(lattice==null)return told(player,world,CompletableFuture.completedFuture(refusedExpansion(HexClaimRules.Reason.NO_LATTICE)),plot,cell);
        UUID operation=UUID.randomUUID(),actor=player.getUuid();
        var request=new PlotTerraformer.Request(world.getName(),lattice,Set.of(cell),()->null,plot);
        return told(player,world,terraformer.expand(world,request,
            ()->HexLand.view(plugin,world).map(v->v.reservedCells().contains(cell)&&v.plotAt(cell)==null
                &&!v.isStreet(cell)&&!v.blockedCells().contains(cell)&&v.plots().containsKey(plot)).orElse(false),
            shape->placeOnWorker(world,actor,plot,cell,operation,production,shape)),plot,cell);
    }

    /**
     * Takes {@code cell} off the plot and back into its owner's hexagons: packs what stands on it into the collection,
     * then puts its ground back. Completes on the world thread with a friendly message. Any thread.
     */
    public CompletableFuture<HexCommitResult> pickUpHex(PlayerRef player,World world,UUID plot,HexCoord cell) {
        return told(player,world,changeHex(world,player.getUuid(),plot,cell,true),plot,cell);
    }

    /** Changes {@code cell} to the other kind with one of the owner's hexagons in hand; the old one joins them. Any thread. */
    public CompletableFuture<HexCommitResult> swapHex(PlayerRef player,World world,UUID plot,HexCoord cell) {
        return told(player,world,changeHex(world,player.getUuid(),plot,cell,false),plot,cell);
    }

    /** The change behind {@link #pickUpHex} ({@code up}) and {@link #swapHex}, without telling anyone. Any thread. */
    public CompletableFuture<HexCommitResult> changeHex(World world,UUID actor,UUID plot,HexCoord cell,boolean up) {
        UUID operation=UUID.randomUUID();
        return PropWork.submit(actor,plot,()->changeOnWorker(world,actor,plot,cell,operation,up));
    }

    private CompletableFuture<HexCommitResult> told(PlayerRef player,World world,CompletableFuture<HexCommitResult> work,UUID plot,HexCoord cell) {
        return work.exceptionally(error->{
            var cause=error;while(cause instanceof CompletionException&&cause.getCause()!=null)cause=cause.getCause();
            if(cause instanceof DomainException||cause instanceof IllegalStateException) {
                String plain=PlayerReasons.plain(cause.getMessage());
                if(!PlayerReasons.GENERAL.equals(plain))return new HexCommitResult(false,plain,plot.toString(),com.hypixel.hytale.server.core.Message.raw(plain),HexClaimRules.Result.of(HexClaimRules.Reason.CHANGED));
            }
            plugin.getLogger().atWarning().withCause(cause).log("Changing hexagon %s of plot %s did not finish",cell,plot);
            return HexCommitResult.failed(HexPlotText.plots("hex.retry","That did not finish. Open Home in your Journal to see your plot, then try again."),plot.toString());
        }).thenApplyAsync(done->{tell(player,done);return done;},world);
    }

    /**
     * Whether the shaped land stays after a claim: when it went through, and when a packed home was being set down (that
     * may already have written blocks, which its own recovery looks after). A plain refusal puts the land back.
     */
    static boolean keepsShapedLand(HexCommitResult result) { return result.ok() || result.plotId() != null; }

    private Supplier<HexCommitResult> prepareNewClaim(World world, PlayerRef player, PlotCells cells,
            ClaimEligibility account, UUID operation, PlotTerraformer.Outcome terrain,long maxCrowns) {
        var verdict = HexClaimCheck.validate(plugin, world, cells.cells(), account);
        if (!verdict.valid()) return () -> HexCommitResult.refused(verdict);
        var context = HexLand.context(plugin, world).orElseThrow();
        if (!cells.lattice().equals(context.lattice())) return () -> refusedExpansion(HexClaimRules.Reason.CHANGED);
        UUID property = UUID.randomUUID();
        int height = groundY(world, player, cells);
        var probe = new HubPlotRecord(property, world.getName(), HubPlotFootprint.forCells(cells, height), null);
        NativeRelocationCoordinator.CapturedGround ground;
        try {
            ground = Objects.requireNonNull(NativeRelocationCoordinator.readBaseline(plugin, world, probe));
        } catch (NativeSnapshotStore.StorageBusy busy) {
            throw new PlotTerraformer.RetryLater(busy);
        }
        return () -> {
            NativeRelocationCoordinator.saveBaseline(plugin, ground);
            var services = plugin.getServices();
            boolean reserved = false;
            try {
                var out = services.batch(() -> {
                    var current = ClaimEligibility.load(services, account.actor(), account.scope(), account.paid());
                    if (!current.equals(account)) return new HousingService.HexOutcome(
                        HexClaimRules.Result.of(HexClaimRules.Reason.CHANGED), null, null, 0, world.getName());
                    return HexClaimCheck.reserve(plugin, world.getName(), current, cells, context, property, operation,maxCrowns);
                });
                if (!out.ok()) return HexCommitResult.refused(out.result());
                reserved = true;
                onWorld(world, () -> saveClaimProjection(world, account.actor(), out, height,
                    terrain.shaped() ? terrain.level() : null)).thenCompose(saved -> saved).join();
                finishClaimJournal(property, operation);
                if (out.slot().owner().kind() == Owner.Kind.GUILD) plugin.getRuntime().welcomeGuild(out.slot().owner().id());
                return claimSuccess(out);
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not finish claim %s", property);
                if (!reserved) {
                    try { reserved = services.housing().property(property).isPresent(); }
                    catch (RuntimeException unknown) {
                        plugin.getLogger().atWarning().withCause(unknown).log("Could not verify reservation %s", property);
                        reserved = true;
                    }
                }
                return unfinishedClaim(reserved ? property : null);
            }
        };
    }

    private static HexCommitResult unfinishedClaim(UUID property) {
        return HexCommitResult.failed(HexPlotText.plots("claim.failed",
            "Your claim could not finish. Open Home in your Journal to check it before you try again."), property == null ? null : property.toString());
    }

    private CompletableFuture<Void> saveClaimProjection(World world, UUID actor, HousingService.HexOutcome out, int groundY, Integer level) {
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var slot = out.slot();
        if (manager.getPlot(slot.propertyId()) == null) {
            UUID guild = slot.owner().kind() == Owner.Kind.GUILD ? slot.owner().id() : null;
            var plot = new HubPlotRecord(slot.propertyId(), world.getName(), HubPlotFootprint.forCells(out.cells(), groundY), guild == null ? actor : null);
            plot.setGuildOwnerUuid(guild);
            plot.setAttachedGuildUuid(slot.attachedGuild());
            if (level != null) plot.setTerrainLevel(level);
            manager.addPlot(plot);
        }
        return manager.saveAsync();
    }

    private HexCommitResult claimSuccess(HousingService.HexOutcome out) {
        String shape=shapeName(out.cells());
        var line=out.charged()>0
            ?HexPlotText.plots("claim.paid","Your {shape} is ready! {coins} paid. Next, press Choose a house in Home and place one.","shape",shape,"coins",HexPlotSettings.current().priceText(out.charged()))
            :HexPlotText.plots("claim.done","Your {shape} is ready! Next, press Choose a house in Home and place your free one.","shape",shape);
        return HexCommitResult.success(line,out.slot().propertyId().toString(),out.result());
    }

    /** The terraform worker owns the job until the footprint is saved and the journal acknowledges it.
     * No database transaction spans a world callback. */
    private HexCommitResult placeOnWorker(World world,UUID actor,UUID plotId,HexCoord cell,UUID operation,boolean production,
            Supplier<PlotTerraformer.Outcome> shape) {
        if (world.isInThread()) throw new IllegalStateException("Placing a hexagon needs a storage worker");
        var services = plugin.getServices();
        var housing = services.housing();
        try { settleHexChange(world, plotId); }
        catch (java.io.IOException unreadable) { throw new java.io.UncheckedIOException(unreadable); }
        var property = housing.property(plotId).orElse(null);
        if (property == null) return refusedExpansion(HexClaimRules.Reason.NO_PLOT);
        if (property.slot().state() != HousingService.State.ACTIVE) return refusedExpansion(HexClaimRules.Reason.RECOVERY);
        if (HousingBiomes.applies(world) && property.location() != null && property.location().isHex()) {
            var owned = property.location().cells();
            if (owned.cells().stream().noneMatch(cell::adjacent)) return refusedExpansion(HexClaimRules.Reason.TOUCH);
            var lattice = owned.lattice();
            // The whole hex: the housing lands also sample just inside its corners.
            onWorld(world, () -> loadSections(world, lattice.bounds(cell),
                HousingBiomes.SAMPLE_Y, HousingBiomes.SAMPLE_Y + 1)).thenCompose(loading -> loading).join();
        }
        var commit = onWorld(world, () -> preparePlacing(world, actor, property, cell, operation, production)).join();
        var placed = services.batch(commit);
        if (!placed.result().ok()) return placed.result();
        var terrain = shape.get();
        onWorld(world, () -> saveExpandedPlot(world, plotId, property.slot().owner(), placed.cells(), cell, placed.roles(), terrain)).thenCompose(saved -> saved).join();
        housing.completeExpansion(plotId, operation);
        return placed.result();
    }

    private record Placed(HexCommitResult result, PlotCells cells, String roles) {
        Placed(HexCommitResult refusal) { this(refusal, null, ""); }
    }

    private static HexCommitResult refusedExpansion(HexClaimRules.Reason reason) {
        return HexCommitResult.refused(HexClaimRules.Result.of(reason));
    }

    /** Why a plot's kinds do not allow a change, as a player reads it. */
    private static HexCommitResult refusedKind(String reason, UUID plotId) {
        return HexCommitResult.failed(HexPlotText.plots("hex." + reason, switch (reason) {
            case "roleProductionFull" -> "This plot already has all the production hexes it can hold.";
            case "roleHouseFull" -> "This plot already has all the house hexes it can hold.";
            case "roleHouseTouch" -> "A house hex has to touch one of your house hexes.";
            case "roleLastHouse" -> "Every plot keeps one house hex.";
            case "swapHouseTouch", "houseApart" -> "Your house hexes have to stay joined together.";
            default -> "This hex is not part of your plot.";
        }), plotId.toString());
    }

    private static HexCommitResult guildRefused(UUID plotId) {
        return HexCommitResult.failed(HexPlotText.plots("hex.guildRole", "Your guild role cannot change the guild's hexes."), plotId.toString());
    }

    /** World thread. The plot as the world shows it, when it still matches its record and {@code actor} may be asking. */
    private HubPlotRecord matchingPlot(World world, UUID actor, HousingService.Property property) {
        var owner = property.slot().owner();
        var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(property.slot().propertyId());
        return plot == null || !plot.isHex() || !owner.equals(HousingAccess.owner(plot)) || property.location() == null
            || !world.getName().equals(property.location().worldId()) || !plot.getCells().equals(property.location().cells())
            || owner.kind() == Owner.Kind.PLAYER && !actor.equals(owner.id()) ? null : plot;
    }

    /** World thread. Capture kinds, location and rules. The returned function accesses only storage and these values. */
    private Supplier<Placed> preparePlacing(World world, UUID actor, HousingService.Property property,
            HexCoord cell, UUID operation, boolean production) {
        var slot = property.slot();
        UUID plotId = slot.propertyId();
        Owner owner = slot.owner();
        var plot = matchingPlot(world, actor, property);
        if (plot == null) return () -> new Placed(refusedExpansion(HexClaimRules.Reason.CHANGED));
        var context = HexLand.context(plugin, world).orElse(null);
        if (context == null) return () -> new Placed(refusedExpansion(HexClaimRules.Reason.NO_LATTICE));
        if (plugin.getClaimClosures().isClosed(world.getName()))
            return () -> new Placed(refusedExpansion(HexClaimRules.Reason.CLAIMS_CLOSED));
        var biome = HousingBiomes.refusal(world, context.lattice(), Set.of(cell));
        if (biome != null) return () -> new Placed(refusedExpansion(biome));
        if (!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())
            return () -> new Placed(refusedExpansion(HexClaimRules.Reason.ROAD_WORK));
        var before = com.hexvane.eterniamod.production.HexRoles.of(plugin, plot);
        if (before == null || before.cells().contains(cell))
            return () -> new Placed(refusedExpansion(HexClaimRules.Reason.CHANGED));
        var chosen = production ? PlotRoles.Role.PRODUCTION : PlotRoles.Role.HOUSE;
        String refused = before.canAddAs(cell, chosen, com.hexvane.eterniamod.production.HexRoles.maxHouse(plot));
        if (refused != null) return () -> new Placed(refusedKind(refused, plotId));
        try {
            var band=NativeRelocationCoordinator.bounds(plot);
            NativeSnapshotStore.Bounds.forCells(plot.getCells().with(cell),band.minY(),band.maxY());
        } catch (IllegalArgumentException oversized) {
            return () -> new Placed(HexCommitResult.failed(HexPlotText.plots("expand.tooLarge",
                "Your plot would be too large to save here."),plotId.toString()));
        }
        String roles = before.withAddedCell(cell, chosen).text();
        boolean guildPlot = owner.kind() == Owner.Kind.GUILD;
        var kind = guildPlot ? HexClaimRules.Kind.GUILD_ESTATE : plot.getAttachedGuildUuid() == null ? HexClaimRules.Kind.PUBLIC : HexClaimRules.Kind.GUILD_MEMBER;
        var services = plugin.getServices();
        return () -> {
            if (guildPlot && !services.guilds().can(actor, owner.id(), HousingService.RESIZE)) return new Placed(guildRefused(plotId));
            var out = services.housing().placeHex(new HousingService.HexChange(owner, plotId, cell, slot.revision(), operation, actor, production, roles), kind, context);
            if (!out.ok()) return new Placed(HexCommitResult.refused(out.result()));
            var message = production ? HexPlotText.plots("hex.placedProduction", "You placed a production hex. Your plot now has {cells} hexes.", "cells", out.cells().size())
                : HexPlotText.plots("hex.placedHouse", "You placed a house hex. Your plot now has {cells} hexes.", "cells", out.cells().size());
            return new Placed(HexCommitResult.success(message, plotId.toString(), out.result()), out.cells(), roles);
        };
    }

    /** What picking up or swapping a hexagon would do, read from the world: the new kinds and what gets packed. */
    private record HexPlan(String refused, HubPlotRecord live, boolean production, String roles, Set<UUID> stations) {}

    /** World thread. {@code up}: picking the hexagon up, else changing it to the other kind. */
    private HexPlan planChange(World world, UUID actor, HousingService.Property property, HexCoord cell, boolean up) {
        var plot = matchingPlot(world, actor, property);
        var before = plot == null ? null : com.hexvane.eterniamod.production.HexRoles.of(plugin, plot);
        if (before == null) return null;
        String refused = up ? before.canPickUp(cell) : before.canChange(cell, com.hexvane.eterniamod.production.HexRoles.maxHouse(plot));
        if (refused != null) return new HexPlan(refused, plot, false, "", Set.of());
        boolean was = before.of(cell) == PlotRoles.Role.PRODUCTION;
        var stations = com.hexvane.eterniamod.production.HexStations.on(plugin, plot, cell).stream()
            .map(HubPlotProp::getInstanceId).collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new HexPlan(null, plot, up ? was : !was, (up ? before.without(cell) : before.changed(cell)).text(), stations);
    }

    /** The placement worker owns the plot for the whole change, so nothing can be placed on it meanwhile. */
    private HexCommitResult changeOnWorker(World world, UUID actor, UUID plotId, HexCoord cell, UUID operation, boolean up) throws Exception {
        var services = plugin.getServices();
        settleHexChange(world, plotId);
        var property = services.housing().property(plotId).orElse(null);
        if (property == null) return refusedExpansion(HexClaimRules.Reason.NO_PLOT);
        var owner = property.slot().owner();
        if (property.slot().state() != HousingService.State.ACTIVE) return refusedExpansion(HexClaimRules.Reason.RECOVERY);
        if (owner.kind() == Owner.Kind.GUILD && !services.guilds().can(actor, owner.id(), HousingService.RESIZE)) return guildRefused(plotId);
        var plan = onWorld(world, () -> planChange(world, actor, property, cell, up)).join();
        if (plan == null) return refusedExpansion(HexClaimRules.Reason.CHANGED);
        if (plan.refused() != null) return refusedKind(plan.refused(), plotId);
        // Check the count before packing anything, so a refused swap leaves the hexagon as it was.
        if (!up && services.hexes().count(owner).of(plan.production()) < 1)
            return refusedExpansion(plan.production() ? HexClaimRules.Reason.NO_PRODUCTION_HEX : HexClaimRules.Reason.NO_HOUSE_HEX);
        var lattice = property.location().cells().lattice();
        var loading = onWorld(world, () -> loadGround(world, lattice.bounds(cell))).thenCompose(ready -> ready);
        var before = standing(plotId, lattice);
        if (up) {
            var verdict = HexClaimRules.pickUp(property.location().cells().asSet(), cell, before.of("HOUSE"), before.of("PATH"));
            if (!verdict.valid()) return HexCommitResult.refused(verdict);
        }
        loading.join();
        int packed = packFrom(world, actor, plan, before, cell, up);
        if (up && NativeRelocationCoordinator.holdsItems(plugin, world, plan.live(), cell))
            return HexCommitResult.failed(HexPlotText.plots("hex.holdsItems", "Something on this hex still has items in it. Empty it first."), plotId.toString());
        var after = standing(plotId, lattice);
        var change = new HousingService.HexChange(owner, plotId, cell, property.slot().revision(), operation, actor, plan.production(), plan.roles());
        var out = services.batch(() -> {
            // Nothing may have been placed or started on the plot since it was read.
            if (HousingAccess.locked(services, owner, plotId) || !after.items().equals(services.provenance().instances(plotId)))
                return new HousingService.HexOutcome(HexClaimRules.Result.of(HexClaimRules.Reason.CHANGED), null, null, 0, world.getName());
            return up ? services.housing().pickUpHex(change, after.of("HOUSE"), after.of("PATH")) : services.housing().swapHex(change);
        });
        if (!out.ok()) return HexCommitResult.refused(out.result());
        settleHexChange(world, plotId);
        world.execute(() -> HexLandEvents.fire(world.getName(), Set.of(cell), HexLandEvents.Cause.ROLES));
        String note = packed == 0 ? "" : packed == 1 ? " 1 decoration went back to the collection." : " " + packed + " decorations went back to the collection.";
        var line = up
            ? plan.production() ? HexPlotText.plots("hex.upProduction", "You picked up a production hex.{packed}", "packed", note)
                : HexPlotText.plots("hex.upHouse", "You picked up a house hex.{packed}", "packed", note)
            : plan.production() ? HexPlotText.plots("hex.toProduction", "This is a production hex now.{packed}", "packed", note)
                : HexPlotText.plots("hex.toHouse", "This is a house hex now.{packed}", "packed", note);
        return HexCommitResult.success(line, plotId.toString(), out.result());
    }

    /** Packs what stands on {@code cell}: everything when it is picked up, only its stations when it becomes a house hexagon. */
    private int packFrom(World world, UUID actor, HexPlan plan, Standing standing, HexCoord cell, boolean up) throws Exception {
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        var live = plan.live();
        int packed = 0;
        var newestFirst = standing.items().stream().filter(item -> item.state().equals("PLACED"))
            .sorted(Comparator.comparingLong((ProvenanceService.Instance i) -> Long.parseLong(i.nativeData().getOrDefault("placedAt", "0"))).reversed()).toList();
        for (var item : newestFirst) {
            String kind = item.nativeData().getOrDefault("kind", "PROP");
            if (kind.equals("HOUSE") || kind.equals("PATH")) continue;
            if (up ? !standing.cells().getOrDefault(item.id(), Set.of()).contains(cell) : plan.production() || !plan.stations().contains(item.id())) continue;
            record Target(HubPlotRecord snapshot, HubPlotProp prop) {}
            var target = PropWork.world(world, () -> new Target(live.snapshot(),
                live.getProps().stream().filter(prop -> item.id().equals(prop.getInstanceId())).findFirst().orElse(null)));
            if (target.prop() == null) throw new IllegalStateException("Something on this hex changed. Try again.");
            com.hexvane.eterniamod.placement.PropPackageCommit.packNow(plugin, world, manager, live, target.snapshot(), actor, target.prop(), () -> {
                if (manager.getPlot(live.getPlotId()) != live || !live.getProps().contains(target.prop()))
                    throw new IllegalStateException("Something on this hex changed. Try again.");
            }, custody -> false);
            packed++;
        }
        return packed;
    }

    /** What stands on a plot and which of its hexagons each thing touches. */
    private record Standing(List<ProvenanceService.Instance> items, Map<UUID, Set<HexCoord>> cells) {
        Set<HexCoord> of(String kind) {
            var out = new HashSet<HexCoord>();
            for (var item : items) if (kind.equals(item.nativeData().get("kind"))) out.addAll(cells.getOrDefault(item.id(), Set.of()));
            return out;
        }
    }

    /** Storage worker. Reads the verified footprint file of everything placed on the plot. */
    private Standing standing(UUID plot, HexLattice lattice) throws java.io.IOException {
        var store = NativePlacementTransactions.snapshots(plugin);
        var items = plugin.getServices().provenance().instances(plot);
        var cells = new HashMap<UUID, Set<HexCoord>>();
        for (var item : items) {
            if (!item.state().equals("PLACED")) continue;
            var b = store.load(new SnapshotFiles.Saved(item.nativeData().get("before"), item.nativeData().get("beforeHash"))).bounds();
            cells.put(item.id(), Set.copyOf(lattice.cellsTouching(new PlotRect(b.minX(), b.minZ(), b.maxX() - b.minX(), b.maxZ() - b.minZ()))));
        }
        return new Standing(List.copyOf(items), Map.copyOf(cells));
    }

    /** World thread. Snapshot the changed footprint and ground, then let the worker wait for both saves. */
    private static CompletableFuture<Void> saveRoles(UUID plotId, String roles) {
        if (roles.isEmpty()) return CompletableFuture.completedFuture(null); // Older pending claims have no recorded roles.
        var runtime = ProductionRuntime.get();
        if (runtime == null) throw new IllegalStateException("Production roles are not ready");
        return runtime.saveExpansionRoles(plotId, roles);
    }

    private CompletableFuture<Void> saveExpandedPlot(World world, UUID plotId, Owner owner, PlotCells cells, HexCoord added, String roles,
            com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.Outcome terrain) {
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plot = manager.getPlot(plotId);
        if (plot == null || !owner.equals(HousingAccess.owner(plot))) throw new IllegalStateException("Expanded plot is awaiting recovery");
        var rolesSaved = saveRoles(plotId, roles);
        if (!cells.equals(plot.getCells()) || terrain != null && terrain.shaped() && plot.getTerrainLevel() == null) {
            plot.setFootprint(plot.getFootprint().withCells(cells));
            if (terrain != null && terrain.shaped() && plot.getTerrainLevel() == null) plot.setTerrainLevel(terrain.level());
            manager.updatePlot(plot);
        }
        return CompletableFuture.allOf(rolesSaved, manager.saveAsync(),
            com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator.extendBaselineLater(plugin, world, plot, added));
    }

    /** Applies durable cells to the world record. Storage is acknowledged separately after saving. */
    static boolean showExpansion(HousingService.PendingExpansion pending,java.util.function.Function<UUID,HubPlotRecord> plots,java.util.function.Consumer<HubPlotRecord> updated) {
        var plot=plots.apply(pending.propertyId());
        if(plot==null||pending.location()==null||!pending.location().isHex())return false;
        var cells=pending.location().cells();boolean changed=!cells.equals(plot.getCells());
        if(changed){plot.setFootprint(plot.getFootprint().withCells(cells));updated.accept(plot);}
        return changed;
    }

    private void finishClaimJournal(UUID property,UUID operation) {
        var services=plugin.getServices();
        services.batch(()->{
            var op=services.journal().find(operation).orElseThrow();
            if(op.state()==JournalService.State.PREPARED)op=services.journal().advance(operation,op.revision(),JournalService.State.WORLD_APPLIED);
            if(op.state()==JournalService.State.WORLD_APPLIED)services.housing().activate(property,operation);
            return null;
        });
    }

    private boolean hexWorld(World world){return plugin.getInfrastructure().world(world.getName()).map(HousingInfrastructure.WorldPlan::hexPlots).orElse(false);}

    static HousingRules.Scope scope(HexClaimRules.Kind kind) {
        return switch(kind){case PUBLIC->HousingRules.Scope.PUBLIC;case GUILD_ESTATE->HousingRules.Scope.GUILD_ROOT;case GUILD_MEMBER->HousingRules.Scope.GUILD_MEMBER;};
    }

    /** A claim of the larger start shape needs the plot upgrade; when both shapes match, the free one is meant. */
    static boolean paidFor(HexClaimRules.Kind kind,int cells) {
        var s=HexPlotSettings.current();
        return s.startCells(kind,false)!=s.startCells(kind,true)&&cells==s.startCells(kind,true);
    }

    /** Player name of a plot's shape ("Cottage plot"), or "plot" for a grown shape with no name. English. */
    static String shapeName(PlotCells cells) {
        for(var shape:HexShape.values())if(HexClaimRules.hasShape(cells.cells(),shape))
            return new HexPlotText.Line("eternia_hexplots.shape."+shape.name().toLowerCase(Locale.ROOT),Map.of(),shape.displayName()+" plot").english().toLowerCase(Locale.ROOT);
        return "plot";
    }

    /**
     * Cells for a rectangle request in a hex world: the start shape placed over the hexagon under the rectangle's
     * centre, preferring a free placement with road frontage, else the first.
     */
    PlotCells cellsForRect(World world,PlotRect rect,HousingRules.Scope scope,boolean paid) {
        var lattice=plugin.getInfrastructure().world(world.getName()).flatMap(HousingInfrastructure.WorldPlan::hexLattice).orElseThrow();
        HexCoord centre=lattice.cellAt(rect.x()+rect.width()/2,rect.z()+rect.depth()/2);
        var shape=HexClaimCheck.startShape(scope,paid);
        var view=HexLand.view(plugin,world).orElse(null);
        List<Set<HexCoord>> placements=shape.placementsCovering(centre);
        Set<HexCoord> best=placements.getFirst();
        if(view!=null)for(var p:placements)if(p.stream().allMatch(view::isFree)&&p.stream().anyMatch(view::isFrontage)){best=p;break;}
        return PlotCells.of(lattice,best);
    }

    private static HousingRules.Result asRectResult(HexClaimRules.Result r) {
        String code=r.reason()==HexClaimRules.Reason.ROAD_WORK?"splineRoad":r.code();
        return new HousingRules.Result(r.valid(),code,HexPlotText.reason(r).english());
    }

    private static UUID parse(String id){try{return UUID.fromString(id);}catch(IllegalArgumentException bad){return null;}}

    private static void tell(PlayerRef player,HexCommitResult done){if(player.isValid())player.sendMessage(done.message());}

    /** Ground under the middle of the cells (the plot's glow height), else where the player stands. World thread. */
    private static int groundY(World world,PlayerRef player,PlotCells cells) {
        var box=cells.bounds();int x=box.x()+box.width()/2,z=box.z()+box.depth()/2;
        int y=ChunkSectionBlockUtil.columnHeight(world,x,z);
        if(y>=com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y)return y+1;
        var t=player.getTransform();
        return t==null?64:(int)Math.floor(t.getPosition().y);
    }

    /** Every chunk column and section under {@code box}, so the terrain baseline can be captured. Call on the world thread. */
    /** Loads every chunk section under {@code box} so its ground can be read and restored. Call on the world thread. */
    public static CompletableFuture<Void> loadGroundFor(World world,PlotRect box) { return loadGround(world,box); }
    private static CompletableFuture<Void> loadGround(World world,PlotRect box) {
        return loadSections(world,box,com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y,com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MAX_Y);
    }
    /** Loads columns first, then just the sections intersecting the requested vertical interval. */
    public static CompletableFuture<Void> loadSections(World world,PlotRect box,int bottom,int topExclusive) {
        int minX=Math.floorDiv(box.x(),32),maxX=Math.floorDiv(box.endX()-1,32),minZ=Math.floorDiv(box.z(),32),maxZ=Math.floorDiv(box.endZ()-1,32);
        int minY=Math.floorDiv(bottom,32),maxY=Math.floorDiv(topExclusive-1,32);
        var columns=new ArrayList<CompletableFuture<?>>();
        for(int x=minX;x<=maxX;x++)for(int z=minZ;z<=maxZ;z++)columns.add(world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunk(x,z),GetChunkFlags.SET_TICKING));
        return CompletableFuture.allOf(columns.toArray(CompletableFuture[]::new)).thenCompose(v->{
            var sections=new ArrayList<CompletableFuture<?>>();
            for(int x=minX;x<=maxX;x++)for(int z=minZ;z<=maxZ;z++)for(int y=minY;y<=maxY;y++)sections.add(world.getChunkStore().getChunkSectionReferenceAsync(x,y,z,GetChunkFlags.SET_TICKING));
            return CompletableFuture.allOf(sections.toArray(CompletableFuture[]::new));
        });
    }

    /** Owner group of a fresh claim for terraforming: the player, or their guild for an estate or member plot. Off the world thread. */
    private String claimGroup(UUID actor,HexClaimRules.Kind kind) {
        if(kind==HexClaimRules.Kind.PUBLIC)return com.hexvane.eterniamod.hexplots.terraform.TerraformLevel.playerGroup(actor);
        return plugin.getServices().guilds().membership(actor).map(m->com.hexvane.eterniamod.hexplots.terraform.TerraformLevel.guildGroup(m.guildId()))
            .orElse(com.hexvane.eterniamod.hexplots.terraform.TerraformLevel.playerGroup(actor));
    }


    private static HexCommitResult restored(UUID property, HexClaimRules.Result verdict) {
        return HexCommitResult.success(HexPlotText.plots("claim.restored","Your home is back! It stands on its new hexes."),property.toString(),verdict);
    }

    private static <T> CompletableFuture<T> onWorld(World world,java.util.function.Supplier<T> work) {
        return world.isInThread()?CompletableFuture.completedFuture(work.get()):CompletableFuture.supplyAsync(work,world);
    }
}
