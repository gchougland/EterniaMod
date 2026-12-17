package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.logger.HytaleLogger;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;

/**
 * The world thread's view of each player's goblin steps. Reads never touch storage: a player not in memory yet reads
 * as unknown and starts loading on the worker. Credits commit on the worker and then replace what is in memory.
 */
public final class GoblinLedgers {
    private static final int CREDIT_ATTEMPTS=3;
    static final com.hexvane.eterniamod.runtime.WorkerPools.Key<java.util.concurrent.ThreadPoolExecutor> CREDITS=new com.hexvane.eterniamod.runtime.WorkerPools.Key<>(
        "Goblin progress",com.hexvane.eterniamod.runtime.WorkerPools.Phase.STORAGE,
        ()->new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(256),
            Thread.ofPlatform().daemon().name("Eternia-goblin-progress-",0).factory()));
    private final EterniaServices services;
    private final HytaleLogger logger;
    private final Map<UUID,CompletableFuture<Map<String,Integer>>> loaded=new ConcurrentHashMap<>();

    public GoblinLedgers(EterniaServices services,HytaleLogger logger){this.services=services;this.logger=logger;}

    /** The player's steps, loading them first when needed. Completes on the worker or at once. */
    public CompletableFuture<Map<String,Integer>> ensure(UUID player) {
        var read=loaded.computeIfAbsent(player,p->SocialUiBootstrap.supply(services,()->services.goblins().levels(p)));
        read.whenComplete((levels,failure)->{if(failure!=null&&loaded.remove(player,read))logger.atWarning().withCause(failure).log("Goblin progress could not load for %s",player);});
        return read;
    }

    /** Null while the player's steps are still loading; any thread, no storage. */
    @Nullable public Map<String,Integer> now(UUID player) {
        try{return ensure(player).getNow(null);}catch(CompletionException|java.util.concurrent.CancellationException failure){return null;}
    }

    public boolean known(UUID player){return now(player)!=null;}

    /**
     * A step for each of these players for whom it is the next one. Credits commit one at a time, in the order they
     * were made, on a storage worker that finishes its queue at shutdown, so console level 2 never lands before 1.
     */
    public CompletableFuture<Map<UUID,Map<String,Integer>>> credit(Collection<UUID> players,String key,int level) {
        var recipients=List.copyOf(new LinkedHashSet<>(players));
        try {
            return CompletableFuture.supplyAsync(()->commit(recipients,key,level),CREDITS.get()).whenComplete((result,failure)->{
                if(failure!=null)logger.atWarning().withCause(failure).log("Goblin step %s %d could not be saved for %s",key,level,recipients);
                else result.forEach(this::remember);
            });
        } catch(java.util.concurrent.RejectedExecutionException closing) {
            logger.atWarning().log("Goblin step %s %d for %s was not saved: %s",key,level,recipients,closing.getMessage());
            return CompletableFuture.failedFuture(closing);
        }
    }
    private Map<UUID,Map<String,Integer>> commit(List<UUID> players,String key,int level) {
        RuntimeException last=null;
        for(int attempt=1;attempt<=CREDIT_ATTEMPTS;attempt++) {
            try{return services.goblins().credit(players,key,level);}
            catch(RuntimeException failure){last=failure;}
        }
        throw last;
    }

    /** Replaces what is in memory with a committed ledger. */
    public void remember(UUID player,Map<String,Integer> levels){loaded.put(player,CompletableFuture.completedFuture(Map.copyOf(levels)));}
    public void forget(UUID player){loaded.remove(player);}
}
