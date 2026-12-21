package com.hexvane.eterniamod.setup;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.WorldForgetRecords;
import com.hexvane.eterniamod.guildroads.GuildRoads;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotWorldFile;
import com.hexvane.eterniamod.pathtool.SplineRoadTool;
import com.hexvane.eterniamod.runtime.ChunkPregen;
import com.hexvane.eterniamod.runtime.JoinSpawns;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.setup.paving.RoadPaving;
import com.hexvane.eterniamod.town.TownRoadNetwork;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.Page;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * /e admin setup forget: wipes every record a world name left behind, so a world deleted and made again under the same
 * name starts from nothing. Never needs the world or its setup to exist, and does nothing where nothing is left. The
 * world's terrain is never touched. All file and storage work runs on one bounded worker; plots change on their world.
 */
public final class WorldForget {
    private WorldForget() {}

    private static final WorkerPools.Key<ThreadPoolExecutor> WORKER = new WorkerPools.Key<>("World forget", WorkerPools.Phase.STORAGE,
        () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4), Thread.ofPlatform().daemon().name("Eternia-world-forget-", 0).factory()));
    private static final Set<String> RUNNING = ConcurrentHashMap.newKeySet();

    /** What a world left behind. {@code refusal} is set, in plain words, when it cannot be forgotten now. */
    public record Survey(String world, String refusal, int roads, int paving, int guildRoads, int services, TownRoadNetwork.Leftovers town,
                         int plots, WorldForgetRecords.Counts records, boolean setup, boolean border, int joinSpots, boolean savedPregen) {
        public boolean any() {
            return roads + paving + guildRoads + services + town.networks() + plots + joinSpots > 0 || town.town() || records.any() || setup || border || savedPregen;
        }
        /** One line per kind of record found, in plain words. */
        public List<String> lines() {
            var out = new ArrayList<String>();
            add(out, setup ? 1 : 0, "world setup entry", "world setup entries");
            add(out, roads, "road", "roads");
            add(out, paving, "paved stretch", "paved stretches");
            add(out, guildRoads, "guild road", "guild roads");
            add(out, services, "Hub helper or portal pad record", "Hub helper or portal pad records");
            add(out, town.town() ? 1 : 0, "town record", "town records");
            add(out, town.networks(), "town road plan", "town road plans");
            add(out, town.portalTowns(), "portal town", "portal towns");
            add(out, plots, "plot", "plots");
            add(out, records.homes(), "saved home", "saved homes");
            add(out, records.placed(), "placed furnishing", "placed furnishings");
            add(out, records.portals(), "travel portal", "travel portals");
            add(out, records.wildClaims(), "wild land claim", "wild land claims");
            add(out, border ? 1 : 0, "world border", "world borders");
            add(out, joinSpots, "join spot", "join spots");
            add(out, savedPregen ? 1 : 0, "paused land generation run", "paused land generation runs");
            return out;
        }
    }

    private static void add(List<String> out, int count, String one, String many) {
        if (count > 0) out.add(count + " " + (count == 1 ? one : many));
    }

    /** Command entry, on the admin's world thread: counts on the worker, then shows the review with one confirm. */
    public static void open(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, String world) {
        SetupAccess.require(player.getUuid());
        var here = store.getExternalData().getWorld();
        CompletableFuture<Survey> counting;
        try { counting = CompletableFuture.supplyAsync(() -> survey(plugin, world), WORKER.get()); }
        catch (RejectedExecutionException busy) { player.sendMessage(Message.raw("World records are busy. Try again in a moment.")); return; }
        player.sendMessage(Message.raw("Looking for old records of " + world + "."));
        counting.whenComplete((survey, failure) -> here.execute(() -> {
            if (!ref.isValid() || !ref.equals(player.getReference())) return;
            if (failure != null) { player.sendMessage(Message.raw("Could not read the old records of " + world + ": " + reason(failure))); return; }
            if (survey.refusal() != null) { player.sendMessage(Message.raw(survey.refusal())); return; }
            if (!survey.any()) { player.sendMessage(Message.raw("Nothing is left from " + world + ". It is ready to set up.")); return; }
            String found = String.join(", ", survey.lines());
            ChoicePage.open(ref, store, player, "Forget " + world,
                "Old records found for " + world + ": " + found + ". Forgetting removes them for good. The world and its blocks stay as they are.",
                List.of(new ChoicePage.Choice("Clear every old record of " + world, "Forget", (r, s) -> confirm(plugin, r, s, player, world))));
        }));
    }

    private static void confirm(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, String world) {
        SetupAccess.require(player.getUuid());
        var component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().setPage(ref, store, Page.None);
        UUID actor = player.getUuid();
        try {
            CompletableFuture.supplyAsync(() -> {
                try { return forget(plugin, world, actor); }
                catch (Exception failure) { throw new CompletionException(failure); }
            }, WORKER.get()).whenComplete((result, failure) -> player.sendMessage(Message.raw(failure != null
                ? "Could not forget " + world + ": " + reason(failure)
                : result.message())));
            player.sendMessage(Message.raw("Clearing the old records of " + world + "."));
        } catch (RejectedExecutionException busy) { player.sendMessage(Message.raw("World records are busy. Try again in a moment.")); }
    }

    private static String reason(Throwable failure) {
        var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        return Objects.requireNonNullElse(cause.getMessage(), "unknown error");
    }

    /** Why the world cannot be forgotten right now, or null. Reads storage: worker only. */
    static String refusal(EterniaModPlugin plugin, String world) throws IOException {
        if (world == null || world.isBlank()) return "Name the world to forget.";
        if (plugin.getInfrastructure().world(world).map(p -> p.role().equals("hub")).orElse(false)) return world + " is the Hub. The Hub cannot be forgotten.";
        var main = Universe.get().getDefaultWorld();
        if (main != null && main.getName().equals(world)) return world + " is the server's main world. It cannot be forgotten.";
        if (TownRoadNetwork.busyNow()) return "A town or its roads are being built or removed. Try again when that finishes.";
        if (SplineRoadTool.pendingInWorld(world)) return "A road in " + world + " was left unfinished. Stand in " + world + " and run /e admin town roads recover first.";
        if (RoadPaving.pendingInWorld(world)) return "Paving in " + world + " was interrupted. Recover it first.";
        if (GuildRoads.unfinishedInWorld(world)) return "A guild road in " + world + " is still being built or removed. Let it finish first.";
        return null;
    }

    /** Counts what {@link #forget} would remove. Worker only. */
    public static Survey survey(EterniaModPlugin plugin, String world) {
        try {
            String refusal = refusal(plugin, world);
            var joins = plugin.getJoinSpawns();
            int joinSpots = 0;
            for (var kind : JoinSpawns.Kind.values()) if (joins.get(kind).map(s -> s.world().equals(world)).orElse(false)) joinSpots++;
            return new Survey(world, refusal, SplineRoadTool.countWorld(world), RoadPaving.countWorld(world), GuildRoads.countWorld(world),
                ManagedHubServices.countWorld(world), TownRoadNetwork.leftovers(plugin, world), savedPlots(plugin, world),
                WorldForgetRecords.count(plugin.getServices(), world), plugin.getInfrastructure().world(world).isPresent(),
                plugin.getWorldBorders().get(world).isPresent(), joinSpots, savedPregenOf(plugin, world));
        } catch (IOException failure) { throw new CompletionException(failure); }
    }

    private static int savedPlots(EterniaModPlugin plugin, String world) throws IOException {
        return HubPlotWorldFile.readOrEmpty(plotFile(plugin, world)).getPlots().size();
    }

    private static Path plotFile(EterniaModPlugin plugin, String world) {
        return HubPlotManager.saveFolder(plugin.getDataDirectory(), world).resolve("hub_plots.json");
    }

    private static boolean savedPregenOf(EterniaModPlugin plugin, String world) {
        var file = plugin.getDataDirectory().resolve("pregen").resolve("pregen.properties");
        if (!Files.isRegularFile(file) || world.equals(ChunkPregen.runningWorld())) return false;
        var p = new Properties();
        try (var in = Files.newBufferedReader(file)) { p.load(in); } catch (IOException unreadable) { return false; }
        return world.equals(p.getProperty("world"));
    }

    /** What one forget removed, and anything it left on purpose. */
    public record Result(String world, Survey removed, List<String> notes) {
        public String message() {
            var lines = removed.lines();
            String body = lines.isEmpty() ? "Nothing was left from " + world + "." : "Forgot " + world + ": " + String.join(", ", lines) + ".";
            for (String note : notes) body += " " + note;
            return body + " To hold homes there again, travel to " + world + " and run /e admin setup world housing.";
        }
    }

    /**
     * Removes every record of the world name. Dependents go first and the world's setup entry last, so stopping
     * partway never leaves records that point at a setup that is gone. Safe to run again. Worker or smoke thread only.
     */
    public static Result forget(EterniaModPlugin plugin, String world, UUID actor) throws Exception {
        SetupAccess.require(actor);
        if (!RUNNING.add(world)) throw new IllegalStateException(world + " is already being cleared.");
        var done = new ArrayList<String>();
        try {
            String refusal = refusal(plugin, world);
            if (refusal != null) throw new IllegalStateException(refusal);
            var notes = new ArrayList<String>();
            int roads = SplineRoadTool.forgetWorld(world);
            add(done, roads, "road", "roads");
            int paving = RoadPaving.forgetWorld(world);
            add(done, paving, "paved stretch", "paved stretches");
            int guildRoads = GuildRoads.forgetWorld(world);
            add(done, guildRoads, "guild road", "guild roads");
            int services = ManagedHubServices.forgetWorld(world);
            add(done, services, "Hub helper or portal pad record", "Hub helper or portal pad records");
            var town = TownRoadNetwork.forgetWorld(plugin, world);
            add(done, town.networks() + (town.town() ? 1 : 0), "town record", "town records");
            int plots = forgetPlots(plugin, world);
            add(done, plots, "plot", "plots");
            var records = WorldForgetRecords.wipe(plugin.getServices(), world);
            add(done, records.homes() + records.placed() + records.portals() + records.wildClaims(), "saved record", "saved records");
            com.hexvane.eterniamod.portals.PortalBootstrap.removed(records.portalIds());
            if (records.wildClaims() > 0) com.hexvane.eterniamod.wildland.WildLandIndex.reload(plugin.getServices());
            boolean border = plugin.getWorldBorders().remove(world);
            int joinSpots = 0;
            for (var kind : JoinSpawns.Kind.values()) {
                if (plugin.getJoinSpawns().get(kind).map(s -> s.world().equals(world)).orElse(false)) { plugin.getJoinSpawns().set(kind, null); joinSpots++; }
            }
            boolean pregen = ChunkPregen.forgetSaved(plugin, world);
            if (world.equals(ChunkPregen.runningWorld())) notes.add("Land generation is running in " + world + " and was left alone.");
            // Last: the setup entry. Everything above already lets go of it.
            var snapshot = plugin.getInfrastructure().snapshot();
            boolean setup = plugin.getInfrastructure().removeWorld(snapshot.revision(), world);
            com.hexvane.eterniamod.hexplots.HexLand.forgetWorld(world);
            // Removing the setup entry already told maps and borders the whole world changed; say it when it was gone too.
            if (!setup) com.hexvane.eterniamod.hexplots.HexLandEvents.fire(world, Set.of(), com.hexvane.eterniamod.hexplots.HexLandEvents.Cause.LATTICE);
            if (setup && Universe.get().getWorld(world) != null)
                com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().whenComplete((unused, failure) -> {
                    if (failure != null) plugin.getLogger().atWarning().withCause(failure).log("World rules did not refresh after forgetting %s", world);
                });
            plugin.getLogger().atInfo().log("Administrator %s forgot world %s: roads=%d paving=%d guildRoads=%d services=%d town=%s plots=%d records=%s border=%s joinSpots=%d pregen=%s setup=%s",
                actor, world, roads, paving, guildRoads, services, town, plots, records, border, joinSpots, pregen, setup);
            return new Result(world, new Survey(world, null, roads, paving, guildRoads, services, town, plots, records, setup, border, joinSpots, pregen), List.copyOf(notes));
        } catch (Exception failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Forgetting world %s stopped partway after %s", world, done);
            if (done.isEmpty()) throw failure;
            throw new IllegalStateException("Stopped partway after clearing " + String.join(", ", done) + ". Run the command again to finish. " + reason(failure), failure);
        } finally {
            RUNNING.remove(world);
        }
    }

    /** Removes the world's plot records: on its own thread when it is loaded, from disk when it is not. */
    private static int forgetPlots(EterniaModPlugin plugin, String world) throws IOException {
        var file = plotFile(plugin, world);
        World loaded = Universe.get().getWorld(world);
        if (loaded != null) {
            int removed = CompletableFuture.supplyAsync(() -> {
                var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(loaded, plugin);
                int count = 0;
                for (var plot : List.copyOf(manager.listPlots())) if (manager.removePlot(plot.getPlotId())) count++;
                manager.saveIfDirty();
                return count;
            }, loaded).orTimeout(60, TimeUnit.SECONDS).join();
            // Saving keeps the old file as a backup copy; it holds the forgotten plots, so it goes too.
            Files.deleteIfExists(file.resolveSibling("hub_plots.json.bak"));
            return removed;
        }
        EterniaWorldRegistries.forget(world);
        int removed = HubPlotWorldFile.readOrEmpty(file).getPlots().size();
        Files.deleteIfExists(file);
        Files.deleteIfExists(file.resolveSibling("hub_plots.json.bak"));
        Files.deleteIfExists(file.resolveSibling("hub_plots.json.tmp"));
        try { Files.deleteIfExists(file.getParent()); } catch (DirectoryNotEmptyException kept) { /* other files of the world stay */ }
        return removed;
    }
}
