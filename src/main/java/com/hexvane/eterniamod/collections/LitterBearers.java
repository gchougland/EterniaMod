package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.builtin.mounts.MountedComponent;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.AnimationSlot;
import com.hypixel.hytale.protocol.MovementControllerType;
import com.hypixel.hytale.protocol.PlayerSkin;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.cosmetics.CosmeticsModule;
import com.hypixel.hytale.server.core.entity.AnimationUtils;
import com.hypixel.hytale.server.core.modules.entity.component.*;
import com.hypixel.hytale.server.core.modules.entity.tracker.NetworkId;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;
import org.joml.Vector3f;
import java.util.*;

/**
 * The Royal Litter's bearers: four vanilla player characters in Eternia livery, linked to the litter so they move with it.
 * They are never saved. Each one is removed as soon as its litter is gone, so a bearer the engine parks in a sleeping chunk
 * section and brings back later (see CollectionRuntime.removeStrays) does not stay behind.
 */
public final class LitterBearers {
    /** Where a bearer stands, in blocks from the litter's origin, facing its front; the Bearer- nodes of Royal_Litter.build.mjs. */
    /** tone: a light skin tone id from the vanilla Skin gradient set, fixed so the bearers stay light skinned. */
    record Spot(double x, double z, String asset, long seed, String tone) {}
    private static final Map<String,List<Spot>> LAYOUTS=Map.of("Eternia_Mount_Royal_Litter",List.of(
        new Spot(65/64.0,84/64.0,"Eternia_Litter_Bearer_Right",11,"01"),new Spot(-65/64.0,84/64.0,"Eternia_Litter_Bearer_Left",23,"09"),
        new Spot(65/64.0,-84/64.0,"Eternia_Litter_Bearer_Right",37,"15"),new Spot(-65/64.0,-84/64.0,"Eternia_Litter_Bearer_Left",41,"02")));
    /** Linked (the client carries them with the litter) unless the server is started with -Deternia.litter.followBearers=true. */
    static final boolean FOLLOW=Boolean.getBoolean("eternia.litter.followBearers");
    /** Every bearer wears this; face, hair and build come from a fixed random skin per bearer, so the four look like different people. */
    private static final Map<String,String> LIVERY=Map.of("overtop","Tunic_Villager.Green","undertop","LongSleeveShirt.Cream",
        "pants","LeatherPants.Brown","shoes","LeatherBoots.BrownDark","headAccessory","Merchant_Beret.Green");
    private static ComponentType<EntityStore,Bearer> type;

    public static final class Bearer implements Component<EntityStore> {
        final Ref<EntityStore> litter;final double x,z;Vector3d last;double speed;String movement="Idle";
        Bearer(Ref<EntityStore> litter,double x,double z){this.litter=litter;this.x=x;this.z=z;}
        @Override public Component<EntityStore> clone(){return this;}
    }
    private LitterBearers(){}

    static void register(EterniaModPlugin plugin){
        type=plugin.getEntityStoreRegistry().registerComponent(Bearer.class,()->new Bearer(null,0,0));
        plugin.getEntityStoreRegistry().registerSystem(new EntityTickingSystem<EntityStore>(){
            @Override public Query<EntityStore> getQuery(){return type;}
            @Override public void tick(float dt,int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> commands){
                var ref=chunk.getReferenceTo(index);var bearer=chunk.getComponent(index,type);
                var litter=bearer.litter==null||!bearer.litter.isValid()||bearer.litter.getStore()!=store?null:store.getComponent(bearer.litter,TransformComponent.getComponentType());
                if(litter==null){commands.removeEntity(ref,RemoveReason.REMOVE);return;}
                var transform=store.getComponent(ref,TransformComponent.getComponentType());if(transform==null||dt<=0)return;
                var at=new Vector3d(litter.getPosition());float yaw=litter.getRotation().yaw();
                if(bearer.last!=null)bearer.speed+=(Math.hypot(at.x-bearer.last.x,at.z-bearer.last.z)/dt-bearer.speed)*Math.min(1,dt*6);
                bearer.last=at;
                // Kept in step on the server in both modes, so the bearer stays in view where the litter goes.
                var spot=offset(bearer.x,bearer.z,yaw);
                transform.setPosition(new Vector3d(at.x+spot[0],at.y,at.z+spot[1]));
                transform.setRotation(new Rotation3f(0,yaw,0));
                var head=store.getComponent(ref,HeadRotation.getComponentType());if(head!=null)head.setRotation(new Rotation3f(0,yaw,0));
                var next=movement(bearer.speed);
                if(!next.equals(bearer.movement)){
                    bearer.movement=next;
                    AnimationUtils.playAnimation(ref,AnimationSlot.Movement,next,store);
                    var animations=store.getComponent(ref,ActiveAnimationComponent.getComponentType());if(animations!=null)animations.setPlayingAnimation(AnimationSlot.Movement,next);
                }
            }
        });
    }

