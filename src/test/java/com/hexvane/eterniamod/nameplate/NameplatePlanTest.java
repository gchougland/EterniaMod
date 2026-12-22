package com.hexvane.eterniamod.nameplate;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.collections.TitleColors;
import com.hexvane.eterniamod.domain.GuildBanner;
import com.hexvane.eterniamod.ranks.Rank;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class NameplatePlanTest {
    static final Path RES = Path.of("src/main/resources");
    static PlateIndex index;
    static final TitleColors COLOURS = TitleColors.get();

    @BeforeAll static void load() throws IOException {
        try (Reader reader = Files.newBufferedReader(RES.resolve(PlateIndex.RESOURCE), StandardCharsets.UTF_8)) { index = PlateIndex.parse(reader); }
    }

    @Test void aWornRankTitleShowsAsTheBadgeAndInTheLine() {
        var plate = NameplatePlan.of("Prowl", "eternia:title/rank_founder", "Founder", "eternia:title/of_the_hearth", "of the Hearth", COLOURS, null, index);
        assertEquals("founder", plate.badge());
        assertEquals("Founder of the Hearth", plate.titleLine());
        assertEquals(COLOURS.of("eternia:title/rank_founder"), plate.titleColour(), "a worn prefix colours the line");
    }

    @Test void anEarnedPrefixAndSuffixShareOneLineInThePrefixColour() {
        var plate = NameplatePlan.of("Prowl", "eternia:title/wayfarer", "Wayfarer", "eternia:title/dragonslayer", "the Dragonslayer", COLOURS, null, index);
        assertNull(plate.badge());
        assertEquals("Wayfarer the Dragonslayer", plate.titleLine());
        assertEquals("#9ec9ff", plate.titleColour());
    }

    @Test void aPlayerWithNothingShowsOnlyTheirName() {
        var plate = NameplatePlan.of("Hexvane", null, "", null, "", COLOURS, null, index);
        assertEquals(new NameplatePlan.Plate("Hexvane", null, "", NameplatePlan.PLAIN, null), plate);
        assertTrue(NameplatePlan.pieces(plate, index).isEmpty());
        assertEquals(List.of(NameplateRuntime.Kind.NAME), NameplateRuntime.kinds(plate));
    }

    @Test void aWornStaffTitleCanBeReadWithoutItsPicture() {
        var plate = NameplatePlan.of("Hexvane", "eternia:title/rank_mod", "Mod", null, "", COLOURS, null, index);
        assertEquals("mod", plate.badge());
        assertEquals("Mod", plate.titleLine());
        assertTrue(NameplateRuntime.kinds(plate).contains(NameplateRuntime.Kind.TITLE));
    }

    @Test void theHighestRankShowsWhateverTitleIsWorn() {
        var plate = NameplatePlan.of("Prowl", "founder", "eternia:title/wayfarer", "Wayfarer", "eternia:title/dragonslayer", "the Dragonslayer", COLOURS, null, index);
        assertEquals("founder", plate.badge());
        assertEquals("Wayfarer the Dragonslayer", plate.titleLine());
        assertEquals("#9ec9ff", plate.titleColour());
    }

    @Test void aWornLowerRankTitleKeepsTheHighestRanksBadge() {
        var plate = NameplatePlan.of("Prowl", "eternal", "eternia:title/rank_founder", "Founder", null, "", COLOURS, null, index);
        assertEquals("eternal", plate.badge());
        assertEquals("Founder", plate.titleLine());
    }

    @Test void staffComeFirstThenStreamerThenTheTopSupporterRank() {
        assertEquals("mod", NameplatePlan.topRank(java.util.Set.of("eternal", "streamer"), java.util.Set.of(com.hexvane.eterniamod.ranks.Rank.MOD)));
        assertEquals("streamer", NameplatePlan.topRank(java.util.Set.of("founder", "streamer"), java.util.Set.of()));
        assertEquals("eternal", NameplatePlan.topRank(java.util.Set.of("founder", "eternal", "wanderer"), java.util.Set.of()));
        assertEquals("founder", NameplatePlan.topRank(java.util.Set.of("founder", "cosmic"), java.util.Set.of()));
        assertNull(NameplatePlan.topRank(java.util.Set.of(), java.util.Set.of()));
    }

    @Test void everyRankHasAPlaceInTheBadgeOrder() {
        for (var rank : com.hexvane.eterniamod.ranks.Rank.values())
            assertEquals(rank.id(), NameplatePlan.topRank(java.util.Set.of(rank.id()), java.util.Set.of()), rank.name());
    }

    @Test void textIsCleaned() {
        var plate = NameplatePlan.of("Hex\nvane", null, "  Alpha   Tester ", null, null, COLOURS, null, index);
        assertEquals("Hex vane", plate.name());
        assertEquals("Alpha Tester", plate.titleLine());
    }

    @Test void theSigilIsDrawnBackToFrontInTheGuildsColours() {
        var banner = new GuildBanner("crimson", "chevron", "cream", "swords", "gold");
        var plate = NameplatePlan.of("Prowl", "eternia:title/rank_founder", "Founder", null, "", COLOURS, banner, index);
        var pieces = NameplatePlan.pieces(plate, index);
        assertEquals("Eternia_Badge_Founder", pieces.getFirst().systemId());
        assertTrue(pieces.getFirst().y() > 0, "the badge sits above the name");
        var sigil = pieces.subList(1, pieces.size()).stream().map(NameplatePlan.Piece::systemId).map(id -> id.replaceFirst("Eternia_Sigil_B\\d_", "")).toList();
        assertEquals(List.of("Rim", "Field", "P_Chevron", "E_Swords", "Overlay"), sigil);
        assertEquals("#9e2b2b", pieces.get(2).tint());
        assertEquals("#efe4c8", pieces.get(3).tint());
        assertEquals("#d8b66b", pieces.get(4).tint());
        assertNull(pieces.get(1).tint(), "the outline is never tinted");
    }

    @Test void aPlainBannerHasNoPatternLayer() {
        var plate = NameplatePlan.of("Prowl", null, "", null, "", COLOURS, new GuildBanner("navy", "plain", "gold", "wolf", "white"), index);
        assertEquals(4, NameplatePlan.pieces(plate, index).size());
    }

    @Test void longerNamesHangTheSigilFurtherOut() {
        int shortName = index.bucket(NameplatePlan.nameHalfWidth("Al", index.nameCap()));
        int longName = index.bucket(NameplatePlan.nameHalfWidth("xxTheMightyMinotaurxx", index.nameCap()));
        assertTrue(longName > shortName, shortName + " vs " + longName);
    }

    @Test void changingOnlyTheTitleKeepsTheNameAnchor() {
        var a = NameplatePlan.of("Prowl", null, "", "eternia:title/dragonslayer", "the Dragonslayer", COLOURS, null, index);
        var b = NameplatePlan.of("Prowl", null, "", "eternia:title/of_the_hearth", "of the Hearth", COLOURS, null, index);
        assertTrue(NameplateRuntime.same(NameplateRuntime.Kind.NAME, a, b));
        assertFalse(NameplateRuntime.same(NameplateRuntime.Kind.TITLE, a, b));
    }

    @Test void everyRankHasItsBadgePicture() {
        for (Rank rank : Rank.values()) {
            assertTrue(index.badges().containsKey(rank.id()), "no badge for " + rank.id() + ": run scripts/nameplates/PlateArt.java");
            String id = "Eternia_Badge_" + Character.toUpperCase(rank.id().charAt(0)) + rank.id().substring(1);
            assertEffect("Server/Particles/Eternia/Nameplates/" + id);
        }
    }

    /** The first pictures seen in game sat over the letters and left of the name (2026-12-22). */
    @Test void everyBadgeIsCentredAndClearsTheName() throws Exception {
        for (Rank rank : Rank.values()) {
            var plate = NameplatePlan.of("Hexvane", rank.id(), null, "", null, "", COLOURS, null, index);
            var size = index.badges().get(rank.id());
            assertTrue(NameplatePlan.pieces(plate, index).getFirst().y() - size.height() / 2 > index.nameCap() / 2, rank.id());
            String id = Character.toUpperCase(rank.id().charAt(0)) + rank.id().substring(1);
            var art = javax.imageio.ImageIO.read(RES.resolve("Common/Particles/Eternia/Nameplates/Badge_" + id + ".png").toFile());
            int left = art.getWidth(), right = -1;
            for (int x = 0; x < art.getWidth(); x++) for (int y = 0; y < art.getHeight(); y++)
                if (art.getRGB(x, y) >>> 24 > 8) { left = Math.min(left, x); right = Math.max(right, x); }
            assertTrue(Math.abs(left - (art.getWidth() - 1 - right)) <= 2, rank.id() + " is off centre: " + left + " and " + (art.getWidth() - 1 - right));
        }
    }

    @Test void everyBannerChoiceHasItsSigilLayersInEveryWidth() {
        for (int b = 0; b < index.buckets().size(); b++) {
            for (String fixed : List.of("Rim", "Field", "Overlay")) assertEffect(sigil(b, fixed));
            for (var pattern : GuildBanner.PATTERNS) if (!pattern.id().equals("plain")) assertEffect(sigil(b, "P_" + NameplatePlan.words(pattern.id())));
            for (var emblem : GuildBanner.EMBLEMS) assertEffect(sigil(b, "E_" + NameplatePlan.words(emblem.id())));
        }
        assertEquals(GuildBanner.EMBLEMS.size(), index.emblems().size(), "run scripts/nameplates/PlateArt.java");
    }

    /** The client warns about any other size, and vanilla ships none. */
    @Test void everyPictureSideIsAMultipleOf32() throws Exception {
        try (var files = Files.walk(RES.resolve("Common/Particles/Eternia/Nameplates"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".png")).toList()) {
                var picture = javax.imageio.ImageIO.read(file.toFile());
                assertTrue(picture.getWidth() % 32 == 0 && picture.getHeight() % 32 == 0, file + " " + picture.getWidth() + "x" + picture.getHeight());
            }
        }
    }

    /** Pictures ride on the carrier's model, and the client draws none on a model with no parts. */
    @Test void theCarrierModelHasAPart() throws Exception {
        String carrier = Files.readString(RES.resolve("Server/Models/Eternia/Eternia_Nameplate_Anchor.json"));
        assertTrue(carrier.contains("\"Characters/Empty_Cube.blockymodel\""), carrier);
        assertTrue(carrier.contains("\"Texture\""), carrier);
    }

    private static String sigil(int bucket, String layer) { return "Server/Particles/Eternia/Nameplates/Sigil/Eternia_Sigil_B" + bucket + "_" + layer; }

    private static void assertEffect(String path) {
        assertTrue(Files.exists(RES.resolve(path + ".particlesystem")), path);
        assertTrue(Files.exists(RES.resolve(path + "_Spawner.particlespawner")), path + " spawner");
        try {
            String spawner = Files.readString(RES.resolve(path + "_Spawner.particlespawner"));
            var texture = spawner.replaceAll("(?s).*\"Texture\": \"([^\"]+)\".*", "$1");
            assertTrue(Files.exists(RES.resolve("Common").resolve(texture)), texture);
        } catch (IOException e) { fail(e); }
    }
}
