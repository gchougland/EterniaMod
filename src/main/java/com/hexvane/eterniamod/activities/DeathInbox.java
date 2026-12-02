package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.ActivitySourceService.Death;
import com.hexvane.eterniamod.domain.EterniaServices;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** World threads append immutable facts. One storage worker removes each batch after commit. */
final class DeathInbox {
    private final ArrayDeque<Death> pending = new ArrayDeque<>();
    private final int capacity;
    private boolean accepting = true;
    private int overflow;

    DeathInbox(int capacity) { this.capacity = capacity; }

    synchronized void offer(Death death) {
        if (!accepting) return;
        if (pending.size() == capacity) { overflow++; return; }
        pending.addLast(death);
    }

    synchronized void stopAccepting() { accepting = false; }

    synchronized int takeOverflow() {
        int count = overflow;
        overflow = 0;
        return count;
    }

    int persistBatch(EterniaServices services, int limit) {
        return flush(limit, batch -> services.batch(() -> {
            for (Death death : batch) services.activitySources().verifiedDeath(death);
            return null;
        }));
    }

    int flush(int limit, Consumer<List<Death>> persist) {
        var batch = new ArrayList<Death>(limit);
        synchronized (this) {
            for (Death death : pending) {
                batch.add(death);
                if (batch.size() == limit) break;
            }
        }
        if (batch.isEmpty()) return 0;
        persist.accept(List.copyOf(batch));
        synchronized (this) {
            for (int i = 0; i < batch.size(); i++) pending.removeFirst();
        }
        return batch.size();
    }
}
