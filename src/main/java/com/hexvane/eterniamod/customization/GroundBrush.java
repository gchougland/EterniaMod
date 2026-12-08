package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.placement.BuildingPlacementCameraUtil;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChain;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChains;
import com.hypixel.hytale.protocol.packets.interaction.CancelInteractionChain;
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
import com.hypixel.hytale.protocol.BlockUpdate;
import com.hypixel.hytale.protocol.ComponentUpdate;
import com.hypixel.hytale.protocol.Direction;
import com.hypixel.hytale.protocol.EntityUpdate;
import com.hypixel.hytale.protocol.ModelTransform;
import com.hypixel.hytale.protocol.Position;
import com.hypixel.hytale.protocol.TransformUpdate;
import com.hypixel.hytale.protocol.packets.entities.EntityUpdates;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.joml.Vector3i;
import com.hypixel.hytale.server.core.modules.interaction.components.CarriedBlock;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.server.core.event.events.ecs.InventorySetActiveSlotEvent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;

/** The camera sends the ground under its cursor. All brush state is owned by the player's world thread. */
public final class GroundBrush {
    public static final String TOOL = "Eternia_Ground_Brush";
    private BrushHud hud;
    private static final Map<UUID,GroundBrush> active = new ConcurrentHashMap<>();
    private record Dab(int x,int y,int z,boolean raise) {}
    private final ArrayDeque<Dab> queue = new ArrayDeque<>();
    private final Set<Long> stroke = new HashSet<>();
    private final World world;
    private final UUID plot;
    private final PlayerRef player;
    private final CustomizationCatalog.PathStyle material;
    private final boolean cutGrass;
    private final boolean smooth;
    private int width = 1;
    private static com.hypixel.hytale.server.core.io.adapter.PacketFilter inputFilter;
    private MouseButtonType held;
    private boolean working;
    private volatile boolean finishing;
    private Vector3i lastTarget;

    private GroundBrush(World world,UUID plot,PlayerRef player,CustomizationCatalog.PathStyle material,boolean cutGrass,boolean smooth) {
        this.smooth=smooth; this.cutGrass=cutGrass; this.world=world; this.plot=plot; this.player=player; this.material=material;
    }

