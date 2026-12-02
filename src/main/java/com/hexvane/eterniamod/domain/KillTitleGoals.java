package com.hexvane.eterniamod.domain;

import com.google.gson.JsonParser;
import com.hexvane.eterniamod.persistence.TransactionalStore.Transaction;
import com.hexvane.eterniamod.stats.StatsFields;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Permanent collection unlocks earned from saved per-role kills across worlds. */
public final class KillTitleGoals {
    private record Goal(String title, Set<String> targets, long required) {}
    private static final List<Goal> FREE = load();
    private final OwnershipService ownership;

    KillTitleGoals(OwnershipService ownership) { this.ownership = ownership; }

    private static List<Goal> load() {
        var source = KillTitleGoals.class.getResourceAsStream("/Server/EterniaMod/Titles/goals.json");
        if (source == null) throw new IllegalStateException("Missing title goals");
        try (var reader = new InputStreamReader(source, StandardCharsets.UTF_8)) {
            var goals = new ArrayList<Goal>();
            for (var item : JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("titles")) {
                var data = item.getAsJsonObject();
                if (!data.get("source").getAsString().equals("FREE")) continue;
                var selectors = new HashSet<String>();
                data.getAsJsonArray("targets").forEach(target -> selectors.add(target.getAsString()));
                long required = data.get("required").getAsLong();
                if (required <= 0 || selectors.isEmpty()) throw new IllegalArgumentException("Invalid free title goal: " + data);
                goals.add(new Goal(data.get("title").getAsString(), Set.copyOf(selectors), required));
            }
            return List.copyOf(goals);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    public void award(Transaction tx, UUID player, Map<String,String> totals) {
        var qualified = new LinkedHashMap<String, OwnershipService.GrantRequest>();
        for (var goal : FREE) {
            long remaining = goal.required();
            for (var field : totals.entrySet()) {
                String key = field.getKey();
                if (!key.startsWith(StatsFields.KILL_PREFIX)) continue;
                String role = key.substring(StatsFields.KILL_PREFIX.length());
                if (!QuestTargets.matches(goal.targets(), role)) continue;
                try {
                    remaining -= Math.max(0L, Long.parseLong(field.getValue()));
                } catch (NumberFormatException invalidSavedCount) {
                    continue;
                }
                if (remaining <= 0) {
                    String receipt = "kill-title:" + player + ":" + goal.title();
                    qualified.put(DomainSupport.key(receipt), new OwnershipService.GrantRequest(receipt,
                        Owner.player(player), goal.title(), OwnershipService.Kind.UNLOCK, 1, null));
                    break;
                }
            }
        }
        if (qualified.isEmpty()) return;
        tx.findAll("grant_receipt", qualified.keySet()).keySet().forEach(qualified::remove);
        qualified.values().forEach(grant -> ownership.grantIn(tx, grant));
    }
}
