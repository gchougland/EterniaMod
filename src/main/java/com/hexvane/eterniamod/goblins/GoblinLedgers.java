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

    /** A step for each of these players for whom it is the next one. Retries a failed commit, then logs it. */
    public CompletableFuture<Map<UUID,Map<String,Integer>>> credit(Collection<UUID> players,String key,int level){return credit(List.copyOf(new LinkedHashSet<>(players)),key,level,1);}
    private CompletableFuture<Map<UUID,Map<String,Integer>>> credit(List<UUID> players,String key,int level,int attempt) {
        return SocialUiBootstrap.supply(services,()->services.goblins().credit(players,key,level)).handle((result,failure)->{
            if(failure==null){result.forEach(this::remember);return CompletableFuture.completedFuture(result);}
            if(attempt<CREDIT_ATTEMPTS)return credit(players,key,level,attempt+1);
            logger.atWarning().withCause(failure).log("Goblin step %s %d could not be saved for %s",key,level,players);
            return CompletableFuture.<Map<UUID,Map<String,Integer>>>failedFuture(failure);
        }).thenCompose(f->f);
    }

    /** Replaces what is in memory with a committed ledger. */
    public void remember(UUID player,Map<String,Integer> levels){loaded.put(player,CompletableFuture.completedFuture(Map.copyOf(levels)));}
    public void forget(UUID player){loaded.remove(player);}
}