    static void register(EterniaModPlugin plugin) {
        plugin.getEntityStoreRegistry().registerSystem(new SlotChange());
        inputFilter=com.hypixel.hytale.server.core.io.adapter.PacketAdapters.registerInbound(
            (com.hypixel.hytale.server.core.io.adapter.PlayerPacketFilter)(player,packet) -> {
                var brush=active.get(player.getUuid());
                if (brush==null || brush.finishing) return false;
                if(!(packet instanceof SyncInteractionChains chains)) return false;
                return filterItemClicks(chains,update -> {
                    if(update.interactionType==InteractionType.Ability1)
                        brush.world.execute(()->{if(active.get(player.getUuid())==brush && !brush.finishing) brush.finish();});
                    player.getPacketHandler().writeNoCache(new CancelInteractionChain(update.chainId,update.forkedId));
                });
            });
        var events=plugin.getEventRegistry();
        events.register(PlayerMouseButtonEvent.class,event -> {
            var brush=active.get(event.getPlayerRefComponent().getUuid());
            if(brush==null || brush.finishing || !brush.inWorld(event.getPlayerRef())) return;
            event.setCancelled(true);
            brush.aim(event.getTargetBlock());
            var button=event.getMouseButton();
            if((brush.material!=null || brush.cutGrass || brush.smooth) && button.mouseButtonType==MouseButtonType.Right) {
                if(button.state==MouseButtonState.Released) brush.finish();
                return;
            }
            if(button.state==MouseButtonState.Released) {
                if(brush.held==button.mouseButtonType) {
                    brush.dab(event.getTargetBlock());
                    brush.held=null;
                    brush.stroke.clear();
                }
                return;
            }
            if(button.mouseButtonType==MouseButtonType.Middle) {
                brush.resize(brush.width==5?1:brush.width+2);
                return;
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
            if(brush!=null && !brush.finishing && brush.inWorld(ref)) {
                brush.aim(event.getTargetBlock());
                if(brush.held!=null) brush.dab(event.getTargetBlock());
            }
        });
        events.registerGlobal(AddPlayerToWorldEvent.class,event -> clearTool(event.getHolder()));
        events.registerGlobal(RemovedPlayerFromWorldEvent.class,event -> {
            clearTool(event.getHolder());
            var player=event.getHolder().getComponent(PlayerRef.getComponentType());
            if(player!=null) { var brush=active.get(player.getUuid()); if(brush!=null && brush.world==event.getWorld()) {
                BrushHud.hide(event.getHolder().getComponent(Player.getComponentType()),player);
                brush.abort();
            } }
        });
    }

    static void start(Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,HubPlotRecord plot,CustomizationCatalog.PathStyle material) {
        start(ref,store,player,plot,material,false,false);
    }
    static boolean filterItemClicks(SyncInteractionChains chains,java.util.function.Consumer<SyncInteractionChain> cancel) {
        if(chains.updates==null || chains.updates.length==0) return false;
        var allowed=new ArrayList<SyncInteractionChain>();
        for(var update:chains.updates) {
            if(update!=null && brushClick(update.interactionType)) {
                if(update.initial) cancel.accept(update);
            } else allowed.add(update);
        }
        if(allowed.size()==chains.updates.length) return false;
        if(allowed.isEmpty()) return true;
        chains.updates=allowed.toArray(SyncInteractionChain[]::new);
        return false;
    }

    static boolean brushClick(InteractionType type) {
        return type==InteractionType.Primary || type==InteractionType.Secondary
            || type==InteractionType.Use || type==InteractionType.Pick
            || type==InteractionType.Ability1 || type==InteractionType.Ability2
            || type==InteractionType.Ability3 || type==InteractionType.Ability4;
    }
    static void start(Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,HubPlotRecord plot,CustomizationCatalog.PathStyle material,boolean cutGrass,boolean smooth) {
        var pos=store.getComponent(ref,TransformComponent.getComponentType()).getPosition();
        if(!plot.containsColumn((int)Math.floor(pos.x),(int)Math.floor(pos.z))) {
            player.sendMessage(Message.raw("Stand on your plot to use the brush.")); return;
        }
        if(store.getComponent(ref,CarriedBlock.getComponentType())!=null) {
            player.sendMessage(Message.translation("eterniamod_common.eterniamod.common.carryHandsFull"));
            return;
        }
        var component=store.getComponent(ref,Player.getComponentType());
        component.getPageManager().setPage(ref,store,Page.None);
        var brush=new GroundBrush(store.getExternalData().getWorld(),plot.getPlotId(),player,material,cutGrass,smooth);
        store.addComponent(ref,CarriedBlock.getComponentType(),new CarriedBlock(TOOL,null,null));
        active.put(player.getUuid(),brush);
        brush.hud=new BrushHud(player,material,cutGrass,smooth);
        component.getHudManager().addCustomHud(player,brush.hud);
        BuildingPlacementCameraUtil.applyBirdsEye(player,24,pos.x,pos.y,pos.z,pos.x,pos.y,pos.z);
        player.sendMessage(Message.raw("Scroll to resize the brush, or middle click to cycle sizes. " + (smooth ? "Drag over uneven ground to smooth it. Right click to finish." : cutGrass
            ? "Drag to trim grass blades. Right click to finish." : material==null
            ? "Click or drag on the ground. Left raises it, right lowers it. Press your first ability key (Q by default) to finish."
            : "Click or drag to paint "+material.name()+". Right click to finish.")));
    }

    private boolean inWorld(Ref<EntityStore> ref) {
        return ref.isValid() && ref.getStore()==world.getEntityStore().getStore();
    }

    private static final class SlotChange extends EntityEventSystem<EntityStore, InventorySetActiveSlotEvent> {
        SlotChange() { super(InventorySetActiveSlotEvent.class); }
        @Override public Query<EntityStore> getQuery() { return PlayerRef.getComponentType(); }
        @Override public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                                     CommandBuffer<EntityStore> buffer, InventorySetActiveSlotEvent event) {
            if (event.getInventorySectionId() != InventoryComponent.HOTBAR_SECTION_ID || active.isEmpty()) return;
            var player = chunk.getComponent(index, PlayerRef.getComponentType());
            var brush = active.get(player.getUuid());
            if (brush == null || brush.finishing || brush.world != store.getExternalData().getWorld()) return;
            var hotbar = chunk.getComponent(index, InventoryComponent.Hotbar.getComponentType());
            if (hotbar != null) brush.resize(scrolledWidth(brush.width, event.getPreviousSlot(),
                event.getNewSlot(), hotbar.getInventory().getCapacity()));
        }
    }

