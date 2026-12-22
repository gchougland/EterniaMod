package com.hexvane.eterniamod.activities;


import com.hexvane.eterniamod.domain.EterniaServices;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** World threads append immutable facts. One storage worker removes each batch after commit. */
final class ActivityInbox<T> {
    private final java.util.function.BiConsumer<EterniaServices, T> writer;
    private final ArrayDeque<T> pending = new ArrayDeque<>();
    private final int capacity;
    private boolean accepting = true;
    private int overflow;

    ActivityInbox(int capacity, java.util.function.BiConsumer<EterniaServices, T> writer) {
        this.capacity = capacity;
        this.writer = writer;
    }

    /** False when the event was not taken: the queue is full or closed. Never waits. */
    synchronized boolean offer(T event) {
        if (!accepting) return false;
        if (pending.size() == capacity) { overflow++; return false; }
        pending.addLast(event);
        return true;
    }

    synchronized void stopAccepting() { accepting = false; }

    synchronized int takeOverflow() {
        int count = overflow;
        overflow = 0;
        return count;
    }

    int persistBatch(EterniaServices services, int limit) {
        return flush(limit, batch -> services.batch(() -> {
            for (T event : batch) writer.accept(services, event);
            return null;
        }));
    }

    int flush(int limit, Consumer<List<T>> persist) {
        var batch = new ArrayList<T>(limit);
        synchronized (this) {
            for (T event : pending) {
                batch.add(event);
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
