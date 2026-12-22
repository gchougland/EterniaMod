package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import org.joml.Vector3i;

/** Exercises native ripe states, drops and the asynchronous quest pipeline in the disposable world. */
public final class NativeCropQuestSmoke {
    private NativeCropQuestSmoke(){}
    public static void run(EterniaModPlugin plugin,World world) throws Exception {
        for(String name:List.of("Pumpkin","Carrot","Wheat","Corn")) for(String suffix:List.of("","_Eternal")){
            var plant=BlockType.getAssetMap().getAsset("Plant_Crop_"+name+"_Block"+suffix);
            var ripe=plant.getBlockForState("StageFinal");
            if(ripe==null || ripe.getGathering()==null || ripe.getGathering().getHarvest()==null)
                throw new AssertionError("Missing ripe block for "+plant.getId());
            var use=ripe.getInteractions()==null?null:ripe.getInteractions().get(com.hypixel.hytale.protocol.InteractionType.Use);
            var root=use==null?null:com.hypixel.hytale.server.core.modules.interaction.interaction.config.RootInteraction.getAssetMap().getAsset(use);
            if(root==null || Arrays.stream(root.getInteractionIds()).noneMatch(id->
                com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction.getAssetMap().getAsset(id)
                instanceof com.hexvane.eterniamod.activities.EterniaHarvestCrop))
                throw new AssertionError("Missing quest harvest interaction for "+plant.getId()+": "+use);
        }
        var infra=plugin.getInfrastructure();
        infra.saveWorld(infra.snapshot().revision(),world.getName(),new HousingInfrastructure.WorldPlan("adventure",List.of(),List.of(),new HousingInfrastructure.Point(0,2,0)));
        com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().join();
        verifySavedPlacement(world);
        var actor=UUID.randomUUID();
        plugin.getRuntime().welcome(actor,"PumpkinTester");
        var seasons=plugin.getServices().seasons();
        var pumpkin=seasons.definitions().stream().flatMap(p->p.quests().stream()).filter(q->q.id().endsWith("/daily_pumpkin")).findFirst().orElseThrow();
        var pass=new SeasonService.Definition("eternia:harvest_test","Harvest",List.of(1000L),List.of(),List.of(pumpkin));
        seasons.register(pass);
        seasons.alsoOffer(pass.id());
        seasons.configureXp(pass.id(),List.of(new SeasonService.XpRate(SeasonService.ActivityKind.HARVEST,10,4,1000)));
        seasons.select(actor,pass.id());
        PropWork.world(world,()->{
            for(int n=0;n<12;n++){
                var pos=new Vector3i(10+n,2,10);
                var plant=BlockType.getAssetMap().getAsset(n%2==0?"Plant_Crop_Pumpkin_Block":"Plant_Crop_Pumpkin_Block_Eternal");
                ChunkSectionBlockUtil.setBlock(world,pos.x,pos.y-1,pos.z,BlockType.getAssetMap().getAsset("Soil_Dirt"),0);
                ChunkSectionBlockUtil.setBlock(world,pos.x,pos.y,pos.z,plant.getBlockForState("StageFinal"),0);
                if(!EterniaHarvestCrop.harvest(world,world.getEntityStore().getStore(),null,pos,actor))
                    throw new AssertionError("Native harvest failed for "+plant.getId());
            }
            return null;
        });
        for(int attempt=0;attempt<100;attempt++){
            var progress=seasons.quests(actor,pass.id()).getFirst();
            if(progress.count()==12 && progress.completed()) {
                var day=seasons.dailyXp(actor,pass.id()).getFirst();
                if(day.count()!=12 || day.earned()!=4) throw new AssertionError("Twelve crops should pay 4 XP: "+day);
                plugin.getLogger().atInfo().log("ETERNIA_NATIVE_CROP_XP_PASS: 12 crops paid %d XP",day.earned());
                return;
            }
            Thread.sleep(250);
        }
        throw new AssertionError("Twelve native pumpkin harvests did not finish Pumpkin Patch");
    }

    private static void verifySavedPlacement(World world) throws Exception {
        var pos = new Vector3i(24, 2, 10);
        var dirt = BlockType.getAssetMap().getAsset("Soil_Dirt");
        PropWork.world(world, () -> {
            var entities = world.getEntityStore().getStore();
            var holder = com.hypixel.hytale.server.core.universe.world.storage.EntityStore.REGISTRY.newHolder();
            holder.addComponent(com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType(),
                new com.hypixel.hytale.server.core.entity.UUIDComponent(UUID.randomUUID()));
            var actor = entities.addEntity(holder, com.hypixel.hytale.component.AddReason.SPAWN);
            try {
                var event = new com.hypixel.hytale.server.core.event.events.ecs.PlaceBlockEvent(world.getChunkStore(),
                    new com.hypixel.hytale.server.core.inventory.ItemStack(dirt.getId(), 1), pos,
                    com.hypixel.hytale.server.core.asset.type.blocktype.config.RotationTuple.NONE);
                entities.invoke(actor, event);
                if (event.isCancelled()) throw new AssertionError("Adventure placement cancelled");
                ChunkSectionBlockUtil.setBlock(world, pos.x, pos.y, pos.z, dirt, 0);
            } finally { entities.removeEntity(actor, com.hypixel.hytale.component.RemoveReason.REMOVE); }
            return null;
        });
        com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.flush(world,
            new com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.Bounds(24,2,10,25,3,11));
        var section = ChunkSectionBlockUtil.savedSectionHolder(world, 0, 0, 0);
        var components = com.hypixel.hytale.server.core.universe.world.storage.ChunkStore.REGISTRY
            .serialize(section).getDocument("Components");
        var marks = AdventurePlacementSection.CODEC.decode(components.getDocument("EterniaAdventurePlacements"),
            new com.hypixel.hytale.codec.ExtraInfo());
        var blocks = section.getComponent(com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection.getComponentType());
        if (!marks.contains(pos) || marks.contains(new Vector3i(pos).add(0, 0, 1))
            || blocks.get(com.hypixel.hytale.math.util.ChunkUtil.indexBlock(pos.x,pos.y,pos.z)) != BlockType.getAssetMap().getIndex(dirt.getId()))
            throw new AssertionError("Saved adventure block and placement history disagree");
    }
}
