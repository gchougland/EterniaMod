package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionMath.Mods;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The professions that exist, and how a station's upgrades fold into its multipliers. */
public final class Professions {
    /** Profession files to load, in the order they are offered. More professions are added here. */
    private static final List<String> FILES = List.of("Miner", "Farmer");
    private final Map<String, Profession> byId = new LinkedHashMap<>();
    /** Extra loads Harvest Day is worth for each rank of the luck tool (the Scarecrow): 5 becomes 7 at rank 10. */
    static final double HARVEST_PER_FORTUNE = 0.2;

    public Professions(ClassLoader loader) {
        for (String file : FILES) {
            Profession p = Profession.load(loader, file);
            byId.put(p.id(), p);
        }
    }

    Professions(List<Profession> professions) { for (Profession p : professions) byId.put(p.id(), p); }

    public Profession get(String id) { return byId.get(id); }

    public List<Profession> all() { return List.copyOf(byId.values()); }

    /** How many cards of {@code path} the station holds. */
    public static int held(Profession p, StationProgress s, String path) {
        int n = 0;
        for (String id : s.talents) { var card = p.card(id); if (card != null && card.path().equals(path)) n++; }
        return n;
    }

    /**
     * Folds tools, talent cards and their set bonuses, the album, Renown and the plot's Estate ranks into one set of
     * multipliers. {@code estate} is ranks in path order (bounty, fortune, vigor); {@code boost} is any outside boost
     * to output (a good pair, feeding), 1 for none.
     */
    public static Mods mods(ProductionRules r, Profession p, StationProgress s, int[] estate, double boost) {
        var m = new Mods();
        int start = r.startingToolRanks();
        int pace = s.tools[ProductionRules.PACE];
        m.pace = 1 - r.paceStep() * Math.min(start, pace);
        m.output = (1 + r.haulStep() * effectiveRanks(s.tools[ProductionRules.HAUL], start)) * boost;
        m.cap = 1 + r.storesStep() * effectiveRanks(s.tools[ProductionRules.STORES], start);
        m.luck = m.veinChance = 1 + r.fortuneStep() * effectiveRanks(s.tools[ProductionRules.FORTUNE], start);
        // Veins do nothing at a Harvest Day station, so there the luck tool makes Harvest Day richer instead.
        if (p.harvest()) m.harvestWorth += HARVEST_PER_FORTUNE * effectiveRanks(s.tools[ProductionRules.FORTUNE], start);
        for (String id : s.talents) { var card = p.card(id); if (card != null) apply(m, card.effects()); }
        for (String path : Profession.PATHS) if (held(p, s, path) >= r.setSize()) apply(m, p.sets().getOrDefault(path, Map.of()));
        m.output *= (1 + r.findBonus() * s.finds.size()) * (1 + r.renownBonus() * s.renown);
        if (estate != null) {
            m.output *= 1 + 0.05 * estate[0];
            m.cap *= 1 + 0.10 * estate[0];
            m.luck *= 1 + 0.10 * estate[1];
            m.hand *= 1 + 0.10 * estate[2];
        }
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
