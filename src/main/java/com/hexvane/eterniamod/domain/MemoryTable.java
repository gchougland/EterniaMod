package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.BatchedStore;
import com.hexvane.eterniamod.persistence.TransactionalStore.Row;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * One namespace's committed rows kept in memory: read once at startup, then updated as each batch commits a write
 * to it ({@link BatchedStore#committedRows}). Reads never touch storage, so they are safe on any thread.
 * <p>For display and other advisory reads only. A change is still authorized and committed against the database
 * inside a transaction; this copy then catches up on commit. The server is the only writer of its records, so the
 * copy cannot drift.
 */
final class MemoryTable {
    private record Indexed(List<Row> source, Map<String, Row> byKey) {}

    private final Supplier<List<Row>> rows;
    private volatile Indexed indexed = new Indexed(null, Map.of());

    MemoryTable(BatchedStore store, String namespace) { rows = store.committedRows(namespace); }

    /** Every committed row, in key order. */
    List<Row> rows() { return rows.get(); }

    /** One committed row by key. The key index is rebuilt only after a commit replaces the row list. */
    Optional<Row> find(String key) {
        var source = rows.get();
        var current = indexed;
        if (current.source() != source) {
            var byKey = new HashMap<String, Row>();
            for (var row : source) byKey.put(row.key(), row);
            current = new Indexed(source, Map.copyOf(byKey));
            indexed = current;
        }
        return Optional.ofNullable(current.byKey().get(key));
    }
}
