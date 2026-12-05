package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.AccountService;
import com.hexvane.eterniamod.domain.GuildService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.WildLandService;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.HexLandView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Who owns which hexagon in the adventure worlds, kept in memory so block guards answer without touching storage.
 * Rebuilt whole after every change (claims are few) and swapped in at once, so readers on any thread see either the
 * old land or the new, never half of it.
 */
public final class WildLandIndex {
    /** One claim as the guards see it. {@code trust} maps a player id, or {@code *}, to what they may do. */
    public record Land(UUID id, String world, Owner owner, String ownerName, Set<HexCoord> cells, Map<String, Set<WildPerm>> trust, Map<HexCoord, Long> paid) {
        public Land { cells = Set.copyOf(cells); trust = Map.copyOf(trust); paid = Map.copyOf(paid); }
    }

    private record Snapshot(HexLattice lattice, Map<String, Map<HexCoord, Land>> byWorld, Map<UUID, Land> byId, Map<String, HexLandView> maps) {}

    private static volatile Snapshot snapshot = new Snapshot(WildLandSettings.DEFAULTS.lattice(), Map.of(), Map.of(), Map.of());

    private WildLandIndex() {}

    /** Reads every claim again. Any thread but the world's; storage work only. */
    public static synchronized void reload(EterniaServices services) {
        HexLattice lattice = WildLandSettings.current().lattice();
        record ClaimData(List<WildLandService.Claim> claims, Map<UUID, Map<String, Set<WildPerm>>> trusts,
                         Map<UUID, AccountService.Account> players, Map<UUID, GuildService.Profile> guilds) {}
        var data = services.batch(() -> {
            var claims = services.wildLand().all().stream().filter(c -> c.cells().latticeId().equals(lattice.id())).toList();
            var players = claims.stream().map(WildLandService.Claim::owner).filter(o -> o.kind() == Owner.Kind.PLAYER)
                .map(Owner::id).distinct().toList();
            var guilds = claims.stream().map(WildLandService.Claim::owner).filter(o -> o.kind() == Owner.Kind.GUILD)
                .map(Owner::id).distinct().toList();
            return new ClaimData(claims, services.wildLand().allTrusts(), services.accounts().findAll(players),
                services.guilds().profiles(guilds));
        });
        Map<String, Map<HexCoord, Land>> byWorld = new HashMap<>();
        Map<UUID, Land> byId = new HashMap<>();
        Map<String, List<HexLandView.PlotInfo>> plots = new HashMap<>();
        for (var claim : data.claims()) {
            UUID owner = claim.owner().id();
            String name;
            if (claim.owner().kind() == Owner.Kind.GUILD) {
                var guild = data.guilds().get(owner);
                name = guild == null ? "A guild" : guild.name();
            } else {
                var player = data.players().get(owner);
                name = player == null ? "Someone" : player.displayName();
            }
            Land land = new Land(claim.id(), claim.world(), claim.owner(), name, claim.cells().asSet(), data.trusts().getOrDefault(claim.id(), Map.of()), claim.paid());
            byId.put(claim.id(), land);
            boolean guild = claim.owner().kind() == Owner.Kind.GUILD;
            plots.computeIfAbsent(claim.world(), w -> new ArrayList<>()).add(new HexLandView.PlotInfo(
                claim.id(), guild ? HexLandView.OwnerKind.GUILD : HexLandView.OwnerKind.PLAYER,
                claim.owner().id(), guild ? claim.owner().id() : null, claim.cells()));
            var cells = byWorld.computeIfAbsent(claim.world(), w -> new HashMap<>());
            for (HexCoord cell : land.cells()) cells.put(cell, land);
        }
        Map<String, Map<HexCoord, Land>> frozen = new HashMap<>();
        byWorld.forEach((w, m) -> frozen.put(w, Map.copyOf(m)));
        Map<String, HexLandView> maps = new HashMap<>();
        plots.forEach((world, land) -> maps.put(world,new HexLandView(world,lattice,Set.of(),Set.of(),Set.of(),land)));
        snapshot = new Snapshot(lattice, Map.copyOf(frozen), Map.copyOf(byId), Map.copyOf(maps));
    }

    public static HexLattice lattice() { return snapshot.lattice(); }

    /** The claim covering block column {@code x, z}, or null. */
    public static Land at(String world, int x, int z) {
        Snapshot s = snapshot;
        var cells = s.byWorld().get(world);
        return cells == null ? null : cells.get(s.lattice().cellAt(x, z));
    }

    public static Land at(String world, HexCoord cell) {
        var cells = snapshot.byWorld().get(world);
        return cells == null ? null : cells.get(cell);
    }

    public static HexLandView mapView(String world) { return snapshot.maps().get(world); }

    public static Land byId(UUID id) { return snapshot.byId().get(id); }

    /** Every claimed hexagon in a world. */
    public static Map<HexCoord, Land> world(String world) { return snapshot.byWorld().getOrDefault(world, Map.of()); }

}
