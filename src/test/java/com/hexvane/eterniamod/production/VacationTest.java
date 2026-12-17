package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hexvane.eterniamod.domain.DomainException;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Buying a Vacation: the Coins, the 30 day wait, and stations that keep earning for 7 days instead of 3. */
class VacationTest {
    private static final long HOUR = IdleMath.HOUR, DAY = IdleMath.DAY;

    private static ProductionStore.StationRow mine(String owner) {
        var row = new ProductionStore.StationRow();
        row.id = UUID.randomUUID();
        row.plot = UUID.randomUUID();
        row.owner = owner;
        row.world = "housing";
        row.placed = true;
        row.progress.profession = "miner";
        row.progress.level = row.progress.peakLevel = 12;
        return row;
    }

    @Test void aVacationIsPaidOnceAndThenWaitsThirtyDays() throws Exception {
        UUID player = UUID.randomUUID();
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(Owner.player(player).key()));
        List<String> receipts = new ArrayList<>();
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertTrue(runtime.vacationQuote(player).available(System.currentTimeMillis()));
            assertNull(runtime.startVacation(player, receipt -> receipts.add(receipt)).get(5, TimeUnit.SECONDS));
            var quote = runtime.vacationQuote(player);
            long now = System.currentTimeMillis();
            assertTrue(quote.activeUntil() > now + 7 * DAY - 60_000 && quote.activeUntil() <= now + 7 * DAY);
            assertTrue(quote.nextAt() > now + 29 * DAY);
            assertNotNull(runtime.startVacation(player, receipt -> receipts.add(receipt)).get(5, TimeUnit.SECONDS), "a second one is refused");
            assertEquals(1, receipts.size(), "and nothing more is paid");
        }
        // It survives a restart.
        try (var runtime = new ProductionRuntime(null, store, null)) {
            assertTrue(runtime.vacationQuote(player).activeUntil() > System.currentTimeMillis() + 6 * DAY);
        }
    }

    @Test void aRetryAfterAFailedSavePaysWithTheSameReceipt() throws Exception {
        UUID player = UUID.randomUUID();
        var memory = new InMemoryStore();
        var failNext = new java.util.concurrent.atomic.AtomicBoolean();
        TransactionalStore flaky = new TransactionalStore() {
            @Override public <T> T transaction(java.util.function.Function<Transaction, T> work) {
                if (failNext.getAndSet(false)) throw new IllegalStateException("storage down");
                return memory.transaction(work);
            }
        };
        var store = new ProductionStore(flaky);
        store.save(mine(Owner.player(player).key()));
        List<String> receipts = new ArrayList<>();
        try (var runtime = new ProductionRuntime(null, store, null)) {
            var first = runtime.startVacation(player, receipt -> { receipts.add(receipt); failNext.set(true); return true; });
            assertThrows(java.util.concurrent.ExecutionException.class, () -> first.get(5, TimeUnit.SECONDS), "the owner save fails");
            assertEquals(0, runtime.vacationQuote(player).activeUntil(), "nothing starts when it is not saved");
            // The ledger already holds the receipt, so the retry's payment is a no op (false) and the vacation starts.
            assertNull(runtime.startVacation(player, receipt -> { receipts.add(receipt); return false; }).get(5, TimeUnit.SECONDS));
            assertEquals(2, receipts.size());
            assertEquals(receipts.get(0), receipts.get(1), "both tries name the same payment");
            assertTrue(runtime.vacationQuote(player).activeUntil() > System.currentTimeMillis());
        }
    }

    @Test void notEnoughCoinsStartsNothing() throws Exception {
        UUID player = UUID.randomUUID();
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(Owner.player(player).key()));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            String refusal = runtime.startVacation(player, receipt -> {
                throw new DomainException(DomainException.Code.INSUFFICIENT_BALANCE, "Insufficient coins");
            }).get(5, TimeUnit.SECONDS);
            assertEquals("A vacation costs 5,000 Coins.", refusal);
            assertEquals(0, runtime.vacationQuote(player).activeUntil());
        }
    }

    @Test void stationsOnVacationKeepEarningForSevenDays() throws Exception {
        UUID player = UUID.randomUUID();
        var store = new ProductionStore(new InMemoryStore());
        store.save(mine(Owner.player(player).key()));
        try (var runtime = new ProductionRuntime(null, store, null)) {
            long t = System.currentTimeMillis() + 1_000;
            runtime.advance(Set.of(player), Set.of(), t, 0.25, true);
            assertNull(runtime.startVacation(player, receipt -> true).get(5, TimeUnit.SECONDS));
            long until = runtime.vacationQuote(player).activeUntil();
            runtime.advance(Set.of(), Set.of(), t + 1_000, 0.25, true);
            var s = runtime.stations().get(0);
            double before = s.row.progress.lifetime;
            runtime.advance(Set.of(), Set.of(), t + 10 * DAY, 0.25, true);
            runtime.advance(Set.of(player), Set.of(), t + 10 * DAY + 1_000, 0.25, false);
            double expected = runtime.perHour(s) * (until - (t + 1_000)) / HOUR;
            assertEquals(expected, s.row.progress.lifetime - before, expected * 1e-6, "earns until the vacation ends, well past 3 days");
        }
    }
}
