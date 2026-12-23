package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.mounts.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.HolderSystem;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.ClientCameraView;
import com.hypixel.hytale.protocol.packets.camera.SetServerCamera;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.model.config.*;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.movement.*;
import com.hypixel.hytale.server.core.modules.entity.component.*;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.modules.entity.tracker.NetworkId;
import com.hypixel.hytale.server.core.modules.physics.component.PhysicsValues;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.NPCPlugin;
import java.util.*;
import java.util.concurrent.*;
import org.joml.Vector3d;

/** Summoned mounts use native horse controls and never become persistent livestock. */
public final class MountRuntime {
    /** The node on a mount's model where Update 8 seats the rider; vanilla horses and the Royal Palanquin both have it. */
    static final String RIDER_NODE = "Mount-Attachment";
    /** Server/InputActions/Eternia_Mount.json: H by default, rebindable in Controls. */
    static final String MOUNT_KEY = "Eternia_Mount";
    private static final String ELSEWHERE = "You cannot ride your mount here. Ride it in the Hub, a housing world or an adventure world.";
    private static ComponentType<EntityStore,Tag> type;
    private static final Set<UUID> pending=ConcurrentHashMap.newKeySet();
    private MountRuntime(){}
    private static final class Unavailable extends RuntimeException {Unavailable(String message){super(message);}}
    public static final class Tag implements Component<EntityStore>{
        final PlayerRef owner;
        Tag(PlayerRef owner){this.owner=owner;}
        @Override public Component<EntityStore> clone(){return new Tag(owner);}
    }
    public static void register(EterniaModPlugin plugin){
        type=plugin.getEntityStoreRegistry().registerComponent(Tag.class,()->new Tag(null));
        LitterBearers.register(plugin);
        plugin.getEntityStoreRegistry().registerSystem(new ReturningMount());
        plugin.getEntityStoreRegistry().registerSystem(new ParkedMount());
        plugin.registerInputAction(com.hypixel.hytale.server.core.event.events.player.PlayerInputActionEvent.Started.class, MOUNT_KEY, event -> {
            var player=event.getPlayerRefComponent();var ref=player.getReference();
            if(ref!=null&&ref.isValid())toggle(plugin.getServices(),player,ref,ref.getStore());
        });
        plugin.getEntityStoreRegistry().registerSystem(new EntityTickingSystem<EntityStore>(){
            @Override public Query<EntityStore> getQuery(){return type;}
            @Override public void tick(float dt,int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> commands){
                var ref=chunk.getReferenceTo(index);var tag=chunk.getComponent(index,type);
                var rider=tag.owner==null?null:tag.owner.getReference();
                var player=rider!=null&&rider.isValid()&&rider.getStore()==store?store.getComponent(rider,Player.getComponentType()):null;
                var network=store.getComponent(ref,NetworkId.getComponentType());
                boolean riding=player!=null&&network!=null&&player.getMountEntityId()==network.getId();
                if(riding&&(!plugin.getInfrastructure().allowsMounts(store.getExternalData().getWorld().getName())||store.getComponent(rider,DeathComponent.getComponentType())!=null||store.getComponent(rider,Teleport.getComponentType())!=null)){
                    player.setMountEntityId(0);MountPlugin.resetOriginalPlayerMovementSettings(rider,commands);riding=false;
                }
                if(!riding){
                    // Give the camera back: summon locked it in third person.
                    if(tag.owner!=null&&tag.owner.isValid())tag.owner.getPacketHandler().writeNoCache(new SetServerCamera(ClientCameraView.Custom,false,null));
                    commands.removeEntity(ref,RemoveReason.REMOVE);
                }
            }
        });
    }
    /**
     * The game parks a mount that enters a section which is not awake yet, throws its rider off, and adds the mount again when
     * the section wakes. Its NPCMountSystems.OnAdd then removes Interactable without checking for it, which stops the whole world
     * when it is missing, as it always is on a mount that was ridden before. Holder systems run before every ref system.
     */
    private static final class ReturningMount extends HolderSystem<EntityStore>{
        @Override public Query<EntityStore> getQuery(){return NPCMountComponent.getComponentType();}
        @Override public void onEntityAdd(Holder<EntityStore> holder,AddReason reason,Store<EntityStore> store){
            holder.ensureComponent(Interactable.getComponentType());
            if(reason!=AddReason.LOAD||holder.getComponent(type)==null)return;
            // Its rider was sent on without it. Never seat them again: with no owner, the tick above removes it.
            holder.putComponent(type,new Tag(null));
            holder.removeComponent(NPCMountComponent.getComponentType());
        }
        @Override public void onEntityRemoved(Holder<EntityStore> holder,RemoveReason reason,Store<EntityStore> store){}
    }
    /** The game has already dismounted the rider of a parked mount, but still counts them as riding and leaves the camera locked. */
    private static final class ParkedMount extends RefSystem<EntityStore>{
        @Override public Query<EntityStore> getQuery(){return type;}
        @Override public void onEntityAdded(Ref<EntityStore> ref,AddReason reason,Store<EntityStore> store,CommandBuffer<EntityStore> commands){}
        @Override public void onEntityRemove(Ref<EntityStore> ref,RemoveReason reason,Store<EntityStore> store,CommandBuffer<EntityStore> commands){
            if(reason!=RemoveReason.UNLOAD)return;
            var owner=store.getComponent(ref,type).owner;var rider=owner==null?null:owner.getReference();
            if(rider==null||rider.getStore()!=store)return;
            var player=store.getComponent(rider,Player.getComponentType());var network=store.getComponent(ref,NetworkId.getComponentType());
            if(player==null||network==null||player.getMountEntityId()!=network.getId())return;
            player.setMountEntityId(0);
            owner.getPacketHandler().writeNoCache(new SetServerCamera(ClientCameraView.Custom,false,null));
            owner.sendMessage(Message.raw("Your mount fell behind. Summon it again to keep riding."));
        }
    }
    /** The mount key: rides the equipped mount, or sends it away while riding it. World thread. */
    static void toggle(EterniaServices services,PlayerRef player,Ref<EntityStore> ref,Store<EntityStore> store){
        var rider=store.getComponent(ref,Player.getComponentType());
        if(rider==null)return;
        if(rider.getMountEntityId()!=0){
            var mount=store.getExternalData().getRefFromNetworkId(rider.getMountEntityId());
            // Only mounts summoned here. Anything else, like a tamed horse, keeps the game's own dismount key.
            if(mount==null||!mount.isValid()||store.getComponent(mount,type)==null)return;
            rider.setMountEntityId(0);
            MountPlugin.resetOriginalPlayerMovementSettings(ref,store);
            return; // The tick above removes the mount and gives the camera back.
        }
        summon(services,player,ref,store,null);
    }
    /** Adds a mount with its rider already in the saddle, or returns null when the game refuses it. */
    static Ref<EntityStore> spawn(Store<EntityStore> store,PlayerRef player,ModelAsset asset,int role,Vector3d position,com.hypixel.hytale.math.vector.Rotation3f rotation){
        var result=NPCPlugin.get().spawnEntity(store,role,position,rotation,Model.createScaledModel(asset,1),
            (npc,holder,access)->{var mount=new NPCMountComponent();mount.setOriginalRoleName("Empty_Role");mount.setOwnerPlayerRef(player);mount.setAnchorNodeName(RIDER_NODE);
                holder.ensureComponent(Interactable.getComponentType());holder.putComponent(NPCMountComponent.getComponentType(),mount);holder.putComponent(type,new Tag(player));
                holder.putComponent(EntityStore.REGISTRY.getNonSerializedComponentType(),NonSerialized.get());
                holder.putComponent(Invulnerable.getComponentType(),Invulnerable.INSTANCE);},null);
        return result==null?null:result.first();
    }
    static ComponentType<EntityStore,Tag> tagType(){return type;}
    public static void summon(EterniaServices services,PlayerRef player,Ref<EntityStore> ref,Store<EntityStore> store,String content){
        var world=store.getExternalData().getWorld();
        var infrastructure=EterniaModPlugin.get().getInfrastructure();
        if(!infrastructure.allowsMounts(world.getName())){
            player.sendMessage(Message.raw(ELSEWHERE));
            return;
        }
        if(!pending.add(player.getUuid()))return;
        com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(services,
            () -> services.collection().mountForRide(player.getUuid(), content)).whenCompleteAsync((definition,failure)->{
            try{
                if(!ref.isValid()||ref.getStore()!=store)return;
                if(!EterniaModPlugin.get().getInfrastructure().allowsMounts(world.getName()))
                    throw new Unavailable(ELSEWHERE);
                if(failure!=null){
                    Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
                    if(cause instanceof DomainException problem && problem.code()!=DomainException.Code.STORAGE_UNAVAILABLE)
                        throw new Unavailable(problem.getMessage());
                    throw new CompletionException(cause);
                }
                var rider=store.getComponent(ref,Player.getComponentType());
                if(rider.getMountEntityId()!=0||store.getComponent(ref,MountedComponent.getComponentType())!=null)throw new Unavailable("Dismount before summoning another mount.");
                if(store.getComponent(ref,DeathComponent.getComponentType())!=null||store.getComponent(ref,Teleport.getComponentType())!=null)throw new Unavailable("You cannot summon a mount right now.");
                var pose=store.getComponent(ref,TransformComponent.getComponentType());var position=new Vector3d(pose.getPosition());
                // Leave room for both horse and rider. Never load or alter terrain to summon.
                for(double x:new double[]{-.8,0,.8})for(double z:new double[]{-1.3,0,1.3})for(double y:new double[]{.1,1,2,3}){
                    int bx=(int)Math.floor(position.x+x),by=(int)Math.floor(position.y+y),bz=(int)Math.floor(position.z+z);
                    if(!ChunkSectionBlockUtil.isChunkInMemory(world,bx,bz)||ChunkSectionBlockUtil.sectionRefAt(world,bx,by,bz)==null)throw new Unavailable("Find an open space to summon your mount.");
                    var block=ChunkSectionBlockUtil.blockType(world,bx,by,bz);
                    if(block!=null&&block!=BlockType.EMPTY&&block.getMaterial()!=BlockMaterial.Empty)throw new Unavailable("Find an open space to summon your mount.");
                }
                var asset=ModelAsset.getAssetMap().getAsset(definition.assetId());int role=NPCPlugin.get().getIndex("Empty_Role");
                if(asset==null||role<0)throw new Unavailable("This mount is not ready yet.");
                var result=spawn(store,player,asset,role,position,pose.getRotation());
                if(result==null)throw new Unavailable("Your mount could not be summoned. Try again.");
                if(LitterBearers.carries(definition.assetId()))LitterBearers.spawn(store,result,definition.assetId());
                var movement=store.getComponent(ref,MovementManager.getComponentType());// A mount may ship its own movement config, named after its model asset (the litter's bearers walk slower than a horse).
                var config=MovementConfig.getAssetMap().getAsset(definition.assetId());
                if(config==null)config=MovementConfig.getAssetMap().getAsset("Mount");
                if(config!=null){movement.setDefaultSettings(config,store.getComponent(ref,PhysicsValues.getComponentType()),rider.getGameMode());movement.applyDefaultSettings();movement.update(player.getPacketHandler());}
                // Riders see their mount from behind, as on the horse, and cannot switch to first person while riding.
                player.getPacketHandler().writeNoCache(new SetServerCamera(ClientCameraView.ThirdPerson,true,null));
                player.sendMessage(Message.raw("Your mount is ready. Dismount to send it away."));
            }catch(RuntimeException error){if(!(error instanceof Unavailable))EterniaModPlugin.get().getLogger().atWarning().withCause(error).log("Could not summon collection mount");player.sendMessage(Message.raw(error instanceof Unavailable?error.getMessage():"Your mount could not be summoned. Try again."));}
        },world).whenComplete((ignored,error)->pending.remove(player.getUuid()));
    }
}
