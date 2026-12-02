package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.dependency.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.protocol.*;
import com.hypixel.hytale.server.core.inventory.*;
import com.hypixel.hytale.server.core.modules.entity.player.PlayerSettings;
import com.hypixel.hytale.server.core.modules.entity.tracker.EntityTrackerSystems;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

/** Cosmetic equipment projection only. Real inventory, armor and combat stats remain untouched. */
final class CustomWearables {
    private static ComponentType<EntityStore,Clothing> type;
    static final String ITEM="Eternia_Prowl_Shirt";
    static final class Clothing implements Component<EntityStore>{
        Map<ItemArmorSlot,String> items=Map.of(); boolean dirty=true;
        @Override public Component<EntityStore> clone(){var copy=new Clothing();copy.items=items;return copy;}
    }
    static void register(EterniaModPlugin plugin){
        type=plugin.getEntityStoreRegistry().registerComponent(Clothing.class,Clothing::new);
        plugin.getEntityStoreRegistry().registerSystem(new EntityTickingSystem<EntityStore>(){
            @Override public Query<EntityStore> getQuery(){return Query.and(type,EntityTrackerSystems.Visible.getComponentType());}
            @Override public SystemGroup<EntityStore> getGroup(){return EntityTrackerSystems.QUEUE_UPDATE_GROUP;}
            @Override public Set<Dependency<EntityStore>> getDependencies(){return Set.of(new SystemDependency<>(Order.AFTER,InventorySystems.SyncEquipmentSystem.class));}
            @Override public void tick(float dt,int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> commands){
                var ref=chunk.getReferenceTo(index);var clothing=chunk.getComponent(index,type);
                var visible=chunk.getComponent(index,EntityTrackerSystems.Visible.getComponentType());
                for(var viewer:visible.visibleTo.values()){
                    // Amend native changes in the same update batch, including new observers and held item changes.
                    var queued=viewer.updates.get(ref);var updates=queued==null?null:queued.toUpdatesArray();
                    if(!clothing.items.isEmpty()&&updates!=null)for(var update:updates)if(update instanceof EquipmentUpdate equipment)project(equipment,clothing.items);
                    if(clothing.dirty){
                        var equipment=InventoryUtils.createEquipmentUpdate(ref,store,store.getComponent(ref,PlayerSettings.getComponentType()),store.getComponent(ref,InventoryComponent.Armor.getComponentType()),store.getComponent(ref,InventoryComponent.Utility.getComponentType()));
                        if(!clothing.items.isEmpty())project(equipment,clothing.items);
                        viewer.queueUpdate(ref,equipment);
                    }
                }
                clothing.dirty=false;
                if(clothing.items.isEmpty())commands.removeComponent(ref,type);
            }
        });
    }
    private static final Map<String,ItemArmorSlot> SLOTS=Map.of(ITEM,ItemArmorSlot.Chest,
        "Eternia_Eclipse_Doublet",ItemArmorSlot.Chest,"Eternia_Dawnfire_Diadem",ItemArmorSlot.Head,
        "Eternia_Starweaver_Hat",ItemArmorSlot.Head,"Eternia_Eclipse_Court_Trousers",ItemArmorSlot.Legs);
    static boolean custom(String id){return SLOTS.containsKey(id);}
    static Map<ItemArmorSlot,String> equipment(Collection<String> assets){
        var result=new EnumMap<ItemArmorSlot,String>(ItemArmorSlot.class);
        for(String id:assets)if(custom(id))result.put(SLOTS.get(id),id);
        return Map.copyOf(result);
    }
    static void project(EquipmentUpdate equipment,Map<ItemArmorSlot,String> items){
        String[] armor=equipment.armorIds==null?new String[ItemArmorSlot.values().length]:Arrays.copyOf(equipment.armorIds,ItemArmorSlot.values().length);
        for(int i=0;i<armor.length;i++)if(armor[i]==null)armor[i]="";
        items.forEach((slot,id)->armor[slot.ordinal()]=id);equipment.armorIds=armor;
    }
    static void apply(Ref<EntityStore> ref,Store<EntityStore> store,Map<ItemArmorSlot,String> items){
        var clothing=store.getComponent(ref,type);
        if(clothing==null && !items.isEmpty()){var next=new Clothing();next.items=items;store.putComponent(ref,type,next);}
        else if(clothing!=null&&!clothing.items.equals(items)){clothing.items=items;clothing.dirty=true;}
    }
    static void departed(Holder<EntityStore> holder){holder.tryRemoveComponent(type);}
}
