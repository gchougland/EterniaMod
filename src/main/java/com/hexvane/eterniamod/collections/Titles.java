package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hypixel.hytale.server.core.Message;

/**
 * Player text for titles lives in {@code eternia_titles.lang}, keyed by the part of the content id after
 * {@code eternia:title/}: {@code <slug>.name} matches the definition's name and {@code <slug>.description}
 * says how the title is earned. The nameplate itself still uses the definition's {@code assetId}.
 */
public final class Titles {
    public static final String PREFIX = "eternia:title/";
    public static final String LANG = "eternia_titles";
    /** Longest suffix or prefix text, so a Collection card and a nameplate both stay readable. */
    public static final int MAX_TEXT = 24;

    private Titles() {}

    public static boolean isTitle(CollectionService.Kind kind) {
        return kind == CollectionService.Kind.PREFIX_TITLE || kind == CollectionService.Kind.SUFFIX_TITLE;
    }

    public static boolean hasFounderBadge(String titleId) {
        return "eternia:title/rank_founder".equals(titleId);
    }

    /** The lang key stem for a title id, or null when the id is not a title. */
    public static String slug(String contentId) {
        if (contentId == null || !contentId.startsWith(PREFIX)) return null;
        String slug = contentId.substring(PREFIX.length());
        return slug.matches("[a-z0-9_]+") ? slug : null;
    }

    public static String descriptionKey(String contentId) {
        String slug = slug(contentId);
        return slug == null ? null : LANG + "." + slug + ".description";
    }

    /** An existing item from the creature's faction or habitat, shown beside its title. */
    public static String collectionIcon(String contentId) {
        return switch (slug(contentId)) {
            case "trork_slayer", "chieftain_breaker", "of_the_trork_warband" -> "Weapon_Axe_Stone_Trork";
            case "goblin_bane", "of_the_scrap_heap", "gobliterators_end", "thief_catcher" -> "Deco_Goblin_Plush";
            case "kweebec_friend", "of_the_kweebec_grove" -> "Deco_Kweebec_Plush";
            case "windwalker", "feran_tracker" -> "Deco_Bone_Skulls_Feran";
            case "outlander_hunter", "cultbreaker" -> "Furniture_Outlander_Banner";
            case "bonebreaker", "gravewarden", "pirates_bane", "ghoulhunter", "of_the_shadow_vigil" -> "Deco_Bone_Skulls";
            case "scarak_hunter", "broodbreaker" -> "Deco_Scarak_Cocoon";
            case "voidwarden" -> "Ingredient_Void_Essence";
            case "dragonslayer", "crocodile_wrangler" -> "Ingredient_Hide_Scaled";
            case "feastbreaker" -> "Lore_Note_Goblin_Feastmaster_Menu";
            case "of_the_wolf_pack", "bearwrestler", "sabertooth_stalker", "slothians_friend" -> "Ingredient_Voidtaken_Grizzly_Hide";
            case "of_the_yeti_peaks" -> "Ingredient_Ice_Essence";
            case "spiderbane" -> "Deco_SpiderWeb";
            case "of_the_emberwulf" -> "Ingredient_Crystal_Red";
            case "golem_breaker" -> "Ingredient_Crystal_Blue";
            case "chicken_whisperer" -> "Ingredient_Feathers_Light";
            case null, default -> null;
        };
    }

    /** How the title is earned, for a card detail or a store line; empty for anything that is not a title. */
    public static Message description(String contentId) {
        String key = descriptionKey(contentId);
        return key == null ? Message.raw("") : Message.translation(key);
    }
}