    static boolean carries(String asset){return LAYOUTS.containsKey(asset);}

    /** Called on the litter's world thread right after the litter is spawned. */
    static void spawn(Store<EntityStore> store,Ref<EntityStore> litter,String asset){
        var pose=store.getComponent(litter,TransformComponent.getComponentType());if(pose==null)return;
        var at=pose.getPosition();float yaw=pose.getRotation().yaw();
        int seat=0;
        for(var spot:LAYOUTS.getOrDefault(asset,List.of())){
            // Since Update 8 every rider of an entity needs its own seat, or the second one is thrown off. Seat 0 stays the driver's.
            seat++;
            var base=ModelAsset.getAssetMap().getAsset(spot.asset());if(base==null)continue;
            var offset=offset(spot.x(),spot.z(),yaw);
            var holder=EntityStore.REGISTRY.newHolder();
            holder.addComponent(NetworkId.getComponentType(),new NetworkId(store.getExternalData().takeNextNetworkId()));
            holder.addComponent(EntityStore.REGISTRY.getNonSerializedComponentType(),NonSerialized.get());
            holder.addComponent(type,new Bearer(litter,spot.x(),spot.z()));
            holder.addComponent(TransformComponent.getComponentType(),new TransformComponent(new Vector3d(at.x+offset[0],at.y,at.z+offset[1]),new Rotation3f(0,yaw,0)));
            holder.addComponent(HeadRotation.getComponentType(),new HeadRotation(new Rotation3f(0,yaw,0)));
            holder.addComponent(ModelComponent.getComponentType(),new ModelComponent(new Livery(Model.createUnitScaleModel(base),skin(spot.seed(),spot.tone()),new UUID(0x11773e5L,spot.seed()))));
            var animations=new ActiveAnimationComponent();animations.setPlayingAnimation(AnimationSlot.Movement,"Idle");
            holder.addComponent(ActiveAnimationComponent.getComponentType(),animations);
            if(!FOLLOW)holder.addComponent(MountedComponent.getComponentType(),MountedComponent.forEntity(litter,seat,null,new Vector3f((float)spot.x(),0,(float)spot.z()),MovementControllerType.Minecart));
            var ref=store.addEntity(holder,AddReason.SPAWN);
            // ModelSpawned gives every model a collider. Bearers must not block players or catch projectiles.
            if(ref!=null&&store.getComponent(ref,BoundingBox.getComponentType())!=null)store.removeComponent(ref,BoundingBox.getComponentType());
        }
    }

    static PlayerSkin skin(long seed,String tone){
        var skin=CosmeticsModule.get().generateRandomSkin(new Random(seed));
        var dressed=new PlayerSkin(skin);
        dressed.bodyCharacteristic=body(skin.bodyCharacteristic,tone);
        dressed.overtop=LIVERY.get("overtop");dressed.undertop=LIVERY.get("undertop");dressed.pants=LIVERY.get("pants");dressed.shoes=LIVERY.get("shoes");
        dressed.headAccessory=LIVERY.get("headAccessory");dressed.overpants=null;dressed.gloves=null;dressed.cape=null;dressed.faceAccessory=null;dressed.earAccessory=null;
        try{CosmeticsModule.get().validateSkin(dressed);return dressed;}
        catch(CosmeticsModule.InvalidSkinException failure){
            EterniaModPlugin.get().getLogger().atWarning().log("Litter bearer livery is not a valid skin, using random clothes: %s",failure.getMessage());
            return skin;
        }
    }

    /** Keeps the random build (Default, Muscular or Goblin) with this bearer's fixed skin tone. */
    static String body(String random,String tone){
        int dot=random==null?-1:random.indexOf('.');
        String build=dot>0?random.substring(0,dot):"Default";
        return build+"."+tone;
    }

    /** A bearer's place relative to the litter, turned by the litter's yaw: the model faces +Z, the game's yaw 0 faces -Z. */
    static double[] offset(double x,double z,double yaw){
        double c=Math.cos(yaw),s=Math.sin(yaw);
        return new double[]{-x*c-z*s,x*s-z*c};
    }
    static String movement(double speed){return speed<.4?"Idle":speed<3?"Walk":"Run";}

    /** The vanilla player model with this bearer's skin layers. Its own animation sets (the pole clips) are kept. */
    private static final class Livery extends Model {
        final com.hypixel.hytale.protocol.Model packet;
        Livery(Model base,PlayerSkin skin,UUID id){
            super(base);
            var avatar=new com.hypixel.hytale.protocol.Model(base.toPacket());
            WardrobeAvatar.dress(avatar,skin,id);
            packet=avatar;
        }
        @Override public String getModelAssetId(){return packet.assetId;}
        @Override public com.hypixel.hytale.protocol.Model toPacket(){return packet;}
    }
}
