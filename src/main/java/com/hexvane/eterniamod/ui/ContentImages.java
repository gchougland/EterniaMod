package com.hexvane.eterniamod.ui;

import com.hypixel.hytale.server.core.ui.*;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;

/** Native images are shipped in the asset pack; UI pages never fetch remote URLs. */
public final class ContentImages {
    private ContentImages() {}
    private static String catalogBase(String content) {
        if(content==null||!content.matches("eternia:[a-z0-9_-]+(?:/[a-z0-9_-]+)*"))return null;
        String relative=content.substring(8);
        if(relative.startsWith("addition/"))relative="prop/"+relative.substring(9);
        return "EterniaMod/Catalog/"+relative+"/";
    }
    /** A full-size store preview is loaded by AssetImage only when the item is selected. */
    public static String previewAsset(String content) {
        String base=catalogBase(content);
        if(base==null)return null;
        String asset=base+"screenshot.png";
        return ContentImages.class.getClassLoader().getResource("Common/"+asset)==null ? null : asset;
    }
    public static String path(String content,boolean screenshot) {
        String base=catalogBase(content);
        if(base==null)return "EterniaMod/Icons/collection.png";
        // Older authored packs can still supply their preview as a UI texture.
        if(screenshot&&exists(base+"screenshot.png"))return base+"screenshot.png";
        if(exists(base+"icon.png"))return base+"icon.png";
        if(content.equals("eternia:prop/guild_waygate"))return "EterniaMod/Icons/worlds.png";
        if(content.equals(com.hexvane.eterniamod.domain.RankRewards.HOUSE_HEX))return "EterniaMod/Icons/voucherHouse.png";
        if(content.equals(com.hexvane.eterniamod.domain.RankRewards.PRODUCTION_HEX))return "EterniaMod/Icons/voucherProduction.png";
        if(content.equals(com.hexvane.eterniamod.domain.RankRewards.PLOT)||content.equals(com.hexvane.eterniamod.domain.RankRewards.GUILD_PLOT))return "EterniaMod/Icons/plot.png";
        String kind=content.substring(8).split("/",2)[0];
        return "EterniaMod/Icons/"+switch(kind){
            case "house" -> "housing";
            case "prop" -> "furnishing";
            case "addition" -> "addition";
            case "plot" -> "plot";
            case "palette" -> "palette";
            case "path" -> "path";
            case "move","plot_move_credit" -> "move";
            case "season","season_paid" -> "season";
            case "wearable","outfit" -> "wardrobe";
            case "voucher","guild_voucher" -> "charter";
            case "title" -> "title";
            case "pet" -> "pet";
            case "convenience" -> "worlds";
            case "currency","crowns" -> "crown";
            case "coins" -> "coins";
            default -> "collection";
        }+".png";
    }
    private static boolean exists(String path){return ContentImages.class.getClassLoader().getResource("Common/UI/Custom/"+path)!=null;}
    public static void show(UICommandBuilder c,String selector,String id,boolean screenshot){c.set(selector+".Visible",id!=null&&!id.isBlank());if(id!=null&&!id.isBlank())c.setObject(selector+".Background",new PatchStyle(Value.of(path(id,screenshot))));}
    public static void shopPreview(UICommandBuilder c,String content,boolean model) {
        String previewAsset=model ? null : previewAsset(content);
        c.set("#SelectedPreview.Visible",previewAsset!=null);
        if(previewAsset!=null)c.set("#SelectedPreview.AssetPath",previewAsset);
        boolean fallback=!model && previewAsset==null;
        c.set("#SelectedImage.Visible",fallback);
        if(fallback){
            String image=path(content,true);
            boolean wide=image.endsWith("screenshot.png");
            c.setObject("#SelectedImage.Background",new PatchStyle(Value.of(image)));
            c.setObject("#SelectedImage.Anchor",UiAnchors.size(wide?560:320,wide?350:320));
        }
    }
    /** Prefer the game's actual item icon for stacks, and authored catalog images for collection content. */
    public static void row(UICommandBuilder c,String selector,String id){
        if(id!=null && id.startsWith("eternia:path/")) {
            var service=com.hexvane.eterniamod.customization.CustomizationBootstrap.service();
            if(service!=null) {
                String style=id.substring("eternia:path/".length());
                for(var path:service.catalog().paths()) if(path.id().equals(style)) { id=path.blockId(); break; }
            }
        }
        if(id!=null && id.startsWith("eternia:prop/qa_")) {
            String shortcut = switch(id.substring("eternia:prop/".length())) {
                case "qa_crown_kiosk" -> "Eternia_QA_Crown_Kiosk";
                case "qa_guild_board" -> "Eternia_QA_Guild_Board";
                case "qa_guild_treasury" -> "Eternia_QA_Guild_Treasury";
                case "qa_mailbox" -> "Eternia_QA_Mailbox";
                case "qa_market_stall" -> "Eternia_QA_Market_Stall";
                case "qa_production_ledger" -> "Eternia_QA_Production_Ledger";
                case "qa_season_board" -> "Eternia_QA_Season_Board";
                default -> null;
            };
            if(shortcut!=null) id=shortcut;
        }
        if(id!=null && id.startsWith("eternia:palette/")) {
            var service=com.hexvane.eterniamod.customization.CustomizationBootstrap.service();
            if(service!=null) {
                String style=id.substring("eternia:palette/".length());
                for(var palette:service.catalog().palettes()) if(palette.id().equals(style)) {
                    id=palette.blocks().values().stream().sorted().findFirst().orElse(id);
                    break;
                }
            }
        }
        boolean item=id!=null&&!id.isBlank()&&!id.startsWith("eternia:")&&com.hypixel.hytale.server.core.asset.type.item.config.Item.getAssetMap().getAsset(id)!=null;
        show(c,selector+" #RowImage",item?"":id,false);c.set(selector+" #RowItem.Visible",item);
        if(item)c.set(selector+" #RowItem.ItemId",id);
    }
}