    static int scrolledWidth(int width, int previous, int next, int slots) {
        if (slots < 3 || previous < 0 || previous >= slots || next < 0 || next >= slots) return width;
        if (next == (previous + slots - 1) % slots) return Math.min(5, width + 2);
        if (next == (previous + 1) % slots) return Math.max(1, width - 2);
        return width;
    }

    private void resize(int next) {
        if (width == next) return;
        width = next;
        hud.size(width);
        drawRing();
    }
    static void finishFor(PlayerRef player) {
        var brush=active.get(player.getUuid());
        if(brush!=null && !brush.finishing) brush.finish();
    }
    private void finish() {
        held=null;
        finishing=true;
        putAway();
        drain();
    }
    private static void clearTool(Holder<EntityStore> holder) {
        var carried=holder.getComponent(CarriedBlock.getComponentType());
        if(carried!=null && TOOL.equals(carried.getBlockTypeKey())) holder.removeComponent(CarriedBlock.getComponentType());
    }
    private void putAway() {
        hideRing();
        var ref=player.getReference();
        if(ref!=null && inWorld(ref)) {
            var store=ref.getStore();
            var carried=store.getComponent(ref,CarriedBlock.getComponentType());
            if(carried!=null && TOOL.equals(carried.getBlockTypeKey())) store.removeComponent(ref,CarriedBlock.getComponentType());
            BrushHud.hide(store.getComponent(ref,Player.getComponentType()),player);
        }
        BuildingPlacementCameraUtil.resetToPlayerCamera(player);
    }
    public static void onDeath(PlayerRef player,World world) {
        var brush=active.get(player.getUuid());
        if(brush!=null && brush.world==world) world.execute(brush::abort);
    }
    private void abort() {
        if(active.remove(player.getUuid(),this)) putAway();
    }
    static void stop() {
        if(inputFilter!=null) { com.hypixel.hytale.server.core.io.adapter.PacketAdapters.deregisterInbound(inputFilter); inputFilter=null; }
        active.values().forEach(brush -> { if(brush.world.isInThread()) brush.abort(); else brush.world.execute(brush::abort); }); }

    private Vector3i cursor;
    private int ringId=-1;
    private int ringWidth;
    private void aim(Vector3i target) {
        if(Objects.equals(cursor,target)) return;
        cursor=target==null?null:new Vector3i(target);
        if(cursor==null) hideRing(); else drawRing();
    }

    private void hideRing() {
        if(ringId<0) return;
        player.getPacketHandler().writeNoCache(new EntityUpdates(new int[]{ringId},null));
        ringId=-1;
    }

    private void drawRing() {
        if(cursor==null || finishing) return;
        boolean spawn=ringId<0;
        var updates=new ArrayList<ComponentUpdate>();
        if(spawn || ringWidth!=width) {
            var blocks=com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap();
            var ring=blocks.getAsset(TOOL).getBlockForState("Cursor");
            if(ring==null) return;
            if(spawn) ringId=world.getEntityStore().takeNextNetworkId();
            updates.add(new BlockUpdate(blocks.getIndex(ring.getId()),2*radius(width)));
            ringWidth=width;
        }
        var surface=ChunkSectionBlockUtil.blockType(world,cursor.x,cursor.y,cursor.z);
        double y=cursor.y+(surface!=null && TerraformBlocks.isKeptGrass(surface.getId())?0:1)+.045;
        var move=new TransformUpdate();
        move.transform=new ModelTransform();
        move.transform.position=new Position(cursor.x+.5,y,cursor.z+.5);
        move.transform.bodyOrientation=new Direction(0,0,0);
        move.transform.lookOrientation=new Direction(0,0,0);
        updates.add(move);
        var entity=new EntityUpdate();
        entity.networkId=ringId;
        entity.updates=updates.toArray(ComponentUpdate[]::new);
        player.getPacketHandler().writeNoCache(new EntityUpdates(null,new EntityUpdate[]{entity}));
    }

