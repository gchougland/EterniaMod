package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;

public final class InactivePlots {
    public record Due(Owner owner, Instant activity, UUID claimOperation) {}

    /** Called on a storage worker. A missed reminder always starts a full notice period. */
    public static Optional<Due> review(EterniaServices services, UUID plot, Set<UUID> online) {
        MailService mail = services.mail();
        return services.store().transaction(tx -> {
            var slot = tx.find("housing_slot", plot.toString()).orElse(null);
            if (slot == null || !slot.value("state").equals("ACTIVE")) return Optional.empty();
            Owner owner = HousingService.ownerOf(slot);
            UUID recipient = owner.id();
            List<String> accounts;
            Instant last = Instant.MIN;
            if (owner.kind() == Owner.Kind.PLAYER) {
                accounts = List.of(owner.id().toString());
            } else if (owner.kind() == Owner.Kind.GUILD) {
                var guild = tx.find("guild", owner.id().toString()).orElse(null);
                if (guild == null) return Optional.empty();
                recipient = UUID.fromString(guild.value("leader"));
                if (!guild.value("lastRosterDeparture").isEmpty()) last = Instant.parse(guild.value("lastRosterDeparture"));
                accounts = tx.scan("guild_member").stream().filter(row -> row.value("active").equals("true")
                    && row.value("guild").equals(owner.id().toString())).map(TransactionalStore.Row::key).toList();
                if (!accounts.contains(recipient.toString())) return Optional.empty();
            } else return Optional.empty();
            if (accounts.stream().map(UUID::fromString).anyMatch(online::contains)) return Optional.empty();
            var records = tx.findAll("account", accounts);
            if (records.size() != accounts.size()) return Optional.empty();
            for (var account : records.values()) {
                if (account.value("lastSeen").isEmpty()) return Optional.empty();
                Instant seen = Instant.parse(account.value("lastSeen"));
                if (seen.isAfter(last)) last = seen;
            }
            Instant now = mail.clock.instant();
            if (last.isAfter(now.minus(Duration.ofDays(75)))) return Optional.empty();
            Instant notice = mail.plotReminder(tx, recipient, owner, last);
            if (last.isAfter(now.minus(Duration.ofDays(90))) || notice.isAfter(now.minus(Duration.ofDays(15))))
                return Optional.empty();
            return Optional.of(new Due(owner, last, UUID.fromString(slot.value("operation"))));
        });
    }
}
