package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.goblins.GoblinProgress;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/**
 * Each player's own goblin campaign steps, one record per adventure world: the lab repaired in one world is still broken
 * in the next. {@code set} is the world group, as memories and inventories use. Levels only rise, except by an
 * administrator.
 */
public final class GoblinLedgerService extends DomainSupport {
    static final String NAMESPACE="goblin_ledger";
    GoblinLedgerService(TransactionalStore store,Clock clock,Supplier<UUID> ids){super(store,clock,ids);}

    static String rowKey(UUID player,String set){return Objects.requireNonNull(player)+"@"+text(set,"world set",200);}

    /** A player's steps in one set. */
    public Map<String,Integer> levels(UUID player,String set) {
        return store.transaction(tx->row(tx,player,set).map(GoblinLedgerService::levels).orElseGet(Map::of));
    }

    /**
     * The player's record for a set. Steps made before each world had its own were kept once per player, with no note of
     * the world: the first adventure world that asks takes them, once, and every other world starts from nothing.
     */
    private static Optional<TransactionalStore.Row> row(TransactionalStore.Transaction tx,UUID player,String set) {
        String key=rowKey(player,set);var own=tx.find(NAMESPACE,key);
        if(own.isPresent()||!set.startsWith("world:"))return own;
        var old=tx.find(NAMESPACE,player.toString()).filter(r->!r.fields().isEmpty());
        if(old.isEmpty())return own;
        tx.save(NAMESPACE,old.get().key(),old.get().revision(),Map.of());
        return Optional.of(tx.save(NAMESPACE,key,0,old.get().fields()));
    }

    /**
     * A step was made in a temple. Each of these players gets it in that temple's set if it is their next step there, and
     * keeps what they had otherwise. Returns every player's steps in the set afterwards. Repeating a credit changes nothing.
     */
    public Map<UUID,Map<String,Integer>> credit(Collection<UUID> players,String set,String key,int level) {
        require(GoblinProgress.campaignKey(key),INVALID_INPUT,"Not a goblin campaign step");
        return store.transaction(tx->{
            var out=new HashMap<UUID,Map<String,Integer>>();
            for(UUID player:new LinkedHashSet<>(players)) {
                var row=row(tx,player,set);var current=row.map(GoblinLedgerService::levels).orElseGet(Map::of);
                if(GoblinProgress.nextStep(current,key,level)) {
                    var fields=new TreeMap<>(row.map(TransactionalStore.Row::fields).orElseGet(Map::of));fields.put(key,Integer.toString(level));
                    current=levels(tx.save(NAMESPACE,rowKey(player,set),row.map(TransactionalStore.Row::revision).orElse(0L),fields));
                }
                out.put(player,current);
            }
            return Map.copyOf(out);
        });
    }

    /** Administrator correction: sets one step exactly. Zero or less removes it. */
    public Map<String,Integer> set(UUID player,String set,String key,int level) {
        require(GoblinProgress.campaignKey(key),INVALID_INPUT,"Not a goblin campaign step");
        return store.transaction(tx->{
            var row=row(tx,player,set);var fields=new TreeMap<>(row.map(TransactionalStore.Row::fields).orElseGet(Map::of));
            if(level>0)fields.put(key,Integer.toString(level));else fields.remove(key);
            return levels(tx.save(NAMESPACE,rowKey(player,set),row.map(TransactionalStore.Row::revision).orElse(0L),fields));
        });
    }

    /** Administrator correction: clears every step in one set. */
    public void reset(UUID player,String set) {
        store.transaction(tx->{row(tx,player,set).ifPresent(r->tx.save(NAMESPACE,r.key(),r.revision(),Map.of()));return null;});
    }

    private static Map<String,Integer> levels(TransactionalStore.Row row) {
        var out=new TreeMap<String,Integer>();
        for(var field:row.fields().entrySet()){try{int level=Integer.parseInt(field.getValue());if(level>0)out.put(field.getKey(),level);}catch(NumberFormatException ignored){}}
        return Collections.unmodifiableMap(out);
    }
}
