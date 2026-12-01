package com.hexvane.eterniamod.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CollectionCategoriesTest {
    @Test void serviceEntitlementsAreHiddenAndHousingTypesStaySeparate(){
        for(String category:new String[]{"houses","decorations","modules","materials","upgrades"})assertFalse(CollectionCategories.matches(category,"eternia:service/mailbox",null));
        assertTrue(CollectionCategories.matches("houses","eternia:house/founders_hall",null));
        assertFalse(CollectionCategories.matches("decorations","eternia:house/founders_hall",null));
        assertTrue(CollectionCategories.matches("decorations","eternia:addition/porch",null));
        assertTrue(CollectionCategories.matches("decorations","eternia:prop/aqua_lamp",null));
        assertFalse(CollectionCategories.matches("houses","eternia:wearable/prowl_shirt",null));
        assertTrue(CollectionCategories.matches("materials","eternia:palette/stone",null));
        assertTrue(CollectionCategories.matches("upgrades","eternia:guild_voucher/large",null));
    }

    @Test void mineAndCropModulesAreSeparateFromFurniture() throws Exception {
        var gson = new com.google.gson.Gson();
        for (String id : java.util.List.of("station_miner", "station_farmer", "aqua_lamp")) {
            var path = java.nio.file.Path.of("src/main/resources/Server/EterniaMod/Props", id + ".json");
            var def = gson.fromJson(java.nio.file.Files.readString(path), com.hexvane.eterniamod.prop.PropDefinition.class);
            boolean station = !id.equals("aqua_lamp");
            assertEquals(station, CollectionCategories.matches("modules", "eternia:prop/" + id, def), id);
            assertEquals(!station, CollectionCategories.matches("decorations", "eternia:prop/" + id, def), id);
        }
    }
}
