package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/**
 * Alpha and beta playtests: who took part in the alpha, the starting allowance, and the wipe between alpha and beta.
 *
 * <p>The beta wipe preserves paid rank entitlements, payment history and {@link #ALPHA_TESTERS}, the list of players who joined
 * during the alpha. That list is how they get the Alpha Tester title back in the beta. Configured content (season
 * passes, Crown Store items, products, collections) is not lost: it is loaded again from the data folder's files every
 * time the server starts.
 */
public final class PlaytestService extends DomainSupport {
    /** One row per player who joined during the alpha. */
    public static final String ALPHA_TESTERS = "alpha_tester";
    public static final String ALPHA_TITLE = "eternia:title/alpha_tester";
    public static final String HERALD_TITLE = "eternia:title/herald";
    static String heraldReceipt(String owner) { return "approved-creator:herald:" + owner; }
    static final String ALLOWANCE = "starting_allowance";

    /** What a wipe found or did: records per namespace, and how many alpha testers are kept. */
    public record Report(SortedMap<String, Integer> records, int alphaTesters) {
        public int total() { return records.values().stream().mapToInt(Integer::intValue).sum(); }
    }

    public record LaunchPreview(long coins,long reservedCoins,long playerCrowns,long owedCrowns,long guildCrowns,
                                int betaClaims,int incompleteClaims) {}

    /** Reads a single consistent snapshot without running the alpha tester backfill or changing progress. */
    public static LaunchPreview previewLaunch(TransactionalStore store) {
        return store.transaction(tx -> {
            long coins=0,reserved=0,crowns=0,owed=0,guild=0;
            for(var wallet:tx.scan("wallet")){
                coins=Math.addExact(coins,wallet.number("available"));
                reserved=Math.addExact(reserved,wallet.number("reserved"));
            }
            for(var wallet:tx.scan("premium_wallet")){
                long balance=wallet.number("balance");
                if(balance<0)owed=Math.subtractExact(owed,balance);
                else crowns=Math.addExact(crowns,balance);
            }
            for(var wallet:tx.scan(GuildCrownService.WALLET))guild=Math.addExact(guild,wallet.number("balance"));
            var claims=tx.scan(SeasonService.BETA_CLAIMS);
            return new LaunchPreview(coins,reserved,crowns,owed,guild,claims.size(),incompleteClaims(tx,claims));
        });
    }

    private static int incompleteClaims(TransactionalStore.Transaction tx, List<TransactionalStore.Row> claims) {
        if (claims.isEmpty()) return 0;
        var ids = claims.stream().map(TransactionalStore.Row::key).toList();
        var grants = tx.findAll("grant",ids);
        var receipts = tx.findAll("grant_receipt",ids);
        int incomplete = 0;
        for (var claim : claims)
            if (!matchingRewardRecords(claim, grants.get(claim.key()), receipts.get(claim.key()))) incomplete++;
        return incomplete;
    }

    private static boolean matchingRewardRecords(TransactionalStore.Row claim, TransactionalStore.Row grant,
                                                 TransactionalStore.Row receipt) {
        if (grant == null || receipt == null || !claim.value("owner").equals(grant.value("owner"))) return false;
        String source = grant.value("receipt");
        if (!source.startsWith("season:") || !key(source).equals(claim.key())) return false;
        // Compare the original award. A placed decoration legitimately has fewer available copies.
        for (String field : List.of("owner", "content", "kind", "quantity", "until")) {
            String issued = receipt.fields().get(field);
            if (issued == null || !issued.equals(grant.fields().get(field))) return false;
        }
        return true;
    }

    private final PremiumService premium;
    private final EconomyService economy;

    PlaytestService(TransactionalStore store, Clock clock, Supplier<UUID> ids, PremiumService premium, EconomyService economy) {
        super(store, clock, ids);
        this.premium = premium;
        this.economy = economy;
    }

    /** Remembers that a player took part in the alpha. Recorded once; later joins change nothing. */
    public void recordAlphaTester(UUID player, String name) {
        Objects.requireNonNull(player);
        store.transaction(tx -> {
            if (tx.find(ALPHA_TESTERS, player.toString()).isEmpty())
                tx.save(ALPHA_TESTERS, player.toString(), 0, fields("name", name == null ? "" : name, "firstSeen", clock.instant()));
            return null;
        });
    }

    public boolean isAlphaTester(UUID player) {
        return store.transaction(tx -> tx.find(ALPHA_TESTERS, player.toString()).isPresent());
    }

