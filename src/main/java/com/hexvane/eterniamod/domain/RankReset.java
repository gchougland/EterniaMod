package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore.Row;
import com.hexvane.eterniamod.persistence.TransactionalStore.Transaction;
import java.util.*;

/** Keep purchase evidence in place. The normal login sync rebuilds held ranks and their rewards. */
final class RankReset {
    private RankReset() {}

    static boolean rankPurchase(Transaction tx, Row purchase) {
        return tx.find("commerce_product", purchase.value("package") + ":" + purchase.value("productRevision"))
            .filter(product -> product.number("count") == 1)
            .map(product -> product.value("b0.content"))
            .filter(content -> content.startsWith(SupporterRanks.STEP_PREFIX)
                || content.equals(SupporterRanks.content("founder")) || content.equals(SupporterRanks.content("eternal")))
            .isPresent();
    }

    static Set<String> protectedGrants(Transaction tx, String owner) {
        Set<String> keys = new HashSet<>(), eternalBuyers = new HashSet<>();
        for (Row purchase : tx.scan("commerce_purchase")) {
            if (owner != null && !owner.equals(purchase.value("recipient"))) continue;
            if (!rankPurchase(tx, purchase)) continue;
            for (String receipt : purchase.value("grants").split("\n")) {
                if (receipt.isEmpty()) continue;
                String key = DomainSupport.key(receipt);
                keys.add(key);
                if (purchase.value("state").equals("DELIVERED") && tx.find("grant", key)
                        .filter(g -> g.value("content").equals(SupporterRanks.content("eternal"))).isPresent())
                    eternalBuyers.add(purchase.value("recipient"));
            }
        }
        // Former subscribers keep earned permanent items even when there is no active rank to sync on login.
        for (Row grant : tx.scan("grant")) {
            String recipient = grant.value("owner");
            if ((owner == null || owner.equals(recipient)) && CreatorCodes.TITLE.equals(grant.value("content"))
                    && CreatorCodes.receipt(recipient).equals(grant.value("receipt"))) keys.add(grant.key());
            if ((owner == null || owner.equals(recipient)) && PlaytestService.HERALD_TITLE.equals(grant.value("content"))
                    && PlaytestService.heraldReceipt(recipient).equals(grant.value("receipt"))) keys.add(grant.key());
            if (!eternalBuyers.contains(grant.value("owner"))) continue;
            String receipt = grant.value("receipt");
            if (receipt.startsWith("rank-reward:eternal:") || receipt.startsWith("rank-reward-trial:eternal:"))
                keys.add(grant.key());
        }
        return keys;
    }

    static boolean keepNamespace(String ns) {
        return ns.equals(PlaytestService.ALPHA_TESTERS) || ns.equals(RankService.ROUNDS)
            || ns.equals(CreatorCodes.CODES) || ns.equals(CreatorCodes.REFERRALS)
            || ns.startsWith("commerce_") || ns.startsWith("tebex_") || ns.equals("subscription") || ns.startsWith("subscription_");
    }

    static boolean grantTable(String ns) { return ns.equals("grant") || ns.equals("grant_receipt"); }

    static void replenish(Transaction tx, Row grant) {
        if (grant.namespace().equals("grant") && !Boolean.parseBoolean(grant.value("revoked"))
                && grant.number("available") != grant.number("quantity"))
            DomainSupport.save(tx, grant, "available", grant.number("quantity"));
    }
}
