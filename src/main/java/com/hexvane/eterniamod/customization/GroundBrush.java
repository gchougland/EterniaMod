package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.placement.BuildingPlacementCameraUtil;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.MouseButtonState;
import com.hypixel.hytale.protocol.MouseButtonType;
import com.hypixel.hytale.protocol.packets.interface_.Page;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.player.*;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.joml.Vector3i;

/** The camera sends the ground under its cursor. All brush state is owned by the player's world thread. */
final class GroundBrush {
    private static final Map<UUID,GroundBrush> active = new ConcurrentHashMap<>();
    private record Dab(int x,int y,int z,boolean raise) {}
    private final ArrayDeque<Dab> queue = new ArrayDeque<>();
    private final Set<Long> stroke = new HashSet<>();
    private final World world;
    private final UUID plot;
    private final PlayerRef player;
    private final CustomizationCatalog.PathStyle material;
    private MouseButtonType held;
    private boolean working;
    private boolean finishing;
    private Vector3i lastTarget;

    private GroundBrush(World world,UUID plot,PlayerRef player,CustomizationCatalog.PathStyle material) {
        this.world=world; this.plot=plot; this.player=player; this.material=material;
    }

    static void register(EterniaModPlugin plugin) {
        var events=plugin.getEventRegistry();
        events.register(PlayerMouseButtonEvent.class,event -> {
            var brush=active.get(event.getPlayerRefComponent().getUuid());
            if(brush==null || brush.finishing || !brush.inWorld(event.getPlayerRef())) return;
            event.setCancelled(true);
            var button=event.getMouseButton();
            if(button.state==MouseButtonState.Released) {
                if(brush.held==button.mouseButtonType) {
                    brush.dab(event.getTargetBlock());
                    brush.held=null;
                    brush.stroke.clear();
                }
                return;
            }
            if(button.mouseButtonType==MouseButtonType.Middle || (brush.material!=null && button.mouseButtonType==MouseButtonType.Right)) {
                brush.finish(); return;
            }
            if(button.mouseButtonType!=MouseButtonType.Left && button.mouseButtonType!=MouseButtonType.Right) return;
            brush.lastTarget=null;
            brush.held=button.mouseButtonType;
            brush.stroke.clear();
            brush.dab(event.getTargetBlock());
        });
        events.register(PlayerMouseMotionEvent.class,event -> {
            if(active.isEmpty()) return;
            var ref=event.getPlayerRef();
            if(!ref.isValid()) return;
            var player=ref.getStore().getComponent(ref,PlayerRef.getComponentType());
            var brush=player==null?null:active.get(player.getUuid());
            if(brush!=null && brush.held!=null && brush.inWorld(ref)) brush.dab(event.getTargetBlock());
        });
        events.registerGlobal(RemovedPlayerFromWorldEvent.class,event -> {
            var player=event.getHolder().getComponent(PlayerRef.getComponentType());
            if(player!=null) { var brush=active.get(player.getUuid()); if(brush!=null && brush.world==event.getWorld()) brush.abort(); }
        });
    }

    static void start(Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,HubPlotRecord plot,CustomizationCatalog.PathStyle material) {
        var pos=store.getComponent(ref,TransformComponent.getComponentType()).getPosition();
        if(!plot.containsColumn((int)Math.floor(pos.x),(int)Math.floor(pos.z))) {
            player.sendMessage(Message.raw("Stand on your plot to use the brush.")); return;
        }
        store.getComponent(ref,Player.getComponentType()).getPageManager().setPage(ref,store,Page.None);
        active.put(player.getUuid(),new GroundBrush(store.getExternalData().getWorld(),plot.getPlotId(),player,material));
        BuildingPlacementCameraUtil.applyBirdsEye(player,24,pos.x,pos.y,pos.z,pos.x,pos.y,pos.z);
        player.sendMessage(Message.raw(material==null
            ? "Click or drag on the ground. Left raises it, right lowers it. Middle click or open your Journal to finish."
            : "Click or drag to paint "+material.name()+". Right click to finish."));
    }