    /**
     * Gives a player the starting allowance the first time they join. Given once per player, whatever the amounts are
     * later changed to; returns true when it was given now.
     */
    public boolean grantStartingAllowance(UUID player, long crowns, long coins) {
        Objects.requireNonNull(player);
        if (crowns <= 0 && coins <= 0) return false;
        return store.transaction(tx -> {
            row(tx, "account", player.toString());
            if (!receipt(tx, ALLOWANCE, player.toString(), fields("player", player))) return false;
            String source = "starting-allowance:" + player;
            if (crowns > 0) premium.creditIn(tx, player, crowns, source);
            if (coins > 0) economy.creditIn(tx, Owner.player(player), coins, source);
            return true;
        });
    }

    /** Tracks beta play money separately from purchases. A retry, a changed amount or a clock rollback cannot pay twice. */
    public boolean grantCreatorBonus(UUID player, long bonus, boolean weekly) {
        positive(bonus);
        var monday = clock.instant().atZone(java.time.ZoneOffset.UTC).toLocalDate()
            .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
        return store.transaction(tx -> {
            String id = player.toString();
            var last = tx.find("beta_creator_allowance", id);
            if (last.isPresent() && (!weekly || last.get().number("week") >= monday.toEpochDay())) return false;
            String source = "beta-creator:" + id + ":" + monday;
            premium.creditIn(tx, player, bonus, source);
            tx.save("beta_creator_allowance", id, last.map(TransactionalStore.Row::revision).orElse(0L), fields("week", monday.toEpochDay()));
            tx.save("beta_creator_payment", key(source), 0, fields("player", id));
            return true;
        });
    }

    /** What a wipe would remove, without changing anything. */
    public static Report preview(TransactionalStore store) {
        return store.transaction(tx -> {
            var counts = resetRecords(tx, false);
            var testers = new HashSet<String>();
            tx.scan(ALPHA_TESTERS).forEach(row -> testers.add(row.key()));
            tx.scan("account").forEach(row -> testers.add(row.key()));
            return new Report(counts, testers.size());
        });
    }

    /**
     * Resets play progress while keeping purchases and the alpha tester list, in one transaction. Anyone who has an account but
     * was somehow never recorded as a tester (they joined before testers were recorded) is added to the list first, so
     * nobody who played the alpha loses the title.
     *
     * <p>Pass the store underneath any cache; the server must be restarted straight after.
     */
    public static Report wipeForBeta(TransactionalStore store, java.time.Instant now) {
        return store.transaction(tx -> {
            var claims = tx.scan(SeasonService.BETA_CLAIMS);
            if (incompleteClaims(tx, claims) != 0)
                throw new DomainException(DomainException.Code.INVALID_STATE,
                    "Beta reward records are missing or inconsistent. Restore the records before resetting.");
            for (var account : tx.scan("account")) {
                if (tx.find(ALPHA_TESTERS, account.key()).isEmpty())
                    tx.save(ALPHA_TESTERS, account.key(), 0, Map.of("name", account.value("name"), "firstSeen", now.toString()));
            }
            var cleared = resetRecords(tx, true);
            return new Report(cleared, tx.scan(ALPHA_TESTERS).size());
        });
    }
    private static SortedMap<String, Integer> resetRecords(TransactionalStore.Transaction tx, boolean apply) {
        var protectedGrants = RankReset.protectedGrants(tx, null);
        for (var claim : tx.scan(SeasonService.BETA_CLAIMS)) protectedGrants.add(claim.key());
        var counts = new TreeMap<String, Integer>();
        for (String ns : tx.namespaces()) {
            if (ns.equals("commerce_purchase")) {
                int removed = 0;
                for (var purchase : tx.scan(ns)) {
                    if (RankReset.rankPurchase(tx, purchase)) continue;
                    if (apply) tx.delete(ns, purchase.key(), purchase.revision());
                    removed++;
                }
                counts.put(ns, removed);
                continue;
            }
            if (RankReset.keepNamespace(ns) || ns.equals(SeasonService.BETA_CLAIMS)) continue;
            if (!RankReset.grantTable(ns) || protectedGrants.isEmpty()) {
                counts.put(ns, apply ? tx.clear(ns) : tx.scan(ns).size());
                continue;
            }
            int removed = 0;
            for (var row : tx.scan(ns)) {
                if (protectedGrants.contains(row.key())) {
                    if (apply) RankReset.replenish(tx, row);
                } else {
                    if (apply) tx.delete(ns, row.key(), row.revision());
                    removed++;
                }
            }
            counts.put(ns, removed);
        }
        return counts;
    }
}
