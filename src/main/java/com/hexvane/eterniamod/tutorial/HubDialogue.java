package com.hexvane.eterniamod.tutorial;

import com.hexvane.eterniamod.domain.TutorialService;
import com.hexvane.eterniamod.setup.HubNpcIdentity;
import java.util.List;
import javax.annotation.Nullable;

/**
 * What each Hub NPC says, as keys into eternia_tutorial.lang (prowl's lines). A first meeting shows the opening
 * lines on a dialogue page; later visits show the returning line on the NPC's desk.
 */
public final class HubDialogue {
    private static final String LANG = "eternia_tutorial.";

    private HubDialogue() {}

    /** The tutorial key for an NPC identity, or null for one outside the tutorial. */
    @Nullable
    public static String npcKey(HubNpcIdentity identity) {
        return switch (identity) {
            case GREETER -> TutorialService.GUIDE;
            case HOUSING -> "housing";
            case GUILD -> "guild";
            case SHOP -> "shop";
            case STORE -> "store";
            case MINIGAME -> "minigame";
            case GATEHOUSE -> "gatehouse";
            case NEWS -> "news";
            case RULES -> "rules";
        };
    }

    public static String key(String npc, String line) { return LANG + "npc." + npc + "." + line; }

    public static String text(String key) { return LANG + key; }

    /**
     * The dialogue pages to show for a meeting, or an empty list when the NPC's desk should open straight away:
     * the opening lines on a first meeting, and the guide's farewell when the tutorial has just been finished.
     */
    public static List<String> pages(String npc, TutorialService.Meeting meeting) {
        if (meeting.finishedNow()) return List.of(key(npc, "returning1"), key(npc, "returning2"));
        if (!meeting.first()) return List.of();
        if (npc.equals("rules")) return List.of(key(npc, "opening"), key(npc, "opening2"));
        return List.of(key(npc, "opening"));
    }

    /** The Hub NPC behind a tutorial key, or null for an unknown key. */
    @Nullable
    public static HubNpcIdentity identity(String npc) {
        for (var identity : HubNpcIdentity.values()) if (npc.equals(npcKey(identity))) return identity;
        return null;
    }

    /** A short display name for the walkthrough panel and chat, such as "Bramble Hearthleaf". */
    public static String name(String npc) {
        var identity = identity(npc);
        return identity == null ? npc : identity.characterName();
    }

    public static String profession(String npc) {
        var identity = identity(npc);
        return identity == null ? "" : identity.profession();
    }

    /** An optional quest for a townsperson not met yet: a topic header, who to visit, what they cover and a picture. */
    public record OptionalQuest(String npc, String header, String detail, String item) {}

    /** The optional quests for the townspeople this player has not met yet, in walkthrough order. */
    public static List<OptionalQuest> optionalQuests(TutorialService.State state, List<String> route) {
        var out = new java.util.ArrayList<OptionalQuest>();
        for (String npc : route) {
            if (state.met().contains(npc)) continue;
            String[] about = switch (npc) {
                case "rules" -> new String[] {"Realm Rules", "Learn the rules of the realm.", "Deco_Book_Pile_Small"};
                case "housing" -> new String[] {"Housing", "Get your free plot of land and a house. Open Home and choose a green spot on the map.", "Furniture_Ancient_Bed"};
                case "gatehouse" -> new String[] {"Season Passes", "Pick up a Season Pass and earn rewards as you play.", "Furniture_Human_Ruins_Banner"};
                case "store" -> new String[] {"Crown Store", "See the outfits, pets and decorations in the Crown Store.", "Halloween_Basket_Straw"};
                case "shop" -> new String[] {"Player Market", "Buy from and sell to other players.", "Furniture_Ancient_Sack"};
                case "guild" -> new String[] {"Guild Building", "Find out how to start or join a guild.", "Furniture_Outlander_Banner"};
                case "news" -> new String[] {"Town news", "Find community news and updates.", "Deco_Scroll"};
                case "minigame" -> new String[] {"Minigames", "Hear about the games on the way.", "Deco_Halloween_Pumpkin_Lamp_Orange"};
                default -> new String[] {name(npc), "", ""};
            };
            String who = name(npc) + (profession(npc).isEmpty() ? "" : ", the " + profession(npc));
            out.add(new OptionalQuest(npc, about[0], "Visit " + who + " in the Hub. " + about[1], about[2]));
        }
        return List.copyOf(out);
    }

    /** The panel's line saying why a step's NPC is worth meeting. */
    public static String why(TutorialStep step) {
        return text(step.kind() == TutorialStep.Kind.RETURN_GUIDE ? "hud.why.return" : "hud.why." + step.npc());
    }
}
