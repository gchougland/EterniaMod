package com.hexvane.eterniamod.placement;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.hexvane.eterniamod.building.BuildingDefinition;
import com.hexvane.eterniamod.catalog.CatalogContentValidator;
import com.hexvane.eterniamod.hub.HubPlotFootprint;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.PrefabRotation;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdditionPlacementTest {
    private static final String HOUSE = """
        {"id":"cabin","prefabPath":"cabin.prefab.json","additionSockets":[
        {"addition":"porch","origin":[3,-1,5],"rotationYaw":"Ninety"}]}
        """;
    @Test void socketsFollowHouseOriginRotationAndRelabeling() {
        var house = new Gson().fromJson(HOUSE,BuildingDefinition.class).withDisplayName("Cabin");
        var rotations = new Rotation[]{Rotation.None,Rotation.Ninety,Rotation.OneEighty,Rotation.TwoSeventy};
        for(int i=0;i<4;i++) {
            var origin = new Vector3i(-21,70,42);
            var target = new Vector3i(3,-1,5);
            PrefabRotation.fromRotation(rotations[i]).rotate(target);
            target.add(origin);
            var facing = rotations[(i+1)%4];
            assertEquals(target,house.nearbySocket("porch",origin,rotations[i],new Vector3i(target).add(2,1,0)));
            assertNull(house.nearbySocket("porch",origin,rotations[i],new Vector3i(target).add(4,0,0)));
            assertNull(house.nearbySocket("shed",origin,rotations[i],target));
            assertNull(house.socketProblem("porch",origin,rotations[i],target,facing));
            assertEquals("additionSocket",house.socketProblem("porch",origin,rotations[i],target,rotations[i]));
            assertEquals("additionSocket",house.socketProblem("porch",origin,rotations[i],new Vector3i(target).add(0,1,0),facing));
            assertEquals("additionIncompatible",house.socketProblem("shed",origin,rotations[i],target,facing));
        }
        assertFalse(new BuildingDefinition().hasAdditionSockets());
        assertTrue(CatalogContentValidator.validate(JsonParser.parseString(HOUSE).getAsJsonObject(),true).isEmpty());
        for(String bad:new String[]{HOUSE.replace("Ninety","bad"),HOUSE.replace("[3,-1,5]","[0]"),HOUSE.replace("\"porch\"","42")})
            assertFalse(CatalogContentValidator.validate(JsonParser.parseString(bad).getAsJsonObject(),true).isEmpty());
    }
    @Test void boundsCanShareAWallRoofOrFloorButNeverOnlyAnEdgeOrAnAirGap() {
        var house=new HubPlotFootprint(-4,5,-4,4,10,4);
        assertTrue(PropPlacementValidator.additionTouches(house,new HubPlotFootprint(5,5,0,7,6,2)));
        assertTrue(PropPlacementValidator.additionTouches(house,new HubPlotFootprint(0,11,0,2,12,2)));
        assertTrue(PropPlacementValidator.additionTouches(house,new HubPlotFootprint(0,1,0,2,4,2)));
        assertFalse(PropPlacementValidator.additionTouches(house,new HubPlotFootprint(5,5,5,7,6,7)));
        assertFalse(PropPlacementValidator.additionTouches(house,new HubPlotFootprint(0,12,0,2,14,2)));
        assertFalse(PropPlacementValidator.additionTouches(house,new HubPlotFootprint(0,0,0,2,3,2)));
    }
}
