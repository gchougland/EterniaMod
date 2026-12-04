package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

public final class JournalService extends DomainSupport {
    public enum State { PREPARED, SNAPSHOT_READY, WORLD_APPLIED, PACKED, COMPLETED, RECOVERY_REQUIRED, CANCELLED }
    public record Operation(UUID id,String kind,Owner owner,State state,long revision,String snapshotRef,String snapshotHash,String detail) {
        public boolean blocksHousing(){return JournalService.blocksHousing(state.name());}
    }
    // PACKED is a stable waiting state. Its own slot stays locked until the player restores it.
    private static boolean blocksHousing(String state){return !state.equals("COMPLETED")&&!state.equals("CANCELLED")&&!state.equals("PACKED");}
    JournalService(TransactionalStore s,Clock c,Supplier<UUID> i) { super(s,c,i); }
    private MemoryTable operations;
    private record Unfinished(List<TransactionalStore.Row> source,Map<Owner,String> firstLocks, Set<Owner> multipleLocks) {}
    private volatile Unfinished unfinishedOwners=new Unfinished(null,Map.of(),Set.of());
    /** Keeps the operations in memory for checks that must answer on a world thread. Called once while the services start. */
    void keepInMemory(com.hexvane.eterniamod.persistence.BatchedStore batched){operations=new MemoryTable(batched,"operation");}
    /** Whether the owner has an operation that blocks housing, from the committed operations kept in memory: no storage, any
     * thread. The owner set is rebuilt only after a commit changes an operation. */
    public boolean hasHousingLockNow(Owner owner){
        if(operations==null)return unfinished().stream().anyMatch(op->op.owner().equals(owner)&&op.blocksHousing());
        return housingLocks().firstLocks().containsKey(owner);
    }
    private Unfinished housingLocks() {
        var rows=operations.rows();
        var cached=unfinishedOwners;
        if (cached.source()==rows) return cached;
        var first=new HashMap<Owner,String>();
        var multiple=new HashSet<Owner>();
        for (var row : rows) {
            if (!blocksHousing(row.value("state"))) continue;
            Owner owner;
            try { owner=Owner.parse(row.value("owner")); }
            catch (RuntimeException invalidOwner) { continue; }
            if (first.putIfAbsent(owner,row.key())!=null) multiple.add(owner);
        }
        cached=new Unfinished(rows,Map.copyOf(first),Set.copyOf(multiple));
        unfinishedOwners=cached;
        return cached;
    }
    /** A prepared edit holds its own lock while checking for competing housing operations. */
    public boolean hasOtherHousingLockNow(Owner owner, UUID operation) {
        var locks=housingLocks();
        var first=locks.firstLocks().get(owner);
        return first!=null && (!operation.toString().equals(first) || locks.multipleLocks().contains(owner));
    }
    /** Personal plots with a committed interrupted pickup. Used to schedule recovery when Home opens. */
    public Set<UUID> pickupPlotsNow(Owner owner) {
        if (!hasHousingLockNow(owner)) return Set.of();
        var plots = new HashSet<UUID>();
        for (var row : operations.rows()) {
            if (!"RECOVERY_REQUIRED".equals(row.value("state")) || !"PICKUP".equals(row.value("kind"))
                || !owner.key().equals(row.value("owner"))) continue;
            try { plots.add(UUID.fromString(row.value("detail"))); }
            catch (IllegalArgumentException invalidPlot) { /* Legacy entries without a plot id require manual recovery. */ }
        }
        return Set.copyOf(plots);
    }
    public Operation prepare(UUID id,String kind,Owner owner,String detail) { return store.transaction(tx->prepareIn(tx,id,kind,owner,detail)); }
    Operation prepareIn(TransactionalStore.Transaction tx,UUID id,String kind,Owner owner,String detail) {
        text(kind,"operation kind",80);text(detail,"operation detail",100000);
        var previous=tx.find("operation",id.toString());
        if(previous.isPresent()) { var p=previous.get();require(p.value("kind").equals(kind)&&p.value("owner").equals(owner.key())&&p.value("detail").equals(detail),CONFLICT,"Operation id reused");return operation(p); }
        return operation(tx.save("operation",id.toString(),0,fields("kind",kind,"owner",owner.key(),"detail",detail,"state",State.PREPARED,"snapshotRef","","snapshotHash","","at",clock.instant())));
    }
    public Operation attachVerifiedSnapshot(UUID id,long revision,String reference,String sha256) {
        text(reference,"snapshot reference",2000);require(sha256!=null&&sha256.matches("[0-9a-f]{64}"),INVALID_INPUT,"Expected SHA256");
        return store.transaction(tx->{var r=row(tx,"operation",id.toString());require(r.revision()==revision,CONFLICT,"Operation changed");
            require(r.value("state").equals("PREPARED"),INVALID_STATE,"Snapshot can only be attached before applying world changes");
            return operation(save(tx,r,"snapshotRef",reference,"snapshotHash",sha256,"state",State.SNAPSHOT_READY));});
    }
    /** WORLD_APPLIED is an acknowledgement by the native adapter, never a simulated world mutation. */
    public Operation advance(UUID id,long revision,State target) { return store.transaction(tx->advanceIn(tx,id,revision,target)); }
    Operation advanceIn(TransactionalStore.Transaction tx,UUID id,long revision,State target) {
        var r=row(tx,"operation",id.toString());require(r.revision()==revision,CONFLICT,"Operation changed");State from=State.valueOf(r.value("state"));
        boolean valid=switch(from) {
            case PREPARED -> target==State.SNAPSHOT_READY||target==State.WORLD_APPLIED||target==State.CANCELLED||target==State.RECOVERY_REQUIRED;
            case SNAPSHOT_READY -> target==State.WORLD_APPLIED||target==State.CANCELLED||target==State.RECOVERY_REQUIRED;
            case WORLD_APPLIED -> target==State.COMPLETED||target==State.PACKED||target==State.RECOVERY_REQUIRED;
            case PACKED -> target==State.WORLD_APPLIED||target==State.RECOVERY_REQUIRED;
            case RECOVERY_REQUIRED -> target==State.SNAPSHOT_READY||target==State.WORLD_APPLIED||target==State.PACKED||target==State.CANCELLED;
            default -> false;
        };
        require(valid,INVALID_STATE,"Illegal journal transition");
        if(target==State.SNAPSHOT_READY||target==State.PACKED)require(!r.value("snapshotHash").isEmpty(),INVALID_STATE,"Verified snapshot is required");
        return operation(save(tx,r,"state",target,"at",clock.instant()));
    }
    public Optional<Operation> find(UUID id) { return store.transaction(tx->tx.find("operation",id.toString()).map(JournalService::operation)); }
    public List<Operation> unfinished() { return store.transaction(tx->tx.scan("operation").stream().filter(r->!Set.of("COMPLETED","CANCELLED").contains(r.value("state"))).map(JournalService::operation).toList()); }
    static Operation operation(TransactionalStore.Row r) { return new Operation(UUID.fromString(r.key()),r.value("kind"),Owner.parse(r.value("owner")),State.valueOf(r.value("state")),r.revision(),r.value("snapshotRef"),r.value("snapshotHash"),r.value("detail")); }
}
