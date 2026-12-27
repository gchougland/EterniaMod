package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.augmentblocks.AugmentBlock;
import com.hypixel.hytale.builtin.gameflags.GameFlagsResource;
import com.hypixel.hytale.builtin.instances.InstancesPlugin;
import com.hypixel.hytale.builtin.instances.config.InstanceWorldConfig;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.math.vector.Transform;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import java.util.*;

/**
 * Real server check for per party temples: two hosts get two copies with their own keys, a repair in one reaches the
 * host's whole party and nobody else, the same host's temple from another adventure world stays unrepaired, the other copy stays unrepaired, the server's shared flags stay empty, and a
 * copy opened again by name (as a return does) keeps its key and restores its host's lab.
 */
public final class NativeGoblinTempleSmoke {
    private static final int GATE_X=4975,GATE_Y=163,GATE_Z=5036;
    private static final String ONE="world:Smoke Orbis",TWO="world:Smoke Orbis Two";
    private NativeGoblinTempleSmoke(){}

    public static void run(EterniaModPlugin plugin) throws Exception {
        int portals=0;
        for(var interaction:com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction.getAssetMap().getAssetMap().values())
            if(interaction instanceof com.hypixel.hytale.builtin.portals.interactions.EnterPortalInteraction){
                check(interaction instanceof OwnedPortalEntry,"portal "+interaction.getId()+" still lets strangers in");portals++;}
        plugin.getLogger().atInfo().log("Owned portal entries: %d",portals);
        check(com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.OpenCustomUIInteraction.PAGE_CODEC.getClassFor("AugmentUpgrade")==TempleUpgradePage.Supplier.class,"the lab repair page is still vanilla's");
        check(com.hypixel.hytale.builtin.adventure.worldevents.condition.location.EventLocation.Config.TYPE_CODEC.getClassFor("WildernessLocation")==ClaimFreeLocation.Config.class,"breach sites still ignore claims");
        var services=plugin.getServices();var ledgers=Objects.requireNonNull(GoblinCampaign.ledgers(),"goblin ledgers");
        UUID hostA=UUID.randomUUID(),partner=UUID.randomUUID(),hostB=UUID.randomUUID();
        for(UUID id:List.of(hostA,partner,hostB))services.accounts().recordAuthenticatedLogin(id,"temple-"+id.toString().substring(0,8));
        services.parties().create(hostA);services.parties().invite(hostA,partner);services.parties().accept(partner,hostA);
        for(UUID id:List.of(hostA,partner,hostB))ledgers.ensure(id,ONE).join();
        ledgers.ensure(hostA,TWO).join();
        var hub=Universe.get().getDefaultWorld();
        World a=open(hub,hostA,ONE),b=open(hub,hostB,ONE),elsewhere=open(hub,hostA,TWO);
        check(a!=b&&!a.getName().equals(b.getName()),"two hosts share one temple");
        check(a!=elsewhere&&new TempleCopies.Copy(hostA,ONE).equals(TempleCopies.copy(a))&&new TempleCopies.Copy(hostA,TWO).equals(TempleCopies.copy(elsewhere)),"one host has one temple for two adventure worlds");
        for(World w:List.of(a,b,elsewhere))check(w.getName().equals(InstanceWorldConfig.get(w.getWorldConfig()).getInstanceKey()),"temple "+w.getName()+" kept the shared key");
        check(TempleCopies.count()>=3,"temples are not counted");
        loadGate(a);loadGate(b);loadGate(elsewhere);
        Thread.sleep(2500);
        check("Spawn_Temple_Goblin_Fence".equals(gate(a))&&"Spawn_Temple_Goblin_Fence".equals(gate(b)),"a new temple's gate is already open");

        PropWork.world(a,()->{GoblinCampaign.credit(a,null,GoblinProgress.POWER,1);return null;});
        waitFor(()->Integer.valueOf(1).equals(ledgers.now(partner,ONE).get(GoblinProgress.POWER)),"the absent party member did not get the repair");
        check(Integer.valueOf(1).equals(ledgers.now(hostA,ONE).get(GoblinProgress.POWER)),"the host did not get the repair");
        check(services.goblins().levels(hostB,ONE).isEmpty(),"another party got the repair");
        check(services.goblins().levels(hostA,TWO).isEmpty()&&services.goblins().levels(partner,TWO).isEmpty(),"the repair counted in another adventure world");
        PropWork.world(a,()->{GoblinCampaign.credit(a,null,GoblinProgress.BREACH_DURATION,3);return null;});
        waitFor(()->"Empty".equals(gate(a)),"the powered temple's gate stayed shut");
        Thread.sleep(2500);
        check("Spawn_Temple_Goblin_Fence".equals(gate(b)),"the other party's gate opened");
        check("Spawn_Temple_Goblin_Fence".equals(gate(elsewhere)),"the host's gate opened in another adventure world");
        var shared=GameFlagsResource.get().snapshot().keySet().stream().filter(GoblinProgress::campaignKey).toList();
        check(shared.isEmpty(),"server wide goblin steps were written: "+shared);
        check(!services.goblins().levels(hostA,ONE).containsKey(GoblinProgress.BREACH_DURATION),"a console step skipped ahead");

        // Reopen A by name only, the way a return into a closed temple does, and check its key and its lab.
        String name=a.getName();
        check(Universe.get().removeWorld(name),"temple did not close");
        World again=InstancesPlugin.get().spawnInstance(TempleCopies.INSTANCE,name,hub,new Transform()).join();
        check(name.equals(InstanceWorldConfig.get(again.getWorldConfig()).getInstanceKey()),"a reopened temple lost its own key");
        loadGate(again);
        waitFor(()->"Empty".equals(gate(again)),"a reopened temple forgot its host's power");
        loadGate(b);
        var levels=powerLevels(again);var other=powerLevels(b);
        check(!levels.isEmpty()&&!other.isEmpty(),"a temple generator was not loaded: host "+levels+", other "+other);
        plugin.getLogger().atInfo().log("Temple generators: host %s, other %s",levels,other);
        check(levels.stream().allMatch(l->l>=1),"the host's generator was not restored: "+levels);
        check(other.stream().allMatch(l->l==0),"the other party's generator was restored: "+other);
        // Nobody is inside either temple, so both close by themselves and free their places.
        for(int i=0;i<240&&TempleCopies.count()>0;i++)Thread.sleep(250);
        check(TempleCopies.count()==0,"empty temples stayed open: "+TempleCopies.count());
        plugin.getLogger().atInfo().log("ETERNIA_GOBLIN_TEMPLES_PASS generators found %d, owned portals %d",levels.size(),portals);
    }

