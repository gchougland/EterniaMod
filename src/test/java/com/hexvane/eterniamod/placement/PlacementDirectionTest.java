package com.hexvane.eterniamod.placement;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.hexvane.eterniamod.placement.BuildingPlacementNudgeUtil.*;

class PlacementDirectionTest {
    @Test void carriedPropsTurnOncePerPrimaryClick() throws Exception {
        var assets = java.nio.file.Path.of("src/main/resources/Server/Item");
        var box = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
            assets.resolve("Items/Eternia/Eternia_Prop_Carry.json"))).getAsJsonObject();
        String root = box.getAsJsonObject("CarryInteractions").get("Primary").getAsString();
        var interaction = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
            assets.resolve("RootInteractions/Eternia/" + root + ".json"))).getAsJsonObject();
        assertTrue(interaction.get("RequireNewClick").getAsBoolean());
        var action = interaction.getAsJsonArray("Interactions").get(0).getAsJsonObject();
        assertEquals("EterniaPropCarry", action.get("Type").getAsString());
        assertEquals("Rotate", action.get("Action").getAsString());

        var session = new PropPlacementSession(null, java.util.UUID.randomUUID(), new org.joml.Vector3i(), 0, "potion_shelf");
        for (int degrees : new int[]{90, 180, 270, 0}) {
            session.rotateClockwise90();
            assertEquals(degrees, session.getPrefabYaw().getDegrees());
        }
    }
    @Test void forwardFollowsNearestLookDirectionIncludingAlmostEast(){
        assertArrayEquals(new int[]{0,-1},horizontalStep(false,0,Horizontal.NEG_Z));
        assertArrayEquals(new int[]{1,0},horizontalStep(false,(float)Math.toRadians(-80),Horizontal.NEG_Z));
        assertArrayEquals(new int[]{0,1},horizontalStep(false,(float)Math.PI,Horizontal.NEG_Z));
        assertArrayEquals(new int[]{-1,0},horizontalStep(false,(float)Math.PI/2,Horizontal.NEG_Z));
        assertArrayEquals(new int[]{0,-1},horizontalStep(false,(float)(2*Math.PI),Horizontal.NEG_Z));
    }
    @Test void sidewaysRemainsPerpendicularAndBackwardsOpposite(){
        for(int degrees=-360;degrees<=360;degrees++){
            float yaw=(float)Math.toRadians(degrees);
            var f=horizontalStep(false,yaw,Horizontal.NEG_Z);var r=horizontalStep(false,yaw,Horizontal.POS_X);
            assertEquals(1,Math.abs(f[0])+Math.abs(f[1]));assertEquals(0,f[0]*r[0]+f[1]*r[1]);
            assertArrayEquals(new int[]{-f[0],-f[1]},horizontalStep(false,yaw,Horizontal.POS_Z));
            assertArrayEquals(new int[]{-r[0],-r[1]},horizontalStep(false,yaw,Horizontal.NEG_X));
        }
    }
    @Test void overheadDirectionsIgnoreThePlayersBodyAndHead(){
        for(float yaw:new float[]{0,1,-1,3}){
            assertArrayEquals(new int[]{0,-1},horizontalStep(true,yaw,Horizontal.NEG_Z));
            assertArrayEquals(new int[]{1,0},horizontalStep(true,yaw,Horizontal.POS_X));
        }
    }
}
