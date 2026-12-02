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
        var ref=store.addEntity(holder,AddReason.SPAWN);
        try{
            var pieces=CustomWearables.selected(List.of("Eternia_Eclipse_Doublet","Eternia_Dawnfire_Diadem","Eternia_Eclipse_Court_Trousers"));
            CustomWearables.apply(ref,store,pieces);
            var result=store.getComponent(ref,type);
            var original=base.toPacket().attachments;
            if(result.getModel().toPacket().attachments.length!=(original==null?0:original.length)+3)throw new AssertionError("Missing model attachments");
            CustomWearables.apply(ref,store,pieces);
            if(result!=store.getComponent(ref,type))throw new AssertionError("Reapplied unchanged wardrobe");
            CustomWearables.apply(ref,store,List.of());
            if(store.getComponent(ref,type).getModel()!=base)throw new AssertionError("Original model was not restored");
        }finally{store.removeEntity(ref,RemoveReason.REMOVE);}
    }
}
