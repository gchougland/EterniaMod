package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hypixel.hytale.protocol.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CustomWearablesTest {
    @Test void diademAttachesDirectlyToTheBaseHead() throws Exception {
        try(var model=getClass().getResourceAsStream("/Common/Items/Cosmetics/Eternia/Dawnfire_Diadem.blockymodel")){
            assertNotNull(model);
            var head=com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(model,java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("nodes").get(0).getAsJsonObject();
            assertEquals("Head",head.get("name").getAsString());
            var pivot=head.getAsJsonArray("children").get(0).getAsJsonObject();
            assertFalse(pivot.getAsJsonObject("shape").getAsJsonObject("settings").get("isPiece").getAsBoolean());
        }
    }
    @Test void wardrobeAddsThreeMeshesWithoutChangingTheSharedPlayerModel(){
        var base=new Model();
        var existing=new ModelAttachment("Other.blockymodel","Other.png",null,null);
        base.attachments=new ModelAttachment[]{existing};
        var pieces=CustomWearables.selected(java.util.List.of("Eternia_Dawnfire_Diadem","Eternia_Eclipse_Doublet","Eternia_Eclipse_Court_Trousers","Vanilla"));
        var packet=CustomWearables.attach(base,pieces);
        assertEquals(1,base.attachments.length);assertEquals(4,packet.attachments.length);
        assertEquals(existing,packet.attachments[0]);
        for(var attachment:java.util.Arrays.copyOfRange(packet.attachments,1,4)){
            assertNotNull(getClass().getResource("/Common/"+attachment.model));
            assertNotNull(getClass().getResource("/Common/"+attachment.texture));
        }
    }

    @Test void founderCapeAndCrownAttachTogetherAndHideTheirSlots(){
        var packet=CustomWearables.attach(new Model(),CustomWearables.selected(java.util.List.of("Eternia_Founders_Cape","Eternia_Founders_Crown")));
        assertEquals(2,packet.attachments.length);
        for(var attachment:packet.attachments){
            assertNotNull(getClass().getResource("/Common/"+attachment.model),attachment.model);
            assertNotNull(getClass().getResource("/Common/"+attachment.texture),attachment.texture);
        }
        assertEquals(java.util.List.of("cape"),CustomWearables.covered("Eternia_Founders_Cape"));
        assertEquals(java.util.List.of("head_accessory"),CustomWearables.covered("Eternia_Founders_Crown"));
    }

    @Test void theWanderersHoodHidesHairEarsAndHats(){
        var packet=CustomWearables.attach(new Model(),CustomWearables.selected(java.util.List.of("Eternia_Wanderers_Cape")));
        assertEquals(1,packet.attachments.length);
        assertNotNull(getClass().getResource("/Common/"+packet.attachments[0].model));
        assertNotNull(getClass().getResource("/Common/"+packet.attachments[0].texture));
        var skin=new PlayerSkin();
        skin.haircut="Morning.Brown";skin.ears="Default";skin.earAccessory="SimpleEarring.Gold";skin.headAccessory="Beanie.Red";skin.cape="Cape_Royal.Red";skin.eyebrows="Medium.Brown";
        var cape=new CollectionService.Definition("eternia:wearable/wanderers_cape","Wanderers Cape",CollectionService.Kind.WEARABLE,"cape","Eternia_Wanderers_Cape");
        var worn=SkinComposer.compose(skin,Map.of(),Map.of("cape",cape));
        assertNull(worn.haircut);assertNull(worn.earAccessory);assertNull(worn.headAccessory);assertNull(worn.cape);
        assertEquals("Default",worn.ears,"the game refuses a look with no ears, so the hood only leaves them undrawn");
        assertTrue(CustomWearables.hidesEars(java.util.List.of("Eternia_Wanderers_Cape")));
        assertFalse(CustomWearables.hidesEars(java.util.List.of("Eternia_Founders_Cape")));
        assertEquals("Medium.Brown",worn.eyebrows);
        assertEquals("Morning.Brown",skin.haircut,"the player's own look is left alone");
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
        var composed=SkinComposer.compose(skin,Map.of(),Map.of("overtop",shirt));
        assertNull(composed.overtop);assertNull(composed.undertop);assertEquals("Face",composed.face);
        assertEquals("Jacket.Red",skin.overtop);assertEquals("Shirt.Blue",skin.undertop);
        assertEquals(skin,SkinComposer.compose(skin,Map.of(),Map.of()));
    }
}