    private boolean inWorld(Ref<EntityStore> ref) {
        return ref.isValid() && ref.getStore()==world.getEntityStore().getStore();
    }
    static void finishFor(PlayerRef player) {
        var brush=active.get(player.getUuid());
        if(brush!=null && !brush.finishing) brush.finish();
    }
    private void finish() {
        held=null;
        finishing=true;
        BuildingPlacementCameraUtil.resetToPlayerCamera(player);
        drain();
    }
    private void abort() {
        if(active.remove(player.getUuid(),this)) BuildingPlacementCameraUtil.resetToPlayerCamera(player);
    }
    static void stop() { active.values().forEach(GroundBrush::abort); }

    private void dab(Vector3i target) {
        if(target==null || queue.size()>=128 || stroke.size()>=2048) return;
        var ref=player.getReference();
        if(ref==null || !inWorld(ref)) return;
        var pos=ref.getStore().getComponent(ref,TransformComponent.getComponentType()).getPosition();
        if(Math.abs(pos.x-target.x)>48 || Math.abs(pos.z-target.z)>48 || Math.abs(pos.y-target.y)>48) return;
        if(lastTarget!=null && target.y==lastTarget.y) {
            int dx=target.x-lastTarget.x, dz=target.z-lastTarget.z;
            int steps=Math.max(Math.abs(dx),Math.abs(dz));
            if(steps<=32) for(int i=1;i<steps && queue.size()<127;i++)
                enqueue(new Vector3i(lastTarget.x+Math.round((float)dx*i/steps),target.y,lastTarget.z+Math.round((float)dz*i/steps)));
        }
        enqueue(target);
        lastTarget=new Vector3i(target);
        drain();
    }
    private void enqueue(Vector3i target) {
        var block=ChunkSectionBlockUtil.blockType(world,target.x,target.y,target.z);
        if(block==null || !stroke.add(((long)target.x<<32) | Integer.toUnsignedLong(target.z))) return;
        int y=target.y-(TerraformBlocks.isKeptGrass(block.getId())?1:0);
        queue.add(new Dab(target.x,y,target.z,held==MouseButtonType.Left));
    }

    private void drain() {
        if(working || active.get(player.getUuid())!=this) return;
        if(queue.isEmpty()) {
            if(finishing) active.remove(player.getUuid(),this);
            return;
        }
        var first=queue.removeFirst();
        int dx=0,dz=0,length=1;
        var last=first;
        while(!queue.isEmpty() && length<16) {
            var next=queue.peekFirst();
            int sx=next.x-last.x, sz=next.z-last.z;
            if(next.y!=first.y || next.raise!=first.raise || Math.abs(sx)+Math.abs(sz)!=1
                || (length>1 && (dx!=sx || dz!=sz))) break;
            dx=sx; dz=sz; last=queue.removeFirst(); length++;
        }
        int x=Math.min(first.x,last.x),z=Math.min(first.z,last.z);
        int width=Math.abs(first.x-last.x)+1,depth=Math.abs(first.z-last.z)+1;
        working=true;
        PropWork.submit(player.getUuid(),plot,()->{
            var service=CustomizationBootstrap.service();
            if(service==null || active.get(player.getUuid())!=this) return null;
            var edit=service.brush(world,plot,player.getUuid(),x,first.y,z,width,depth,first.raise,material);
            if(active.get(player.getUuid())==this) service.confirm(world,edit);
            return null;
        }).whenCompleteAsync((unused,error)->{
            working=false;
            if(active.get(player.getUuid())!=this) return;
            if(error!=null) {
                while(error.getCause()!=null) error=error.getCause();
                player.sendMessage(Message.raw(Objects.requireNonNullElse(error.getMessage(),"Choose open ground on your plot.")));
            }
            drain();
        },world);
    }
}
