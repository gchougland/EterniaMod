package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionMath.Mods;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The professions that exist, and how a station's upgrades fold into its multipliers. */
public final class Professions {
    /** Profession files to load, in the order they are offered. More professions are added here. */
    private static final List<String> FILES = List.of("Miner", "Farmer", "Fisher", "Lumberjack");
    private final Map<String, Profession> byId = new LinkedHashMap<>();
    /** Extra loads Harvest Day is worth for each rank of the luck tool (the Scarecrow): 5 becomes 7 at rank 10. */
    static final double HARVEST_PER_FORTUNE = 0.2;
    static final double VEIN_PER_FORTUNE = 0.25;

    public Professions(ClassLoader loader) {
        for (String file : FILES) {
            Profession p = Profession.load(loader, file);
            byId.put(p.id(), p);
        }
    }

    Professions(List<Profession> professions) { for (Profession p : professions) byId.put(p.id(), p); }

    /**
     * Stations still being polished: loaded so anything already saved keeps working, but not given out, offered,
     * placed or ranked. Remove an id here to open that station to players.
     */
    public static final java.util.Set<String> COMING_SOON = java.util.Set.of("fisher", "lumberjack");

    /** Whether players can get, place and see this profession's station. */
    public static boolean offered(String professionId) { return professionId != null && !COMING_SOON.contains(professionId); }

    /** Whether a prop or content id ("station_miner", "eternia:prop/station_miner") is a station players cannot have yet. */
    public static boolean comingSoonProp(String id) {
        if (id == null) return false;
        String prop = id.startsWith("eternia:prop/") ? id.substring("eternia:prop/".length()) : id;
        return prop.startsWith("station_") && !offered(prop.substring("station_".length()));
    }

    public Profession get(String id) { return byId.get(id); }

    public List<Profession> all() { return List.copyOf(byId.values()); }

    /** The professions players can have, in the order they are offered. */
    public List<Profession> offered() { return byId.values().stream().filter(p -> offered(p.id())).toList(); }

    /** How many cards of {@code path} the station holds. */
    public static int held(Profession p, StationProgress s, String path) {
        int n = 0;
        for (String id : s.talents) { var card = p.card(id); if (card != null && card.path().equals(path)) n++; }
        return n;
    }

    /**
     * Folds tools, talent cards and their set bonuses, the album and Renown into one set of
     * multipliers. {@code boost} is any outside boost
     * to output (a good pair, feeding), 1 for none.
     */
    public static Mods mods(ProductionRules r, Profession p, StationProgress s, double boost) {
        var m = new Mods();
        int start = r.startingToolRanks();
        int pace = s.tools[ProductionRules.PACE];
        m.pace = 1 - r.paceStep() * Math.min(start, pace);
        m.output = (1 + r.haulStep() * effectiveRanks(s.tools[ProductionRules.HAUL], start)) * boost;
        m.cap = 1 + r.storesStep() * effectiveRanks(s.tools[ProductionRules.STORES], start);
        m.luck = 1 + r.fortuneStep() * effectiveRanks(s.tools[ProductionRules.FORTUNE], start);
        // Veins grow more slowly from the luck tool than finds do, so a mine stays level with the other stations.
        m.veinChance = 1 + VEIN_PER_FORTUNE * r.fortuneStep() * effectiveRanks(s.tools[ProductionRules.FORTUNE], start);
        // Veins do nothing at a Harvest Day station, so there the luck tool makes Harvest Day richer instead.
        if (p.harvest()) m.harvestWorth += HARVEST_PER_FORTUNE * effectiveRanks(s.tools[ProductionRules.FORTUNE], start);
        for (String id : s.talents) { var card = p.card(id); if (card != null) apply(m, card.effects()); }
        for (String path : Profession.PATHS) if (held(p, s, path) >= r.setSize()) apply(m, p.sets().getOrDefault(path, Map.of()));
        m.output *= (1 + r.findBonus() * s.finds.size()) * (1 + r.renownBonus() * s.renown);

        if (pace > start) {
            // Even a fully talented station approaches the cycle floor gradually.
            m.pace = 0.25 + (m.pace - 0.25) / (1 + r.paceStep() * Math.log1p(pace - start));
        }
        return m;
    }

    private static double effectiveRanks(int rank, int start) {
        return rank <= start ? rank : start + Math.log1p(rank - start);
    }

    private static void apply(Mods m, Map<String, Double> effects) {
        for (var e : effects.entrySet()) {
            double v = e.getValue();
            switch (e.getKey()) {
                case "output" -> m.output *= v;
                case "cap" -> m.cap *= v;
                case "pace" -> m.pace *= v;
                case "luck" -> m.luck *= v;
                case "veinChance" -> m.veinChance *= v;
                case "rareValue" -> m.rareValue *= v;
                case "hand" -> m.hand *= v;
                case "firstCollect" -> m.firstCollect *= v;
                case "veinCycles" -> m.veinCycles += (int) v;
                case "rushSeconds" -> m.rushSeconds += v;
                case "harvestEvery" -> m.harvestEvery += (int) v;
                case "harvestWorth" -> m.harvestWorth += v;
                case "handHarvest" -> m.handHarvest += (int) v;
                default -> throw new IllegalStateException("Unknown talent effect " + e.getKey());
            }
        }
    }
}
