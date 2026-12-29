package com.hexvane.eterniamod.socialui;

import com.google.gson.Gson;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.prop.PropDefinition;
import com.hexvane.eterniamod.runtime.GameplayContent;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** The plushie and treasure decorations: price, picture, prefab, and that buying one unlocks it. */
class StorePlushiePropsTest {
    private static final Map<Integer, List<String>> PRICES = Map.of(
        100, List.of("bat_plushie_chair", "goblin_plushie_chair", "kweebec_plushie_chair", "penguin_plushie_chair", "harvest_trophy_chair",
            "bat_plushie_shelf", "goblin_plushie_shelf", "kweebec_plushie_shelf", "penguin_plushie_shelf", "harvest_trophy_shelf", "plushie_adventure"),
        200, List.of("plushie_bed", "plushie_bookcase", "plushie_collector", "plushie_display_desk_1", "plushie_display_desk_2", "plushie_picnic"),
        300, List.of("treasure_talk", "plushie_hot_spring"));

    @Test void everyDecorationIsSoldAtItsPriceWithAPictureAndPrefab(@TempDir Path data) throws Exception {
        var services = new EterniaServices(new InMemoryStore());
        GameplayContent.load(services, data);
        UUID player = UUID.randomUUID();
        services.welcomePlayer(player, "Mira");
        services.premium().creditLocalExample(player, 5000, "local-playground:plushie-props");
        for (var entry : PRICES.entrySet()) for (String id : entry.getValue()) {
            var item = services.premium().listed().stream().filter(i -> i.id().equals("eternia:store/" + id)).findFirst().orElseThrow(() -> new AssertionError(id));
            assertEquals(entry.getKey().longValue(), item.price(), id);
            assertFalse(item.description().contains("-"), id);
            services.premium().purchase(player, item.id(), item.revision(), item.price(), id);
            assertTrue(services.ownership().owns(Owner.player(player), "eternia:prop/" + id), id);
            assertNotNull(getClass().getResource("/Common/UI/Custom/EterniaMod/Catalog/prop/" + id + "/icon.png"), id);
            assertNotNull(getClass().getResource("/Common/EterniaMod/Catalog/prop/" + id + "/screenshot.png"), id);
            var prop = prop(id);
            assertNotNull(getClass().getResource("/Server/Prefabs/" + prop.getPrefabPath()), id);
            assertEquals(id.equals("plushie_hot_spring"), prop.isSunken(), id);
        }
        assertEquals(5000 - 11 * 100 - 6 * 200 - 2 * 300, services.premium().balance(player).available());
        assertTrue(prop("plushie_hot_spring").withPresentation("Pool", "prop").isSunken());
    }
    private PropDefinition prop(String id) throws Exception {
        try (var in = new InputStreamReader(getClass().getResourceAsStream("/Server/EterniaMod/Props/" + id + ".json"), StandardCharsets.UTF_8)) {
            return new Gson().fromJson(in, PropDefinition.class);
        }
    }
}
