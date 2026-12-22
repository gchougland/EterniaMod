package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.wildland.WildLandIndex;
import com.hypixel.hytale.builtin.adventure.wilderness.component.WildernessLocation;
import com.hypixel.hytale.builtin.adventure.worldevents.condition.location.EventLocation;
import com.hypixel.hytale.builtin.adventure.worldevents.util.Vector3iList;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.concurrent.CompletableFuture;
import org.joml.Vector3i;

/**
 * Vanilla's wilderness search for world event sites (goblin breaches), registered under its own id, that drops every
 * spot on or near someone's land. Claims are read from the in memory land index, never from storage.
 */
public final class ClaimFreeLocation implements EventLocation {
    /** How far from a claim a site must be: the breach prefab plus the clearance vanilla asks for. */
    static final int MARGIN=24;
    private final EventLocation inner;
    ClaimFreeLocation(EventLocation inner){this.inner=inner;}

    @Override public CompletableFuture<Vector3iList> find(Store<EntityStore> store) {
        String world=store.getExternalData().getWorld().getName();
        return inner.find(store).thenApply(found->{
            var kept=new Vector3iList(found.size());var at=new Vector3i();
            for(int i=0;i<found.size();i++){found.get(i,at);if(free(world,at.x,at.z))kept.add(at.x,at.y,at.z);}
            return kept;
        });
    }
    static boolean free(String world,int x,int z) {
        for(int dx=-MARGIN;dx<=MARGIN;dx+=MARGIN/2)for(int dz=-MARGIN;dz<=MARGIN;dz+=MARGIN/2)
            if(WildLandIndex.at(world,x+dx,z+dz)!=null)return false;
        return true;
    }

    public static final class Config extends WildernessLocation.Config {
        public static final BuilderCodec<Config> CODEC=BuilderCodec.builder(Config.class,Config::new,WildernessLocation.Config.CODEC)
            .documentation("Random wilderness positions near a player, away from anyone's land.")
            .afterDecode(Config::decoded).build();
        private void decoded(){afterDecode();}
        @Override public EventLocation create(){return new ClaimFreeLocation(super.create());}
    }
}
