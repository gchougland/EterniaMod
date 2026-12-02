package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hexvane.eterniamod.domain.OwnershipService;
import java.util.List;
import java.util.Locale;

final class GrantCatalog {
    private GrantCatalog() {}

    record Entry(String contentId, String name, OwnershipService.Kind kind, String category) {}

    static String tab(CollectionService.Kind kind) {
        return switch (kind) {
            case PET -> "Pets";
            case MOUNT -> "Mounts";
            case WEARABLE -> "Wardrobe";
            case OUTFIT -> "Outfits";
            case PREFIX_TITLE, SUFFIX_TITLE -> "Titles";
        };
    }

    static List<Entry> matches(List<Entry> catalog, String category, String search) {
        String query = search.strip().toLowerCase(Locale.ROOT);
        return catalog.stream().filter(it -> category.equals("All") || category.equals(it.category()))
            .filter(it -> it.name().toLowerCase(Locale.ROOT).contains(query) || it.contentId().toLowerCase(Locale.ROOT).contains(query)).toList();
    }
}
