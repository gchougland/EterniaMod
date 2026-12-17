package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.goblins.GoblinProgress;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Each player's own goblin campaign steps. Levels only rise, except by an administrator. */
public final class GoblinLedgerService extends DomainSupport {
    static final String NAMESPACE="goblin_ledger";
    GoblinLedgerService(TransactionalStore store,Clock clock,Supplier<UUID> ids){super(store,clock,ids);}

    public Map<String,Integer> levels(UUID player){Objects.requireNonNull(player);return store.transaction(tx->tx.find(NAMESPACE,player.toString()).map(GoblinLedgerService::levels).orElseGet(Map::of));}

    /** Several players' steps in one read. Players with nothing recorded map to an empty ledger. */
    public Map<UUID,Map<String,Integer>> levels(Collection<UUID> players) {
        var keys=players.stream().map(UUID::toString).distinct().toList();
        return store.transaction(tx->{var rows=tx.findAll(NAMESPACE,keys);var out=new HashMap<UUID,Map<String,Integer>>();
            for(String key:keys)out.put(UUID.fromString(key),rows.containsKey(key)?levels(rows.get(key)):Map.of());return Map.copyOf(out);});
    }

    /**
     * A step was made in a temple. Each of these players gets it if it is their next step, and keeps what they had
     * otherwise. Returns every player's ledger afterwards. Repeating a credit changes nothing.
     */
    public Map<UUID,Map<String,Integer>> credit(Collection<UUID> players,String key,int level) {
        require(GoblinProgress.campaignKey(key),INVALID_INPUT,"Not a goblin campaign step");
        var keys=players.stream().map(UUID::toString).distinct().toList();
        return store.transaction(tx->{
            var rows=tx.findAll(NAMESPACE,keys);var out=new HashMap<UUID,Map<String,Integer>>();
            for(String id:keys) {
                var row=rows.get(id);var current=row==null?Map.<String,Integer>of():levels(row);
                if(GoblinProgress.nextStep(current,key,level)) {
                    var fields=new TreeMap<>(row==null?Map.<String,String>of():row.fields());fields.put(key,Integer.toString(level));
                    current=levels(tx.save(NAMESPACE,id,row==null?0:row.revision(),fields));
                }
                out.put(UUID.fromString(id),current);
            }
            return Map.copyOf(out);
        });
    }

    /** Administrator correction: sets one step exactly. Zero or less removes it. */
    public Map<String,Integer> set(UUID player,String key,int level) {
        require(GoblinProgress.campaignKey(key),INVALID_INPUT,"Not a goblin campaign step");
        return store.transaction(tx->{
            var row=tx.find(NAMESPACE,player.toString());var fields=new TreeMap<>(row.map(TransactionalStore.Row::fields).orElseGet(Map::of));
            if(level>0)fields.put(key,Integer.toString(level));else fields.remove(key);
            return levels(tx.save(NAMESPACE,player.toString(),row.map(TransactionalStore.Row::revision).orElse(0L),fields));
        });
    }

    /** Administrator correction: clears every step. */
    public void reset(UUID player) {
        store.transaction(tx->{var row=tx.find(NAMESPACE,player.toString());
            row.ifPresent(r->tx.save(NAMESPACE,r.key(),r.revision(),Map.of()));return null;});
    }

    private static Map<String,Integer> levels(TransactionalStore.Row row) {
        var out=new TreeMap<String,Integer>();
        for(var field:row.fields().entrySet()){try{int level=Integer.parseInt(field.getValue());if(level>0)out.put(field.getKey(),level);}catch(NumberFormatException ignored){}}
        return Collections.unmodifiableMap(out);
    }
}
