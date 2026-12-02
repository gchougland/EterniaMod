package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.domain.CollectionService;
import com.hypixel.hytale.protocol.PlayerSkin;
import com.hypixel.hytale.server.core.modules.entity.player.PlayerSkinComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class SkinComposerTest {
    @TempDir Path data;
    @Test void leavingWorldRestoresOnlyAnActiveWardrobeOverride() {
        var original = new PlayerSkin();
        original.overtop = "OriginalJacket";
        var appearance = new CollectionRuntime.Appearance(original, null);
        var updated = new PlayerSkin(original);
        updated.overtop = "NewJacket";
        var current = new PlayerSkinComponent(updated);
        appearance.lastApplied = new PlayerSkin(original);
        assertNull(appearance.restoreSkin(current));
        assertNull(appearance.restoreSkin(new PlayerSkinComponent(original)));

        appearance.lastApplied.overtop = "WardrobeJacket";
        assertNull(appearance.restoreSkin(current));
        assertNull(appearance.restoreSkin(null));
        var restored = appearance.restoreSkin(new PlayerSkinComponent(new PlayerSkin(appearance.lastApplied)));
        assertEquals(original, restored.getPlayerSkin());
        assertNotSame(original, restored.getPlayerSkin());
    }
    @Test void wearableChangesOnlyItsSlotAndNeverMutatesOriginal() {
        var original=new PlayerSkin();original.face="OriginalFace";original.haircut="OriginalHair.Blue";original.overtop="OriginalJacket.Red";
        var wearable=new CollectionService.Definition("eternia:wearable/test","Test",CollectionService.Kind.WEARABLE,"overtop","PuffyJacket.Turquoise");
        var changed=SkinComposer.compose(original,Map.of(),Map.of("overtop",wearable));
        assertEquals("PuffyJacket.Turquoise",changed.overtop);assertEquals("OriginalJacket.Red",original.overtop);
        assertEquals(original.face,changed.face);assertEquals(original.haircut,changed.haircut);
        assertEquals(original,SkinComposer.compose(original,Map.of(),Map.of()));
    }
    /** With nothing equipped, a full character skin must come back unchanged, or every player's own clothes would be rewritten. */
    @Test void nothingEquippedKeepsEveryPartOfAFullSkin() throws IllegalAccessException {
        var original=new PlayerSkin();int filled=0;
        for(var field:PlayerSkin.class.getFields())if(field.getType()==String.class&&!java.lang.reflect.Modifier.isStatic(field.getModifiers())){field.set(original,"Part"+filled+".Tex.Var");filled++;}
        assertTrue(filled>=20,"every skin part should be filled, found "+filled);
        var composed=SkinComposer.compose(original,Map.of(),Map.of());
        assertEquals(original,composed);
        for(var field:PlayerSkin.class.getFields())if(field.getType()==String.class&&!java.lang.reflect.Modifier.isStatic(field.getModifiers()))assertEquals(field.get(original),field.get(composed),field.getName());
    }
    @Test void shippedJacketNamesTheVariantItsSkinPartRequires() throws java.io.IOException {
        // PuffyJacket has style variants, so the native skin check refuses an id without one.
        assertEquals("PuffyJacket.Turquoise.Default",SkinComposer.outfit(data,"citadel_traveler").get("overtop"));
        try(var stream=SkinComposer.class.getClassLoader().getResourceAsStream("Server/EterniaMod/Collections/citadel_jacket.json")){
            assertEquals("PuffyJacket.Turquoise.Default",com.google.gson.JsonParser.parseString(new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject().get("assetId").getAsString());
        }
    }
    @Test void shippedOutfitPreservesIdentityAndRejectsUnsafeAssetReferences() {
        var original=new PlayerSkin();original.face="OriginalFace";original.eyes="OriginalEyes.Green";original.cape="OriginalCape.Red";
        var changed=SkinComposer.compose(original,SkinComposer.outfit(data,"citadel_traveler"),Map.of());
        assertEquals(original.face,changed.face);assertEquals(original.eyes,changed.eyes);assertNull(changed.cape);assertNotNull(original.cape);
        assertThrows(IllegalArgumentException.class,()->SkinComposer.outfit(data,"../escape"));
        assertThrows(IllegalArgumentException.class,()->SkinComposer.compose(original,Map.of("unknown","Some.Part"),Map.of()));
    }
}
