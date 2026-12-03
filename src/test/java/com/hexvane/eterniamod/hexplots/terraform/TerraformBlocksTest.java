package com.hexvane.eterniamod.hexplots.terraform;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TerraformBlocksTest {
    @Test
    void attachmentsOnAzureAndMossTreesAreRecognized() {
        for(String id : new String[]{"Plant_Fruit_Azure","*Plant_Fruit_Azure_State_Definitions_Ripe",
            "Plant_Moss_Rug_Green","Plant_Moss_Cave_Green","Plant_Moss_Wall_Green"})
            assertTrue(TerraformBlocks.isTreeAttachment(id),id);
        assertFalse(TerraformBlocks.isTreeAttachment("Soil_Grass"));
    }

    @Test
    void naturalLandMayBeShaped() {
        for (String id : new String[] {"Soil_Grass", "Soil_Dirt", "Rock_Stone", "Sand_White", "Snow_Block", "Ore_Iron_Stone", "Plant_Grass_Lush", "Plant_Leaves_Oak", "Wood_Oak_Trunk", "Rubble_Stone"})
            assertTrue(TerraformBlocks.isNatural(id), id);
    }

    @Test
    void buildsAndCropsAreNeverShaped() {
        for (String id : new String[] {"Soil_Gravel_Sand_Red", "Soil_Basalt_Gravel", "Soil_Gravel"})
            assertTrue(TerraformBlocks.isGround(id), id);
        for (String id : new String[] {"Rock_Stone_Beam", "Rock_Stone_Brick", "Soil_Sand_White_Path_Half", "Soil_Pathway", "Soil_Gravel_Half"})
            assertFalse(TerraformBlocks.isGround(id), id);
        for (String id : new String[] {"Wood_Oak_Planks", "Rock_Stone_Brick", "Rock_Stone_Cobble", "Wood_Oak_Trunk_Stairs", "Furniture_Table", "Rock_Stone_Brick_Smooth", "Soil_Grass_Stairs", "", "Planter_Box"})
            assertFalse(TerraformBlocks.isNatural(id), id);
    }

    @Test
    void growthIsClearedButGrassStays() {
        for (String id : new String[] {"Plant_Leaves_Oak", "Plant_Flower_Common_Red", "Plant_Bush_Green", "Wood_Oak_Trunk", "Wood_Oak_Roots", "Rubble_Stone", "Plant_Crop_Wheat_Stage_4", "Plant_Crop_Berry_Block", "Plant_Bush_Berry", "Plant_Mushroom_Spotted"})
            assertTrue(TerraformBlocks.isGrowth(id), id);
        for (String id : new String[] {"Soil_Gravel", "Rock_Stone", "Planter_Box", "Wood_Oak_Planks", "Furniture_Flower_Pot", "Plant_Flower_Potted"})
            assertFalse(TerraformBlocks.isGrowth(id), id);
        assertTrue(TerraformBlocks.isKeptGrass("Plant_Grass_Lush"));
        assertFalse(TerraformBlocks.isKeptGrass("Plant_Flower_Common_Red"));
    }

    @Test
    void cropsTreesAndTilledSoil() {
        assertTrue(TerraformBlocks.isCrop("Plant_Crop_Wheat_Stage_2"));
        assertFalse(TerraformBlocks.isCrop("Plant_Bush_Berry"));
        assertTrue(TerraformBlocks.isTilled("Soil_Dirt_Tilled"));
        assertFalse(TerraformBlocks.isTilled("Soil_Dirt"));
        for (String id : new String[] {"Wood_Oak_Trunk", "Wood_Oak_Trunk_Full", "Wood_Oak_Branch_Long", "Wood_Oak_Branch_Corner", "Wood_Oak_Roots"})
            assertTrue(TerraformBlocks.isTreeWood(id), id);
        for (String id : new String[] {"Wood_Oak_Planks", "Wood_Oak_Trunk_Half", "Wood_Oak_Trunk_Stairs", "Plant_Leaves_Oak"})
            assertFalse(TerraformBlocks.isTreeWood(id), id);
        assertTrue(TerraformBlocks.isLeaves("Plant_Leaves_Oak"));
    }

    @Test
    void grownCropsAndBerriesInTheirStatesAreGrowth() {
        for (String id : new String[] {"*Plant_Crop_Wheat_Block_State_Definitions_Stage4", "*Plant_Crop_Berry_Block_State_Definitions_StageFinal", "*Plant_Leaves_Oak_State_Definitions_Snow"})
            assertTrue(TerraformBlocks.isGrowth(id), id);
        assertTrue(TerraformBlocks.isCrop("*Plant_Crop_Wheat_Block_State_Definitions_Stage2"));
        assertFalse(TerraformBlocks.isGrowth("*Wood_Darkwood_Roof_Steep_State_Definitions_Corner_Right"));
    }

    @Test
    void groundAndTopsoil() {
        assertTrue(TerraformBlocks.isGround("Rock_Stone"));
        assertFalse(TerraformBlocks.isGround("Plant_Grass_Lush"));
        assertTrue(TerraformBlocks.isTopsoil("Soil_Grass"));
        assertFalse(TerraformBlocks.isTopsoil("Rock_Stone"));
        assertEquals("Soil_Dirt", TerraformBlocks.subsoilFor("Soil_Grass"));
        assertEquals("Sand_White", TerraformBlocks.subsoilFor("Sand_White"));
        for (String sand : new String[] {"Soil_Sand", "Soil_Sand_White", "Soil_Sand_Red", "Soil_Sand_Ashen"})
            assertEquals(sand, TerraformBlocks.subsoilFor(sand));
        assertEquals("Soil_Dirt", TerraformBlocks.subsoilFor("Soil_Sand_White_Path_Half"));
    }
}
