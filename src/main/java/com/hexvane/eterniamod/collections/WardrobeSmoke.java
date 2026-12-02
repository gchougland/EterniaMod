package com.hexvane.eterniamod.collections;

import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;

/** Isolated local acceptance test with the installed player model and no inventory at all. */
public final class WardrobeSmoke {
    private WardrobeSmoke(){}
    public static void check(World world){
        var store=world.getEntityStore().getStore();var holder=EntityStore.REGISTRY.newHolder();
        var type=ModelComponent.getComponentType();
        var base=Model.createUnitScaleModel(ModelAsset.getAssetMap().getAsset("Player"));
        holder.addComponent(type,new ModelComponent(base));
        var skin=com.hypixel.hytale.server.core.cosmetics.CosmeticsModule.get().generateRandomSkin(new java.util.Random(35));
        var originalSkin=new com.hypixel.hytale.protocol.PlayerSkin(skin);
        skin.headAccessory=null;skin.pants=null;skin.overpants=null;skin.undertop=null;skin.overtop=null;
        holder.addComponent(com.hypixel.hytale.server.core.modules.entity.player.PlayerSkinComponent.getComponentType(),
            new com.hypixel.hytale.server.core.modules.entity.player.PlayerSkinComponent(originalSkin));
        var wearer=java.util.UUID.randomUUID();
        var ref=store.addEntity(holder,AddReason.SPAWN);
        try{
            var pieces=CustomWearables.selected(List.of("Eternia_Eclipse_Doublet","Eternia_Dawnfire_Diadem","Eternia_Eclipse_Court_Trousers"));
            CustomWearables.apply(ref,store,pieces,wearer,skin);
            var result=store.getComponent(ref,type);
            var packet=result.getModel().toPacket();
            if(packet.assetId.equals(base.toPacket().assetId) || packet.texture==null || packet.gradientId==null)
                throw new AssertionError("Wardrobe did not select a distinct model with body and skin tone");
            var paths=java.util.Arrays.stream(packet.attachments).map(a->a.model).toList();
            if(paths.size()<=3 || paths.stream().filter(p->p.startsWith("Items/Cosmetics/Eternia/")).count()!=3 ||
                paths.stream().filter(p->p.contains("/Eyes/")).count()!=1)throw new AssertionError("Missing wardrobe pieces or incorrect eye layers: "+paths);
            CustomWearables.apply(ref,store,pieces,wearer,skin);
            if(result!=store.getComponent(ref,type))throw new AssertionError("Reapplied unchanged wardrobe");
            if(!store.getComponent(ref,com.hypixel.hytale.server.core.modules.entity.player.PlayerSkinComponent.getComponentType()).getPlayerSkin().equals(originalSkin))
                throw new AssertionError("Wardrobe changed the underlying avatar");
            // Preserve the exact synthetic appearance sent by this fixture for an offline fitting.
            var layers=new java.util.ArrayList<java.util.Map<String,String>>();
            for(var mesh:packet.attachments){
                var layer=new java.util.TreeMap<String,String>();layer.put("Model",mesh.model);layer.put("Texture",mesh.texture);
                if(mesh.gradientSet!=null)layer.put("GradientSet",mesh.gradientSet);
                if(mesh.gradientId!=null)layer.put("GradientId",mesh.gradientId);
                layers.add(layer);
            }
            try{
                java.nio.file.Files.writeString(java.nio.file.Path.of("wardrobe-avatar-preview.json"),new com.google.gson.Gson().toJson(java.util.Map.of(
                    "Model",packet.path,"Texture",packet.texture,"GradientSet",packet.gradientSet,"GradientId",packet.gradientId,"DefaultAttachments",layers)));
            }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
            CustomWearables.apply(ref,store,List.of(),wearer,null);
            if(store.getComponent(ref,type).getModel()!=base)throw new AssertionError("Original model was not restored");
        }finally{store.removeEntity(ref,RemoveReason.REMOVE);}
    }
}
