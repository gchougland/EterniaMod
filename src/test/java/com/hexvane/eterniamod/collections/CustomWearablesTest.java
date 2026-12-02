package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hypixel.hytale.protocol.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CustomWearablesTest {
    @Test void shirtChangesOnlyTheDisplayedChestAndDoesNotMutateArmorSource(){
        var equipment=new EquipmentUpdate();String[] original={"Helmet","Chest","Hands","Legs"};
        equipment.armorIds=original;equipment.rightHandItemId="Pickaxe";equipment.leftHandItemId="Shield";
        CustomWearables.project(equipment,Map.of(ItemArmorSlot.Chest,CustomWearables.ITEM));
        assertNotSame(original,equipment.armorIds);
        for(var slot:ItemArmorSlot.values())assertEquals(slot==ItemArmorSlot.Chest?CustomWearables.ITEM:original[slot.ordinal()],equipment.armorIds[slot.ordinal()]);
        assertEquals("Chest",original[ItemArmorSlot.Chest.ordinal()]);
        assertEquals("Pickaxe",equipment.rightHandItemId);assertEquals("Shield",equipment.leftHandItemId);
        CustomWearables.project(equipment,Map.of(ItemArmorSlot.Chest,CustomWearables.ITEM));assertEquals(CustomWearables.ITEM,equipment.armorIds[ItemArmorSlot.Chest.ordinal()]);
    }
    @Test void newWardrobeLayersCanBeMixedAndHatsReplaced(){
        var names=java.util.List.of("Eternia_Eclipse_Doublet","Eternia_Dawnfire_Diadem","Eternia_Eclipse_Court_Trousers");
        var slots=CustomWearables.equipment(names);
        var update=new EquipmentUpdate();update.armorIds=new String[]{"Helmet","Coat","Gloves","Boots"};
        CustomWearables.project(update,slots);assertEquals(3,slots.size());
        for(var e:slots.entrySet())assertEquals(e.getValue(),update.armorIds[e.getKey().ordinal()]);
        assertEquals("Eternia_Starweaver_Hat",CustomWearables.equipment(java.util.List.of("Eternia_Starweaver_Hat")).get(ItemArmorSlot.Head));
    }
    @Test void earnedCourtPiecesEquipTogetherAndSwitchHats(@org.junit.jupiter.api.io.TempDir java.nio.file.Path data){
        var services=new com.hexvane.eterniamod.domain.EterniaServices(new com.hexvane.eterniamod.persistence.InMemoryStore());
        com.hexvane.eterniamod.runtime.GameplayContent.load(services,data);
        var player=java.util.UUID.randomUUID();services.welcomePlayer(player,"CourtTester");
        for(String slug:java.util.List.of("eclipse_doublet","eclipse_court_trousers","dawnfire_diadem","starweaver_hat")){
            String id="eternia:wearable/"+slug;
            assertThrows(com.hexvane.eterniamod.domain.DomainException.class,()->services.collection().equip(player,id));
            services.ownership().grant(new com.hexvane.eterniamod.domain.OwnershipService.GrantRequest("court:"+slug,
                com.hexvane.eterniamod.domain.Owner.player(player),id,com.hexvane.eterniamod.domain.OwnershipService.Kind.UNLOCK,1,null));
            var selected=services.collection().equip(player,id);
            if(slug.equals("starweaver_hat"))assertEquals(Map.of("head_accessory",id,"pants","eternia:wearable/eclipse_court_trousers",
                "overtop","eternia:wearable/eclipse_doublet"),selected.wearables());
        }
    }
    @Test void customShirtKeepsAuthenticatedClothesAvailableForRestoration(){
        var skin=new PlayerSkin();skin.overtop="Jacket.Red";skin.undertop="Shirt.Blue";skin.face="Face";
        var shirt=new CollectionService.Definition("eternia:wearable/prowl_shirt","Prowl Shirt",CollectionService.Kind.WEARABLE,"overtop",CustomWearables.ITEM);
        assertEquals(skin,SkinComposer.compose(skin,Map.of(),Map.of("overtop",shirt)));
    }
}
