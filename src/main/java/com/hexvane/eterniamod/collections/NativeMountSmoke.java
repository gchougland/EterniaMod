package com.hexvane.eterniamod.collections;

import com.hypixel.hytale.builtin.mounts.NPCMountComponent;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.ToClientPacket;
import com.hypixel.hytale.protocol.ToServerPacket;
import com.hypixel.hytale.protocol.packets.camera.SetServerCamera;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.io.PacketHandler;
import com.hypixel.hytale.server.core.io.ProtocolVersion;
import com.hypixel.hytale.server.core.modules.entity.component.Interactable;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.player.ChunkTracker;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.EntitySection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import com.hypixel.hytale.server.npc.NPCPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.joml.Vector3d;

/** Rides a mount into land that is still asleep and then wakes that land: the crash that closed adventure1 on 2026-12-23. */
public final class NativeMountSmoke {
    private NativeMountSmoke(){}

    private static final class Wire extends PacketHandler {
        final List<ToClientPacket> sent=new ArrayList<>();
        Wire(){super(null,new ProtocolVersion(0));}
        @Override public String getIdentifier(){return "mount-smoke";}
        @Override public void accept(ToServerPacket packet){}
        @Override public void write(ToClientPacket packet){sent.add(packet);}
        @Override public void writeNoCache(ToClientPacket packet){sent.add(packet);}
    }

    public static void run(World world) throws Exception {
        int x=8,z=8;
        world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunkFromBlock(x,z),GetChunkFlags.SET_TICKING).get(30,TimeUnit.SECONDS);
        world.getChunkStore().getChunkSectionReferenceAsync(x>>5,0,z>>5,GetChunkFlags.SET_TICKING).get(30,TimeUnit.SECONDS);
        world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunkFromBlock(x+32,z),GetChunkFlags.SET_TICKING).get(30,TimeUnit.SECONDS);
        var ahead=world.getChunkStore().getChunkSectionReferenceAsync((x+32)>>5,0,z>>5,GetChunkFlags.SET_TICKING).get(30,TimeUnit.SECONDS);
        CompletableFuture.runAsync(()->check(world,new Vector3d(x+.5,3,z+.5),ahead),world).get(30,TimeUnit.SECONDS);
        // The returned mount has no rider, so its own system takes it away.
        for(int i=0;i<50;i++){
            Thread.sleep(100);
            if(CompletableFuture.supplyAsync(()->world.getEntityStore().getStore().getEntityCountFor(MountRuntime.tagType()),world).get(5,TimeUnit.SECONDS)==0)return;
        }
        throw new AssertionError("The returned mount stayed in the world");
    }

    private static void check(World world,Vector3d at,Ref<ChunkStore> ahead){
        Store<EntityStore> store=world.getEntityStore().getStore();
        var wire=new Wire();var holder=EntityStore.REGISTRY.newHolder();
        var player=new Player();
        var owner=new PlayerRef(holder,UUID.randomUUID(),"MountSmoke","en-US",wire,new ChunkTracker());
        var rider=store.addEntity(holder,AddReason.SPAWN);
        owner.addedToStore(rider);
        // Added afterwards, so the systems that greet a real joining player stay out of this.
        store.addComponent(rider,Player.getComponentType(),player);
        Ref<EntityStore> horse=null;
        try{
            var asset=ModelAsset.getAssetMap().getAsset("Horse");int role=NPCPlugin.get().getIndex("Empty_Role");
            var mount=MountRuntime.spawn(store,owner,asset,role,new Vector3d(at),new Rotation3f());
            if(mount==null||player.getMountEntityId()==0)throw new AssertionError("The rider was not seated");
            if(store.getComponent(mount,Interactable.getComponentType())!=null)throw new AssertionError("A ridden mount should not be interactable");
            wire.sent.clear();
            rideIntoSleepingLand(world,mount,ahead);
            if(mount.isValid())throw new AssertionError("The mount was not parked");
            if(player.getMountEntityId()!=0)throw new AssertionError("The rider still counts as riding a parked mount");
            if(wire.sent.stream().noneMatch(SetServerCamera.class::isInstance))throw new AssertionError("The rider's camera stayed locked");
            wake(world,ahead);
            if(player.getMountEntityId()!=0)throw new AssertionError("The rider was put back on a returned mount");
            if(store.getEntityCountFor(MountRuntime.tagType())!=1)throw new AssertionError("The parked mount did not come back");

            // A mount of the game's own, ridden before and without our tag, goes through the same step.
            var spawned=NPCPlugin.get().spawnEntity(store,role,new Vector3d(at),new Rotation3f(),com.hypixel.hytale.server.core.asset.type.model.config.Model.createScaledModel(asset,1),(npc,added,access)->{
                var ridden=new NPCMountComponent();ridden.setOriginalRoleName("Empty_Role");ridden.setOwnerPlayerRef(owner);
                added.putComponent(NPCMountComponent.getComponentType(),ridden);
            },null);
            horse=spawned.first();
            rideIntoSleepingLand(world,horse,ahead);wake(world,ahead);
            var back=player.getMountEntityId()==0?null:store.getExternalData().getRefFromNetworkId(player.getMountEntityId());
            if(horse.isValid()||back==null||!back.isValid())throw new AssertionError("The game's own mount did not return with its rider");
            horse=back;
        }finally{
            player.setMountEntityId(0);
            if(horse!=null&&horse.isValid())store.removeEntity(horse,RemoveReason.REMOVE);
            store.tryRemoveComponent(rider,Player.getComponentType());
            store.removeEntity(rider,RemoveReason.REMOVE);
        }
    }
    /** What UpdateLocationSystems does to an entity that crosses into a section that is not ticking. */
    private static void rideIntoSleepingLand(World world,Ref<EntityStore> mount,Ref<ChunkStore> ahead){
        var store=world.getEntityStore().getStore();var chunks=world.getChunkStore().getStore();
        chunks.ensureComponent(ahead,ChunkStore.REGISTRY.getNonTickingComponentType());
        var from=store.getComponent(mount,TransformComponent.getComponentType()).getSectionRef();
        if(from!=null&&from.isValid())chunks.getComponent(from,EntitySection.getComponentType()).removeEntityReference(mount);
        var holder=EntityStore.REGISTRY.newHolder();
        store.removeEntity(mount,holder,RemoveReason.UNLOAD);
        chunks.getComponent(ahead,EntitySection.getComponentType()).addEntityHolder(holder);
    }
    private static void wake(World world,Ref<ChunkStore> section){world.getChunkStore().getStore().tryRemoveComponent(section,ChunkStore.REGISTRY.getNonTickingComponentType());}
}
