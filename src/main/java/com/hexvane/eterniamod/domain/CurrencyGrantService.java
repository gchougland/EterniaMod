package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/** Only the permission-checked administrator command may invoke grants. Never expose to the web bridge. */
public final class CurrencyGrantService extends DomainSupport {
    public enum Currency { CROWNS, COINS }
    public record Result(boolean added,long balance) {}
    private final PremiumService premium;
    private final EconomyService economy;
    CurrencyGrantService(TransactionalStore store,Clock clock,Supplier<UUID> ids,PremiumService premium,EconomyService economy) {
        super(store,clock,ids);this.premium=premium;this.economy=economy;
    }
    public enum PrizeState { PREVIEW, AWARDED, ALREADY_AWARDED }
    public record ContestPrize(String winner, UUID player, String world, String wonAt, PrizeState state) {}

    /** One prize per saved server first. The caller cannot choose the recipient or supply a retry key. */
    public ContestPrize firstBossPrize(String administrator,String boss,String difficulty,int amount,boolean award) {
        text(administrator,"administrator",100);
        positive(amount);
        for (String part : new String[]{boss,difficulty})
            require(part!=null && part.matches("[a-zA-Z0-9_-]{1,60}"),DomainException.Code.INVALID_INPUT,"Enter the boss and difficulty IDs.");
        String contest = com.hexvane.eterniamod.stats.StatsFields.bossKey(boss,difficulty);
        return store.transaction(tx -> {
            var first=tx.find(com.hexvane.eterniamod.stats.StatsService.FIRST,contest).orElseThrow(() ->
                new DomainException(DomainException.Code.NOT_FOUND,"No first victory has been recorded for this boss and difficulty."));
            UUID player=UUID.fromString(first.value("player"));
            var previous=tx.find("boss_contest_prize",contest);
            PrizeState state=PrizeState.PREVIEW;
            if(previous.isPresent()) {
                require(previous.get().number("amount")==amount && player.toString().equals(previous.get().value("recipient")),
                    DomainException.Code.CONFLICT,"A different prize has already been recorded for this victory.");
                state=PrizeState.ALREADY_AWARDED;
            } else if(award) {
                premium.creditIn(tx,player,amount,"boss-contest:"+contest);
                tx.save("boss_contest_prize",contest,0,fields("administrator",administrator,"recipient",player,
                    "amount",amount,"at",clock.instant(),"wonAt",first.value("at"),"world",first.value("world")));
                state=PrizeState.AWARDED;
            }
            return new ContestPrize(first.value("name"),player,first.value("world"),first.value("at"),state);
        });
    }
    public Result grant(String administrator,UUID recipient,Currency currency,long amount,String reference) {
        text(administrator,"administrator",100);Objects.requireNonNull(recipient);Objects.requireNonNull(currency);
        positive(amount);text(reference,"grant reference",160);
        return store.transaction(tx->{
            row(tx,"account",recipient.toString());
            var input=fields("administrator",administrator,"recipient",recipient,"currency",currency,"amount",amount);
            boolean fresh=receipt(tx,"admin_currency_receipt",reference,input);
            if(fresh) {
                String source="admin-currency:"+reference;
                if(currency==Currency.CROWNS)premium.creditIn(tx,recipient,amount,source);
                else economy.creditIn(tx,Owner.player(recipient),amount,source);
                input.put("at",clock.instant().toString());
                tx.save("admin_currency_audit",key(reference),0,input);
            }
            long balance=currency==Currency.CROWNS?Math.max(0,tx.find("premium_wallet",recipient.toString()).orElseThrow().number("balance"))
                :economy.balanceIn(tx,Owner.player(recipient)).available();
            return new Result(fresh,balance);
        });
    }
}
