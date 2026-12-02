package com.hexvane.eterniamod.collections;

import com.hypixel.hytale.protocol.ModelAttachment;
import com.hypixel.hytale.protocol.PlayerSkin;
import com.hypixel.hytale.server.core.cosmetics.*;
import java.util.*;

/** Builds the visible native skin layers for a model which uses custom mesh attachments. */
final class WardrobeAvatar {
    private WardrobeAvatar() {}

    static void dress(com.hypixel.hytale.protocol.Model packet, PlayerSkin s, UUID wearer) {
        var registry = CosmeticsModule.get().getRegistry();
        var body = layer(registry.getBodyCharacteristics(), s.bodyCharacteristic, null);
        if (body == null) throw new IllegalArgumentException("No body for the wardrobe model");
        packet.assetId = "Eternia_Wardrobe_" + wearer;
        packet.path = body.model;
        packet.texture = body.texture;
        packet.gradientSet = body.gradientSet;
        packet.gradientId = body.gradientId;

        var parts = new ArrayList<ModelAttachment>();
        add(parts,registry.getFaces(),s.face,body.gradientId);
        add(parts,registry.getMouths(),s.mouth,body.gradientId);
        add(parts,registry.getEars(),s.ears,body.gradientId);
        add(parts,registry.getEyes(),s.eyes,null);
        add(parts,registry.getEyebrows(),s.eyebrows,null);
        add(parts,registry.getFacialHairs(),s.facialHair,null);
        add(parts,registry.getSkinFeatures(),s.skinFeature,null);
        add(parts,registry.getUnderwear(),s.underwear,null);
        add(parts,registry.getPants(),s.pants,null);
        add(parts,registry.getOverpants(),s.overpants,null);
        add(parts,registry.getUndertops(),s.undertop,null);
        add(parts,registry.getOvertops(),s.overtop,null);
        add(parts,registry.getShoes(),s.shoes,null);
        add(parts,registry.getGloves(),s.gloves,null);
        add(parts,registry.getCapes(),s.cape,null);
        String hair=s.haircut;
        if(s.headAccessory!=null && hair!=null){
            var hat=registry.getHeadAccessories().get(s.headAccessory.split("\\.",2)[0]);
            var hairId=hair.split("\\.",-1);
            var style=registry.getHaircuts().get(hairId[0]);
            if(hat!=null && hat.getHeadAccessoryType()==PlayerSkinPart.HeadAccessoryType.FullyCovering)hair=null;
            else if(hat!=null && hat.getHeadAccessoryType()==PlayerSkinPart.HeadAccessoryType.HalfCovering && style!=null && style.doesRequireGenericHaircut() && hairId.length>1)
                hair="Generic"+style.getHairType()+"."+hairId[1];
        }
        add(parts,registry.getHaircuts(),hair,null);
        add(parts,registry.getHeadAccessories(),s.headAccessory,null);
        add(parts,registry.getEarAccessories(),s.earAccessory,null);
        add(parts,registry.getFaceAccessories(),s.faceAccessory,null);
        // The base Player asset already carries mannequin eyes, face, ears, mouth and brows.
        // Its defaults must be replaced, or a player gets both faces drawn in the same place.
        packet.attachments=parts.toArray(ModelAttachment[]::new);
    }

    private static void add(List<ModelAttachment> parts,Map<String,PlayerSkinPart> defs,String id,String tint){
        var mesh=layer(defs,id,tint);
        if(mesh!=null)parts.add(mesh);
    }
    private static ModelAttachment layer(Map<String,PlayerSkinPart> defs,String id,String tint){
        if(id==null || id.isBlank())return null;
        String[] tokens=id.split("\\.",-1);
        var part=defs.get(tokens[0]);
        if(part==null)return null;
        String shade=tokens.length>1?tokens[1]:tint;
        var variants=part.getVariants();
        var variant=variants==null||tokens.length<3?null:variants.get(tokens[2]);
        String model=variant==null?part.getModel():variant.getModel();
        if(model==null)return null;
        var textures=variant==null?part.getTextures():variant.getTextures();
        var color=shade==null||textures==null?null:textures.get(shade);
        String texture=color==null?(variant==null?part.getGreyscaleTexture():variant.getGreyscaleTexture()):color.getTexture();
        return texture==null?null:new ModelAttachment(model,texture,color==null?part.getGradientSet():null,color==null?shade:null);
    }
}
