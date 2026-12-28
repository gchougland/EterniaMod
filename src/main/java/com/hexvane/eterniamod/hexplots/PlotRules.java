package com.hexvane.eterniamod.hexplots;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

/**
 * How many plots and hexagons players and guilds may have, what is free and what extra ones cost, from the
 * {@code Plots} section of {@code Server/EterniaMod/Housing/HexPlots.json} (Prowl's design of 2026-11-19). Missing values
 * fall back to {@link #DEFAULTS}. Immutable; the live copy is {@link #current()}.
 */
public record PlotRules(Tier player, Tier guild, String productionBonus) {
    /**
     * One kind of owner's allowances.
     *
     * @param maxPlots          plots one owner may hold, packed ones included
     * @param plotsPerWorld     plots one owner may have standing in one housing world
     * @param extraPlotCrowns   price of every plot after the first
     * @param houseFree         housing hexagons a plot is claimed with
     * @param houseMax          most housing hexagons a plot may have
     * @param houseCrowns       price of one housing hexagon
     * @param productionFree    production hexagons a plot gets free
     * @param productionMax     most production hexagons a plot may have
     * @param productionCrowns  price of one production hexagon
     * @param unitsPerHexagon   production units one production hexagon holds
     * @param samePerPlot       how many of one production unit a plot may have
     */
    public record Tier(int maxPlots, int plotsPerWorld, long extraPlotCrowns, int houseFree, int houseMax, long houseCrowns,
                       int productionFree, int productionMax, long productionCrowns, int unitsPerHexagon, int samePerPlot) {
        public Tier {
            maxPlots = Math.max(1, maxPlots);
            plotsPerWorld = Math.max(1, plotsPerWorld);
            extraPlotCrowns = Math.max(0, extraPlotCrowns);
            houseMax = Math.max(1, houseMax);
            houseFree = Math.max(1, Math.min(houseFree, houseMax));
            houseCrowns = Math.max(0, houseCrowns);
            productionMax = Math.max(1, productionMax);
            productionFree = Math.max(0, Math.min(productionFree, productionMax));
            productionCrowns = Math.max(0, productionCrowns);
            unitsPerHexagon = Math.max(0, unitsPerHexagon);
            samePerPlot = Math.max(1, samePerPlot);
        }

        /** Most hexagons a plot of this kind may have. */
        public int maxCells() { return houseMax + productionMax; }
    }

    public static final PlotRules DEFAULTS = new PlotRules(
        new Tier(5, 1, 1500, 1, 4, 500, 1, 6, 500, 2, 1),
        new Tier(2, 1, 2500, 4, 10, 1000, 2, 12, 1000, 2, 2),
        "eternia:plot/production_bonus");

    private static volatile PlotRules current = DEFAULTS;

    public PlotRules {
        if (player == null) player = DEFAULTS.player;
        if (guild == null) guild = DEFAULTS.guild;
        if (productionBonus == null || productionBonus.isBlank()) productionBonus = "eternia:plot/production_bonus";
    }

    public static PlotRules current() { return current; }

    /** Player plots and guild plots. */
    public Tier tier(boolean guildPlot) { return guildPlot ? guild : player; }

    public Tier tier(HexClaimRules.Kind kind) { return tier(kind == HexClaimRules.Kind.GUILD_ESTATE); }

    /**
     * Free production hexagons on one plot: the tier's, plus one on a player plot when its owner has the season bonus
     * (the first season's free pass).
     */
    public int productionFree(boolean guildPlot, boolean bonus) {
        Tier t = tier(guildPlot);
        return Math.min(t.productionMax(), t.productionFree() + (!guildPlot && bonus ? 1 : 0));
    }

    /** What claiming one more plot costs an owner who holds {@code plots} already: the first is free. */
    public long plotPrice(boolean guildPlot, int plots) { return plots <= 0 ? 0 : tier(guildPlot).extraPlotCrowns(); }

    /** Whether a new plot may go in a world where its owner has {@code there} standing. */
    public boolean roomForNew(boolean guildPlot, int there) { return there < tier(guildPlot).plotsPerWorld(); }

    /**
     * Whether a packed plot may be set down in {@code world}, where its owner has {@code there} others standing. It may
     * always go back to the world it was packed in, so owners from before the limit keep what they had. When that world
     * takes no plots any more ({@code fromOpen} false) it may go anywhere, so it can never be stuck.
     */
    public boolean roomForPacked(boolean guildPlot, int there, String world, String from, boolean fromOpen) {
        return roomForNew(guildPlot, there) || world.equals(from) || !fromOpen;
    }

    public static PlotRules install(ClassLoader loader) {
        PlotRules loaded = load(loader);
        current = loaded;
        return loaded;
    }

    public static PlotRules load(ClassLoader loader) {
        try (InputStream input = loader.getResourceAsStream(HexPlotSettings.RESOURCE)) {
            if (input == null) return DEFAULTS;
            return parse(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (java.io.IOException | RuntimeException unreadable) {
            return DEFAULTS;
        }
    }

    public static PlotRules parse(Reader reader) {
        JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
        JsonObject plots = object(root, "Plots");
        int legacyLimit = Math.clamp(integer(object(root, "PerCell"), "Generators", HexPlotSettings.DEFAULTS.generatorsPerCell()), 0, 10_000);
        return new PlotRules(tier(object(plots, "Player"), DEFAULTS.player, legacyLimit), tier(object(plots, "Guild"), DEFAULTS.guild, legacyLimit),
            plots != null && plots.has("ProductionBonus") ? plots.get("ProductionBonus").getAsString() : DEFAULTS.productionBonus);
    }

    private static Tier tier(JsonObject json, Tier d, int legacyLimit) {
        JsonObject house = object(json, "Housing"), production = object(json, "Production");
        return new Tier(integer(json, "MaxPlots", d.maxPlots()), integer(json, "PlotsPerWorld", d.plotsPerWorld()), number(json, "ExtraPlotCrowns", d.extraPlotCrowns()),
            integer(house, "Free", d.houseFree()), integer(house, "Max", d.houseMax()), number(house, "Crowns", d.houseCrowns()),
            integer(production, "Free", d.productionFree()), integer(production, "Max", d.productionMax()), number(production, "Crowns", d.productionCrowns()),
            integer(production, "UnitsPerHexagon", legacyLimit), integer(production, "SameUnitPerPlot", d.samePerPlot()));
    }

    private static JsonObject object(JsonObject json, String key) {
        JsonElement e = json == null ? null : json.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static int integer(JsonObject json, String key, int fallback) {
        try { JsonElement e = json == null ? null : json.get(key); return e != null && e.isJsonPrimitive() ? e.getAsInt() : fallback; }
        catch (RuntimeException bad) { return fallback; }
    }

    private static long number(JsonObject json, String key, long fallback) {
        try { JsonElement e = json == null ? null : json.get(key); return e != null && e.isJsonPrimitive() ? e.getAsLong() : fallback; }
        catch (RuntimeException bad) { return fallback; }
    }
}