    private void dab(Vector3i target) {
        if(target==null || queue.size()>=512 || stroke.size()>=4096) return;
        var ref=player.getReference();
        if(ref==null || !inWorld(ref)) return;
        var pos=ref.getStore().getComponent(ref,TransformComponent.getComponentType()).getPosition();
        if(Math.abs(pos.x-target.x)>48 || Math.abs(pos.z-target.z)>48 || Math.abs(pos.y-target.y)>48) return;
        if(lastTarget!=null && Math.abs(target.y-lastTarget.y)<=2) {
            int dx=target.x-lastTarget.x, dz=target.z-lastTarget.z;
            int steps=Math.max(Math.abs(dx),Math.abs(dz));
            if(steps<=32) for(int i=1;i<steps && queue.size()<510;i++)
                enqueue(new Vector3i(lastTarget.x+Math.round((float)dx*i/steps),lastTarget.y+Math.round((float)(target.y-lastTarget.y)*i/steps),lastTarget.z+Math.round((float)dz*i/steps)));
        }
        enqueue(target);
        lastTarget=new Vector3i(target);
        drain();
    }
    private void enqueue(Vector3i target) {
        var center=ChunkSectionBlockUtil.blockType(world,target.x,target.y,target.z);
        int groundY=target.y-(center!=null && TerraformBlocks.isKeptGrass(center.getId())?1:0);
        int r=width/2;
        for(int x=target.x-r;x<=target.x+r;x++) for(int z=target.z-r;z<=target.z+r;z++) {
            if(!insideBrush(width,x-target.x,z-target.z)) continue;
            if(queue.size()>=512 || stroke.size()>=4096) return;
            boolean raise = held == MouseButtonType.Left;
            if (smooth) {
                int height = naturalHeight(x, groundY, z);
                if (height < 0) continue;
                int sum = 0, count = 0;
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int nearby = naturalHeight(x + dx, height, z + dz);
                    if (nearby >= 0) { sum += nearby; count++; }
                }
                if (count == 0) continue;
                int wanted = Math.round((float)sum / count);
                if (wanted == height) continue;
                raise = wanted > height;
            }
            if(!stroke.add(((long)x<<32)|Integer.toUnsignedLong(z))) continue;
            queue.add(new Dab(x,groundY,z,raise));
        }
    }

    private int naturalHeight(int x, int near, int z) {
        for (int y = Math.min(near + 2, com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MAX_Y - 3); y >= Math.max(1, near - 2); y--) {
            var block = ChunkSectionBlockUtil.blockType(world,x,y,z);
            if (block == null) return -1;
            if (block == com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.EMPTY || TerraformBlocks.isKeptGrass(block.getId())) continue;
            return TerraformBlocks.isGround(block.getId()) && !TerraformBlocks.isTilled(block.getId()) ? y : -1;
        }
        return -1;
    }

    static boolean insideBrush(int width,int dx,int dz) {
        float radius=radius(width);
        return dx*dx+dz*dz<=radius*radius;
    }

    private static float radius(int width) { return width==3?1.4f:width*.5f; }

    private void drain() {
        if(working || active.get(player.getUuid())!=this) return;
        if(queue.isEmpty()) {
            if(finishing) active.remove(player.getUuid(),this);
            return;
        }
        boolean raise=queue.getFirst().raise;
        var cells=new ArrayList<Vector3i>();
        while(!queue.isEmpty() && cells.size()<64 && queue.getFirst().raise==raise) {
            var cell=queue.removeFirst();
            cells.add(new Vector3i(cell.x,cell.y,cell.z));
        }
        working=true;
        PropWork.submit(player.getUuid(),plot,()->{
            var service=CustomizationBootstrap.service();
            if(service!=null) service.editGround(world,plot,player.getUuid(),material,material==null&&!cutGrass?raise:null,
                cells,()->active.get(player.getUuid())==this);
            return null;
        }).whenCompleteAsync((unused,error)->completed(error),world);
    }
    private void completed(Throwable error) {
            working=false;
            if(active.get(player.getUuid())!=this) return;
            if(error!=null) {
                while(error.getCause()!=null) error=error.getCause();
                player.sendMessage(Message.raw(Objects.requireNonNullElse(error.getMessage(),"Choose open ground on your plot.")));
            }
            drain();
    }
}
