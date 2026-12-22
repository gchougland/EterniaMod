package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore.Row;
import com.hexvane.eterniamod.persistence.TransactionalStore.Transaction;
import java.util.*;
import java.util.function.Predicate;

/** Durable, per-account playtest resets. A pending request survives an interrupted native cleanup. */
public final class PlayerReset {
    private static final String PENDING = "player_reset_pending";
    private PlayerReset() {}

    public static UUID queue(EterniaServices services, String username, String administrator) {
        return services.batch(() -> {
            var account = services.accounts().findByName(username).orElseThrow(() ->
                new IllegalArgumentException("No player with that username has joined Eternia."));
            return services.store().transaction(tx -> {
                String id = account.id().toString();
                if (tx.find(PENDING, id).isEmpty()) {
                    tx.save(PENDING, id, 0, Map.of("name", account.displayName(), "staff", administrator));
                }
                return account.id();
            });
        });
    }

    public static List<UUID> pending(EterniaServices services) {
        return services.store().transaction(tx -> tx.scan(PENDING).stream().map(r -> UUID.fromString(r.key())).toList());
    }

    public static boolean stepPrepared(EterniaServices services, UUID player, String step) {
        return services.store().transaction(tx -> tx.find(PENDING, player.toString()).orElseThrow().fields().containsKey(step));
    }

    public static void prepareStep(EterniaServices services, UUID player, String step) {
        services.store().transaction(tx -> {
            var row = tx.find(PENDING, player.toString()).orElseThrow();
            if (!row.fields().containsKey(step))
                tx.save(PENDING, row.key(), row.revision(), DomainSupport.changed(row, step, "prepared"));
            return null;
        });
    }

    /** A refused preflight must let the player sign back in to resolve the issue. Never discard a partial reset. */
    public static boolean releaseUntouched(EterniaServices services, UUID player) {
        return services.store().transaction(tx -> {
            var request = tx.find(PENDING, player.toString());
            if (request.isEmpty()) return true;
            var row = request.get();
            if (!row.fields().keySet().equals(Set.of("name", "staff"))) return false;
            tx.delete(PENDING, row.key(), row.revision());
            return true;
        });
    }

    public static void preflight(Transaction tx, UUID player) {
        preflightAndListBetaClaims(tx, player);
    }

    /** Check the same retained rewards before native cleanup and again in the final reset transaction. */
    private static List<Row> preflightAndListBetaClaims(Transaction tx, UUID player) {
        String id = player.toString(), owner = Owner.player(player).key();
        var personalPlots = keysOfProperties(tx, Owner.player(player));
        if (tx.scan("placed_instance").stream().anyMatch(r -> owner.equals(r.value("owner")) && "PLACED".equals(r.value("state"))
                && !personalPlots.contains(r.value("property"))))
            throw new IllegalStateException("Return the player's placed items from shared property first.");
        if (tx.scan("trade").stream().anyMatch(r -> r.value("state").equals("OPEN") &&
                (id.equals(r.value("first")) || id.equals(r.value("second")))))
            throw new IllegalStateException("Close the player's open trade first.");
        if (tx.scan("listing").stream().anyMatch(r -> id.equals(r.value("seller")) && "ACTIVE".equals(r.value("state"))))
            throw new IllegalStateException("Close the player's market listings first.");
        if (tx.scan("mail").stream().anyMatch(r -> !r.value("attachments").isEmpty() && !"true".equals(r.value("claimed"))
                && (id.equals(r.value("recipient")) || id.equals(r.value("sender")))))
            throw new IllegalStateException("Claim outstanding mail attachments first.");
        if (tx.scan("operation").stream().anyMatch(r -> owner.equals(r.value("owner")) &&
                !Set.of("PACKED", "COMPLETED", "CANCELLED").contains(r.value("state"))))
            throw new IllegalStateException("Finish the player's housing recovery first.");
        if (tx.scan("escrow").stream().anyMatch(r -> owner.equals(r.value("owner"))
                && Set.of("HELD", "AWAITING_NATIVE_REMOVAL").contains(r.value("state"))))
            throw new IllegalStateException("Finish the player's pending item exchange first.");
        if (tx.scan("delivery").stream().anyMatch(r -> owner.equals(r.value("recipient")) && "HANDOFF".equals(r.value("state"))))
            throw new IllegalStateException("Finish the player's pending item delivery first.");
        if (tx.scan("commerce_purchase").stream().anyMatch(r -> owner.equals(r.value("recipient")) && !RankReset.rankPurchase(tx, r)))
            throw new IllegalStateException("This account has a non-rank payment provider purchase. Its paid entitlements need review first.");
        var claims = tx.scan(SeasonService.BETA_CLAIMS);
        var ids = claims.stream().map(Row::key).toList();
        var grants = tx.findAll("grant", ids);
        var receipts = tx.findAll("grant_receipt", ids);
        var rewards = new ArrayList<Row>();
        for (var claim : claims) {
            var grant = grants.get(claim.key());
            var receipt = receipts.get(claim.key());
            if (!owner.equals(claim.value("owner")) && !(grant != null && owner.equals(grant.value("owner")))
                    && !(receipt != null && owner.equals(receipt.value("owner")))) continue;
            if (!PlaytestService.matchingRewardRecords(claim, grant, receipt))
                throw new IllegalStateException("Restore this player's missing or inconsistent beta reward records before resetting.");
            rewards.add(claim);
        }
        return rewards;
    }

