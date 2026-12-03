package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.*;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MemoryTableTest {
    @Test void permissionLookupsSeeCommitsWithoutOpeningStorage() {
        var durable = new InMemoryStore();
        var transactions = new java.util.concurrent.atomic.AtomicInteger();
        var store = new BatchedStore(new TransactionalStore() {
            public <T> T transaction(Function<Transaction, T> action) {
                transactions.incrementAndGet();
                return durable.transaction(action);
            }
        });
        var table = new MemoryTable(store, "guild_role");
        assertTrue(table.find("member").isEmpty());
        store.transaction(tx -> {
            for (String key : java.util.List.of("officer", "architect", "member"))
                tx.save("guild_role", key, 0, Map.of("caps", "wild.build"));
            return null;
        });
        int before = transactions.get();
        for (int i = 0; i < 1000; i++) {
            for (String key : java.util.List.of("architect", "member", "officer"))
                assertEquals("wild.build", table.find(key).orElseThrow().value("caps"));
            assertTrue(table.find("guest").isEmpty());
        }
        assertEquals(before, transactions.get());
        store.transaction(tx -> tx.save("guild_role", "member", 1, Map.of("caps", "wild.use")));
        before = transactions.get();
        assertEquals("wild.use", table.find("member").orElseThrow().value("caps"));
        assertEquals(before, transactions.get());
    }
}
