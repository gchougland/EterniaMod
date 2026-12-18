package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.claimmap.ClaimMapLogic.Account;
import com.hexvane.eterniamod.claimmap.ClaimMapLogic.Mode;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.RankRewards;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.HexLandEvents;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexPlotSettings;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.common.plugin.PluginIdentifier;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Claim Map: a picture of the land around the player with the hexagon grid on it. Click a hexagon to see what it
 * is; claim a start plot, add a hexagon to a plot, or set a packed home down, with a confirm step. Hex worlds only;
 * open it through {@link ClaimMapRoutes}.
 *
 * <p>Threads: every field is touched on the world thread. Account data loads on the service executor, map pictures
 * are painted on a small worker pool, and both hand back with {@code world.execute}. A newer picture request makes an
 * older one drop its result ({@link #pictureRequest}).
 */
public final class ClaimMapPage extends EterniaInteractiveCustomUIPage<ClaimMapPage.Data> {
    private static final WorkerPools.Key<ExecutorService> PAINTERS =
        new WorkerPools.Key<>("ClaimMapPage", () -> Executors.newFixedThreadPool(2, Thread.ofPlatform().daemon(true).name("eternia-claim-map-", 0).factory()));

    /** How long a picked layout keeps glowing without a new click (renewed on every change). */
    private static final long FOCUS_MILLIS = 10 * 60 * 1000L;
    private final EterniaModPlugin plugin;
    private final World world;
    private Mode mode;
    private HousingRules.Scope scope;
    private UUID plotId;
    private UUID packedOperation;
    private java.util.Map<HexCoord, Long> salePrices = java.util.Map.of();
    private long salePriceRequest;
    private long quotedRevision = -1;
    private long confirmedRevision = -1;
    private Role confirmedRole;
    private ExpansionQuote expansionQuote;

    record ExpansionQuote(UUID plot, HexCoord cell, Role role, long maximumCharge) {
        boolean invalidatedBy(HexLandEvents.Change change) {
            return change.wholeWorld() || change.cells().contains(cell);
        }

        java.util.concurrent.CompletableFuture<HexClaimCommits.Result> submit(
                HexClaimCommits commits, PlayerRef player, World world) {
            return commits.expandPlot(player, world, plot.toString(), cell, maximumCharge, role);
        }
    }
    private long confirmedCrownPrice = -1;
    private Account account;
    private long accountRequest;
    private ClaimMapGeometry wanted;
    private ClaimMapGeometry shown;
    private HexCoord selected;
    private int option;
    private boolean confirming, working, resultOk;
    private Message result;
    private String picture;
    private int pictureSlot;
    private long pictureRequest;
    private boolean painting, paintAgain;
    private ClaimMapGeometry tilesAsked;
    private Runnable stopListening;
    private Set<HexCoord> customLayout;
    private Set<HexCoord> packedSpots = Set.of();
    private com.hexvane.eterniamod.hexplots.HexLattice wildLattice;
    private java.util.function.Predicate<HexCoord> wild;
    /** The first hexagon picked for a swap of kinds, while the player picks the second; null when not swapping. */
    private HexCoord swapFrom;
    /** The swap the pop-up asks about; null while it is closed. */
    private com.hexvane.eterniamod.production.HexSwap.Plan swapPlan;
    /** The kind the player picked for the hexagon they are adding; null takes the suggested one. */
    private Role addRole;
    private static final int PACKED_RADIUS = 7, PACKED_LIMIT = 60;

    private ClaimMapPage(PlayerRef player, EterniaModPlugin plugin, World world, Mode mode, HousingRules.Scope scope, UUID plotId, ClaimMapGeometry window) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.plugin = plugin;
        this.world = world;
        this.mode = mode;
        this.scope = scope;
        this.plotId = mode == Mode.PACKED ? null : plotId;
        this.packedOperation = mode == Mode.PACKED ? plotId : null;
        this.wanted = window;
    }

    /**
     * Opens the map on the player's world, centred on them (or on {@code plotId} when given). Returns false when the
     * map is unavailable or the selected expansion plot no longer exists. World thread.
     */
    static boolean open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, Mode mode, HousingRules.Scope scope, UUID plotId) {
        if (mode == Mode.SELL) return false;
        World world = store.getExternalData().getWorld();
        HexLandView view = HexLand.view(plugin, world).orElse(null);
        Player component = store.getComponent(ref, Player.getComponentType());
        if (view == null || component == null) return false;
        ClaimMapGeometry window;
        HexLandView.PlotInfo plot = plotId == null || mode == Mode.PACKED ? null : view.plots().get(plotId);
        if (mode == Mode.EXPAND && plot == null) return false;
        if (plot != null) {
            var b = plot.cells().bounds();
            window = ClaimMapGeometry.centredOn(view.lattice(), b.x() + b.width() / 2.0, b.z() + b.depth() / 2.0);
        } else {
            double[] at = position(ref, store);
            window = ClaimMapGeometry.centredOn(view.lattice(), at[0], at[1]);
            // A first claim opens on free land beside a road when there is none around the player.
            if (mode == Mode.CLAIM) window = towardsFreeLand(view, window, at);
        }
        // Growing a guild estate reads as guild land throughout the page.
        if ((mode == Mode.EXPAND || mode == Mode.SELL) && plot != null && plot.ownerKind() == HexLandView.OwnerKind.GUILD) scope = HousingRules.Scope.GUILD_ROOT;
        component.getPageManager().openCustomPage(ref, store, new ClaimMapPage(player, plugin, world, mode, scope, plotId, window));
        return true;
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        ClaimMapScreen.open(c, wanted);
        showLayoutButton(c);
        bindHome(e);
        showWallet(c, ref, store);
        for (ClaimMapScreen.Binding b : ClaimMapScreen.ACTIONS) e.addEventBinding(CustomUIEventBindingType.Activating, b.selector(), new EventData().append("Action", b.action()), false);
        for (ClaimMapScreen.Binding b : ClaimMapScreen.cellBindings()) {
            e.addEventBinding(CustomUIEventBindingType.Activating, b.selector(), new EventData().append("Action", b.action()).append("Slot", b.slot()), false);
            // A brick has no tips, so a whole hexagon outline follows the mouse instead of a button highlight.
            e.addEventBinding(CustomUIEventBindingType.MouseEntered, b.selector(), new EventData().append("Action", "Hover").append("Slot", b.slot()), false);
            e.addEventBinding(CustomUIEventBindingType.MouseExited, b.selector(), new EventData().append("Action", "Unhover").append("Slot", b.slot()), false);
        }
        HexLandView view = HexLand.view(plugin, world).orElse(null);
        if (view != null) {
            var situation = situation(view);
            showPurchasePanel(c, view, situation);
        }
        if (stopListening == null) stopListening = HexLandEvents.listen(this::landChanged);
        loadAccount(ref, store, view);
        loadSalePrices();
        paint(ref, store);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Events
    // ---------------------------------------------------------------------------------------------------------------

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            try {
                act(ref, store, data);
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Claim map action failed");
                working = false;
                confirming = false;
                result = HexLand.message(com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.CHANGED));
                resultOk = false;
                refreshPanel();
            }
        });
    }

    private void act(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (swapPlan != null && !Set.of("SwapYes", "SwapNo", "Close", "Hover", "Unhover").contains(data.action)) return;
        if ("Pay".equals(data.action) && !purchasePromptOpen()) return;
        if (purchasePromptOpen() && !Set.of("Pay", "Back", "Close").contains(data.action)) return;
        if ("Pay".equals(data.action) && mode == Mode.EXPAND) {
            // The coordinator rechecks ownership, land, role limits and price before charging.
            // A map redraw or an unavailable display quote must not swallow an accepted offer.
            var quote = expansionQuote;
            if (quote == null) {
                invalidateConfirmation(view());
            } else {
                beginCommit();
                finishCommit(ref, store, quote.submit(HexClaimCommits.current(), playerRef, world));
            }
            refreshPanel();
            return;
        }
        switch (data.action) {
            case "Hover", "Unhover" -> { hover(data.action.equals("Hover"), parse(data.slot)); return; }
            case "Close" -> { close(); return; }
            case "Cell" -> {
                if (working || shown == null) return;
                HexCoord cell = shown.cellOfSlot(parse(data.slot));
                if (cell == null) return;
                if (swapFrom != null) { pickSwap(cell); break; }
                if (!cell.equals(selected)) option = 0;
                if (mode == Mode.PACKED && customLayout != null) {
                    if (!customLayout.remove(cell)) {
                        if (packedCells() == null || customLayout.size() >= packedCells().size()) return;
                        customLayout.add(cell);
                    }
                }
                selected = cell;
                confirming = false;
                result = null;
            }
            case "PanNorth" -> pan(ref, store, 0, -ClaimMapGeometry.PAN_ROWS);
            case "PanSouth" -> pan(ref, store, 0, ClaimMapGeometry.PAN_ROWS);
            case "PanWest" -> pan(ref, store, -ClaimMapGeometry.PAN_COLUMNS, 0);
            case "PanEast" -> pan(ref, store, ClaimMapGeometry.PAN_COLUMNS, 0);
            case "FindLand" -> {
                if (working) return;
                if (mode == Mode.PACKED) {
                    if (packedCells() == null) return;
                    customLayout = customLayout == null ? new java.util.LinkedHashSet<>() : null;
                    selected = null;
                    option = 0;
                    confirming = false;
                    result = null;
                    paint(ref, store);
                    break;
                }
                if (mode != Mode.CLAIM) return;
                HexLandView view = view();
                if (view == null) return;
                double[] at = position(ref, store);
                var nearest = view.nearestFreeFrontage(at[0], at[1]);
                if (nearest.isEmpty()) { result = Message.translation("eternia_hexplots.map.status.noneAnywhere"); resultOk = false; break; }
                wanted = ClaimMapGeometry.centredOn(wanted.lattice(), view.lattice().centerX(nearest.get()), view.lattice().centerZ(nearest.get()));
                selected = nearest.get();
                option = 0;
                confirming = false;
                result = null;
                paint(ref, store);
            }
            case "Recentre" -> {
                double[] at = position(ref, store);
                wanted = ClaimMapGeometry.centredOn(wanted.lattice(), at[0], at[1]);
                paint(ref, store);
            }
            case "Swap" -> {
                if (working || mode != Mode.EXPAND) return;
                if (swapFrom != null) { swapFrom = null; result = null; break; }
                HexLandView view = view();
                var record = view == null ? null : ownRecord(view);
                if (record == null || selected == null || !record.getCells().contains(selected)
                    || !com.hexvane.eterniamod.production.HexSwap.mayChange(plugin, record, playerRef.getUuid())) return;
                swapFrom = selected;
                confirming = false;
                result = null;
            }
            case "SwapYes" -> {
                if (swapPlan == null || working) return;
                runSwap(ref, store);
            }
            case "SwapNo" -> { swapPlan = null; swapFrom = null; }
            case "ShapePrev" -> { option--; confirming = false; result = null; }
            case "ShapeNext" -> { option++; confirming = false; result = null; }
            case "Back" -> confirming = false;
            case "RoleProduction", "RoleHouse" -> {
                if (working || mode != Mode.EXPAND) return;
                addRole = data.action.equals("RoleHouse") ? Role.HOUSE : Role.PRODUCTION;
                confirming = false;
                result = null;
            }
            case "ScopeMine", "ScopeGuild" -> {
                if (mode != Mode.CLAIM || working) return;
                HousingRules.Scope next = data.action.equals("ScopeGuild") ? HousingRules.Scope.GUILD_MEMBER : HousingRules.Scope.PUBLIC;
                if (next == scope) return;
                scope = next;
                option = 0;
                confirming = false;
                result = null;
                paint(ref, store);
            }
            case "Claim", "Pay" -> {
                if (working || account == null) return;
                swapFrom = null;
                HexLandView view = view();
                if (view == null) return;
                var situation = situation(view);
                Set<HexCoord> cells = ClaimMapLogic.chosen(situation);
                if (mode != Mode.SELL && !cells.isEmpty() && com.hexvane.eterniamod.housing.HousingBiomes.refusal(world, view.lattice(), cells)
                        == HexClaimRules.Reason.WILDERNESS) {
                    confirming = false;
                    result = HexLand.message(HexClaimRules.Result.of(HexClaimRules.Reason.WILDERNESS));
                    resultOk = false;
                    refreshPanel();
                    return;
                }
                // Adding a hexagon: the kind the panel shows must be one this plot may still add.
                var roleChoice = mode == Mode.EXPAND ? roleView(view, situation) : null;
                if (cells.isEmpty() || roleChoice != null && (roleChoice.blocked() || confirming && roleChoice.picked() != confirmedRole)) {
                    if (confirming) {
                        invalidateConfirmation(view);
                        refreshPanel();
                    }
                    return;
                }
                if (!confirming) {
                    if (mode == Mode.EXPAND || mode == Mode.CLAIM) {
                        confirmedCrownPrice = situation.knownPrice();
                        if (confirmedCrownPrice < 0) return;
                        if (mode == Mode.EXPAND) {
                            confirmedRole = roleChoice.picked();
                            if (confirmedRole == null) return;
                            expansionQuote = new ExpansionQuote(plotId, cells.iterator().next(), confirmedRole, confirmedCrownPrice);
                        }
                    }
                    if (mode == Mode.SELL) {
                        if (view.plots().get(plotId).cells().size() != salePrices.size()) { loadSalePrices(); return; }
                        confirmedRevision = quotedRevision;
                    }
                    confirming = true;
                    result = null;
                } else {
                    if (mode == Mode.EXPAND || mode == Mode.CLAIM) {
                        if (situation.knownPrice() < 0) return;
                        confirmedCrownPrice = Math.min(confirmedCrownPrice, situation.knownPrice());
                    }
                    commit(ref, store, view, cells);
                }
            }
            default -> { return; }
        }
        refreshPanel();
    }

    /** The window unchanged when it already shows free land beside a road, else centred on the nearest such hexagon. */
    private static ClaimMapGeometry towardsFreeLand(HexLandView view, ClaimMapGeometry window, double[] at) {
        for (var slot : window.slots()) if (slot.cell() != null && view.isFrontage(slot.cell()) && view.isFree(slot.cell())) return window;
        return view.nearestFreeFrontage(at[0], at[1])
            .map(cell -> ClaimMapGeometry.centredOn(view.lattice(), view.lattice().centerX(cell), view.lattice().centerZ(cell)))
            .orElse(window);
    }

    /** The second hexagon of a swap: opens the pop-up, or says why these two cannot swap. */
    private void pickSwap(HexCoord cell) {
        selected = cell;
        HexLandView view = view();
        var record = view == null ? null : ownRecord(view);
        var plan = record == null ? null : com.hexvane.eterniamod.production.HexSwap.plan(plugin, record, swapFrom, cell);
        if (plan == null) { swapFrom = null; return; }
        if (plan.refused() != null) {
            result = ClaimMapScreen.text("swap.no." + plan.refused());
            resultOk = false;
            return;
        }
        swapPlan = plan;
        result = null;
    }

    private void runSwap(Ref<EntityStore> ref, Store<EntityStore> store) {
        HexLandView view = view();
        var record = view == null ? null : ownRecord(view);
        var plan = swapPlan;
        swapPlan = null;
        swapFrom = null;
        if (record == null) return;
        working = true;
        result = ClaimMapScreen.text("swap.working");
        resultOk = true;
        com.hexvane.eterniamod.production.HexSwap.run(plugin, world, playerRef.getUuid(), record.getPlotId(), plan.toProduction(), plan.toHouse())
            .whenComplete((done, failure) -> world.execute(() -> {
                if (isDismissed() || !ref.isValid()) return;
                working = false;
                if (failure != null || done == null) {
                    Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                    result = Message.raw(cause instanceof IllegalStateException && cause.getMessage() != null
                        ? cause.getMessage() : "The swap could not be finished. Try again.");
                    resultOk = false;
                } else {
                    result = done.packed() == 0 ? ClaimMapScreen.text("swap.done")
                        : done.packed() == 1 ? ClaimMapScreen.text("swap.donePackedOne") : ClaimMapScreen.text("swap.donePacked").param("count", done.packed());
                    resultOk = true;
                }
                paint(ref, store);
                refreshPanel();
            }));
    }

    /** The Swap button, the "pick the other one" line and the swap pop-up. */
    private void showSwap(UICommandBuilder c, HexLandView view) {
        var record = mode == Mode.EXPAND && !working && !confirming ? ownRecord(view) : null;
        var roles = record == null ? null : com.hexvane.eterniamod.production.HexRoles.of(plugin, record);
        if (roles == null && !working) { swapFrom = null; swapPlan = null; }
        boolean picking = swapFrom != null && roles != null;
        boolean canStart = !picking && roles != null && selected != null && record.getCells().contains(selected)
            && roles.count(Role.HOUSE) > 0 && roles.count(Role.PRODUCTION) > 0 && com.hexvane.eterniamod.production.HexSwap.mayChange(plugin, record, playerRef.getUuid());
        c.set("#Swap.Visible", picking || canStart);
        if (picking) {
            c.set("#Swap.TextSpans", ClaimMapScreen.text("swap.cancel"));
            if (result == null) c.set("#Status.TextSpans", ClaimMapScreen.text(roles.of(swapFrom) == Role.HOUSE ? "swap.pickProduction" : "swap.pickHouse"));
        } else if (canStart) {
            c.set("#Swap.TextSpans", ClaimMapScreen.text(roles.of(selected) == Role.HOUSE ? "swap.toProduction" : "swap.toHouse"));
        }
        c.set("#SwapOverlay.Visible", swapPlan != null);
        if (swapPlan != null) {
            int stations = swapPlan.stations().size();
            Message question = ClaimMapScreen.text("swap.question");
            if (stations > 0) question = Message.join(question, Message.raw(" "),
                stations == 1 ? ClaimMapScreen.text("swap.station") : ClaimMapScreen.text("swap.stations").param("count", stations));
            var live = ownRecord(view);
            if (live != null && com.hexvane.eterniamod.production.HexRoles.houseCells(plugin, live).contains(swapPlan.toProduction()))
                question = Message.join(question, Message.raw(" "), ClaimMapScreen.text("swap.house"));
            c.set("#SwapTitle.TextSpans", ClaimMapScreen.text("swap.title"));
            c.set("#SwapQuestion.TextSpans", question);
            c.set("#SwapYes.TextSpans", ClaimMapScreen.text("swap.yes"));
            c.set("#SwapNo.TextSpans", ClaimMapScreen.text("swap.no"));
        }
    }

    /** What each hexagon of the packed home will be where the player is setting it down, or nothing. */
    private java.util.Map<HexCoord, Role> packedKinds(HexLandView view, ClaimMapLogic.Situation situation) {
        PlotCells source = packedCells();
        if (mode != Mode.PACKED || source == null || account == null) return java.util.Map.of();
        Set<HexCoord> cells = ClaimMapLogic.chosen(situation);
        if (cells.size() != source.size()) return java.util.Map.of();
        boolean guild = scope == HousingRules.Scope.GUILD_ROOT;
        return com.hexvane.eterniamod.production.HexRoles.packedPreview(guild ? account.packedEstateProperty() : account.packedPersonalProperty(),
            source, PlotCells.of(view.lattice(), cells), guild);
    }

    private void pan(Ref<EntityStore> ref, Store<EntityStore> store, int columns, int rows) {
        wanted = wanted.panned(columns, rows);
        paint(ref, store);
    }

    private void commit(Ref<EntityStore> ref, Store<EntityStore> store, HexLandView view, Set<HexCoord> cells) {
        if (mode == Mode.SELL) return;
        beginCommit();
        var commits = HexClaimCommits.current();
        var future = mode == Mode.EXPAND
            ? commits.expandPlot(playerRef, world, plotId.toString(), cells.iterator().next(), confirmedCrownPrice, confirmedRole)

            : packedOperation != null && mode == Mode.PACKED
            ? plugin.getClaims().claimCells(playerRef, world, PlotCells.of(view.lattice(), cells), ClaimMapLogic.kind(scope), packedOperation)
                .thenApply(r -> new HexClaimCommits.Result(r.ok(), r.message(), r.plotId(), r.reason()))
            : commits.claimCells(playerRef, world, PlotCells.of(view.lattice(), cells), ClaimMapLogic.kind(scope),mode==Mode.CLAIM?confirmedCrownPrice:Long.MAX_VALUE);
        finishCommit(ref, store, future);
    }

    private void beginCommit() {
        working = true;
        confirming = false;
        expansionQuote = null;
        result = null;
    }

    private void finishCommit(Ref<EntityStore> ref, Store<EntityStore> store,
            java.util.concurrent.CompletableFuture<HexClaimCommits.Result> future) {
        future.whenComplete((done, failure) -> world.execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            working = false;
            if (failure != null || done == null) {
                result = HexLand.message(com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.CHANGED));
                resultOk = false;
            } else {
                result = done.message();
                resultOk = done.ok();
            }
            if (done != null && done.reason() != null && done.reason().reason() == HexClaimRules.Reason.PRICE_CHANGED)
                loadAccount(ref, store, view());
            if (mode == Mode.SELL && !resultOk) loadSalePrices();
            if (resultOk && mode == Mode.SELL && view().plots().get(plotId) == null) { close(); return; }
            if (resultOk) {
                if (confirmedCrownPrice > 0) refreshWallet(ref,store);
                packedOperation = null;
                customLayout = null;
                addRole = null;
                // The land is theirs now: reload what they own (a new plot turns the map into "add a hexagon").
                selected = null;
                option = 0;
                loadAccount(ref, store, view());
            }
            paint(ref, store);
            refreshPanel();
        }));
    }

    private void invalidateConfirmation(HexLandView view) {
        confirming = false;
        var reason = mode == Mode.CLAIM && selected != null && view != null && view.plotAt(selected) != null
            ? HexClaimRules.Reason.TAKEN : HexClaimRules.Reason.CHANGED;
        result = HexLand.message(HexClaimRules.Result.of(reason));
        resultOk = false;
    }

    /** Land changed somewhere (a neighbour claimed, roads moved): redraw if it touches what is on screen. */
    private void landChanged(HexLandEvents.Change change) {
        if (isDismissed() || !change.world().equals(world.getName())) return;
        try {
            world.execute(() -> {
                if (isDismissed()) return;
                ClaimMapGeometry g = shown != null ? shown : wanted;
                boolean onScreen = change.wholeWorld() || change.cells().stream().anyMatch(new HashSet<>(g.visibleCells())::contains);
                if (!onScreen) return;
                Ref<EntityStore> ref = playerRef.getReference();
                if (ref == null || !ref.isValid()) return;
                if (change.cause() == HexLandEvents.Cause.LATTICE) {
                    HexLandView view = view();
                    if (view == null) { close(); return; }
                    double[] at = position(ref, ref.getStore());
                    wanted = ClaimMapGeometry.centredOn(view.lattice(), at[0], at[1]);
                    shown = null;
                    selected = null;
                }
                if (swapPlan != null && change.cause() != HexLandEvents.Cause.ROLES) { swapPlan = null; swapFrom = null; }
                if (confirming && (mode != Mode.EXPAND || expansionQuote == null || expansionQuote.invalidatedBy(change))) {
                    invalidateConfirmation(view());
                }
                if (mode == Mode.SELL) {
                    var current = view();
                    var property = current == null ? null : current.plots().get(plotId);
                    if (change.wholeWorld() || change.cells().stream().anyMatch(salePrices::containsKey)
                        || property != null && change.cells().stream().anyMatch(property.cells()::contains)) loadSalePrices();
                }
                paint(ref, ref.getStore());
                refreshPanel();
            });
        } catch (RuntimeException closing) {
            // The world is shutting down.
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Account data
    // ---------------------------------------------------------------------------------------------------------------

    private void loadAccount(Ref<EntityStore> ref, Store<EntityStore> store, HexLandView view) {
        long request = ++accountRequest;
        account = null;
        EterniaServices services = plugin.getServices();
        UUID player = playerRef.getUuid();
        UUID operation = packedOperation;
        List<UUID> owners = new ArrayList<>();
        if (view != null) for (var plot : view.plots().values()) owners.add(plot.ownerId());
        com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(services, () -> {
            HexLand.loadNames(services, owners);
            return ClaimMapAccountLoader.load(services, player, operation);
        }).whenComplete((loaded, failure) -> world.execute(() -> {
            if (isDismissed() || !ref.isValid() || request != accountRequest) return;
            if (failure != null) {
                plugin.getLogger().atWarning().withCause(failure).log("Claim map account check failed");
                result = Message.raw("Your plot details could not be loaded. Reopen the Claim Map to try again.");
                resultOk = false;
            } else {
                account = loaded;
            }
            settleMode();
            paint(ref, store);
            refreshPanel();
        }));
    }

    /**
     * Once the account is known, pick the mode that fits: someone who already has a plot here is shown where it can
     * grow, and someone with a packed home sets it down.
     */
    private void settleMode() {
        HexLandView view = view();
        if (view == null || account == null || packedOperation != null || mode == Mode.EXPAND || mode == Mode.SELL) return;
        var reason = ClaimMapLogic.accountReason(account, scope);
        if (reason == null) { if (mode == Mode.PACKED) mode = Mode.CLAIM; return; }
        switch (reason.reason()) {
            case HAS_PLOT, GUILD_SLOT, PLOT_LIMIT, GUILD_PLOT_LIMIT -> {
                HexLandView.PlotInfo own = ClaimMapLogic.ownPlot(view, account, scope);
                if (own != null) {
                    mode = Mode.EXPAND;
                    plotId = own.plotId();
                    selected = null;
                }
            }
            case PACKED -> {
                // Setting a packed home down: claimCells routes a packed owner to the move engine's restore (integration
                // branch); previews use ClaimMapRestore when wired.
                mode = Mode.PACKED;
                packedOperation = scope == HousingRules.Scope.GUILD_ROOT ? account.estateOperation() : account.personalOperation();
                selected = null;
            }
            default -> { }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The picture
    // ---------------------------------------------------------------------------------------------------------------

    /** Paints a new picture of {@link #wanted}. Coalesces: at most one painting at a time, plus one waiting. */
    private void paint(Ref<EntityStore> ref, Store<EntityStore> store) {
        if (painting) { paintAgain = true; return; }
        HexLandView view = view();
        if (view == null) return;
        painting = true;
        paintAgain = false;
        long request = ++pictureRequest;
        ClaimMapGeometry g = wanted;
        findPackedSpots(g, view);
        var plan = plugin.getInfrastructure().world(world.getName()).orElse(null);
        List<PlotRect> roads = new ArrayList<>();
        if (plan != null) { roads.addAll(plan.roads()); roads.addAll(plan.portals()); }
        double[] at = position(ref, store);
        var scene = ClaimMapLogic.scene(situation(view), g, roads, at[0], at[1]);
        var marks = roleMarks(view);
        var maps = world.getWorldMapManager();
        var tiles = ClaimMapTiles.inMemory(maps, g);
        String packId = new PluginIdentifier(plugin.getManifest()).toString();
        PAINTERS.get().execute(() -> {
            byte[] png = null;
            try {
                var image = ClaimMapRenderer.render(scene, tiles.source());
                ClaimMapRoleArt.paint(image, g, marks);
                png = ClaimMapRenderer.png(image);
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Claim map picture failed");
            }
            byte[] done = png;
            world.execute(() -> {
                painting = false;
                if (isDismissed()) return;
                if (done != null && request == pictureRequest) {
                    String path = ClaimMapAssets.assetPath(playerRef.getUuid(), ++pictureSlot);
                    ClaimMapAssets.push(packId, playerRef, path, done);
                    // Show it one tick later, after the client has the new picture.
                    world.execute(() -> {
                        if (isDismissed() || request != pictureRequest) return;
                        shown = g;
                        picture = path;
                        if (selected != null && !g.shows(selected)) selected = null;
                        refreshPanel();
                    });
                }
                Ref<EntityStore> live = playerRef.getReference();
                if (live == null || !live.isValid()) return;
                if (paintAgain) { paint(live, live.getStore()); return; }
                // Chunks the world map had not drawn yet: ask once per window, then paint again with them.
                if (!tiles.missing().isEmpty() && !g.equals(tilesAsked)) {
                    tilesAsked = g;
                    ClaimMapTiles.request(maps, tiles.missing()).whenComplete((ignored, error) -> world.execute(() -> {
                        Ref<EntityStore> again = playerRef.getReference();
                        if (!isDismissed() && again != null && again.isValid() && g.equals(wanted)) paint(again, again.getStore());
                    }));
                }
            });
        });
        refreshPanel();
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** The slot the mouse is over, or -1. */
    private int hovered = -1;

    /** Moves the whole hexagon outline under the mouse, or hides it when the mouse leaves that hexagon. */
    private void hover(boolean entered, int slot) {
        if (shown == null || isDismissed()) return;
        if (!entered && slot != hovered) return;
        hovered = entered ? slot : -1;
        HexCoord cell = entered ? shown.cellOfSlot(slot) : null;
        var c = new UICommandBuilder();
        ClaimMapScreen.hover(c, cell == null ? null : new ClaimMapScreen.Mark(shown.centre(cell).x(), shown.centre(cell).y()));
        sendUpdate(c, null, false);
    }

    private void showLayoutButton(UICommandBuilder c) {
        c.set("#FindLand.Visible", mode == Mode.CLAIM || mode == Mode.PACKED && packedCells() != null && packedCells().size() > 1);
        c.set("#FindLandText.TextSpans", ClaimMapScreen.text(mode != Mode.PACKED ? "findLand" :
            customLayout == null ? "layout.change" : "layout.original"));
    }

    private boolean purchasePromptOpen() {
        return confirming && (confirmedCrownPrice > 0 && (mode == Mode.EXPAND || mode == Mode.CLAIM) || owedRestoreCrowns() > 0);
    }

    /** Guild Crowns setting the packed guild home down will take, or 0 (see ClaimMapAccountLoader). */
    private long owedRestoreCrowns() {
        return mode == Mode.PACKED && scope == HousingRules.Scope.GUILD_ROOT && account != null ? account.owedEstateCrowns() : 0;
    }

    private void showPurchasePanel(UICommandBuilder c, HexLandView view, ClaimMapLogic.Situation situation) {
        var panel = ClaimMapLogic.panel(situation);
        var roles = roleView(view, situation);
        ClaimMapScreen.show(c, panel);
        ClaimMapRoles.show(c, roles);
        boolean paid = (mode == Mode.EXPAND || mode == Mode.CLAIM) && situation.knownPrice() > 0;
        c.set("#PriceCrown.Visible", paid && !working);
        if (paid && !confirming && !working) {
            var action = roles.claim() == null ? panel.claim() : roles.claim();
            c.set("#Claim.TextSpans", Message.join(action, Message.raw("   " + situation.settings().priceText(situation.knownPrice()))));
        }
        showSwap(c, view);
        ClaimMapScreen.kinds(c, shown, packedKinds(view, situation));
        c.set("#PurchaseOverlay.Visible", purchasePromptOpen());
        if (purchasePromptOpen() && owedRestoreCrowns() > 0) {
            c.set("#PurchaseQuestion.Text", "Spend " + situation.settings().priceText(owedRestoreCrowns()) + " from your guild to set this guild home down?" +
                " It was free with an Eternal rank that ended early.");
        } else if (purchasePromptOpen()) {
            String price = situation.settings().priceText(confirmedCrownPrice);
            c.set("#PurchaseQuestion.Text", "Spend " + price + (scope == HousingRules.Scope.GUILD_ROOT ? " from your guild" : "") +
                (mode == Mode.EXPAND ? " to add this " + (confirmedRole == Role.PRODUCTION ? "production" : "house") + " hexagon?" : " to buy this plot?"));
        }
    }

    private void refreshPanel() {
        HexLandView view = view();
        if (view == null || isDismissed()) return;
        var situation = situation(view);
        var c = new UICommandBuilder();
        showLayoutButton(c);
        showPurchasePanel(c, view, situation);
        sendUpdate(c, null, false);
        focus(situation);
    }

    /** The hexagons being looked at also glow in the world: the picked layout, or where a plot can grow. */
    private void focus(ClaimMapLogic.Situation situation) {
        Set<HexCoord> cells = ClaimMapLogic.focus(situation);
        if (cells.isEmpty()) ClaimMapFocus.current().clear(playerRef.getUuid());
        else ClaimMapFocus.current().show(playerRef.getUuid(), world.getName(), cells, FOCUS_MILLIS);
    }

    private ClaimMapLogic.Situation situation(HexLandView view) {
        boolean loading = shown == null || painting && wanted != shown && !wanted.equals(shown);
        return new ClaimMapLogic.Situation(mode, scope, plotId, account, view, HexLand.names(), shown, selected, option,
            confirming, working, result, resultOk, picture, loading, HexPlotSettings.current(), plugin.getRuntimeConfig().local(),
            packedRule(view), packedSpots, knownPrice(), customLayout, wild(view));
    }

    /** Hexagons homes may not go on, remembered for this page: the land under a hexagon never changes biome. */
    private java.util.function.Predicate<HexCoord> wild(HexLandView view) {
        if (wildLattice == null || !wildLattice.equals(view.lattice())) {
            wildLattice = view.lattice();
            var allowed = com.hexvane.eterniamod.housing.HousingBiomes.preview(world, view.lattice());
            wild = cell -> !allowed.test(cell);
        }
        return wild;
    }

    private void loadSalePrices() {
        if (mode != Mode.SELL || plotId == null) return;
        long request = ++salePriceRequest;
        UUID property = plotId;
        salePrices = java.util.Map.of();
        var services = plugin.getServices();
        com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(services, () -> services.housing().saleQuote(property))
            .whenComplete((prices, failure) -> world.execute(() -> {
                if (isDismissed() || request != salePriceRequest) return;
                if (failure == null) {
                    salePrices = prices.prices();
                    quotedRevision = prices.revision();
                    if (confirmedRevision != quotedRevision) confirming = false;
                }
                else plugin.getLogger().atWarning().withCause(failure).log("Could not load hexagon sale prices");
                refreshPanel();
            }));
    }

    /**
     * What the commit will cost (or, selling, give back), as the commit itself works it out: a new plot past the first
     * costs the extra plot price; a hexagon is free while it is one of its kind's free ones; a sold hexagon gives back
     * what it was bought for. -1 when the page cannot tell yet.
     */
    private long knownPrice() {
        try {
            var rules = com.hexvane.eterniamod.hexplots.PlotRules.current();
            switch (mode) {
                case PACKED -> { return 0; }
                case CLAIM -> {
                    if (account == null) return -1;
                    boolean estate = scope == HousingRules.Scope.GUILD_ROOT;
                    long price = rules.plotPrice(estate, estate ? account.estatePlots() : account.personalPlots());
                    // A plot voucher from a supporter rank pays for it (HousingService.claimCells).
                    return price > 0 && account.vouchers().contains(estate ? RankRewards.GUILD_PLOT : RankRewards.PLOT) ? 0 : price;
                }
                case SELL -> {
                    return selected == null ? -1 : salePrices.getOrDefault(selected, -1L);
                }
                case EXPAND -> {
                    var record = plotId == null ? null : com.hexvane.eterniamod.hub.EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(plotId);
                    var roles = record == null ? null : com.hexvane.eterniamod.production.HexRoles.of(plugin, record);
                    if (roles == null || selected == null || account == null) return -1;
                    var role = ClaimMapRoles.picked(roles, selected, addRole, maxHouse());
                    boolean guildPlot = record.getGuildOwnerUuid() != null;
                    boolean production = role == Role.PRODUCTION;
                    var owner = com.hexvane.eterniamod.housing.HousingAccess.owner(record);
                    boolean bonus = Owner.player(account.player()).equals(owner) && account.productionBonus();
                    long price = rules.hexagonPrice(guildPlot, production, roles.count(role), bonus);
                    return price > 0 && !guildPlot && account.vouchers().contains(production ? RankRewards.PRODUCTION_HEX : RankRewards.HOUSE_HEX) ? 0 : price;
                }
            }
        } catch (RuntimeException unknown) {
            return -1;
        }
        return -1;
    }

    private HexLandView view() { return HexLand.view(plugin, world).orElse(null); }

    // ---------------------------------------------------------------------------------------------------------------
    // House and production hexagons
    // ---------------------------------------------------------------------------------------------------------------

    /** The plot this page is about: the one being grown or sold, else the player's own for the scope. Null for none. */
    private com.hexvane.eterniamod.hub.HubPlotRecord ownRecord(HexLandView view) {
        UUID id = (mode == Mode.EXPAND || mode == Mode.SELL) && plotId != null ? plotId : null;
        if (id == null) {
            HexLandView.PlotInfo own = ClaimMapLogic.ownPlot(view, account, scope);
            id = own == null ? null : own.plotId();
        }
        return id == null ? null : com.hexvane.eterniamod.hub.EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(id);
    }

    private com.hexvane.eterniamod.production.PlotRoles roles(HexLandView view) {
        return com.hexvane.eterniamod.production.HexRoles.of(plugin, ownRecord(view));
    }

    private int maxHouse() {
        HexLandView view = view();
        var record = view == null ? null : ownRecord(view);
        return record == null ? 1 : com.hexvane.eterniamod.production.HexRoles.maxHouse(record);
    }

    private ClaimMapRoles.View roleView(HexLandView view, ClaimMapLogic.Situation situation) {
        var record = ownRecord(view);
        var roles = com.hexvane.eterniamod.production.HexRoles.of(plugin, record);
        return roles == null ? ClaimMapRoles.View.NONE : ClaimMapRoles.view(situation, roles, addRole, com.hexvane.eterniamod.production.HexRoles.maxHouse(record),
            com.hexvane.eterniamod.production.HexRoles.stationsPerHexagon(record));
    }

    /** What each hexagon of the player's own land is (their plot and their guild's estate), for the picture. */
    private java.util.Map<HexCoord, Role> roleMarks(HexLandView view) {
        var out = new java.util.HashMap<HexCoord, Role>();
        var manager = com.hexvane.eterniamod.hub.EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        UUID me = playerRef.getUuid(), guild = account == null ? null : account.guild();
        for (HexLandView.PlotInfo plot : view.plots().values()) {
            boolean mine = plot.ownerKind() == HexLandView.OwnerKind.PLAYER ? me.equals(plot.ownerId()) : guild != null && guild.equals(plot.ownerId());
            if (!mine && !plot.plotId().equals(plotId)) continue;
            var roles = com.hexvane.eterniamod.production.HexRoles.of(plugin, manager.getPlot(plot.plotId()));
            if (roles != null) out.putAll(roles.all());
        }
        return out;
    }

    private PlotCells packedCells() {
        if (account == null) return null;
        return scope == HousingRules.Scope.GUILD_ROOT ? account.packedEstate() : account.packedPersonal();
    }

    private Set<HexCoord> packedAnchors(HexLandView view) {
        return scope == HousingRules.Scope.GUILD_MEMBER && account != null ? view.guildLand(account.guild()) : Set.of();
    }

    private java.util.function.Function<Set<HexCoord>, com.hexvane.eterniamod.hexplots.HexClaimRules.Result> packedRule(HexLandView view) {
        if (mode != Mode.PACKED || packedCells() == null) return null;
        if (!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())
            return cells -> com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.ROAD_WORK);
        var packed = packedCells();
        var anchors = packedAnchors(view);
        return cells -> {
            var biome = com.hexvane.eterniamod.housing.HousingBiomes.refusal(world, view.lattice(), cells);
            if (biome == HexClaimRules.Reason.WILDERNESS) return HexClaimRules.Result.of(biome);
            return com.hexvane.eterniamod.housing.relocation.HexRelocation.check(view.land(), ClaimMapLogic.kind(scope), packed, cells, anchors);
        };
    }

    private void findPackedSpots(ClaimMapGeometry g, HexLandView view) {
        packedSpots = Set.of();
        var packed = packedCells();
        if (mode != Mode.PACKED || customLayout != null || packed == null || !com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty()) return;
        var middle = g.cellAtPixel(g.pixelWidth() / 2.0, g.pixelHeight() / 2.0);
        Set<HexCoord> cells = new HashSet<>();
        for (PlotCells spot : com.hexvane.eterniamod.housing.relocation.HexRelocation.destinations(view.land(), ClaimMapLogic.kind(scope),
                packed, packedAnchors(view), middle, PACKED_RADIUS, PACKED_LIMIT,
                com.hexvane.eterniamod.housing.HousingBiomes.preview(world,view.lattice())))
            cells.addAll(spot.cells());
        packedSpots = Set.copyOf(cells);
    }

    private static double[] position(Ref<EntityStore> ref, Store<EntityStore> store) {
        TransformComponent t = store.getComponent(ref, TransformComponent.getComponentType());
        if (t == null) return new double[] {0, 0};
        return new double[] {t.getPosition().x, t.getPosition().z};
    }

    private static int parse(String slot) {
        try {
            return slot == null ? -1 : Integer.parseInt(slot.trim());
        } catch (NumberFormatException bad) {
            return -1;
        }
    }

    @Override
    public void onDismiss(Ref<EntityStore> ref, Store<EntityStore> store) {
        if (stopListening != null) stopListening.run();
        ClaimMapFocus.current().clear(playerRef.getUuid());
        stopListening = null;
        ClaimMapAssets.forget(new PluginIdentifier(plugin.getManifest()).toString(), playerRef.getUuid());
        super.onDismiss(ref, store);
    }

    public static final class Data {
        public String action;
        public String slot;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add()
            .append(new KeyedCodec<>("Slot", Codec.STRING), (d, v) -> d.slot = v, d -> d.slot).add()
            .build();
    }
}
