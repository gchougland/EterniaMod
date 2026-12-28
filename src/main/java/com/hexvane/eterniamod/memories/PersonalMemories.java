package com.hexvane.eterniamod.memories;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.MemoryService;
import com.hypixel.hytale.builtin.adventure.memories.MemoriesGameplayConfig;
import com.hexvane.eterniamod.portals.PortalPlacement;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.builtin.adventure.memories.memories.Memory;
import com.hypixel.hytale.builtin.adventure.memories.memories.npc.NPCMemory;
import com.hypixel.hytale.codec.ExtraInfo;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.asset.type.gameplay.GameplayConfig;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import org.bson.BsonDocument;
import org.bson.BsonInt64;
import org.bson.BsonString;

/**
 * The world thread's view of each online player's recorded memories, in the set of the world group they are in now
 * (the group their inventory belongs to: Hub and housing worlds share one, each adventure world has its own). Nothing
 * counts until that set has loaded.
 */
public final class PersonalMemories {
    private final EterniaServices services;
    private final HytaleLogger logger;
    /** Keyed by player and set ({@code uuid|set}). */
    private final Map<String,CompletableFuture<Map<String,MemoryService.Entry>>> loaded=new ConcurrentHashMap<>();

    PersonalMemories(EterniaServices services,HytaleLogger logger){this.services=services;this.logger=logger;}

    /** Returns null and starts loading when the player's memories are not in memory yet. */
    @Nullable public Map<String,MemoryService.Entry> recorded(UUID player) {
        String set=set(player);String key=key(player,set);
        var read=loaded.computeIfAbsent(key,unused->SocialUiBootstrap.supply(services,()->services.memories().recorded(player,set)));
        try{return read.getNow(null);}
        catch(java.util.concurrent.CompletionException failure){
            if(loaded.remove(key,read))logger.atWarning().withCause(failure).log("Memories could not load for %s",player);
            return null;
        }
    }
    private static String set(UUID player){return com.hexvane.eterniamod.inventory.WorldInventories.currentGroup(player);}
    private static String key(UUID player,String set){return player+"|"+set;}
    public int level(UUID player,GameplayConfig gameplayConfig) {
        var memories=recorded(player);var config=MemoriesGameplayConfig.get(gameplayConfig);
        return memories==null||config==null?1:MemoryService.level(memories.size(),config.getMemoriesAmountPerLevel());
    }
    CompletableFuture<Void> save(UUID player,String group,List<MemoryService.Entry> entries) {
        String key=key(player,group);
        var previous=loaded.get(key);
        return SocialUiBootstrap.supply(services,()->services.memories().record(player,group,entries)).thenAccept(saved->{
            // An overlapping save or reconnect may already have replaced the old snapshot. Reload it in that case.
            loaded.computeIfPresent(key,(unused,current)->current==previous?CompletableFuture.completedFuture(saved):null);
        });
    }
    /** After staff changed a set: whoever has it loaded sees the new memories at once. */
    void replace(UUID player,String group,Map<String,MemoryService.Entry> entries) {
        loaded.computeIfPresent(key(player,group),(unused,current)->CompletableFuture.completedFuture(entries));
    }
    void forget(UUID player){String prefix=player+"|";loaded.keySet().removeIf(key->key.startsWith(prefix));}

    /** What staff read: how many memories, the teleporters they give, and what the next step takes. */
    static String describe(String name,String world,int count,int added,int[] amounts) {
        int level=MemoryService.level(count,amounts),places=PortalPlacement.limit(level);
        var out=new StringBuilder(name).append(" has ").append(count).append(" memories in ").append(world);
        if(added>0)out.append(" (").append(added).append(" added by staff)");
        out.append(", which gives ").append(places).append(" teleporters.");
        if(amounts!=null)for(int amount:amounts) {
            int more=PortalPlacement.limit(MemoryService.level(amount,amounts));
            if(amount>count&&more>places)return out.append(" ").append(amount).append(" memories gives ").append(more).append(".").toString();
        }
        return out.append(" That is the most there is.").toString();
    }

    /** Vanilla keeps the location private, so it is read and written through the memory's own saved form. */
    static MemoryService.Entry entry(Memory memory) {
        if(!(memory instanceof NPCMemory npc))return new MemoryService.Entry(memory.getId(),memory.getTitle(),"",System.currentTimeMillis());
        var saved=NPCMemory.CODEC.encode(npc,new ExtraInfo());
        String location=text(saved,"FoundLocationNameKey");
        if(location.isEmpty()&&npc.getFoundLocationZoneNameKey()!=null)location="server.map.region."+npc.getFoundLocationZoneNameKey();
        return new MemoryService.Entry(npc.getNpcRole(),npc.getTitle(),location,npc.getCapturedTimestamp());
    }
    static NPCMemory npcMemory(String id,String title,String location,long capturedAt) {
        var saved=new BsonDocument("NPCRole",new BsonString(id)).append("TranslationKey",new BsonString(title))
            .append("CapturedTimestamp",new BsonInt64(capturedAt)).append("FoundLocationNameKey",new BsonString(location));
        return NPCMemory.CODEC.decode(saved,new ExtraInfo());
    }
    private static String text(BsonDocument document,String key){var value=document.get(key);return value!=null&&value.isString()?value.asString().getValue():"";}
}
