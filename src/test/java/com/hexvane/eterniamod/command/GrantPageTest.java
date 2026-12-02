package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hexvane.eterniamod.domain.OwnershipService;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GrantPageTest {
    @Test void everyCollectionKindHasATab() {
        assertEquals(List.of("Titles", "Titles", "Outfits", "Wardrobe", "Pets", "Mounts"),
            java.util.Arrays.stream(CollectionService.Kind.values()).map(GrantCatalog::tab).toList());
    }

    @Test void searchesNamesAndIdsWithinTheSelectedTab() {
        var hat = new GrantCatalog.Entry("eternia:wearable/starweaver_hat", "Starweaver Hat", OwnershipService.Kind.UNLOCK, "Wardrobe");
        var pet = new GrantCatalog.Entry("eternia:pet/hatworm", "Top Hat Worm", OwnershipService.Kind.QUANTITY, "Pets");
        var items = List.of(hat, pet);
        assertEquals(items, GrantCatalog.matches(items, "All", " HAT "));
        assertEquals(List.of(hat), GrantCatalog.matches(items, "Wardrobe", "hat"));
        assertEquals(List.of(pet), GrantCatalog.matches(items, "Pets", "PET/HATWORM"));
        assertEquals(List.of(), GrantCatalog.matches(items, "Mounts", ""));
        assertEquals(items, GrantCatalog.matches(items, "All", ""));
    }
}
