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
        var denied=eligibility.check(rect);if(denied!=null)return denied;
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
        if(hexWorld(world)) throw new IllegalStateException("Open the Claim Map to claim a hexagon plot.");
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
        if (hexWorld(world)) return CompletableFuture.failedFuture(new IllegalStateException("Open the Claim Map to claim a hexagon plot."));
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
        if (hexWorld(world)) throw new IllegalStateException("Open the Claim Map to claim a hexagon plot.");
        var result=validate(world,rect,account);
        if (!result.valid()) throw new IllegalStateException(result.message());
    }

    /** Storage work for world start recovery. One thread, so recoveries of several starting worlds queue instead of
     * crowding the shared database lock; never a world thread. */
    private static final WorkerPools.Key<ExecutorService> RECOVERY =
        new WorkerPools.Key<>("NativeClaimCoordinator", () -> java.util.concurrent.Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-claim-recovery").factory()));

    private record DurableClaims(List<HousingService.Property> properties,List<HousingService.PendingExpansion> expansions,List<HousingService.FinalSale> sales) {}
    private record RecoveredExpansion(HousingService.PendingExpansion pending, CompletableFuture<Void> saved) {}
    private record ClaimFixes(Set<UUID> guilds,List<UUID[]> claims,List<RecoveredExpansion> expansions) {}

    /**
     * A crash after saving the native claim projection is safe to acknowledge on world load, and paid hexagons whose
     * world change was lost are applied then. Storage is read and written on the recovery worker; only the comparison
     * with the world's own plot list runs on the world thread, so a slow database never freezes the world. Any thread.
     */
    public CompletableFuture<Void> recoverClaims(World world) {
        var services=plugin.getServices();String name=world.getName();
        return CompletableFuture.supplyAsync(()->services.batch(()->new DurableClaims(services.housing().properties(),services.housing().pendingExpansions(name),services.housing().pendingFinalSales(name))),RECOVERY.get())
            .thenApplyAsync(durable->inspectClaims(world,durable),world)
            .thenAcceptAsync(this::saveClaimFixes,RECOVERY.get())
            .thenRunAsync(()->endStoppedSetDowns(world),RECOVERY.get());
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
        if(!durable.sales().isEmpty())finishFinalSales(manager,durable.sales());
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

    /** The receipt remains pending across shutdown until the world file no longer contains the plot. */
    private void finishFinalSales(HubPlotManager manager,List<HousingService.FinalSale> sales) {
        for(var sale:sales)manager.removePlot(sale.property());
        manager.saveAsync().thenRunAsync(()->{
            for(var sale:sales)plugin.getServices().housing().completeFinalSale(sale.operation());
        },RECOVERY.get()).exceptionally(failure->{
            plugin.getLogger().atWarning().withCause(failure).log("Could not finish saving sold plots");
            return null;
        });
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
     * Adds {@code cell} to the plot {@code plotId} (the player's own plot, or their guild estate when their guild role
     * may resize it), charging the price from {@code HexPlots.json} to the player. Validates again at commit; completes
     * on the world thread with a friendly message. Safe to call from any thread.
     */
    public CompletableFuture<HexCommitResult> expandPlot(PlayerRef player,World world,String plotId,HexCoord cell) {
        return expandPlot(player, world, plotId, cell, Long.MAX_VALUE);
    }

    public CompletableFuture<HexCommitResult> expandPlot(PlayerRef player,World world,String plotId,HexCoord cell,long maxCharge) {
        return expandPlot(player, world, plotId, cell, maxCharge, null);
    }

    public CompletableFuture<HexCommitResult> expandPlot(PlayerRef player,World world,String plotId,HexCoord cell,long maxCharge,PlotRoles.Role requestedRole) {
        Objects.requireNonNull(player);Objects.requireNonNull(world);Objects.requireNonNull(plotId);Objects.requireNonNull(cell);
        UUID operation=UUID.randomUUID();UUID plot=parse(plotId);
        var lattice=plugin.getInfrastructure().world(world.getName()).flatMap(HousingInfrastructure.WorldPlan::hexLattice).orElse(null);
        if (plot == null || lattice == null) return onWorld(world, () -> {
            var done = HexCommitResult.refused(HexClaimRules.Result.of(plot == null ? HexClaimRules.Reason.NO_PLOT : HexClaimRules.Reason.NO_LATTICE));
            tell(player, done);
            return done;
        });
        var request = new com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.Request(world.getName(), lattice, Set.of(cell), () -> null, plot);
        UUID actor = player.getUuid();
        return terraformer.expand(world, request,
            () -> HexLand.view(plugin, world).map(v -> v.reservedCells().contains(cell) && v.plotAt(cell) == null
                && !v.isStreet(cell) && !v.blockedCells().contains(cell) && v.plots().containsKey(plot)).orElse(false),
            shape -> expandOnWorker(world, actor, plot, cell, operation, maxCharge, requestedRole, shape))
            .thenApplyAsync(done -> { tell(player, done); return done; }, world)
            .exceptionallyAsync(error->{
                plugin.getLogger().atWarning().withCause(error).log("Hex expansion did not finish");
                var done=HexCommitResult.failed(HexPlotText.plots("expand.retry","Your plot could not grow just now. Type /e myplots to check it, then try again."),plotId);
                tell(player,done);return done;
            },world);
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
            "Your claim could not finish. Type /e myplots to check it before you try again."), property == null ? null : property.toString());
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
            ?HexPlotText.plots("claim.paid","Your {shape} is ready! {coins} paid. Next, place your free house: stand on your plot, press J, open Home, then Houses, and press Place.","shape",shape,"coins",HexPlotSettings.current().priceText(out.charged()))
            :HexPlotText.plots("claim.done","Your {shape} is ready! Next, place your free house: stand on your plot, press J, open Home, then Houses, and press Place.","shape",shape);
        return HexCommitResult.success(line,out.slot().propertyId().toString(),out.result());
    }

    /** The terraform worker owns the job until the footprint is saved and the journal acknowledges it.
     * No database transaction spans a world callback. */
    private HexCommitResult expandOnWorker(World world, UUID actor, UUID plotId, HexCoord cell, UUID operation, long maxCharge, PlotRoles.Role requestedRole,
            java.util.function.Supplier<com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.Outcome> shape) {
        if (world.isInThread()) throw new IllegalStateException("Expansion storage requires a worker");
        var services = plugin.getServices();
        var housing = services.housing();
        var pending = housing.pendingExpansion(world.getName(), plotId).orElse(null);
        if (pending != null) {
            onWorld(world, () -> recoverExpansion(world,pending)).thenCompose(saved -> saved).join();
            housing.completeExpansion(plotId, pending.operationId());
        }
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
        var charge = onWorld(world, () -> prepareExpansion(world, actor, property, cell, operation, maxCharge, requestedRole)).join();
        var payment = services.batch(charge);
        if (!payment.result().ok()) return payment.result();
        var terrain = shape.get();
        onWorld(world, () -> saveExpandedPlot(world, plotId, property.slot().owner(), payment.cells(), cell, payment.roles(), terrain)).thenCompose(saved -> saved).join();
        housing.completeExpansion(plotId, operation);
        return payment.result();
    }

    private record ExpansionPayment(HexCommitResult result, PlotCells cells, String roles) {
        ExpansionPayment(HexCommitResult refusal, PlotCells cells) { this(refusal, cells, ""); }
    }

    private static HexCommitResult refusedExpansion(HexClaimRules.Reason reason) {
        return HexCommitResult.refused(HexClaimRules.Result.of(reason));
    }

    /** World thread. Capture role, location and rules. The returned function accesses only storage and these values. */
    private java.util.function.Supplier<ExpansionPayment> prepareExpansion(World world, UUID actor, HousingService.Property property,
            HexCoord cell, UUID operation, long maxCharge, PlotRoles.Role requestedRole) {
        var slot = property.slot();
        UUID plotId = slot.propertyId();
        var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(plotId);
        Owner owner = slot.owner();
        if (plot == null || !plot.isHex() || !owner.equals(HousingAccess.owner(plot)) || property.location() == null
                || !world.getName().equals(property.location().worldId()) || !plot.getCells().equals(property.location().cells()))
            return () -> new ExpansionPayment(refusedExpansion(HexClaimRules.Reason.CHANGED), null);
        boolean guildPlot = owner.kind() == Owner.Kind.GUILD;
        if (!guildPlot && !actor.equals(owner.id()))
            return () -> new ExpansionPayment(refusedExpansion(HexClaimRules.Reason.OUTSIDE), null);
        var context = HexLand.context(plugin, world).orElse(null);
        if (context == null) return () -> new ExpansionPayment(refusedExpansion(HexClaimRules.Reason.NO_LATTICE), null);
        if (plugin.getClaimClosures().isClosed(world.getName()))
            return () -> new ExpansionPayment(refusedExpansion(HexClaimRules.Reason.CLAIMS_CLOSED), null);
        var biome = HousingBiomes.refusal(world, context.lattice(), Set.of(cell));
        if (biome != null) return () -> new ExpansionPayment(refusedExpansion(biome), null);
        if (!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())
            return () -> new ExpansionPayment(refusedExpansion(HexClaimRules.Reason.ROAD_WORK), null);
        var before = com.hexvane.eterniamod.production.HexRoles.of(plugin, plot);
        if (before == null || before.cells().contains(cell))
            return () -> new ExpansionPayment(refusedExpansion(HexClaimRules.Reason.CHANGED), null);
        int maxHouse = com.hexvane.eterniamod.production.HexRoles.maxHouse(plot);
        var chosen = requestedRole == null ? before.suggested(cell, maxHouse) : requestedRole;
        String role = before.canAddAs(cell, chosen, maxHouse);
        if (role != null) {
            var failure = HexCommitResult.failed(HexPlotText.plots("expand."+role,switch(role){
                case "roleProductionFull" -> "Your plot already has all its production hexagons.";
                case "roleHouseFull" -> "Your plot already has all its house hexagons.";
                case "roleHouseTouch" -> "A house hexagon has to touch one of your house hexagons.";
                default -> "Add your free production hexagon first.";}),plotId.toString());
            return () -> new ExpansionPayment(failure, null);
        }
        try {
            var band=NativeRelocationCoordinator.bounds(plot);
            NativeSnapshotStore.Bounds.forCells(plot.getCells().with(cell),band.minY(),band.maxY());
        } catch (IllegalArgumentException oversized) {
            return () -> new ExpansionPayment(HexCommitResult.failed(HexPlotText.plots("expand.tooLarge",
                "Your plot would be too large to save here."),plotId.toString()),null);
        }
        boolean production = chosen == PlotRoles.Role.PRODUCTION;
        int have = before.count(chosen);
        String roles = before.withAddedCell(cell, chosen).text();
        var kind = guildPlot ? HexClaimRules.Kind.GUILD_ESTATE : plot.getAttachedGuildUuid() == null ? HexClaimRules.Kind.PUBLIC : HexClaimRules.Kind.GUILD_MEMBER;
        var rules = PlotRules.current();
        var services = plugin.getServices();
        return () -> {
            boolean bonus = !guildPlot && services.ownership().owns(owner, rules.productionBonus());
            long price = rules.hexagonPrice(guildPlot, production, have, bonus);
            if (guildPlot && !services.guilds().can(actor, owner.id(), price > 0 ? GuildCrownService.SPEND : "housing.resize")) {
                var message = price > 0 ? HexPlotText.plots("expand.guildSpend","Your guild role cannot spend the guild's Crowns.")
                    : HexPlotText.plots("expand.guildRole","Your guild role cannot grow the guild estate.");
                return new ExpansionPayment(HexCommitResult.failed(message,plotId.toString()), null);
            }
            String voucher = guildPlot ? null : production ? RankRewards.PRODUCTION_HEX : RankRewards.HOUSE_HEX;
            var out = services.housing().expandPlot(owner, plotId, cell, slot.revision(), operation, kind, context, owner, price, actor, voucher, roles, maxCharge);
            if (!out.ok()) {
                var reason = out.result().reason();
                if (reason == HexClaimRules.Reason.CROWNS || reason == HexClaimRules.Reason.GUILD_CROWNS) {
                    var line = guildPlot
                        ? HexPlotText.plots("expand.guildBalance", "This hexagon costs {cost} guild Crowns. Your guild has {balance}.",
                            "cost", out.result().count(), "balance", services.guildCrowns().balance(owner.id()))
                        : HexPlotText.plots("expand.personalBalance", "This hexagon costs {cost} Crowns. You have {balance}.",
                            "cost", out.result().count(), "balance", services.premium().balance(owner.id()).available());
                    return new ExpansionPayment(new HexCommitResult(false, line.english(), null, line.message(), out.result()), null);
                }
                return new ExpansionPayment(HexCommitResult.refused(out.result()), null);
            }
            var message = out.charged() > 0
                ? HexPlotText.plots("expand.paid","Your plot grew to {cells} hexagons. {coins} paid.","cells",out.cells().size(),"coins",HexPlotSettings.current().priceText(out.charged()))
                : HexPlotText.plots("expand.done","Your plot grew to {cells} hexagons.","cells",out.cells().size());
            return new ExpansionPayment(HexCommitResult.success(message,plotId.toString(),out.result()), out.cells(), roles);
        };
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

    /**
     * Sells {@code cell} of the plot {@code plotId} back: loads its ground, packs the decorations standing on it, puts
     * its ground back as it was before it was claimed, refunds what the newest hexagon cost and shrinks the plot.
     * Completes on the world thread with a friendly message; never completes exceptionally. Safe from any thread.
     */
    public CompletableFuture<HexCommitResult> sellCell(PlayerRef player,World world,String plotId,HexCoord cell,long quotedRevision) {
        Objects.requireNonNull(player);Objects.requireNonNull(world);Objects.requireNonNull(plotId);Objects.requireNonNull(cell);
        UUID operation=UUID.randomUUID();UUID plot=parse(plotId);
        var lattice=plugin.getInfrastructure().world(world.getName()).flatMap(HousingInfrastructure.WorldPlan::hexLattice).orElse(null);
        if(plot==null||lattice==null)return onWorld(world,()->{var done=HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.NO_PLOT));tell(player,done);return done;});
        UUID actor=player.getUuid();
        return PropWork.submit(actor,plot,()->{
                List<Runnable> checks=new ArrayList<>(1);
                try{
                    var property=plugin.getServices().housing().property(plot).orElse(null);
                    if(property==null)return refusedExpansion(HexClaimRules.Reason.NO_PLOT);
                    var slot=property.slot();
                    if(slot.revision()!=quotedRevision)return refusedExpansion(HexClaimRules.Reason.CHANGED);
                    var owner=slot.owner();
                    if(owner.kind()==Owner.Kind.GUILD) {
                        if(!plugin.getServices().guilds().can(actor,owner.id(),"housing.resize"))return guildSaleDenied(plot);
                    } else if(!actor.equals(owner.id()))return refusedExpansion(HexClaimRules.Reason.OUTSIDE);
                    var location=property.location();
                    if(slot.state()!=HousingService.State.ACTIVE)return refusedExpansion(HexClaimRules.Reason.RECOVERY);
                    if(location==null||!location.isHex()||!world.getName().equals(location.worldId()))
                        return refusedExpansion(HexClaimRules.Reason.NO_PLOT);
                    if(!location.cells().contains(cell))return refusedExpansion(HexClaimRules.Reason.OUTSIDE);
                    var loading=PropWork.world(world,()->loadGround(world,lattice.bounds(cell)));
                    var ground=NativeRelocationCoordinator.readSaleBaseline(plugin,plot,location.cells(),cell);
                    loading.join();
                    for(int attempt=0;attempt<3;attempt++) {
                        var footprints=readSaleFootprints(plot);
                        if(footprints==null)return refusedExpansion(HexClaimRules.Reason.RECOVERY);
                        var result=PropWork.world(world,()->{
                            if(footprints.version()!=plugin.getServices().provenance().instancesVersion())return null;
                            return sellCellNow(world,actor,plot,cell,operation,quotedRevision,checks::add,ground,footprints);
                        });
                        if(result!=null)return result;
                    }
                    return refusedExpansion(HexClaimRules.Reason.CHANGED);
                }
                catch(RuntimeException failure){
                    plugin.getLogger().atWarning().withCause(failure).log("Selling hexagon %s of plot %s did not finish",cell,plotId);
                    return HexCommitResult.failed(HexPlotText.plots("sell.failed","Your hexagon could not be sold just now. Nothing was charged. Try again in a moment."),plotId);
                }
                finally{
                    for(var check:checks)try{check.run();}
                    catch(RuntimeException failure){plugin.getLogger().atWarning().withCause(failure).log("Restored ground verification failed for sold hexagon %s of plot %s",cell,plot);}
                }
            })
            .thenApplyAsync(done->{tell(player,done);return done;},world)
            .exceptionallyAsync(error->{
                plugin.getLogger().atWarning().withCause(error).log("Could not start sale of hexagon %s on plot %s",cell,plotId);
                var done=HexCommitResult.failed(HexPlotText.plots("sell.failed","Your hexagon could not be sold just now. Nothing was charged. Try again in a moment."),plotId);
                tell(player,done);return done;
            },world);
    }

    private record SaleFootprints(long version,List<ProvenanceService.Instance> instances,Map<SnapshotFiles.Saved,NativeSnapshotStore.Bounds> bounds) {}

    /** Load verified footprint files on the placement worker. Their content hashes identify the bounds. */
    private SaleFootprints readSaleFootprints(UUID plot) {
        var result=new HashMap<SnapshotFiles.Saved,NativeSnapshotStore.Bounds>();
        var store=NativePlacementTransactions.snapshots(plugin);
        var provenance=plugin.getServices().provenance();
        long version=provenance.instancesVersion();
        var instances=provenance.instances(plot);
        for(var item:instances) {
            if(!item.state().equals("PLACED"))continue;
            var file=beforeFile(item);
            if(result.containsKey(file))continue;
            try { result.put(file,store.load(file).bounds()); }
            catch(java.io.IOException|RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not read where %s stands",item.id());
                return null;
            }
        }
        return new SaleFootprints(version,instances,Map.copyOf(result));
    }

    private static SnapshotFiles.Saved beforeFile(ProvenanceService.Instance item) {
        return new SnapshotFiles.Saved(item.nativeData().get("before"),item.nativeData().get("beforeHash"));
    }
    private static HexCommitResult guildSaleDenied(UUID plot) {
        return HexCommitResult.failed(HexPlotText.plots("sell.guildRole","Only your guild leader can sell hexagons of the guild estate."),plot.toString());
    }

    /** World thread. The synchronous sale: who may shrink the plot, pack what stands on the hexagon, restore its ground, commit. */
    public HexCommitResult sellCellNow(World world,UUID actor,UUID plotId,HexCoord cell,UUID operation,long quotedRevision) {
        return sellCellNow(world,actor,plotId,cell,operation,quotedRevision,Runnable::run,null,null);
    }
    private synchronized HexCommitResult sellCellNow(World world,UUID actor,UUID plotId,HexCoord cell,UUID operation,long quotedRevision,java.util.function.Consumer<Runnable> verify,NativeRelocationCoordinator.SaleBaseline ground,SaleFootprints footprints) {
        long started=System.nanoTime();
        try{return sellCellNowTimed(world,actor,plotId,cell,operation,quotedRevision,verify,ground,footprints);}
        finally{long ms=(System.nanoTime()-started)/1_000_000;com.hexvane.eterniamod.EterniaModPlugin.get().getLogger().atInfo().log("Housing %s took %d ms","sellCellNow",ms);com.hexvane.eterniamod.perf.PerfLog.task("Housing sellCellNow",ms);}
    }
    private HexCommitResult sellCellNowTimed(World world,UUID actor,UUID plotId,HexCoord cell,UUID operation,long quotedRevision,java.util.function.Consumer<Runnable> verify,NativeRelocationCoordinator.SaleBaseline ground,SaleFootprints footprints) {
        var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
        var plot=plotId==null?null:manager.getPlot(plotId);
        if(plot==null||!plot.isHex())return HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.NO_PLOT));
        var services=plugin.getServices();var owner=HousingAccess.owner(plot);
        if(owner==null)return HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.NO_PLOT));
        HexClaimRules.Kind kind;
        if(owner.kind()==Owner.Kind.GUILD) {
            if(!services.guilds().can(actor,owner.id(),"housing.resize"))
                return guildSaleDenied(plotId);
            kind=HexClaimRules.Kind.GUILD_ESTATE;
        } else {
            if(!actor.equals(plot.getOwnerUuid()))return HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.OUTSIDE));
            kind=plot.getAttachedGuildUuid()!=null?HexClaimRules.Kind.GUILD_MEMBER:HexClaimRules.Kind.PUBLIC;
        }
        var eligibility=services.housing().saleEligibilityNow(world.getName(),plotId,owner,quotedRevision);
        if(eligibility!=HexClaimRules.Reason.SELL_ALLOWED)return refusedExpansion(eligibility);
        var settings=HexPlotSettings.current();var lattice=plot.getCells().lattice();
        // What stands where: the house and a garden path block the sale; decorations on the hexagon are packed first.
        Set<HexCoord> houseCells=new HashSet<>(),pathCells=new HashSet<>();var onCell=new ArrayList<ProvenanceService.Instance>();
        var snapshots=com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.snapshots(plugin);
        var items=footprints!=null?footprints.instances():services.provenance().instances(plotId);
        for(var item:items) {
            if(!item.state().equals("PLACED"))continue;
            com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.Bounds b;
            try{b=footprints==null?snapshots.load(beforeFile(item)).bounds():footprints.bounds().get(beforeFile(item));}
            catch(java.io.IOException|RuntimeException unreadable){plugin.getLogger().atWarning().withCause(unreadable).log("Could not read where %s stands",item.id());return HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.RECOVERY));}
            if(b==null)return refusedExpansion(HexClaimRules.Reason.CHANGED);
            var touched=lattice.cellsTouching(new PlotRect(b.minX(),b.minZ(),b.maxX()-b.minX(),b.maxZ()-b.minZ()));
            if(plot.getCells().size()==1 && !touched.contains(cell))return HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.RECOVERY));
            String what=item.nativeData().getOrDefault("kind","PROP");
            if(what.equals("HOUSE"))houseCells.addAll(touched);
            else if(what.equals("PATH"))pathCells.addAll(touched);
            else if(touched.contains(cell))onCell.add(item);
        }
        var verdict=HexClaimRules.sell(plot.getCells().asSet(),cell,kind,settings,houseCells,pathCells);
        if(!verdict.valid())return HexCommitResult.refused(verdict);
        onCell.sort(Comparator.comparingLong((ProvenanceService.Instance i)->Long.parseLong(i.nativeData().getOrDefault("placedAt","0"))).reversed());
        int packed=0;
        for(var item:onCell) {
            UUID op;
            try{op=com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.pickup(plugin,world,plot,actor,item.id());}
            catch(Exception failure){
                plugin.getLogger().atWarning().withCause(failure).log("Selling %s of plot %s: could not pack %s (%s)",cell,plotId,item.id(),item.contentId());
                return HexCommitResult.failed(HexPlotText.plots("sell.packFailed","{name} on this hexagon could not be packed: {reason}","name",com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.name(plugin,item),"reason",PlayerReasons.plain(failure)),plotId.toString());
            }
            try{manager.removeProp(plot,item.id());manager.saveIfDirty();com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.complete(plugin,op);packed++;}
            catch(RuntimeException failure){com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.lock(plugin,op);throw failure;}
        }
        boolean last=plot.getCells().size()==1;
        if(last && (plot.hasBuilding() || !plot.getProps().isEmpty()))return HexCommitResult.refused(HexClaimRules.Result.of(HexClaimRules.Reason.RECOVERY));
        NativeRelocationCoordinator.releaseCell(plugin,world,plot,cell,verify,ground);
        var out=services.housing().sellCell(owner,plotId,cell,quotedRevision,operation,kind,settings,houseCells,pathCells,owner);
        if(!out.ok())return HexCommitResult.refused(out.result());
        if(out.cells()==null) {
            finishFinalSales(manager,List.of(new HousingService.FinalSale(plotId,operation)));
            var message=HexPlotText.plots("sell.final","You sold your last hexagon for {amount}. The plot is now free.","amount",settings.priceText(out.charged()));
            return HexCommitResult.success(message,plotId.toString(),out.result());
        }
        applyCells(manager,plot,out.cells());
        String packedNote=packed==0?"":packed==1?" 1 decoration from it went back to your inventory.":" "+packed+" decorations from it went back to your inventory.";
        var line=out.charged()>0
            ?HexPlotText.plots("sell.paid","You sold a hexagon for {coins}. Your plot now has {cells} hexagons.{packed}","coins",HexPlotSettings.current().priceText(out.charged()),"cells",out.cells().size(),"packed",packedNote)
            :HexPlotText.plots("sell.done","You gave back a hexagon. Your plot now has {cells} hexagons.{packed}","cells",out.cells().size(),"packed",packedNote);
        return HexCommitResult.success(line,plotId.toString(),out.result());
    }

    /** Coins back for selling one hexagon of a plot with {@code cellsOwned} cells. */
    public static long sellRefund(int cellsOwned){return HexPlotSettings.current().sellRefund(cellsOwned);}

    /** What the next hexagon costs for a plot of {@code cellsOwned} cells (pages show it before the player confirms). */
    public static long expansionPrice(int cellsOwned){return HexPlotSettings.current().expansionPrice(cellsOwned);}

    /** Applies durable cells to the world record. Storage is acknowledged separately after saving. */
    static boolean showExpansion(HousingService.PendingExpansion pending,java.util.function.Function<UUID,HubPlotRecord> plots,java.util.function.Consumer<HubPlotRecord> updated) {
        var plot=plots.apply(pending.propertyId());
        if(plot==null||pending.location()==null||!pending.location().isHex())return false;
        var cells=pending.location().cells();boolean changed=!cells.equals(plot.getCells());
        if(changed){plot.setFootprint(plot.getFootprint().withCells(cells));updated.accept(plot);}
        return changed;
    }

    private static void applyCells(HubPlotManager manager,HubPlotRecord plot,PlotCells cells) {
        if(!cells.equals(plot.getCells())){plot.setFootprint(plot.getFootprint().withCells(cells));manager.updatePlot(plot);}
        manager.saveIfDirty();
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
        return HexCommitResult.success(HexPlotText.plots("claim.restored","Your home is back! It stands on its new hexagons."),property.toString(),verdict);
    }

    private static <T> CompletableFuture<T> onWorld(World world,java.util.function.Supplier<T> work) {
        return world.isInThread()?CompletableFuture.completedFuture(work.get()):CompletableFuture.supplyAsync(work,world);
    }
}
