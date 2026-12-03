package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.BatchedStore;
import com.hexvane.eterniamod.persistence.TransactionalStore.Row;
import java.util.List;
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
    private final Supplier<List<Row>> rows;

    MemoryTable(BatchedStore store, String namespace) { rows = store.committedRows(namespace); }

    /** Every committed row, in key order. */
    List<Row> rows() { return rows.get(); }

    /** Search the already sorted snapshot. The first world-thread read after a commit stays bounded too. */
    Optional<Row> find(String key) {
        var source = rows.get();
        int low = 0, high = source.size() - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            Row row = source.get(middle);
            int comparison = row.key().compareTo(key);
            if (comparison == 0) return Optional.of(row);
            if (comparison < 0) low = middle + 1;
            else high = middle - 1;
        }
        return Optional.empty();
    }
}
