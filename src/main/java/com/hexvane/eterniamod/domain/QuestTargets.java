package com.hexvane.eterniamod.domain;

import java.util.*;

/** Shared native target families used by the activity adapter and quest filters. */
public final class QuestTargets {
    private QuestTargets(){}
    public static boolean matches(Set<String> selectors,String id){return selectors.isEmpty()||selectors.stream().anyMatch(s->matches(s,id));}
    /**
     * What counts for a quest. One that asks for any kind of skeleton takes every kind: released targets cannot be
     * edited (SeasonService.register), so npc:Skeleton_Archer in a published season is widened here instead.
     */
    public static boolean countsForQuest(Set<String> selectors,String id){
        return matches(selectors,id)||skeleton(normal(id))&&selectors.stream().anyMatch(s->s.toLowerCase(Locale.ROOT).startsWith("npc:skeleton"));
    }
    public static boolean matches(String selector,String id){
        if(selector.equals(id))return true;
        String target=normal(id);
        if(selector.startsWith("ore:")){String base="ore_"+selector.substring(4);return ore(target)&&(target.equals(base)||target.startsWith(base+"_"));}
        if(selector.startsWith("crop:")){String base="plant_crop_"+selector.substring(5)+"_";return target.startsWith(base)||selector.equals("crop:wheat")&&target.startsWith("eternia_trial_wheat");}
        if(selector.startsWith("npc:")){String base=selector.substring(4).toLowerCase(Locale.ROOT);return base.equals("skeleton")?skeleton(target):target.equals(base)||target.startsWith(base+"_");}
        return switch(selector){
            case "group:trorks" -> target.startsWith("trork_");
            case "group:undead" -> skeleton(target)||target.equals("ghoul")||target.startsWith("zombie");
            case "group:enemies" -> matches("group:undead",id)||target.startsWith("trork_")||target.startsWith("goblin_")||target.startsWith("outlander_");
            case "group:ores" -> ore(target);
            case "crop:wheat" -> target.startsWith("plant_crop_wheat_")||target.startsWith("eternia_trial_wheat");
            case "crop:corn" -> target.startsWith("plant_crop_corn_");
            case "group:crops" -> target.startsWith("plant_crop_")||target.startsWith("eternia_trial_wheat");
            default -> false;
        };
    }
    private static String normal(String id){return id.toLowerCase(Locale.ROOT).replaceFirst("^\\*+","");}
    /** The game's own Skeleton group (*Skeleton*: dungeon and horse skeletons too), and the raised ones it shows as skeletons. */
    private static boolean skeleton(String target){return target.contains("skeleton")||target.startsWith("risen_");}
    /** The cracked rock around a vein (Ore_Iron_Basalt_Cracked, shown as Cracked Basalt) is named like ore but holds none. */
    private static boolean ore(String target){return target.startsWith("ore_")&&!target.endsWith("_cracked");}
    public static String distinctTarget(SeasonService.ActivityKind kind,String id){
        if(kind!=SeasonService.ActivityKind.HARVEST)return id;
        String normalized=id.toLowerCase(Locale.ROOT).replaceFirst("^\\*+","");
        if(normalized.startsWith("eternia_trial_wheat"))return "plant_crop_wheat_block";
        int block=normalized.indexOf("_block");return block<0?normalized:normalized.substring(0,block+6);
    }
    public static Long defaultXp(SeasonService.ActivityKind kind,String target){return switch(kind){
        case KILL -> matches("group:enemies",target)?100L:null;
        case MINE -> matches("group:ores",target)?40L:null;
        case HARVEST -> matches("group:crops",target)?30L:null;
        default -> null;
    };}
}