    /** Called only after native inventory and all active personal plots were cleared. All database deletions commit together. */
    public static void finish(EterniaServices services, UUID player, Set<UUID> plots) {
        services.batch(() -> {
            services.parties().leave(player);
            return services.store().transaction(tx -> {
                String id = player.toString(), owner = Owner.player(player).key();
                Row request = tx.find(PENDING, id).orElseThrow();
                var betaClaims = preflightAndListBetaClaims(tx, player);
                Set<String> propertyIds = new HashSet<>();
                plots.forEach(p -> propertyIds.add(p.toString()));
                if (!propertyIds.equals(keysOfProperties(tx, Owner.player(player))))
                    throw new IllegalStateException("The player's plots changed during the reset.");
                Set<String> pets = keys(tx, "pet", r -> owner.equals(r.value("owner")));
                Set<String> claims = keys(tx, "wild_claim", r -> owner.equals(r.value("owner")));
                Set<String> grants = keys(tx, "grant", r -> owner.equals(r.value("owner")));
                var keep = RankReset.protectedGrants(tx, owner);
                betaClaims.forEach(claim -> keep.add(claim.key()));
                // Personal resets retain staff and hand assigned ranks. Keep their backing title grants too.
                tx.find(RankService.NAMESPACE, id).ifPresent(row -> row.fields().values().forEach(receipt -> keep.add(DomainSupport.key(receipt))));
                for (String ns : List.of("grant", "grant_receipt")) {
                    for (Row row : tx.scan(ns)) {
                        if (!owner.equals(row.value("owner"))) continue;
                        if (keep.contains(row.key())) RankReset.replenish(tx, row);
                        else tx.delete(ns, row.key(), row.revision());
                    }
                }
                SeasonService.clearObjectives(tx, player);
                for (String ns : List.of("account", "tutorial", "stats_player", "activity_stats", "active_season",
                        "premium_wallet", "collection_selection", "friend_pref", "chat_channel",
                        CreatorProfiles.NAMESPACE))
                    remove(tx, ns, id);
                remove(tx, "wallet", owner);
                remove(tx, "native_inventory_checkpoint", owner);
                for (String ns : List.of("starting_allowance", "premium_order", "premium_housing", "discovery_claim", "loot_chest"))
                    removeWhere(tx, ns, r -> id.equals(r.value("player")));
                for (String ns : List.of("season_progress", SeasonService.DAILY, "quest_notice", "activity_event", "activity_source", "activity_outbox"))
                    removeWhere(tx, ns, r -> id.equals(r.value("actor")));
                for (String ns : List.of("quantity_reservation", "quantity_reserve_receipt",
                        "coin_reservation", "coin_reserve_receipt", "pet", "wild_claim", "operation", "production_station",
                        "escrow", "escrow_deposit_receipt", "local_item_issue"))
                    removeWhere(tx, ns, r -> owner.equals(r.value("owner")));
                removeWhere(tx, "housing_slot", r -> propertyIds.contains(r.value("property"))
                    && (owner.equals(r.value("owner")) || owner.equals(r.key())));
                for (String ns : List.of("placed_instance", "instance_receipt"))
                    removeWhere(tx, ns, r -> owner.equals(r.value("owner")) && propertyIds.contains(r.value("property")));
                for (String p : propertyIds) remove(tx, "production_plot", p);
                removeWhere(tx, "pet_source", r -> pets.contains(r.value("pet")));
                removeWhere(tx, "wild_trust", r -> claims.contains(r.value("claim")));
                removeWhere(tx, "grant_derivation", r -> grants.contains(r.key()));
                removeWhere(tx, "player_memory", r -> r.key().equals(id) || r.key().startsWith(id + "@"));
                removeWhere(tx, "mail", r -> id.equals(r.value("recipient")));
                removeWhere(tx, "delivery", r -> owner.equals(r.value("recipient")));
                // Shared transfers remain immutable. Only replayable personal mint receipts are cleared.
                for (String ns : List.of("ledger", "ledger_receipt"))
                    removeWhere(tx, ns, r -> "MINT".equals(r.value("kind")) && owner.equals(r.value("to")));
                remove(tx, "beta_creator_allowance", id);
                for (var claim : tx.scan(SeasonService.CROWN_CLAIMS)) {
                    if (!id.equals(claim.value("player"))) continue;
                    remove(tx, "premium_credit", claim.key());
                    remove(tx, "premium_credit_state", claim.key());
                    tx.delete(SeasonService.CROWN_CLAIMS, claim.key(), claim.revision());
                }
                for (var payment : tx.scan("beta_creator_payment")) {
                    if (!id.equals(payment.value("player"))) continue;
                    remove(tx, "premium_credit", payment.key());
                    remove(tx, "premium_credit_state", payment.key());
                    tx.delete("beta_creator_payment", payment.key(), payment.revision());
                }
                String allowance = DomainSupport.key("starting-allowance:" + id);
                remove(tx, "premium_credit", allowance);
                remove(tx, "premium_credit_state", allowance);
                tx.delete(PENDING, request.key(), request.revision());
                return null;
            });
        });
    }

    private static void remove(Transaction tx, String namespace, String key) {
        tx.find(namespace, key).ifPresent(r -> tx.delete(namespace, key, r.revision()));
    }
    private static void removeWhere(Transaction tx, String namespace, Predicate<Row> belongs) {
        for (Row r : tx.scan(namespace)) if (belongs.test(r)) tx.delete(namespace, r.key(), r.revision());
    }
    private static Set<String> keys(Transaction tx, String namespace, Predicate<Row> belongs) {
        var result = new HashSet<String>();
        for (Row r : tx.scan(namespace)) if (belongs.test(r)) result.add(r.key());
        return result;
    }
    private static Set<String> keysOfProperties(Transaction tx, Owner owner) {
        var properties = new HashSet<String>();
        HousingService.ownerRowsIn(tx, owner).forEach(row -> properties.add(row.value("property")));
        return properties;
    }
}
