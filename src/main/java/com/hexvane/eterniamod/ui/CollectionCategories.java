package com.hexvane.eterniamod.ui;

/** Internal service grants never appear as collectible items. */
public final class CollectionCategories {
    private CollectionCategories() {}
    public static boolean matches(String category,String id, com.hexvane.eterniamod.prop.PropDefinition prop) {
        if(id.startsWith("eternia:service/"))return false;
        return switch(category){
            case "", "houses" -> id.startsWith("eternia:house/");
            case "modules" -> prop != null && com.hexvane.eterniamod.placement.HexPlacement.isGenerator(prop);
            case "decorations" -> id.startsWith("eternia:addition/") || id.startsWith("eternia:prop/") && (prop == null || !com.hexvane.eterniamod.placement.HexPlacement.isGenerator(prop));
            case "materials" -> id.startsWith("eternia:palette/")||id.startsWith("eternia:path/");
            case "upgrades" -> id.startsWith("eternia:plot/")||id.startsWith("eternia:plot_move_credit")||id.startsWith("eternia:convenience/")||id.startsWith("eternia:guild_voucher/")||id.startsWith("eternia:season_paid/");
            default -> false;
        };
    }
}
