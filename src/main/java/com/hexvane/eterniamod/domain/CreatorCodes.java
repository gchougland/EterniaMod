package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class CreatorCodes extends DomainSupport {
    static final String CODES = "creator_guest_code", REFERRALS = "creator_referral";
    static final String TITLE = "eternia:title/heralds_guest";
    private final OwnershipService ownership;

    CreatorCodes(TransactionalStore store, Clock clock, Supplier<UUID> ids, OwnershipService ownership) {
        super(store, clock, ids);
        this.ownership = ownership;
    }

    public String issue(UUID creator, int uses) {
        require(uses > 0, INVALID_INPUT, "Choose at least one use.");
        String code = ids.get().toString().replace("-", "").toUpperCase(Locale.ROOT);
        return store.transaction(tx -> {
            require(ownership.ownsIn(tx, Owner.player(creator), PlaytestService.HERALD_TITLE),
                INVALID_INPUT, "That creator needs the Herald title first.");
            tx.save(CODES, key(code), 0, fields("creator", creator, "remaining", uses));
            return code;
        });
    }

    static String receipt(String owner) { return "creator-guest:" + owner; }

    public boolean redeem(UUID viewer, String input) {
        String codeKey = key(text(input, "creator code", 64).strip().toUpperCase(Locale.ROOT));
        return store.transaction(tx -> {
            row(tx, "account", viewer.toString());
            var prior = tx.find(REFERRALS, viewer.toString());
            if (prior.isPresent()) {
                require(prior.get().value("code").equals(codeKey), CONFLICT, "You have already used a creator code.");
                return false;
            }
            var code = tx.find(CODES, codeKey).orElseThrow(() -> new DomainException(NOT_FOUND, "That creator code was not found."));
            String creator = code.value("creator");
            require(!creator.equals(viewer.toString()), INVALID_INPUT, "Give your code to another player.");
            long remaining = code.number("remaining");
            require(remaining > 0, CONFLICT, "That code has no uses left.");
            save(tx, code, "remaining", remaining - 1);
            tx.save(REFERRALS, viewer.toString(), 0, fields("creator", creator, "code", codeKey, "at", clock.instant()));
            Owner owner = Owner.player(viewer);
            ownership.grantIn(tx, new OwnershipService.GrantRequest(receipt(owner.key()), owner, TITLE, OwnershipService.Kind.UNLOCK, 1, null));
            return true;
        });
    }

    public Optional<UUID> attributedCreator(UUID viewer) {
        return store.transaction(tx -> tx.find(REFERRALS, viewer.toString()).map(row -> UUID.fromString(row.value("creator"))));
    }
}
