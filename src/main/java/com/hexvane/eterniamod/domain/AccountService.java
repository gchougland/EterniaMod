package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.BatchedStore;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class AccountService extends DomainSupport {
    public record Account(UUID id,String displayName,Instant lastSeen,Instant lastDisconnect,boolean introduced) {}
    public record Stats(long playtimeSeconds,Long mobsDefeated,Long resourcesGathered,Instant updatedAt) {}
    private final MemoryTable accounts;
    AccountService(BatchedStore store, Clock clock, Supplier<UUID> ids) {
        super(store, clock, ids);
        accounts = new MemoryTable(store, "account");
    }
    public Optional<String> displayNameNow(UUID player) {
        return accounts.find(player.toString()).map(row -> row.value("name"));
    }
    public boolean introducedNow(UUID player) {
        return accounts.find(player.toString()).filter(row -> !row.value("introduced").isEmpty()).isPresent();
    }
    /** Whether this player has read the beta notice, from memory; safe on any thread. */
    public boolean betaNoticeReadNow(UUID player) {
        return accounts.find(player.toString()).filter(row -> !row.value("betaNotice").isEmpty()).isPresent();
    }
    public boolean markBetaNoticeRead(UUID id) {
        return store.transaction(tx -> {
            var r = row(tx, "account", id.toString());
            if (!r.value("betaNotice").isEmpty()) return false;
            save(tx, r, "betaNotice", clock.instant());
            return true;
        });
    }
    /** Invoke only after the game adapter has authenticated this UUID. */
    public Account recordAuthenticatedLogin(UUID gameId,String displayName) {
        return login(gameId, displayName).account();
    }

    public record Login(Account account, boolean first) {}

    Login login(UUID gameId, String displayName) {
        Objects.requireNonNull(gameId);
        text(displayName, "display name", 64);
        return store.transaction(tx -> {
            var old = tx.find("account", gameId.toString());
            Instant now = clock.instant();
            var values = old.map(r -> changed(r, "name", displayName, "lastSeen", now, "sessionStarted", now))
                .orElseGet(() -> fields("name", displayName, "lastSeen", now, "lastDisconnect", "", "sessionStarted", now, "playSeconds", 0));
            var saved = tx.save("account", gameId.toString(), old.map(TransactionalStore.Row::revision).orElse(0L), values);
            return new Login(account(saved), old.isEmpty());
        });
    }

    public void recordDisconnect(UUID id) { recordDisconnect(id, clock.instant()); }

    public void recordDisconnect(UUID id, Instant departure) {
        store.transaction(tx -> {
            var r = row(tx, "account", id.toString());
            String started = r.value("sessionStarted");
            if (started.isEmpty() && !r.value("lastDisconnect").isEmpty()) return null;
            Instant now = departure;
            long elapsed = started.isEmpty() ? 0 : Math.max(0, Duration.between(Instant.parse(started), now).getSeconds());
            long total = r.value("playSeconds").isEmpty() ? 0 : r.number("playSeconds");
            save(tx, r, "playSeconds", Math.addExact(total, elapsed), "lastDisconnect", now, "lastSeen", now, "sessionStarted", "");
            return null;
        });
    }
    /** First conversation with a Hub NPC; from then on players without a plot join in the housing area. */
    public boolean markIntroduced(UUID id) { return store.transaction(tx->{var r=row(tx,"account",id.toString());if(!r.value("introduced").isEmpty())return false;save(tx,r,"introduced",clock.instant());return true;}); }
    public Optional<Stats> stats(UUID id) {return store.transaction(tx->tx.find("account",id.toString()).map(r->{var activity=tx.find("activity_stats",id.toString());return new Stats(r.value("playSeconds").isEmpty()?0:r.number("playSeconds"),activity.map(a->a.number("kills")).orElse(null),activity.map(a->a.number("resources")).orElse(null),Instant.parse(r.value("lastSeen")));}));}
    /** External authentication/claim verification happens before this method; never pass browser-chosen IDs. */
    public void recordVerifiedIdentity(UUID gameId,String issuer,String subject,String proofReceipt) {
        text(issuer,"issuer",500);text(subject,"subject",300);
        store.transaction(tx->{row(tx,"account",gameId.toString());var data=fields("gameId",gameId,"issuer",issuer,"subject",subject);
            if(!receipt(tx,"identity_receipt",proofReceipt,data))return null;
            String k=key(issuer,subject);var old=tx.find("identity",k);
            require(old.isEmpty()||old.get().value("gameId").equals(gameId.toString()),CONFLICT,"Identity belongs to another game account");
            if(old.isEmpty())tx.save("identity",k,0,data);return null;});
    }
    public Map<UUID,Account> findAll(Collection<UUID> ids){return store.transaction(tx->{var result=new HashMap<UUID,Account>();tx.findAll("account",ids.stream().map(UUID::toString).toList()).values().forEach(row->{var value=account(row);result.put(value.id(),value);});return Map.copyOf(result);});}
    public Optional<Account> find(UUID id) { return store.transaction(tx->tx.find("account",id.toString()).map(AccountService::account)); }
    public Optional<Account> findByName(String name) {text(name,"display name",64);return store.transaction(tx->{var matches=tx.scan("account").stream().filter(r->r.value("name").equalsIgnoreCase(name)).toList();require(matches.size()<=1,CONFLICT,"Display name is ambiguous");return matches.stream().findFirst().map(AccountService::account);});}
    private static Account account(TransactionalStore.Row r) { return new Account(UUID.fromString(r.key()),r.value("name"),Instant.parse(r.value("lastSeen")),r.value("lastDisconnect").isEmpty()?null:Instant.parse(r.value("lastDisconnect")),!r.value("introduced").isEmpty()); }
}
