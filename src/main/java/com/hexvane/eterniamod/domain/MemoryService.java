package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Memories each player has recorded for themself. Nothing here is shared between players. */
public final class MemoryService extends DomainSupport {
    public record Entry(String id,String title,String location,long capturedAt) {
        public Entry {text(id,"memory id",200);title=title==null?"":title;location=location==null?"":location;}
    }
    private static final String NAMESPACE="player_memory";
    private static final String TITLE="title:",LOCATION="location:",AT="at:",ADDED="added:";
    MemoryService(TransactionalStore store,Clock clock,Supplier<UUID> ids){super(store,clock,ids);}

    /** The set of memories every Hub and housing world shares; each adventure world keeps its own set. */
    public static final String SHARED_SET="shared";

    public Map<String,Entry> recorded(UUID player){return recorded(player,SHARED_SET);}
    /** A player's recorded memories in one set. */
    public Map<String,Entry> recorded(UUID player,String set) {
        Objects.requireNonNull(player);String key=rowKey(player,set);
        return store.transaction(tx->tx.find(NAMESPACE,key).map(MemoryService::entries).orElseGet(Map::of));
    }
    /** The shared set keeps the row every player already had, so memories recorded before sets existed stay there. */
    static String rowKey(UUID player,String set){Objects.requireNonNull(set);return set.equals(SHARED_SET)?player.toString():player+"@"+set;}
    public Map<String,Entry> record(UUID player,Collection<Entry> memories){return record(player,SHARED_SET,memories);}
    /** Adds what the player does not have yet and returns all of their memories. The first recording of a memory is kept. */
    public Map<String,Entry> record(UUID player,String set,Collection<Entry> memories) {
        Objects.requireNonNull(player);Objects.requireNonNull(memories);String key=rowKey(player,set);
        return store.transaction(tx->{
            var existing=tx.find(NAMESPACE,key);
            var fields=new TreeMap<>(existing.map(TransactionalStore.Row::fields).orElseGet(Map::of));boolean changed=false;
            for(Entry memory:memories) {
                if(fields.containsKey(AT+memory.id))continue;
                fields.put(TITLE+memory.id,memory.title);fields.put(LOCATION+memory.id,memory.location);fields.put(AT+memory.id,Long.toString(memory.capturedAt));changed=true;
            }
            if(!changed)return existing.map(MemoryService::entries).orElseGet(Map::of);
            return entries(tx.save(NAMESPACE,key,existing.map(TransactionalStore.Row::revision).orElse(0L),fields));
        });
    }
    /** How many memories a player has after staff set the number, how many of them staff added, and the full list. */
    public record Set(Map<String,Entry> entries,int added) {}
    /** A set of memories, and how many of them staff added. */
    public Set counted(UUID player,String set) {
        String key=rowKey(player,set);
        return store.transaction(tx->tx.find(NAMESPACE,key).map(row->new Set(entries(row),added(row.fields()))).orElseGet(()->new Set(Map.of(),0)));
    }
    /**
     * Staff tool: gives the player exactly {@code count} memories in one set. New ones come from {@code pool} in order and
     * are marked as added, and added ones are the first to go when the number drops. Memories the player recorded are
     * removed, newest first, only when {@code removeRecorded} is set.
     */
    public Set setCount(UUID player,String set,int count,List<Entry> pool,boolean removeRecorded) {
        String key=rowKey(player,set);
        if(count<0)throw new IllegalArgumentException("The number of memories cannot be below 0.");
        return store.transaction(tx->{
            var existing=tx.find(NAMESPACE,key);
            var fields=new TreeMap<>(existing.map(TransactionalStore.Row::fields).orElseGet(Map::of));
            var own=new ArrayList<>(existing.map(MemoryService::entries).orElseGet(Map::of).values());
            // Added ones first, then the newest.
            own.sort(Comparator.comparing((Entry e)->!fields.containsKey(ADDED+e.id)).thenComparing(Comparator.comparingLong(Entry::capturedAt).reversed()).thenComparing(Entry::id));
            int size=own.size(),recorded=size-added(fields);
            if(count<recorded&&!removeRecorded)throw new IllegalArgumentException("That player recorded "+recorded+" memories themselves. Add --confirm=confirm to delete some of those for good.");
            for(int i=0;size>count;i++,size--){String id=own.get(i).id;for(String part:List.of(TITLE,LOCATION,AT,ADDED))fields.remove(part+id);}
            for(Entry memory:pool) {
                if(size>=count)break;
                if(fields.containsKey(AT+memory.id))continue;
                fields.put(TITLE+memory.id,memory.title);fields.put(LOCATION+memory.id,memory.location);fields.put(AT+memory.id,Long.toString(memory.capturedAt));fields.put(ADDED+memory.id,"1");size++;
            }
            if(size<count)throw new IllegalArgumentException("There are only "+size+" memories in the game.");
            var row=tx.save(NAMESPACE,key,existing.map(TransactionalStore.Row::revision).orElse(0L),fields);
            return new Set(entries(row),added(row.fields()));
        });
    }
    private static int added(Map<String,String> fields){return (int)fields.keySet().stream().filter(field->field.startsWith(ADDED)).count();}
    private static Map<String,Entry> entries(TransactionalStore.Row row) {
        var entries=new HashMap<String,Entry>();
        for(var field:row.fields().entrySet()) {
            if(!field.getKey().startsWith(AT))continue;
            String id=field.getKey().substring(AT.length());
            entries.put(id,new Entry(id,row.value(TITLE+id),row.value(LOCATION+id),Long.parseLong(field.getValue())));
        }
        return Map.copyOf(entries);
    }

    /** Level for a number of recorded memories. Level 1 is the start and index 0 of the thresholds is level 2. */
    public static int level(int recordedCount,int[] amountPerLevel) {
        if(amountPerLevel==null)return 1;
        for(int i=amountPerLevel.length-1;i>=0;i--)if(recordedCount>=amountPerLevel[i])return i+2;
        return 1;
    }
    public static boolean canCraft(int requiredLevel,int playerLevel){return requiredLevel<=1||playerLevel>=requiredLevel;}
    public static boolean collectable(String id,Collection<String> recorded,Collection<String> carried){return !recorded.contains(id)&&!carried.contains(id);}
}
