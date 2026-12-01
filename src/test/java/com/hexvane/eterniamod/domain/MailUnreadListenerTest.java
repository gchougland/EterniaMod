package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The mail service tells mailbox flags about each letter that becomes unread or read, only once it has committed. */
class MailUnreadListenerTest {
    final EterniaServices services = new EterniaServices(new InMemoryStore(), Clock.fixed(Instant.parse("2026-11-19T12:00:00Z"), ZoneOffset.UTC), UUID::randomUUID);
    final List<String> heard = new ArrayList<>();
    UUID account(String name) { UUID id = UUID.randomUUID(); services.accounts().recordAuthenticatedLogin(id, name); return id; }
    String item(UUID player, long count) {
        var r = services.escrow().prepareDeposit(Owner.player(player), new EscrowService.Item("Ore_Iron", count, Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}), true), "deposit:" + UUID.randomUUID());
        services.escrow().acknowledgeNativeRemoval(r.id(), "native:" + r.id()); return r.id();
    }
    void listen() {
        services.mail().onUnreadChanged(new MailService.UnreadListener() {
            @Override public void unread(UUID recipient, String letter) { heard.add("unread " + letter); }
            @Override public void read(UUID recipient, String letter) { heard.add("read " + letter); }
        });
    }

    @Test void sendAndReadAreHeard() {
        UUID a = account("Ann"), b = account("Bo");
        listen();
        var letter = services.mail().send(a, b, "Hi", "Hello", List.of(), "r1");
        services.mail().markOpened(b, letter.id());
        assertEquals(List.of("unread " + letter.id(), "read " + letter.id()), heard);
    }

    @Test void aRepeatedSendOfAReadLetterDoesNotRaiseItAgain() {
        UUID a = account("Ann"), b = account("Bo");
        listen();
        var letter = services.mail().send(a, b, "Hi", "Hello", List.of(), "r1");
        services.mail().markRead(b, letter.id());
        services.mail().send(a, b, "Hi", "Hello", List.of(), "r1");
        assertEquals(List.of("unread " + letter.id(), "read " + letter.id()), heard);
    }

    @Test void claimingEverythingReadsEachClaimedLetter() {
        UUID a = account("Ann"), b = account("Bo");
        var one = services.mail().send(a, b, "One", "x", List.of(item(a, 1)), "r1");
        var two = services.mail().send(a, b, "Two", "x", List.of(item(a, 2)), "r2");
        listen();
        services.mail().claimAll(b);
        assertEquals(Set.of("read " + one.id(), "read " + two.id()), new HashSet<>(heard));
        assertTrue(services.mail().unreadLetters().isEmpty());
    }

    @Test void aRolledBackBatchTellsNobody() {
        UUID a = account("Ann"), b = account("Bo");
        listen();
        assertThrows(IllegalStateException.class, () -> services.batch(() -> {
            services.mail().send(a, b, "Hi", "Hello", List.of(), "r1");
            assertTrue(heard.isEmpty(), "nothing is heard before the batch commits");
            throw new IllegalStateException("abort");
        }));
        assertTrue(heard.isEmpty());
        assertTrue(services.mail().unreadLetters().isEmpty());
    }

    @Test void aCommittedBatchIsHeardAfterItCommits() {
        UUID a = account("Ann"), b = account("Bo");
        listen();
        var letter = services.batch(() -> services.mail().send(a, b, "Hi", "Hello", List.of(), "r1"));
        assertEquals(List.of("unread " + letter.id()), heard);
        assertEquals(Map.of(b, Set.of(letter.id())), services.mail().unreadLetters());
    }
}