    private static World open(World hub,UUID host,String set) {
        String name=TempleCopies.worldName(host,set);
        return InstancesPlugin.get().spawnInstance(TempleCopies.INSTANCE,name,hub,new Transform(),c->TempleEntry.keyTo(c,name)).join();
    }
    private static void loadGate(World w) {
        var chunks=w.getChunkStore();
        for(int dx=-2;dx<=2;dx++)for(int dz=-2;dz<=2;dz++)
            chunks.getChunkReferenceAsync(ChunkUtil.indexChunkFromBlock(GATE_X+dx*32,GATE_Z+dz*32),GetChunkFlags.SET_TICKING).join();
        chunks.getChunkSectionReferenceAsync(GATE_X>>5,GATE_Y>>5,GATE_Z>>5,GetChunkFlags.SET_TICKING).join();
    }
    private static String gate(World w) {
        return PropWork.world(w,()->{var t=ChunkSectionBlockUtil.blockType(w,GATE_X,GATE_Y,GATE_Z);return t==null?"unloaded":t.getId();});
    }
    private static List<Integer> powerLevels(World w) {
        return PropWork.world(w,()->{var out=new ArrayList<Integer>();
            w.getChunkStore().getStore().forEachChunk(AugmentBlock.getComponentType(),(chunk,commands)->{
                for(int i=0;i<chunk.size();i++){var block=chunk.getComponent(i,AugmentBlock.getComponentType());
                    if(GoblinProgress.POWER.equals(block.getProgressionKey()))out.add(block.getCurrentLevel());}
            });return out;});
    }
    private static void waitFor(java.util.function.BooleanSupplier done,String failure) throws InterruptedException {
        for(int i=0;i<60;i++){if(done.getAsBoolean())return;Thread.sleep(250);}
        throw new AssertionError(failure);
    }
    private static void check(boolean ok,String failure){if(!ok)throw new AssertionError(failure);}
}
