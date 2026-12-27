package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class OwnershipService extends DomainSupport {
    public enum Kind { UNLOCK, CAPABILITY, QUANTITY }
    /** Receipt prefix of grants on trial ({@code RankService}): spent after every other grant of the same content. */
    static final String TRIAL_PREFIX="rank-reward-trial:";
    public record GrantRequest(String receipt,Owner owner,String contentId,Kind kind,long quantity,Instant validUntil) {
        public GrantRequest { text(receipt,"receipt",240);Objects.requireNonNull(owner);content(contentId);Objects.requireNonNull(kind);positive(quantity);
            require(kind==Kind.QUANTITY||quantity==1,INVALID_INPUT,"Unlock/capability grants have quantity one"); }
    }
    public record Grant(String id,Owner owner,String contentId,Kind kind,long quantity,long available,Instant validUntil,boolean revoked) {}
    public record Reservation(String id,Owner owner,String contentId,long quantity,String state) {}
    public Optional<Reservation> findReservation(String id) { return store.transaction(tx->tx.find("quantity_reservation",id).map(OwnershipService::reservation)); }
    private final java.util.function.Function<String,List<TransactionalStore.Row>> groupedGrants;
    private static final String RANK_GRANTS = "owner_rank_grants";
    private static final long RANK_INDEX_VERSION = 2;
    OwnershipService(com.hexvane.eterniamod.persistence.BatchedStore s,Clock c,Supplier<UUID> i) {
        super(s,c,i);
        groupedGrants=s.groupCommittedRows("grant",row -> {
            String owner = row.value("owner"), content = row.value("content");
            if (content.startsWith("eternia:prop/")) return owner + "/" + content;
            if (GuildBenefitService.WAYGATE.equals(content)) return owner;
            return content.startsWith("eternia:path/") && owner.startsWith(Owner.Kind.GUILD.name()+":") ? "paths:"+owner : null;
        });
        s.transaction(tx -> {
            // Rebuilt in full whenever the version rises. Version 1 was first built by a release that the live server
            // then rolled back from; the older build it ran meanwhile recorded rank purchases without indexing them.
            var marker = tx.find(RANK_GRANTS, "~initialized");
            if (marker.map(row -> row.number("version")).orElse(0L) < RANK_INDEX_VERSION) {
                var byOwner = new HashMap<String,LinkedHashSet<String>>();
                for (var row : tx.scan("grant")) {
                    if (rankContent(row.value("content")))
                        byOwner.computeIfAbsent(row.value("owner"), ignored -> new LinkedHashSet<>()).add(row.key());
                }
                byOwner.forEach((owner, keys) -> {
                    var index = tx.find(RANK_GRANTS, owner);
                    index.ifPresent(row -> row.value("keys").lines().filter(k -> !k.isEmpty()).forEach(keys::add));
                    tx.save(RANK_GRANTS, owner, index.map(TransactionalStore.Row::revision).orElse(0L), fields("keys", String.join("\n", keys)));
                });
                tx.save(RANK_GRANTS, "~initialized", marker.map(TransactionalStore.Row::revision).orElse(0L), fields("version", RANK_INDEX_VERSION));
            }
            return null;
        });
    }
    public boolean ownsWaygateNow(Owner owner){return groupedGrants.apply(owner.key()).stream().anyMatch(this::usable);}
    public boolean ownsPropNow(Owner owner, String content) {
        return groupedGrants.apply(owner.key() + "/" + content).stream().anyMatch(this::usable);
    }
    public Set<String> guildPathsNow(UUID guild) {
        return groupedGrants.apply("paths:"+Owner.guild(guild).key()).stream().filter(this::usable)
            .map(row -> row.value("content")).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
    public Grant grant(GrantRequest request) { return store.transaction(tx->grantIn(tx,request)); }
    /** Fetch existing receipts and grants together, then apply the usual receipt and ownership checks. */
    public void grantAll(List<GrantRequest> requests) {
        store.transaction(tx -> {
            var keys = requests.stream().map(request -> key(request.receipt())).toList();
            var existing = tx.findAll("grant_receipt", keys);
            tx.findAll("grant", existing.keySet());
            for (var request : requests) grantIn(tx, request);
            return null;
        });
    }
    public Grant grantCreatorTitle(UUID player) {
        Owner owner = Owner.player(player);
        return store.transaction(tx -> {
            row(tx, "account", player.toString());
            String receipt = PlaytestService.heraldReceipt(owner.key());
            Grant approval = recordGrant(tx, new GrantRequest(receipt, owner, PlaytestService.HERALD_TITLE, Kind.UNLOCK, 1, null));
            if (!approval.revoked()) return approval;
            var existing = row(tx, "grant", approval.id());
            require(matches(existing, owner, PlaytestService.HERALD_TITLE) && receipt.equals(existing.value("receipt"))
                && approval.kind() == Kind.UNLOCK && approval.quantity() == 1 && approval.validUntil() == null,
                INVALID_STATE, "The saved Herald approval does not match this creator.");
            return grant(save(tx, existing, "revoked", false, "available", 1));
        });
    }
    Grant grantIn(TransactionalStore.Transaction tx,GrantRequest r) {
        require(!PlaytestService.HERALD_TITLE.equals(r.contentId()), FORBIDDEN, "Only staff can award the Herald title to an approved creator.");
        return recordGrant(tx, r);
    }
    boolean approvedCreator(TransactionalStore.Transaction tx, UUID creator) {
        var owner = Owner.player(creator);
        return tx.find("grant", key(PlaytestService.heraldReceipt(owner.key())))
            .filter(row -> matches(row, owner, PlaytestService.HERALD_TITLE) && usable(row)).isPresent();
    }
    private Grant recordGrant(TransactionalStore.Transaction tx,GrantRequest r) {
        var data=fields("owner",r.owner.key(),"content",r.contentId,"kind",r.kind,"quantity",r.quantity,"until",r.validUntil);
        boolean fresh=receipt(tx,"grant_receipt",r.receipt,data);String id=key(r.receipt);
        if(fresh) {
            tx.save("grant",id,0,fields("owner",r.owner.key(),"content",r.contentId,"kind",r.kind,"quantity",r.quantity,"available",r.quantity,"until",r.validUntil,"revoked",false,"receipt",r.receipt));
            if (rankContent(r.contentId)) {
                var index = tx.find(RANK_GRANTS, r.owner.key());
                var keys = index.map(row -> new LinkedHashSet<>(row.value("keys").lines().toList())).orElseGet(LinkedHashSet::new);
                if (keys.add(id)) tx.save(RANK_GRANTS, r.owner.key(), index.map(TransactionalStore.Row::revision).orElse(0L),
                    fields("keys", String.join("\n", keys)));
            }
        }
        return grant(row(tx,"grant",id));
    }
    /** Adds to one running quantity per owner and content, so counts that go up and down often stay one row. */
    void addIn(TransactionalStore.Transaction tx,Owner owner,String contentId,long quantity) {
        positive(quantity);content(contentId);
        String receipt="count:"+owner.key()+":"+contentId;var row=tx.find("grant",key(receipt));
        if(row.isEmpty())recordGrant(tx,new GrantRequest(receipt,owner,contentId,Kind.QUANTITY,quantity,null));
        else save(tx,row.get(),"quantity",Math.addExact(row.get().number("quantity"),quantity),"available",Math.addExact(row.get().number("available"),quantity));
    }
    public boolean owns(Owner owner,String contentId) { return store.transaction(tx->ownsIn(tx,owner,contentId)); }
    boolean ownsIn(TransactionalStore.Transaction tx,Owner owner,String contentId) {
        return tx.scan("grant").stream().anyMatch(r->matches(r,owner,contentId)&&usable(r));
    }
    public Set<String> ownedContent(Owner owner) {
        return store.transaction(tx -> Set.copyOf(ownedContentIn(tx, owner)));
    }
    Set<String> ownedContentIn(TransactionalStore.Transaction tx, Owner owner) {
        var content = new HashSet<String>();
        for (var row : tx.scan("grant")) {
            if (row.value("owner").equals(owner.key()) && usable(row)) content.add(row.value("content"));
        }
        return content;
    }
    private boolean usable(TransactionalStore.Row row) {
        return active(row) && (!row.value("kind").equals(Kind.QUANTITY.name()) || row.number("available") > 0
            || DecorationUnlock.applies(row.value("content")));
    }
    private static boolean rankContent(String content) {
        return content.startsWith(SupporterRanks.RANK_PREFIX) || content.startsWith(SupporterRanks.STEP_PREFIX);
    }
    Set<String> activeRankContentIn(TransactionalStore.Transaction tx, Owner owner) {
        var index = tx.find(RANK_GRANTS, owner.key());
        if (index.isEmpty()) return Set.of();
        var result = new HashSet<String>();
        for (var row : tx.findAll("grant", index.get().value("keys").lines().toList()).values())
            if (owner.key().equals(row.value("owner")) && rankContent(row.value("content")) && active(row))
                result.add(row.value("content"));
        return result;
    }
    public long available(Owner owner,String contentId) { return store.transaction(tx->availableIn(tx,owner,contentId)); }
    long availableIn(TransactionalStore.Transaction tx,Owner owner,String contentId) {
        long sum=0;for(var r:tx.scan("grant"))if(matches(r,owner,contentId)&&active(r)&&r.value("kind").equals("QUANTITY"))sum=Math.addExact(sum,r.number("available"));return sum;
    }
    public List<Grant> grants(Owner owner) { return store.transaction(tx->tx.scan("grant").stream().filter(r->r.value("owner").equals(owner.key())).map(OwnershipService::grant).toList()); }
    public Reservation reserve(Owner owner,String contentId,long quantity,String receipt) { return store.transaction(tx->reserveIn(tx,owner,contentId,quantity,receipt)); }
    Reservation reserveIn(TransactionalStore.Transaction tx,Owner owner,String contentId,long quantity,String receipt) {
        positive(quantity);content(contentId);var input=fields("owner",owner.key(),"content",contentId,"quantity",quantity);
        String id=key(receipt);
        if(!receipt(tx,"quantity_reserve_receipt",receipt,input))return reservation(row(tx,"quantity_reservation",id));
        require(availableIn(tx,owner,contentId)>=quantity,INSUFFICIENT_BALANCE,"Not enough available content");
        var allocation=new TreeMap<>(input);long left=quantity;
        // Grants still on trial (a subscription reward not yet kept for good) are spent last.
        var grants=new ArrayList<>(tx.scan("grant"));grants.sort(Comparator.comparing(r->r.value("receipt").startsWith(TRIAL_PREFIX)));
        for(var r:grants) {
            if(left==0)break;
            if(!matches(r,owner,contentId)||!active(r)||!r.value("kind").equals("QUANTITY"))continue;
            long take=Math.min(left,r.number("available"));if(take==0)continue;
            allocation.put("grant."+r.key(),Long.toString(take));save(tx,r,"available",r.number("available")-take);left-=take;
        }
        allocation.put("state","RESERVED");return reservation(tx.save("quantity_reservation",id,0,allocation));
    }
    public void consumeReservation(String id) { store.transaction(tx->{finishReservationIn(tx,id,true);return null;}); }
    public void releaseReservation(String id) { store.transaction(tx->{finishReservationIn(tx,id,false);return null;}); }
    void finishReservationIn(TransactionalStore.Transaction tx,String id,boolean consume) {
        var reservation=row(tx,"quantity_reservation",id);String target=consume?"CONSUMED":"RELEASED";
        if(reservation.value("state").equals(target))return;
        require(reservation.value("state").equals("RESERVED"),INVALID_STATE,"Reservation has already completed");
        for(var entry:reservation.fields().entrySet()) if(entry.getKey().startsWith("grant.")) {
            var grant=row(tx,"grant",entry.getKey().substring(6));
            if(consume)require(active(grant),INVALID_STATE,"A reserved grant is no longer active");
            else if(active(grant))save(tx,grant,"available",Math.addExact(grant.number("available"),Long.parseLong(entry.getValue())));
        }
        save(tx,reservation,"state",target);
    }
    public void revokeSource(String receipt) { store.transaction(tx->{revokeIn(tx,receipt);return null;}); }
    void revokeIn(TransactionalStore.Transaction tx,String receipt) {
        var pending=new ArrayDeque<String>();var visited=new HashSet<String>();pending.add(key(receipt));
        var links=tx.scan("grant_derivation");
        while(!pending.isEmpty()){
            String id=pending.removeFirst();if(!visited.add(id))continue;
            var grant=row(tx,"grant",id);if(!grant.value("revoked").equals("true"))save(tx,grant,"revoked",true,"available",0);
            for(var link:links)if(link.value("parent").equals(id))pending.add(link.value("child"));
        }
    }
    private boolean active(TransactionalStore.Row r) { return !r.value("revoked").equals("true")&&future(r.value("until"),clock.instant()); }
    private static boolean matches(TransactionalStore.Row r,Owner o,String content) { return r.value("owner").equals(o.key())&&r.value("content").equals(content); }
    private static Grant grant(TransactionalStore.Row r) { return new Grant(r.key(),Owner.parse(r.value("owner")),r.value("content"),Kind.valueOf(r.value("kind")),r.number("quantity"),r.number("available"),r.value("until").isEmpty()?null:Instant.parse(r.value("until")),Boolean.parseBoolean(r.value("revoked"))); }
    private static Reservation reservation(TransactionalStore.Row r) { return new Reservation(r.key(),Owner.parse(r.value("owner")),r.value("content"),r.number("quantity"),r.value("state")); }
}
