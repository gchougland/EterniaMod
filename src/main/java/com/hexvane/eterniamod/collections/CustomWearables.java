package com.hexvane.eterniamod.collections;

import com.hypixel.hytale.component.*;
import com.hypixel.hytale.protocol.ModelAttachment;
import com.hypixel.hytale.protocol.PlayerSkin;
import com.hypixel.hytale.server.core.modules.entity.player.PlayerSkinComponent;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

/** Wardrobe meshes ride the player model. Inventory and equipment updates are entirely native. */
public final class CustomWearables {
    static final String ITEM="Eternia_Prowl_Shirt";
    private record Part(String mesh, String texture, List<String> covered) {
        ModelAttachment attachment(){return new ModelAttachment(mesh+".blockymodel",texture,null,null);}
    }
    private static Part part(String name,String... covered){
        String path="Items/Cosmetics/Eternia/"+name;
        return new Part(path,name.equals("Prowl_Shirt")?"NPC/Eternia/Prowl/prowl_hytale.png":path+".png",List.of(covered));
    }
    private static final Map<String,Part> PARTS=Map.of(
        ITEM,part("Prowl_Shirt","undertop","overtop"),
        "Eternia_Eclipse_Doublet",part("Eclipse_Doublet","undertop","overtop"),
        "Eternia_Eclipse_Court_Trousers",part("Eclipse_Court_Trousers","pants","overpants"),
        "Eternia_Dawnfire_Diadem",part("Dawnfire_Diadem","head_accessory"),
        "Eternia_Starweaver_Hat",part("Starweaver_Hat","head_accessory"),
        "Eternia_Founders_Crown",part("Founders_Crown","head_accessory"),
        "Eternia_Founders_Cape",part("Founders_Cape","cape"),
        // The hood is up, so hair, earrings and hats from the character creator would poke through it.
        "Eternia_Wanderers_Cape",part("Wanderers_Cape","cape","haircut","ear_accessory","head_accessory"));
    /** Worn hoods. The game refuses a look with no ears, so they stay in the look and are only left undrawn. */
    private static final java.util.Set<String> HOODS=java.util.Set.of("Eternia_Wanderers_Cape");
    public static com.hypixel.hytale.protocol.Model preview(List<String> assets){
        if(assets.isEmpty() || !assets.stream().allMatch(CustomWearables::custom))return null;
        var asset=com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset.getAssetMap().getAsset("Player");
        if(asset==null)return null;
        var packet=attach(Model.createUnitScaleModel(asset).toPacket(),assets);
        if(hidesEars(assets))packet.attachments=Arrays.stream(packet.attachments).filter(a->a.model==null || !a.model.contains("/Ears/")).toArray(ModelAttachment[]::new);
        return packet;
    }

    static boolean hidesEars(Collection<String> assets){return assets.stream().anyMatch(HOODS::contains);}
    static boolean custom(String id){return PARTS.containsKey(id);}
    static List<String> covered(String id){return custom(id)?PARTS.get(id).covered():List.of();}
    static List<String> selected(Collection<String> assets){return assets.stream().filter(CustomWearables::custom).distinct().sorted().toList();}

    static com.hypixel.hytale.protocol.Model attach(com.hypixel.hytale.protocol.Model base,List<String> assets){
        var packet=new com.hypixel.hytale.protocol.Model(base);
        int old=base.attachments==null?0:base.attachments.length;
        packet.attachments=old==0?new ModelAttachment[assets.size()]:Arrays.copyOf(base.attachments,old+assets.size());
        for(int i=0;i<assets.size();i++)packet.attachments[old+i]=PARTS.get(assets.get(i)).attachment();
        return packet;
    }

    private static final class Dressed extends Model {
        final Model base;
        final List<String> assets;
        final com.hypixel.hytale.protocol.Model packet;
        final PlayerSkin skin;
        Dressed(Model base,List<String> assets,PlayerSkin skin,UUID wearer){
            super(base);this.base=base;this.assets=List.copyOf(assets);this.skin=new PlayerSkin(skin);
            var avatar=new com.hypixel.hytale.protocol.Model(base.toPacket());
            var drawn=new PlayerSkin(skin);
            if(hidesEars(assets))drawn.ears=null;
            WardrobeAvatar.dress(avatar,drawn,wearer);
            packet=attach(avatar,assets);
        }
        @Override public String getModelAssetId(){return packet.assetId;}
        @Override public com.hypixel.hytale.protocol.Model toPacket(){return packet;}
    }
    static void apply(Ref<EntityStore> ref,Store<EntityStore> store,List<String> assets,UUID wearer,PlayerSkin visibleSkin){
        var type=ModelComponent.getComponentType();
        var component=store.getComponent(ref,type);
        if(component==null)return;
        var base=component.getModel();
        var appearance=store.getComponent(ref,PlayerSkinComponent.getComponentType());
        if(!assets.isEmpty() && visibleSkin==null)return;
        if(base instanceof Dressed current){
            if(current.assets.equals(assets) && current.skin.equals(visibleSkin))return;
            base=current.base;
        }else if(assets.isEmpty() || !"Characters/Player.blockymodel".equals(base.getModel()))return;
        store.putComponent(ref,type,new ModelComponent(assets.isEmpty()?base:new Dressed(base,assets,visibleSkin,wearer)));
        if(assets.isEmpty() && appearance!=null)appearance.setNetworkOutdated();
    }
    static void departed(Holder<EntityStore> holder){
        var type=ModelComponent.getComponentType();var component=holder.getComponent(type);
        if(component!=null && component.getModel() instanceof Dressed current)
            holder.putComponent(type,new ModelComponent(current.base));
    }
}
